package org.antigem.hearnear;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.widget.Toast;

/**
 * Foreground service that owns the microphone -> DSP -> earphone engine.
 *
 * Keeps listening alive when the app is in the background or the screen is
 * off, shows an ongoing notification with a Stop action, and holds a partial
 * wake lock while running. Stops on unsafe routing, device loss, audio focus
 * loss, a Stop tap, or when the task is removed from recents.
 */
public final class ListeningService extends Service {
    public interface Listener {
        void onListeningStateChanged();
        void onListeningStopped(String message, boolean isError);
    }

    public final class LocalBinder extends Binder {
        public ListeningService getService() {
            return ListeningService.this;
        }
    }

    public static final String ACTION_START = "org.antigem.hearnear.action.START";
    public static final String ACTION_STOP = "org.antigem.hearnear.action.STOP";

    private static final String EXTRA_PROFILE = "profile";
    private static final String EXTRA_GAIN = "gainDb";
    private static final String EXTRA_GUARD = "guard";
    private static final String EXTRA_NOISE_REDUCTION = "noiseReduction";
    private static final String EXTRA_OUTPUT_KEY = "outputKey";

    private static final String CHANNEL_ID = "hearnear_listening";
    private static final int NOTIFICATION_ID = 4108;
    private static final int REQ_CONTENT = 1;
    private static final int REQ_STOP = 2;

    private final LocalBinder binder = new LocalBinder();
    private Handler mainHandler;
    private AudioManager audioManager;
    private AudioEngine engine;
    private Listener listener;
    private PowerManager.WakeLock wakeLock;

    private boolean running = false;
    private boolean foregroundStarted = false;
    private String pendingError = "";

    private AudioFocusRequest focusRequest;
    private int savedSystemVolume = -1;
    private int cappedSystemVolume = -1;

    private final AudioManager.OnAudioFocusChangeListener focusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int change) {
                    if (change == AudioManager.AUDIOFOCUS_LOSS
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                        if (running) {
                            stopInternal("Listening stopped because another app started using audio.", true, true);
                        }
                    }
                }
            };

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
            // Nothing to do; listening continues until the active output is lost.
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
            if (!running || engine == null) {
                return;
            }
            String key = engine.getOutputKey();
            if (key != null && !key.isEmpty() && !AudioRoute.isOutputAvailable(audioManager, key)) {
                String msg = engine.isOutputWireless()
                        ? "Bluetooth earbuds disconnected. Listening stopped."
                        : "Earphones unplugged. Listening stopped.";
                stopInternal(msg, true, true);
            }
        }
    };

    private final AudioEngine.Listener engineListener = new AudioEngine.Listener() {
        @Override
        public void onRuntimeError(final String message) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (running) {
                        stopInternal(message, true, true);
                    }
                }
            });
        }

        @Override
        public void onGuardChanged(boolean active) {
            // Activity polls guard state while visible; notification stays simple.
        }
    };

    public static void sendStart(Context context, String profileName, float gainDb,
                                 boolean guardEnabled, int noiseReductionMode,
                                 String preferredOutputKey) {
        Intent intent = new Intent(context, ListeningService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PROFILE, profileName)
                .putExtra(EXTRA_GAIN, gainDb)
                .putExtra(EXTRA_GUARD, guardEnabled)
                .putExtra(EXTRA_NOISE_REDUCTION, NoiseReducer.clampMode(noiseReductionMode))
                .putExtra(EXTRA_OUTPUT_KEY, preferredOutputKey == null ? "" : preferredOutputKey);
        context.startForegroundService(intent);
    }

    public static void sendStop(Context context) {
        Intent intent = new Intent(context, ListeningService.class).setAction(ACTION_STOP);
        context.startService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        engine = new AudioEngine(this, engineListener);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HearNear:listening");
            wakeLock.setReferenceCounted(false);
        }
        createNotificationChannel();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_START.equals(action)) {
            if (!foregroundStarted && !ensureForeground("Starting listening\u2026")) {
                stopInternal("Could not start background listening. Keep HearNear open and try again.", true, true);
                return START_NOT_STICKY;
            }
            String profile = intent.getStringExtra(EXTRA_PROFILE);
            float gainDb = intent.getFloatExtra(EXTRA_GAIN, 6f);
            boolean guard = intent.getBooleanExtra(EXTRA_GUARD, true);
            int noiseReductionMode = NoiseReducer.clampMode(
                    intent.getIntExtra(EXTRA_NOISE_REDUCTION, NoiseReducer.MODE_LIGHT));
            String outputKey = intent.getStringExtra(EXTRA_OUTPUT_KEY);
            beginListening(profile, gainDb, guard, noiseReductionMode, outputKey);
        } else if (ACTION_STOP.equals(action)) {
            stopInternal(null, false, true);
        } else {
            stopInternal(null, false, true);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // If Mom swipes the app away from recents, stop listening rather than
        // leaving an invisible microphone running.
        stopInternal(null, false, true);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        stopInternal(null, false, false);
        listener = null;
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    /* ---------------------------------------------------------------- */
    /* Listening lifecycle                                              */
    /* ---------------------------------------------------------------- */

    private void beginListening(String profileName, float gainDb, boolean guardEnabled,
                                int noiseReductionMode, String preferredOutputKey) {
        if (running) {
            DspProcessor.Params params = HearingProfile.fromStored(profileName)
                    .toParams(gainDb, guardEnabled, noiseReductionMode);
            engine.updateParams(params);
            notifyState();
            return;
        }
        AudioRoute.Output target = AudioRoute.chooseOutput(audioManager, preferredOutputKey);
        if (target == null) {
            stopInternal("Connect wired earphones or Bluetooth earbuds first. Phone speaker output is blocked.", true, true);
            return;
        }
        if (!requestAudioFocus()) {
            stopInternal("Another app is controlling audio right now. Close it and try again.", true, true);
            return;
        }
        applySafeStartVolume();
        DspProcessor.Params params = HearingProfile.fromStored(profileName)
                .toParams(gainDb, guardEnabled, noiseReductionMode);
        boolean ok = engine.start(params, preferredOutputKey);
        if (!ok) {
            restoreSafeStartVolume();
            abandonAudioFocus();
            stopInternal(engine.getLastError(), true, true);
            return;
        }

        running = true;
        acquireWakeLock();
        try {
            audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler);
        } catch (Exception ignored) { }
        updateNotification(notificationText());
        notifyState();
    }

    private void stopInternal(String message, boolean isError, boolean stopService) {
        running = false;
        if (audioManager != null) {
            try {
                audioManager.unregisterAudioDeviceCallback(deviceCallback);
            } catch (Exception ignored) { }
        }
        if (engine != null) {
            engine.stop();
        }
        abandonAudioFocus();
        restoreSafeStartVolume();
        releaseWakeLock();
        if (foregroundStarted) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Exception ignored) { }
            foregroundStarted = false;
        }
        Listener l = listener;
        if (l != null) {
            if (message != null && !message.isEmpty()) {
                l.onListeningStopped(message, isError);
            } else {
                l.onListeningStateChanged();
            }
        } else if (message != null && !message.isEmpty() && isError) {
            pendingError = message;
        }
        if (stopService) {
            stopSelf();
        }
    }

    public String takePendingError() {
        String pending = pendingError;
        pendingError = "";
        return pending;
    }

    public boolean isRunning() {
        return running;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void clearListener(Listener l) {
        if (listener == l) {
            listener = null;
        }
    }

    public void updateParams(DspProcessor.Params params) {
        if (engine != null && params != null) {
            engine.updateParams(params);
        }
    }

    public float getInputLevelDb() {
        return engine != null ? engine.getInputLevelDb() : -120f;
    }

    public boolean isGuardActive() {
        return running && engine != null && engine.isGuardActive();
    }

    public String getInputRouteName() {
        return engine != null ? engine.getInputRouteName() : "";
    }

    public String getOutputRouteName() {
        return engine != null ? engine.getOutputRouteName() : "";
    }

    public boolean isOutputWireless() {
        return engine != null && engine.isOutputWireless();
    }

    private void notifyState() {
        Listener l = listener;
        if (l != null) {
            l.onListeningStateChanged();
        }
    }

    /* ---------------------------------------------------------------- */
    /* Audio focus and safe-start volume                                */
    /* ---------------------------------------------------------------- */

    private boolean requestAudioFocus() {
        abandonAudioFocus();
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(focusListener, mainHandler)
                .build();
        int result = audioManager.requestAudioFocus(focusRequest);
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            focusRequest = null;
            return false;
        }
        return true;
    }

    private void abandonAudioFocus() {
        if (focusRequest != null) {
            try {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } catch (Exception ignored) { }
            focusRequest = null;
        }
    }

    /**
     * If the media volume is already high, lower it to half for startup and
     * remember it. On stop we restore it only if the user did not change it.
     */
    private void applySafeStartVolume() {
        savedSystemVolume = -1;
        cappedSystemVolume = -1;
        try {
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (max > 0 && current > Math.round(max * 0.65f)) {
                int safe = Math.max(1, Math.round(max * 0.5f));
                if (safe < current) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, safe, 0);
                    savedSystemVolume = current;
                    cappedSystemVolume = safe;
                    try {
                        Toast.makeText(this, "Phone volume lowered for a safe start", Toast.LENGTH_LONG).show();
                    } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) {
            savedSystemVolume = -1;
            cappedSystemVolume = -1;
        }
    }

    private void restoreSafeStartVolume() {
        if (savedSystemVolume >= 0 && cappedSystemVolume >= 0) {
            try {
                int current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                if (current == cappedSystemVolume) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, savedSystemVolume, 0);
                }
            } catch (Exception ignored) { }
        }
        savedSystemVolume = -1;
        cappedSystemVolume = -1;
    }

    private void acquireWakeLock() {
        if (wakeLock != null && !wakeLock.isHeld()) {
            try {
                wakeLock.acquire();
            } catch (Exception ignored) { }
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Exception ignored) { }
        }
    }

    /* ---------------------------------------------------------------- */
    /* Foreground notification                                          */
    /* ---------------------------------------------------------------- */

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Listening status", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Shown while HearNear is listening, including with the screen off.");
        channel.setShowBadge(false);
        channel.enableVibration(false);
        channel.setSound(null, null);
        nm.createNotificationChannel(channel);
    }

    private boolean ensureForeground(String text) {
        try {
            Notification n = buildNotification(text);
            if (Build.VERSION.SDK_INT >= 29) {
                int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
                startForeground(NOTIFICATION_ID, n, types);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
            foregroundStarted = true;
            return true;
        } catch (Throwable t) {
            foregroundStarted = false;
            return false;
        }
    }

    private void updateNotification(String text) {
        if (!foregroundStarted) {
            return;
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification(text));
            }
        } catch (Exception ignored) { }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, REQ_CONTENT, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stop = new Intent(this, ListeningService.class).setAction(ACTION_STOP);
        PendingIntent stopIntent = PendingIntent.getService(this, REQ_STOP, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_stop),
                "Stop listening", stopIntent).build();

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_hearnear)
                .setContentTitle("HearNear is listening")
                .setContentText(text)
                .setContentIntent(contentIntent)
                .addAction(stopAction)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build();
    }

    private String notificationText() {
        String out = engine != null ? engine.getOutputRouteName() : "";
        if (out == null || out.isEmpty()) {
            out = "earphones";
        }
        String text = "Phone mic \u2192 " + out;
        if (engine != null && engine.isOutputWireless()) {
            text += " \u00B7 Bluetooth delay";
        }
        return text;
    }
}
