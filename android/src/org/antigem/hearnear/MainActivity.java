package org.antigem.hearnear;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * One-screen, large-type UI for HearNear. Works with wired earphones and
 * Bluetooth earbuds while always using the phone's own microphone. Audio runs
 * in a foreground service so listening continues in the background and with
 * the screen off. Built only with Android framework classes: no third-party
 * libraries, no network access. Colors follow the system light/dark theme.
 */
public final class MainActivity extends Activity {
    private static final int REQ_PERMISSIONS = 4107;

    // Palette loaded from values/ (light) or values-night/ (dark)
    private int cBg;
    private int cBgDeep;
    private int cCard;
    private int cInk;
    private int cInkSoft;
    private int cMuted;
    private int cLine;
    private int cTeal;
    private int cTealDeep;
    private int cTealSoft;
    private int cTealLine;
    private int cTealFill;
    private int cGreen;
    private int cRed;
    private int cAmberBg;
    private int cAmberLine;
    private int cAmberInk;
    private int cAmberDot;
    private int cField;
    private int cLiveBg;
    private int cErrorBg;
    private int cErrorLine;
    private int cErrorInk;
    private int cGuardBg;
    private int cGuardLine;
    private int cSafetyIconBg;
    private int cSafetyIconInk;
    private int cSafetyTitle;
    private int cMeterBg;
    private int cMeterTick;
    private int cRippleTeal;
    private static final int WHITE = 0xFFFFFFFF;

    // State
    private SharedPreferences prefs;
    private AudioManager audioManager;
    private ListeningService service;
    private boolean bound = false;
    private boolean resumed = false;
    private Handler mainHandler;
    private HearingProfile profile = HearingProfile.CLEAR;
    private float gainDb = 6f;
    private boolean guardEnabled = true;
    private int noiseReduction = NoiseReducer.MODE_LIGHT;
    private boolean running = false;
    private boolean pendingStart = false;
    private String preferredOutputKey = "";

    // Views
    private View statusDot;
    private TextView tvDeviceTitle;
    private TextView tvDeviceDetail;
    private Button btnSelectOutput;
    private TextView tvMessage;
    private Button btnToggle;
    private LinearLayout cardLive;
    private LevelMeterView meterView;
    private TextView tvGuard;
    private TextView tvLiveRoute;
    private TextView tvGain;
    private LinearLayout btnSofter;
    private LinearLayout btnLouder;
    private final Button[] profileButtons = new Button[3];
    private final Button[] noiseButtons = new Button[NoiseReducer.MODE_COUNT];
    private static final String[] NOISE_LABELS = {"Off", "Light", "Strong"};
    private Switch swGuard;

    private float meterSmoothDb = -90f;
    private String lastLiveRoute = "";

    private final ListeningService.Listener serviceListener = new ListeningService.Listener() {
        @Override
        public void onListeningStateChanged() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (service != null) {
                        syncFromService();
                    }
                }
            });
        }

        @Override
        public void onListeningStopped(final String message, final boolean isError) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (service == null) {
                        return;
                    }
                    syncFromService();
                    if (message != null && !message.isEmpty()) {
                        showMessage(message, isError);
                    }
                }
            });
        }
    };

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((ListeningService.LocalBinder) binder).getService();
            service.setListener(serviceListener);
            if (service.isRunning()) {
                service.updateParams(currentParams());
            }
            syncFromService();
            String pending = service.takePendingError();
            if (pending != null && !pending.isEmpty()) {
                showMessage(pending, true);
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            syncFromService();
        }
    };

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
            refreshDeviceState();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
            // The foreground service stops listening if the active output is
            // lost; the activity only refreshes the picker and status card.
            refreshDeviceState();
        }
    };

    private final Runnable meterLoop = new Runnable() {
        @Override
        public void run() {
            if (!running || !resumed || service == null) {
                return;
            }
            float db = service.getInputLevelDb();
            if (Float.isNaN(db) || db < -90f) {
                db = -90f;
            } else if (db > 0f) {
                db = 0f;
            }
            if (meterSmoothDb < -85f) {
                meterSmoothDb = db;
            } else {
                meterSmoothDb += 0.35f * (db - meterSmoothDb);
            }
            meterView.setLevelDb(meterSmoothDb);

            boolean guard = service.isGuardActive();
            tvGuard.setVisibility(guard ? View.VISIBLE : View.GONE);

            String route = liveRouteText();
            if (!route.equals(lastLiveRoute)) {
                lastLiveRoute = route;
                tvLiveRoute.setText(route);
            }
            mainHandler.postDelayed(this, 80);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        loadPalette();
        prefs = getSharedPreferences("hearnear", MODE_PRIVATE);
        loadState();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        mainHandler = new Handler(Looper.getMainLooper());

        buildUi();
        updateControlsUi();
        refreshDeviceState();
        updateToggleUi();
    }

    private void loadPalette() {
        cBg = getColor(R.color.hn_bg);
        cBgDeep = getColor(R.color.hn_bg_deep);
        cCard = getColor(R.color.hn_card);
        cInk = getColor(R.color.hn_ink);
        cInkSoft = getColor(R.color.hn_ink_soft);
        cMuted = getColor(R.color.hn_muted);
        cLine = getColor(R.color.hn_line);
        cTeal = getColor(R.color.hn_teal);
        cTealDeep = getColor(R.color.hn_teal_deep);
        cTealSoft = getColor(R.color.hn_teal_soft);
        cTealLine = getColor(R.color.hn_teal_line);
        cTealFill = getColor(R.color.hn_teal_fill);
        cGreen = getColor(R.color.hn_green);
        cRed = getColor(R.color.hn_red);
        cAmberBg = getColor(R.color.hn_amber_bg);
        cAmberLine = getColor(R.color.hn_amber_line);
        cAmberInk = getColor(R.color.hn_amber_ink);
        cAmberDot = getColor(R.color.hn_amber_dot);
        cField = getColor(R.color.hn_field);
        cLiveBg = getColor(R.color.hn_live_bg);
        cErrorBg = getColor(R.color.hn_error_bg);
        cErrorLine = getColor(R.color.hn_error_line);
        cErrorInk = getColor(R.color.hn_error_ink);
        cGuardBg = getColor(R.color.hn_guard_bg);
        cGuardLine = getColor(R.color.hn_guard_line);
        cSafetyIconBg = getColor(R.color.hn_safety_icon_bg);
        cSafetyIconInk = getColor(R.color.hn_safety_icon_ink);
        cSafetyTitle = getColor(R.color.hn_safety_title);
        cMeterBg = getColor(R.color.hn_meter_bg);
        cMeterTick = getColor(R.color.hn_meter_tick);
        cRippleTeal = getColor(R.color.hn_ripple_teal);
    }

    /* ------------------------------------------------------------------ */
    /* State                                                              */
    /* ------------------------------------------------------------------ */

    private void loadState() {
        profile = HearingProfile.fromStored(prefs.getString("profile", HearingProfile.CLEAR.name()));
        gainDb = HearingProfile.clampGain(prefs.getFloat("gainDb", profile.baseGainDb));
        guardEnabled = prefs.getBoolean("guard", true);
        noiseReduction = NoiseReducer.clampMode(prefs.getInt("noiseReduction", NoiseReducer.MODE_LIGHT));
        preferredOutputKey = prefs.getString("outputKey", "");
        if (preferredOutputKey == null) {
            preferredOutputKey = "";
        }
    }

    private void saveState() {
        prefs.edit()
                .putString("profile", profile.name())
                .putFloat("gainDb", gainDb)
                .putBoolean("guard", guardEnabled)
                .putInt("noiseReduction", noiseReduction)
                .putString("outputKey", preferredOutputKey)
                .apply();
    }

    private DspProcessor.Params currentParams() {
        return profile.toParams(gainDb, guardEnabled, noiseReduction);
    }

    private void pushParamsToService() {
        if (service != null) {
            service.updateParams(currentParams());
        }
    }

    private void changeGain(float delta) {
        float next = HearingProfile.clampGain(gainDb + delta);
        if (Math.abs(next - gainDb) < 0.01f) {
            return;
        }
        gainDb = next;
        saveState();
        updateGainUi();
        pushParamsToService();
    }

    private void chooseProfile(HearingProfile next) {
        profile = next;
        gainDb = next.baseGainDb;
        saveState();
        updateProfileUi();
        updateGainUi();
        pushParamsToService();
    }

    private void chooseNoiseReduction(int mode) {
        int next = NoiseReducer.clampMode(mode);
        if (next == noiseReduction) {
            return;
        }
        noiseReduction = next;
        saveState();
        updateNoiseUi();
        pushParamsToService();
    }

    /* ------------------------------------------------------------------ */
    /* Listening lifecycle                                                */
    /* ------------------------------------------------------------------ */

    private boolean hasMicPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasNotificationPermission() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
    }

    private void onTogglePressed() {
        if (running) {
            stopListening();
            return;
        }
        boolean needMic = !hasMicPermission();
        boolean needNotifications = Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission();
        if (needMic || needNotifications) {
            pendingStart = true;
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{
                        Manifest.permission.RECORD_AUDIO,
                        "android.permission.POST_NOTIFICATIONS"
                }, REQ_PERMISSIONS);
            } else {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMISSIONS);
            }
            return;
        }
        startListening();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSIONS) {
            return;
        }
        boolean shouldStart = pendingStart;
        pendingStart = false;
        if (!shouldStart) {
            return;
        }
        if (!hasMicPermission()) {
            showMessage("Microphone permission is needed. Allow it in Android Settings > Apps > HearNear > Permissions.", true);
            return;
        }
        startListening();
        if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()) {
            showMessage("Listening started. Notifications are off, so the background Stop button may be hidden. Allow notifications for HearNear in Android Settings.", false);
        }
    }

    private void startListening() {
        hideMessage();
        pendingStart = false;
        try {
            ListeningService.sendStart(this, profile.name(), gainDb, guardEnabled, noiseReduction, preferredOutputKey);
        } catch (Exception e) {
            showMessage("Could not start background listening. Keep HearNear open and try again.", true);
        }
    }

    private void stopListening() {
        hideMessage();
        try {
            ListeningService.sendStop(this);
        } catch (Exception e) {
            showMessage("Could not stop listening. Tap Stop listening again, or swipe HearNear away from recent apps.", true);
        }
    }

    private String liveRouteText() {
        if (service == null) {
            return "";
        }
        String input = service.getInputRouteName();
        if (input == null || input.isEmpty()) {
            input = "Phone microphone";
        }
        String output = service.getOutputRouteName();
        if (output == null || output.isEmpty()) {
            output = "earphones";
        }
        String base = input + " \u2192 " + output;
        if (service.isOutputWireless()) {
            base += " \u00B7 Delay may be noticeable";
        }
        return base;
    }

    private void syncFromService() {
        boolean nowRunning = service != null && service.isRunning();
        boolean changed = nowRunning != running;
        running = nowRunning;
        mainHandler.removeCallbacks(meterLoop);
        if (running) {
            if (changed) {
                tvGuard.setVisibility(View.GONE);
                meterSmoothDb = -90f;
                meterView.reset();
                lastLiveRoute = "";
            }
            cardLive.setVisibility(View.VISIBLE);
            tvLiveRoute.setText(liveRouteText());
            lastLiveRoute = tvLiveRoute.getText().toString();
            if (resumed) {
                mainHandler.post(meterLoop);
            }
        } else {
            cardLive.setVisibility(View.GONE);
            tvGuard.setVisibility(View.GONE);
            meterView.reset();
            tvLiveRoute.setText("");
            lastLiveRoute = "";
        }
        refreshDeviceState();
        updateToggleUi();
    }

    /* ------------------------------------------------------------------ */
    /* Activity lifecycle                                                 */
    /* ------------------------------------------------------------------ */

    @Override
    protected void onStart() {
        super.onStart();
        bound = bindService(new Intent(this, ListeningService.class), serviceConnection, Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (audioManager != null) {
            audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler);
        }
        refreshDeviceState();
        if (running) {
            mainHandler.removeCallbacks(meterLoop);
            mainHandler.post(meterLoop);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        mainHandler.removeCallbacks(meterLoop);
        if (audioManager != null) {
            try {
                audioManager.unregisterAudioDeviceCallback(deviceCallback);
            } catch (Exception ignored) { }
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (bound) {
            if (service != null) {
                service.clearListener(serviceListener);
            }
            try {
                unbindService(serviceConnection);
            } catch (Exception ignored) { }
            bound = false;
        }
        service = null;
        running = false;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(meterLoop);
        super.onDestroy();
    }

    /* ------------------------------------------------------------------ */
    /* UI state                                                           */
    /* ------------------------------------------------------------------ */

    private void refreshDeviceState() {
        if (audioManager == null) {
            return;
        }
        List<AudioRoute.Output> outputs = AudioRoute.availableOutputs(audioManager);
        AudioRoute.Output chosen = AudioRoute.chooseOutput(audioManager, preferredOutputKey);
        if (chosen != null) {
            statusDot.setBackground(rounded(cGreen, 50, 0, 0));
            setSingleLine(tvDeviceTitle, chosen.label);
            boolean wireless = chosen.kind == AudioRoute.KIND_BLUETOOTH;
            tvDeviceDetail.setText(wireless
                    ? "Bluetooth \u00B7 Delay may be noticeable \u00B7 Built-in mic"
                    : "Wired \u00B7 Built-in mic");
        } else {
            statusDot.setBackground(rounded(cAmberDot, 50, 0, 0));
            tvDeviceTitle.setText("Connect earphones");
            tvDeviceDetail.setText("Wired or Bluetooth \u00B7 Phone speaker blocked");
        }
        boolean showChooser = outputs.size() > 1 && !running;
        btnSelectOutput.setVisibility(showChooser ? View.VISIBLE : View.GONE);
        updateToggleUi();
    }

    private void setSingleLine(TextView tv, String text) {
        tv.setText(text);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
    }

    private void showOutputChooser() {
        if (running || audioManager == null) {
            return;
        }
        final List<AudioRoute.Output> outputs = AudioRoute.availableOutputs(audioManager);
        if (outputs.size() <= 1) {
            return;
        }
        String[] labels = new String[outputs.size() + 1];
        labels[0] = "Automatic (wired first)";
        for (int i = 0; i < outputs.size(); i++) {
            labels[i + 1] = outputs.get(i).label;
        }
        new AlertDialog.Builder(this)
                .setTitle("Audio output")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        preferredOutputKey = which == 0 ? "" : outputs.get(which - 1).key;
                        saveState();
                        refreshDeviceState();
                    }
                })
                .show();
    }

    private void updateToggleUi() {
        boolean canStart = running || !AudioRoute.availableOutputs(audioManager).isEmpty();
        btnToggle.setEnabled(canStart);
        btnToggle.setAlpha(canStart ? 1f : 0.45f);
        btnToggle.setText(running ? "Stop listening" : "Start listening");
        if (running) {
            btnToggle.setBackground(ripple(cRed, 20, 0, 0, 0x33FFFFFF));
        } else {
            btnToggle.setBackground(ripple(cGreen, 20, 0, 0, 0x33FFFFFF));
        }
    }

    private void updateControlsUi() {
        updateProfileUi();
        updateNoiseUi();
        updateGainUi();
    }

    private void updateGainUi() {
        tvGain.setText(formatGain(gainDb));
        boolean canSoften = gainDb > HearingProfile.MIN_GAIN_DB + 0.01f;
        boolean canLouder = gainDb < HearingProfile.MAX_GAIN_DB - 0.01f;
        setStepEnabled(btnSofter, canSoften);
        setStepEnabled(btnLouder, canLouder);
    }

    private void setStepEnabled(View button, boolean enabled) {
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.35f);
    }

    private void updateProfileUi() {
        for (int i = 0; i < profileButtons.length; i++) {
            HearingProfile p = HearingProfile.values()[i];
            styleProfileButton(profileButtons[i], p == profile);
        }
    }

    private void updateNoiseUi() {
        for (int i = 0; i < noiseButtons.length; i++) {
            styleProfileButton(noiseButtons[i], i == noiseReduction);
        }
    }

    private void styleProfileButton(Button b, boolean selected) {
        b.setBackground(ripple(selected ? cTealFill : cField, 14, 1,
                selected ? cTealDeep : cLine, selected ? 0x40FFFFFF : cRippleTeal));
        b.setTextColor(selected ? WHITE : cInkSoft);
    }

    private void showMessage(String text, boolean isError) {
        if (text == null || text.isEmpty()) {
            hideMessage();
            return;
        }
        tvMessage.setVisibility(View.VISIBLE);
        tvMessage.setText(text);
        tvMessage.setTextColor(isError ? cErrorInk : cTealDeep);
        tvMessage.setBackground(rounded(isError ? cErrorBg : cTealSoft, 15, 1,
                isError ? cErrorLine : cTealLine));
    }

    private void hideMessage() {
        tvMessage.setVisibility(View.GONE);
    }

    private String formatGain(float db) {
        int v = Math.round(db);
        return (v > 0 ? "+" : "") + v + " dB";
    }

    /* ------------------------------------------------------------------ */
    /* UI construction                                                    */
    /* ------------------------------------------------------------------ */

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{cBg, cBgDeep}));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int side = dp(18) + Math.max(0, screenWidth - dp(620)) / 2;
        root.setPadding(side, dp(14), side, dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        buildTopBar(root);
        buildDeviceCard(root);
        buildMessage(root);
        buildToggle(root);
        buildLiveCard(root);
        buildControls(root);
        buildSafety(root);
    }

    private void buildTopBar(LinearLayout root) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        BrandMarkView mark = new BrandMarkView(this);
        bar.addView(mark, llp(dp(34), dp(34)));

        TextView brand = makeText("HearNear", 21, cInk, true);
        brand.setLetterSpacing(-0.02f);
        bar.addView(brand, withMargins(llp(WRAP, WRAP), 10, 0, 0, 0));

        bar.addView(new View(this), llp(0, 1, 1f));

        TextView pill = makeText("Private \u00B7 On-device", 11.5f, cTealDeep, true);
        pill.setBackground(rounded(cTealSoft, 999, 1, cTealLine));
        pill.setPadding(dp(11), dp(6), dp(11), dp(6));
        bar.addView(pill, llp(WRAP, WRAP));

        root.addView(bar, withMargins(llp(MATCH, WRAP), 0, 4, 0, 16));
    }

    private void buildDeviceCard(LinearLayout root) {
        LinearLayout card = makeCard(cCard, 20, cLine, 1, 1, 16);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new View(this);
        statusDot.setBackground(rounded(cAmberDot, 50, 0, 0));
        card.addView(statusDot, llp(dp(10), dp(10)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(eyebrow("OUTPUT"));

        tvDeviceTitle = makeText("Checking audio output\u2026", 17, cInk, true);
        col.addView(tvDeviceTitle, withMargins(llp(MATCH, WRAP), 0, 3, 0, 0));

        tvDeviceDetail = makeText("", 12.5f, cInkSoft, false);
        tvDeviceDetail.setLineSpacing(0f, 1.2f);
        col.addView(tvDeviceDetail, withMargins(llp(MATCH, WRAP), 0, 3, 0, 0));

        card.addView(col, withMargins(llp(0, WRAP, 1f), 12, 0, 8, 0));

        btnSelectOutput = new Button(this);
        btnSelectOutput.setText("Change");
        btnSelectOutput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnSelectOutput.setTextColor(cTealDeep);
        btnSelectOutput.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        btnSelectOutput.setAllCaps(false);
        btnSelectOutput.setIncludeFontPadding(false);
        btnSelectOutput.setMinWidth(0);
        btnSelectOutput.setMinimumWidth(0);
        btnSelectOutput.setMinHeight(0);
        btnSelectOutput.setMinimumHeight(0);
        btnSelectOutput.setPadding(dp(12), 0, dp(12), 0);
        btnSelectOutput.setStateListAnimator(null);
        btnSelectOutput.setBackground(ripple(cTealSoft, 12, 1, cTealLine, cRippleTeal));
        btnSelectOutput.setVisibility(View.GONE);
        btnSelectOutput.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showOutputChooser();
            }
        });
        card.addView(btnSelectOutput, llp(dp(76), dp(38)));

        root.addView(card, withMargins(llp(MATCH, WRAP), 0, 0, 0, 12));
    }

    private void buildMessage(LinearLayout root) {
        tvMessage = makeText("", 14, cErrorInk, false);
        tvMessage.setLineSpacing(0f, 1.25f);
        tvMessage.setPadding(dp(14), dp(11), dp(14), dp(11));
        tvMessage.setVisibility(View.GONE);
        root.addView(tvMessage, withMargins(llp(MATCH, WRAP), 0, 0, 0, 12));
    }

    private void buildToggle(LinearLayout root) {
        btnToggle = new Button(this);
        btnToggle.setText("Start listening");
        btnToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        btnToggle.setTextColor(WHITE);
        btnToggle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        btnToggle.setAllCaps(false);
        btnToggle.setIncludeFontPadding(false);
        btnToggle.setGravity(Gravity.CENTER);
        btnToggle.setStateListAnimator(null);
        btnToggle.setPadding(dp(14), dp(8), dp(14), dp(8));
        btnToggle.setElevation(dp(2));
        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onTogglePressed();
            }
        });
        root.addView(btnToggle, withMargins(llp(MATCH, dp(70)), 0, 0, 0, 14));
    }

    private void buildLiveCard(LinearLayout root) {
        cardLive = makeCard(cLiveBg, 20, cTealLine, 1, 0, 16);
        cardLive.setVisibility(View.GONE);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView liveLabel = eyebrow("LIVE INPUT");
        head.addView(liveLabel, llp(0, WRAP, 1f));

        tvGuard = makeText("Guard turned it down", 11.5f, cAmberInk, true);
        tvGuard.setBackground(rounded(cGuardBg, 999, 1, cGuardLine));
        tvGuard.setPadding(dp(10), dp(4), dp(10), dp(4));
        tvGuard.setVisibility(View.GONE);
        head.addView(tvGuard, llp(WRAP, WRAP));
        cardLive.addView(head, llp(MATCH, WRAP));

        meterView = new LevelMeterView(this);
        meterView.setContentDescription("Microphone input level");
        cardLive.addView(meterView, withMargins(llp(MATCH, dp(14)), 0, 12, 0, 0));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.HORIZONTAL);
        TextView low = makeText("Low", 11, cMuted, true);
        TextView good = makeText("Good", 11, cMuted, true);
        TextView loud = makeText("Loud", 11, cMuted, true);
        labels.addView(low, llp(0, WRAP, 1f));
        good.setGravity(Gravity.CENTER);
        labels.addView(good, llp(0, WRAP, 1f));
        loud.setGravity(Gravity.END);
        labels.addView(loud, llp(0, WRAP, 1f));
        cardLive.addView(labels, withMargins(llp(MATCH, WRAP), 0, 5, 0, 0));

        tvLiveRoute = makeText("", 12.5f, cInkSoft, false);
        tvLiveRoute.setLineSpacing(0f, 1.25f);
        cardLive.addView(tvLiveRoute, withMargins(llp(MATCH, WRAP), 0, 11, 0, 0));

        root.addView(cardLive, withMargins(llp(MATCH, WRAP), 0, 0, 0, 12));
    }

    private void buildControls(LinearLayout root) {
        LinearLayout card = makeCard(cCard, 22, cLine, 1, 1, 20);

        // Loudness
        card.addView(eyebrow("LOUDNESS"), withMargins(llp(WRAP, WRAP), 0, 2, 0, 0));

        LinearLayout gainRow = new LinearLayout(this);
        gainRow.setOrientation(LinearLayout.HORIZONTAL);
        gainRow.setGravity(Gravity.CENTER_VERTICAL);

        btnSofter = makeStepButton("\u2212", "SOFTER", new Runnable() {
            @Override
            public void run() {
                changeGain(-1f);
            }
        });
        gainRow.addView(btnSofter, llp(dp(84), dp(74)));

        tvGain = makeText(formatGain(gainDb), 29, cTealDeep, true);
        tvGain.setLetterSpacing(-0.03f);
        tvGain.setGravity(Gravity.CENTER);
        tvGain.setSingleLine(true);
        gainRow.addView(tvGain, lpWeight(1f));

        btnLouder = makeStepButton("+", "LOUDER", new Runnable() {
            @Override
            public void run() {
                changeGain(1f);
            }
        });
        gainRow.addView(btnLouder, llp(dp(84), dp(74)));

        card.addView(gainRow, withMargins(llp(MATCH, WRAP), 0, 11, 0, 0));

        card.addView(divider(), withMargins(llp(MATCH, dp(1)), 0, 17, 0, 0));

        // Sound style
        card.addView(eyebrow("SOUND STYLE"), withMargins(llp(WRAP, WRAP), 0, 16, 0, 0));
        LinearLayout profileRow = new LinearLayout(this);
        profileRow.setOrientation(LinearLayout.HORIZONTAL);
        HearingProfile[] profiles = HearingProfile.values();
        for (int i = 0; i < profiles.length; i++) {
            final HearingProfile p = profiles[i];
            Button b = new Button(this);
            b.setText(p.label);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            b.setAllCaps(false);
            b.setIncludeFontPadding(false);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setPadding(dp(3), 0, dp(3), 0);
            b.setStateListAnimator(null);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    chooseProfile(p);
                }
            });
            LinearLayout.LayoutParams lp = llp(0, dp(48), 1f);
            lp.setMargins(dp(i == 0 ? 0 : 4), 0, dp(i == profiles.length - 1 ? 0 : 4), 0);
            profileRow.addView(b, lp);
            profileButtons[i] = b;
        }
        card.addView(profileRow, withMargins(llp(MATCH, WRAP), 0, 10, 0, 0));

        card.addView(divider(), withMargins(llp(MATCH, dp(1)), 0, 17, 0, 0));

        // Noise reduction
        card.addView(eyebrow("NOISE REDUCTION"), withMargins(llp(WRAP, WRAP), 0, 16, 0, 0));
        LinearLayout noiseRow = new LinearLayout(this);
        noiseRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < NoiseReducer.MODE_COUNT; i++) {
            final int mode = i;
            Button b = new Button(this);
            b.setText(NOISE_LABELS[i]);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            b.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            b.setAllCaps(false);
            b.setIncludeFontPadding(false);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setPadding(dp(3), 0, dp(3), 0);
            b.setStateListAnimator(null);
            b.setContentDescription("Noise reduction: " + NOISE_LABELS[i]);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    chooseNoiseReduction(mode);
                }
            });
            LinearLayout.LayoutParams lp = llp(0, dp(48), 1f);
            lp.setMargins(dp(i == 0 ? 0 : 4), 0, dp(i == NoiseReducer.MODE_COUNT - 1 ? 0 : 4), 0);
            noiseRow.addView(b, lp);
            noiseButtons[i] = b;
        }
        card.addView(noiseRow, withMargins(llp(MATCH, WRAP), 0, 10, 0, 0));
        TextView noiseHint = makeText("Eases steady background noise. Speech may still be hard in noisy places.", 12.5f, cMuted, false);
        noiseHint.setLineSpacing(0f, 1.2f);
        card.addView(noiseHint, withMargins(llp(MATCH, WRAP), 0, 8, 0, 0));

        card.addView(divider(), withMargins(llp(MATCH, dp(1)), 0, 17, 0, 0));

        // Guard switch
        LinearLayout guardRow = new LinearLayout(this);
        guardRow.setOrientation(LinearLayout.HORIZONTAL);
        guardRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout guardCopy = new LinearLayout(this);
        guardCopy.setOrientation(LinearLayout.VERTICAL);
        guardCopy.addView(makeText("Howl & loud-sound guard", 15, cInk, true));
        TextView guardSub = makeText("Lowers volume for squeals or very loud sound.", 12.5f, cMuted, false);
        guardSub.setLineSpacing(0f, 1.2f);
        guardCopy.addView(guardSub, withMargins(llp(WRAP, WRAP), 0, 3, 0, 0));
        guardRow.addView(guardCopy, llp(0, WRAP, 1f));

        swGuard = new Switch(this);
        swGuard.setShowText(false);
        swGuard.setChecked(guardEnabled);
        swGuard.setContentDescription("Howl and loud-sound guard");
        swGuard.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                guardEnabled = isChecked;
                saveState();
                pushParamsToService();
                if (!isChecked) {
                    tvGuard.setVisibility(View.GONE);
                }
            }
        });
        guardRow.addView(swGuard, lpWrap());
        card.addView(guardRow, withMargins(llp(MATCH, WRAP), 0, 15, 0, 2));

        root.addView(card, withMargins(llp(MATCH, WRAP), 0, 0, 0, 12));
    }

    private void buildSafety(LinearLayout root) {
        LinearLayout card = makeCard(cAmberBg, 20, cAmberLine, 1, 0, 16);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.TOP);

        TextView icon = makeText("!", 15, cSafetyIconInk, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(rounded(cSafetyIconBg, 50, 0, 0));
        card.addView(icon, llp(dp(30), dp(30)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView title = makeText("Keep hearing safe", 15, cSafetyTitle, true);
        col.addView(title);

        TextView body = makeText(
                "Start at the lowest clear level. Stop if sound is uncomfortably loud, if earphones squeal, or if there is pain or pressure.\n\n"
                        + "HearNear is not a hearing aid or medical device. Sudden or one-sided hearing loss, ear pain, discharge, dizziness, or ringing needs a doctor.",
                12.5f, cAmberInk, false);
        body.setLineSpacing(0f, 1.28f);
        col.addView(body, withMargins(llp(MATCH, WRAP), 0, 4, 0, 0));

        card.addView(col, withMargins(llp(0, WRAP, 1f), 12, 0, 0, 0));
        root.addView(card, withMargins(llp(MATCH, WRAP), 0, 0, 0, 4));
    }

    /* ------------------------------------------------------------------ */
    /* View helpers                                                       */
    /* ------------------------------------------------------------------ */

    private LinearLayout makeStepButton(String symbol, String label, final Runnable action) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setGravity(Gravity.CENTER);
        ll.setBackground(ripple(cField, 18, 1, cLine, cRippleTeal));
        ll.setClickable(true);
        ll.setFocusable(true);
        ll.setContentDescription(label);

        TextView sym = makeText(symbol, 28, cInk, false);
        sym.setGravity(Gravity.CENTER);
        ll.addView(sym, llp(WRAP, WRAP));

        TextView lbl = makeText(label, 10.5f, cInkSoft, true);
        lbl.setLetterSpacing(0.08f);
        lbl.setGravity(Gravity.CENTER);
        ll.addView(lbl, withMargins(llp(WRAP, WRAP), 0, 2, 0, 0));

        ll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        return ll;
    }

    private TextView makeText(String text, float sizeSp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        tv.setIncludeFontPadding(false);
        return tv;
    }

    private TextView eyebrow(String text) {
        TextView tv = makeText(text, 11, cTeal, true);
        tv.setLetterSpacing(0.12f);
        return tv;
    }

    private LinearLayout makeCard(int fill, float radiusDp, int strokeColor, int strokeDp,
                                  float elevationDp, int padDp) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setBackground(rounded(fill, radiusDp, strokeDp, strokeColor));
        ll.setElevation(dp(elevationDp));
        ll.setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp));
        return ll;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(cLine);
        return v;
    }

    private GradientDrawable rounded(int fill, float radiusDp, int strokeDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) {
            g.setStroke(dp(strokeDp), strokeColor);
        }
        return g;
    }

    private RippleDrawable ripple(int fill, float radiusDp, int strokeDp, int strokeColor, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                rounded(fill, radiusDp, strokeDp, strokeColor), null);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams llp(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    private LinearLayout.LayoutParams llp(int width, int height, float weight) {
        return new LinearLayout.LayoutParams(width, height, weight);
    }

    private LinearLayout.LayoutParams lpWrap() {
        return new LinearLayout.LayoutParams(WRAP, WRAP);
    }

    private LinearLayout.LayoutParams lpWeight(float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, WRAP, weight);
        p.gravity = Gravity.CENTER;
        return p;
    }

    private LinearLayout.LayoutParams withMargins(LinearLayout.LayoutParams p,
                                                  float left, float top, float right, float bottom) {
        p.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return p;
    }

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    /* ------------------------------------------------------------------ */
    /* Small custom views                                                 */
    /* ------------------------------------------------------------------ */

    /** Brand mark matching the launcher icon and web app. */
    private final class BrandMarkView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcRect = new RectF();

        BrandMarkView(Context context) {
            super(context);
            dot.setColor(0xFFFFF7E8);
            dot.setStyle(Paint.Style.FILL);
            stroke.setColor(0xFFFFF7E8);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            bg.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0xFF128388, 0xFF07565B}, null, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            canvas.drawRoundRect(0, 0, w, h, w * 0.30f, w * 0.30f, bg);
            float k = w / 512f;
            float cx = 214f * k;
            float cy = h * 0.5f;
            canvas.drawCircle(cx, cy, 36f * k, dot);
            stroke.setStrokeWidth(26f * k);
            float[] radii = {90f, 146f};
            for (float r : radii) {
                arcRect.set(cx - r * k, cy - r * k, cx + r * k, cy + r * k);
                canvas.drawArc(arcRect, -48f, 96f, false, stroke);
            }
        }
    }

    /** Horizontal live input meter with a fixed green-yellow-red gradient. */
    private final class LevelMeterView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float level = 0f;

        LevelMeterView(Context context) {
            super(context);
            bg.setColor(cMeterBg);
            tick.setColor(cMeterTick);
        }

        void setLevelDb(float db) {
            float n = (db + 58f) / 50f;
            if (n < 0f) {
                n = 0f;
            } else if (n > 1f) {
                n = 1f;
            }
            if (Math.abs(n - level) > 0.004f) {
                level = n;
                invalidate();
            }
        }

        void reset() {
            if (level != 0f) {
                level = 0f;
                invalidate();
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0) {
                fill.setShader(new LinearGradient(0, 0, w, 0,
                        new int[]{0xFF3AA697, 0xFF7FBF7F, 0xFFE9B949, 0xFFDC6B40, 0xFFC53A2C},
                        new float[]{0f, 0.42f, 0.68f, 0.88f, 1f}, Shader.TileMode.CLAMP));
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float r = h / 2f;
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, r, r, bg);
            if (level > 0f) {
                int save = canvas.save();
                canvas.clipRect(0, 0, w * level, h);
                canvas.drawRoundRect(rect, r, r, fill);
                canvas.restoreToCount(save);
            }
            float tw = Math.max(1.5f, getResources().getDisplayMetrics().density * 0.8f);
            canvas.drawRect(w * 0.33f, 0, w * 0.33f + tw, h, tick);
            canvas.drawRect(w * 0.66f, 0, w * 0.66f + tw, h, tick);
        }
    }
}
