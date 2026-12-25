package org.antigem.hearnear;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Process;
import android.os.SystemClock;

/**
 * Single-thread, low-latency microphone -> DSP -> earphone engine.
 *
 * Output may be wired earphones or Bluetooth earbuds (A2DP / LE Audio).
 * Capture is always the phone's own built-in microphone, never an earbud mic.
 *
 * Safety properties:
 *  - refuses phone-speaker output and stops if the output route is unsafe;
 *  - aborts if Android routes capture through a wired/Bluetooth headset mic;
 *  - stops cleanly when the route is removed (the Activity also monitors this).
 */
public final class AudioEngine {
    public interface Listener {
        /** Called from the audio thread. Post to the main thread before touching UI. */
        void onRuntimeError(String message);

        /** Called from the audio thread only when the guard state changes. */
        void onGuardChanged(boolean active);
    }

    private final AudioManager audioManager;
    private final Listener listener;

    private volatile DspProcessor.Params pendingParams;
    private DspProcessor.Params appliedParams;
    private volatile boolean running = false;
    private volatile DspProcessor dsp;
    private volatile AudioRecord recorder;
    private volatile AudioTrack track;
    private Thread worker;
    private final Object releaseLock = new Object();

    private volatile String lastError = "";
    private volatile int sampleRate = 48000;
    private volatile int chunkFrames = 256;
    private volatile int recordBufferBytes = 0;
    private volatile int trackBufferBytes = 0;
    private volatile float inputLevelDb = -120f;
    private volatile boolean guardActive = false;
    private volatile String inputRouteName = "";
    private volatile String outputRouteName = "";
    private volatile String outputKey = "";
    private volatile boolean outputWireless = false;
    private final boolean lowLatencyOutputFeature;
    private final boolean proAudioFeature;

    public AudioEngine(Context context, Listener listener) {
        Context app = context.getApplicationContext();
        this.audioManager = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        this.listener = listener;
        PackageManager pm = app.getPackageManager();
        this.lowLatencyOutputFeature = pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY);
        this.proAudioFeature = pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_PRO);
    }

    public String getLastError() {
        return lastError;
    }

    public boolean isRunning() {
        return running;
    }

    public float getInputLevelDb() {
        return inputLevelDb;
    }

    public boolean isGuardActive() {
        return guardActive;
    }

    public int getSampleRate() {
        return sampleRate;
    }

    public int getChunkFrames() {
        return chunkFrames;
    }

    public float getChunkMs() {
        return chunkFrames * 1000f / sampleRate;
    }

    public int getRecordBufferBytes() {
        return recordBufferBytes;
    }

    public int getTrackBufferBytes() {
        return trackBufferBytes;
    }

    public boolean hasLowLatencyOutputFeature() {
        return lowLatencyOutputFeature;
    }

    public boolean hasProAudioFeature() {
        return proAudioFeature;
    }

    public String getInputRouteName() {
        return inputRouteName;
    }

    public String getOutputRouteName() {
        return outputRouteName;
    }

    /** Key of the target output chosen for the current/last start. */
    public String getOutputKey() {
        return outputKey;
    }

    public boolean isOutputWireless() {
        return outputWireless;
    }

    public void updateParams(DspProcessor.Params params) {
        if (params != null) {
            pendingParams = params;
        }
    }

    /**
     * Starts listening. preferredOutputKey may be empty to prefer wired first,
     * then Bluetooth. Returns false with getLastError() set when not possible.
     */
    public synchronized boolean start(DspProcessor.Params params, String preferredOutputKey) {
        if (running) {
            return true;
        }
        lastError = "";
        pendingParams = params;
        appliedParams = null;
        guardActive = false;
        inputLevelDb = -120f;
        outputKey = "";
        outputWireless = false;
        outputRouteName = "";

        AudioRoute.Output chosen = AudioRoute.chooseOutput(audioManager, preferredOutputKey);
        if (chosen == null) {
            lastError = "Connect wired earphones or Bluetooth earbuds first.";
            return false;
        }
        outputKey = chosen.key;
        outputRouteName = chosen.label;
        outputWireless = chosen.kind == AudioRoute.KIND_BLUETOOTH;

        int sr = parsePositiveInt(audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE), 48000);
        if (sr < 32000 || sr > 96000) {
            sr = 48000;
        }
        int fpb = parsePositiveInt(audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER), 256);
        if (fpb < 96 || fpb > 512) {
            fpb = 256;
        }
        sampleRate = sr;
        chunkFrames = fpb;

        AudioRecord rec = null;
        AudioTrack trk = null;
        try {
            AudioDeviceInfo builtInMic = AudioRoute.findBuiltInMic(audioManager);
            AudioDeviceInfo targetOutput = chosen.device;

            // Open the phone's built-in mic. Try the voice-recognition source
            // first, then plain MIC. Reject any source that Android routes
            // through a wired or Bluetooth headset microphone.
            int[] sources = new int[]{
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC
            };
            boolean micReady = false;
            boolean sawHeadsetMic = false;
            for (int source : sources) {
                AudioRecord candidate = buildRecord(source, sr, fpb, builtInMic);
                if (candidate == null) {
                    continue;
                }
                try {
                    candidate.startRecording();
                } catch (Exception e) {
                    releaseQuietly(candidate, null);
                    continue;
                }
                if (candidate.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    releaseQuietly(candidate, null);
                    continue;
                }
                AudioDeviceInfo routedIn = waitForRoutedInput(candidate);
                if (routedIn != null && AudioRoute.isHeadsetMicType(routedIn.getType())) {
                    sawHeadsetMic = true;
                    releaseQuietly(candidate, null);
                    continue;
                }
                inputRouteName = routedIn != null ? AudioRoute.labelOf(routedIn) : "Phone microphone";
                rec = candidate;
                micReady = true;
                break;
            }
            if (!micReady || rec == null) {
                if (sawHeadsetMic) {
                    lastError = "Android is using the earbud microphone. Use earphones without a microphone, or check phone audio settings.";
                } else {
                    lastError = "Could not access the phone microphone. Close other audio apps and try again.";
                }
                return false;
            }

            int minTrack = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minTrack <= 0) {
                lastError = "This phone does not support the required audio output format.";
                releaseQuietly(rec, null);
                return false;
            }
            int trackBuf = Math.max(minTrack, fpb * 2 * 4);
            AudioFormat outFormat = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            AudioTrack builtTrack = new AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(outFormat)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(trackBuf)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build();
            if (builtTrack.getState() != AudioTrack.STATE_INITIALIZED) {
                lastError = "Could not open the audio output. Check that the earphones are connected.";
                releaseQuietly(rec, builtTrack);
                return false;
            }
            // Stay silent until Android confirms the output is on earphones
            // (wired or Bluetooth), never on the phone speaker.
            try {
                builtTrack.setVolume(0f);
            } catch (Exception ignored) { }
            try {
                builtTrack.setPreferredDevice(targetOutput);
            } catch (Exception ignored) { /* preference only; route is verified below */ }
            trk = builtTrack;
            trackBufferBytes = trackBuf;

            recorder = rec;
            track = trk;

            try {
                trk.play();
            } catch (Exception e) {
                lastError = "Could not start the audio output.";
                releaseAll();
                return false;
            }
            if (trk.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                lastError = "Could not start the audio output.";
                releaseAll();
                return false;
            }

            // Verify the output route. Bluetooth may take a moment to activate
            // A2DP/LE Audio after playback starts, so retry briefly; if the
            // route is still unknown, the worker re-checks after audio flows.
            boolean routeVerified = false;
            AudioDeviceInfo routedOut = waitForRoutedOutput(trk);
            if (routedOut != null) {
                if (!AudioRoute.isSafeOutputType(routedOut.getType())) {
                    lastError = "Sound is not routed to your earphones. Check the connection and try again.";
                    releaseAll();
                    return false;
                }
                applyOutputRoute(routedOut);
                routeVerified = true;
            }

            // Keep the output queue short. If shrinking is unsupported, leave
            // the conservative starting buffer in place.
            try {
                int capacityFrames = trk.getBufferCapacityInFrames();
                int targetFrames = Math.min(capacityFrames, Math.max(fpb * 3, fpb));
                if (targetFrames > 0) {
                    trk.setBufferSizeInFrames(targetFrames);
                    trackBufferBytes = trk.getBufferSizeInFrames() * 2;
                }
            } catch (Exception ignored) { }

            if (routeVerified) {
                // Confirmed earphone route: open the output at normal level.
                try {
                    trk.setVolume(1f);
                } catch (Exception ignored) { }
            }

            DspProcessor processor = new DspProcessor(sr);
            if (pendingParams != null) {
                processor.configure(pendingParams);
                appliedParams = pendingParams;
            }
            dsp = processor;
            running = true;
            final boolean routeConfirmedAtStart = routeVerified;
            worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop(routeConfirmedAtStart);
                }
            }, "HearNearAudio");
            worker.start();
            return true;
        } catch (SecurityException se) {
            lastError = "Microphone permission is needed to listen.";
            releaseAll();
            return false;
        } catch (Throwable t) {
            lastError = "Could not start audio. " + safeMessage(t);
            releaseAll();
            return false;
        }
    }

    private AudioRecord buildRecord(int source, int sr, int fpb, AudioDeviceInfo builtInMic) {
        int minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            return null;
        }
        int bufBytes = Math.max(minBuf, fpb * 2 * 4);
        try {
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build();
            AudioRecord rec = new AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufBytes)
                    .build();
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                releaseQuietly(rec, null);
                return null;
            }
            if (builtInMic != null) {
                try {
                    rec.setPreferredDevice(builtInMic);
                } catch (Exception ignored) { /* preference only */ }
            }
            recordBufferBytes = bufBytes;
            return rec;
        } catch (Exception e) {
            return null;
        }
    }

    private AudioDeviceInfo waitForRoutedInput(AudioRecord rec) {
        for (int i = 0; i < 5; i++) {
            try {
                AudioDeviceInfo d = rec.getRoutedDevice();
                if (d != null) {
                    return d;
                }
            } catch (Exception ignored) { }
            SystemClock.sleep(12);
        }
        return null;
    }

    private AudioDeviceInfo waitForRoutedOutput(AudioTrack trk) {
        for (int i = 0; i < 8; i++) {
            try {
                AudioDeviceInfo d = trk.getRoutedDevice();
                if (d != null) {
                    return d;
                }
            } catch (Exception ignored) { }
            SystemClock.sleep(18);
        }
        return null;
    }

    private void applyOutputRoute(AudioDeviceInfo device) {
        String actualLabel = AudioRoute.labelOf(device);
        if (actualLabel != null && !actualLabel.isEmpty()) {
            outputRouteName = actualLabel;
        }
        outputWireless = AudioRoute.isWirelessOutputType(device.getType());
    }

    private void loop(boolean routeConfirmedAtStart) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        } catch (Exception ignored) { }

        final int n = chunkFrames;
        final short[] inBuf = new short[n];
        final short[] outBuf = new short[n];
        final DspProcessor processor = dsp;
        final AudioRecord rec = recorder;
        final AudioTrack trk = track;
        String error = null;
        boolean lastGuard = false;
        boolean routeConfirmed = routeConfirmedAtStart;
        final long routeDeadline = SystemClock.elapsedRealtime() + 2500L;
        int routeChecks = 0;
        int healthChecks = 0;

        try {
            while (running) {
                if (!routeConfirmed) {
                    if (SystemClock.elapsedRealtime() > routeDeadline) {
                        error = "Could not confirm earphone output. Reconnect the earbuds and try again.";
                        break;
                    }
                    // Keep the track active with silent PCM while waiting for
                    // Android to settle the Bluetooth or wired route.
                    if (routeChecks++ % 2 == 0) {
                        try {
                            AudioDeviceInfo routedOut = trk.getRoutedDevice();
                            if (routedOut != null) {
                                if (!AudioRoute.isSafeOutputType(routedOut.getType())) {
                                    error = "Sound is not routed to your earphones. Listening stopped.";
                                    break;
                                }
                                applyOutputRoute(routedOut);
                                try {
                                    trk.setVolume(1f);
                                } catch (Exception ignored) { }
                                routeConfirmed = true;
                            }
                        } catch (Exception ignored) { }
                    }
                } else if (healthChecks++ % 64 == 0) {
                    // Light periodic check: if routing ever falls back to an
                    // unsafe output, stop immediately.
                    try {
                        AudioDeviceInfo routedOut = trk.getRoutedDevice();
                        if (routedOut != null && !AudioRoute.isSafeOutputType(routedOut.getType())) {
                            error = "Sound moved to the phone speaker. Listening stopped.";
                            break;
                        }
                    } catch (Exception ignored) { }
                }

                DspProcessor.Params p = pendingParams;
                if (p != null && p != appliedParams) {
                    processor.configure(p);
                    appliedParams = p;
                }

                int read = rec.read(inBuf, 0, n, AudioRecord.READ_BLOCKING);
                if (!running) {
                    break;
                }
                if (read <= 0) {
                    if (read == AudioRecord.ERROR_DEAD_OBJECT
                            || read == AudioRecord.ERROR_INVALID_OPERATION
                            || read == AudioRecord.ERROR_BAD_VALUE) {
                        error = "The microphone stopped unexpectedly.";
                        break;
                    }
                    continue;
                }

                if (routeConfirmed) {
                    processor.process(inBuf, outBuf, read);
                    inputLevelDb = (float) processor.getInputLevelDb();
                    boolean g = processor.isGuardActive();
                    if (g != lastGuard) {
                        lastGuard = g;
                        guardActive = g;
                        if (listener != null) {
                            listener.onGuardChanged(g);
                        }
                    }
                } else {
                    // Output is still muted; feed silence to advance routing
                    // discovery without sending microphone audio anywhere.
                    for (int i = 0; i < read; i++) {
                        outBuf[i] = 0;
                    }
                }

                int written = 0;
                while (running && written < read) {
                    int w = trk.write(outBuf, written, read - written, AudioTrack.WRITE_BLOCKING);
                    if (w < 0) {
                        error = "The audio output stopped unexpectedly.";
                        break;
                    }
                    written += w;
                }
                if (error != null) {
                    break;
                }
            }
        } catch (Throwable t) {
            if (running) {
                error = "Audio stopped unexpectedly. " + safeMessage(t);
            }
        } finally {
            boolean wasGuard = lastGuard;
            running = false;
            guardActive = false;
            inputLevelDb = -120f;
            releaseAll();
            if (wasGuard && listener != null) {
                listener.onGuardChanged(false);
            }
            if (error != null) {
                lastError = error;
                if (listener != null) {
                    listener.onRuntimeError(error);
                }
            }
        }
    }

    /** Stops listening and releases audio resources. Safe to call repeatedly. */
    public synchronized void stop() {
        running = false;
        AudioRecord rec = recorder;
        AudioTrack trk = track;
        if (rec != null) {
            try {
                if (rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop();
                }
            } catch (Exception ignored) { }
        }
        if (trk != null) {
            try {
                if (trk.getPlayState() != AudioTrack.PLAYSTATE_STOPPED) {
                    trk.stop();
                }
            } catch (Exception ignored) { }
        }
        Thread t = worker;
        worker = null;
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
            try {
                t.join(800);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        releaseAll();
        dsp = null;
        guardActive = false;
        inputLevelDb = -120f;
    }

    private void releaseAll() {
        synchronized (releaseLock) {
            AudioRecord rec = recorder;
            recorder = null;
            if (rec != null) {
                try {
                    rec.release();
                } catch (Exception ignored) { }
            }
            AudioTrack trk = track;
            track = null;
            if (trk != null) {
                try {
                    trk.release();
                } catch (Exception ignored) { }
            }
        }
    }

    private static void releaseQuietly(AudioRecord rec, AudioTrack trk) {
        if (rec != null) {
            try {
                rec.release();
            } catch (Exception ignored) { }
        }
        if (trk != null) {
            try {
                trk.release();
            } catch (Exception ignored) { }
        }
    }

    private static int parsePositiveInt(String value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String safeMessage(Throwable t) {
        String m = t == null ? null : t.getMessage();
        return (m == null || m.trim().isEmpty()) ? (t == null ? "Unknown error" : t.getClass().getSimpleName()) : m;
    }
}
