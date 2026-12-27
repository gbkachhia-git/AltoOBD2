package com.fr3ts0n.ecu.gui.androbd;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import java.util.Locale;

/**
 * Monitors vehicle speed (km/h) and engine RPM against user-defined thresholds,
 * applies hysteresis + cooldown to prevent chatter, and plays audible warning beeps.
 */
public class DrivingAlertMonitor {

    public enum BeepType { NONE, SPEED, RPM, BOTH }

    public static class AlertState {
        public final boolean speedExceeded;
        public final boolean rpmExceeded;
        public final boolean shouldBeep;
        public final BeepType beepType;

        public AlertState(boolean speedExceeded, boolean rpmExceeded,
                          boolean shouldBeep, BeepType beepType) {
            this.speedExceeded = speedExceeded;
            this.rpmExceeded = rpmExceeded;
            this.shouldBeep = shouldBeep;
            this.beepType = beepType;
        }
    }

    private static final String PREFS_NAME = "alto_driving_alerts_prefs";
    private static final String KEY_SPEED_ENABLED = "alert_speed_enabled";
    private static final String KEY_SPEED_LIMIT = "alert_speed_limit_kmh";
    private static final String KEY_RPM_ENABLED = "alert_rpm_enabled";
    private static final String KEY_RPM_LIMIT = "alert_rpm_limit";
    private static final String KEY_SOUND_ENABLED = "alert_sound_enabled";

    public static final int DEFAULT_SPEED_LIMIT_KMH = 80;
    public static final int DEFAULT_RPM_LIMIT = 3500;
    private static final double SPEED_HYSTERESIS_KMH = 3.0;
    private static final double RPM_HYSTERESIS = 150.0;
    private static final long BEEP_COOLDOWN_MS = 2500L;

    private final SharedPreferences prefs;
    private ToneGenerator toneGenerator;

    private boolean speedAlertEnabled = true;
    private int speedLimitKmh = DEFAULT_SPEED_LIMIT_KMH;
    private boolean rpmAlertEnabled = true;
    private int rpmLimit = DEFAULT_RPM_LIMIT;
    private boolean soundEnabled = true;

    private boolean speedLatched = false;
    private boolean rpmLatched = false;
    private long lastBeepMs = 0L;

    /** Android constructor that loads saved limits from SharedPreferences. */
    public DrivingAlertMonitor(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        reloadPreferences();
    }

    /** Pure-JVM constructor for JUnit testing without Android Context. */
    public DrivingAlertMonitor(boolean speedEnabled, int speedLimitKmh,
                               boolean rpmEnabled, int rpmLimit, boolean soundEnabled) {
        this.prefs = null;
        this.speedAlertEnabled = speedEnabled;
        this.speedLimitKmh = speedLimitKmh;
        this.rpmAlertEnabled = rpmEnabled;
        this.rpmLimit = rpmLimit;
        this.soundEnabled = soundEnabled;
    }

    public void reloadPreferences() {
        if (prefs == null) return;
        speedAlertEnabled = prefs.getBoolean(KEY_SPEED_ENABLED, true);
        speedLimitKmh = prefs.getInt(KEY_SPEED_LIMIT, DEFAULT_SPEED_LIMIT_KMH);
        rpmAlertEnabled = prefs.getBoolean(KEY_RPM_ENABLED, true);
        rpmLimit = prefs.getInt(KEY_RPM_LIMIT, DEFAULT_RPM_LIMIT);
        soundEnabled = prefs.getBoolean(KEY_SOUND_ENABLED, true);
    }

    public void savePreferences() {
        if (prefs == null) return;
        prefs.edit()
                .putBoolean(KEY_SPEED_ENABLED, speedAlertEnabled)
                .putInt(KEY_SPEED_LIMIT, speedLimitKmh)
                .putBoolean(KEY_RPM_ENABLED, rpmAlertEnabled)
                .putInt(KEY_RPM_LIMIT, rpmLimit)
                .putBoolean(KEY_SOUND_ENABLED, soundEnabled)
                .apply();
    }

    public boolean isSpeedAlertEnabled() { return speedAlertEnabled; }
    public int getSpeedLimitKmh() { return speedLimitKmh; }
    public boolean isRpmAlertEnabled() { return rpmAlertEnabled; }
    public int getRpmLimit() { return rpmLimit; }
    public boolean isSoundEnabled() { return soundEnabled; }

    public void setLimits(boolean speedEnabled, int speedLimitKmh,
                          boolean rpmEnabled, int rpmLimit, boolean soundEnabled) {
        this.speedAlertEnabled = speedEnabled;
        this.speedLimitKmh = Math.max(20, Math.min(200, speedLimitKmh));
        this.rpmAlertEnabled = rpmEnabled;
        this.rpmLimit = Math.max(1500, Math.min(7500, rpmLimit));
        this.soundEnabled = soundEnabled;
        resetLatch();
        savePreferences();
    }

    public void resetLatch() {
        speedLatched = false;
        rpmLatched = false;
        lastBeepMs = 0L;
    }

    /** Evaluates speed and RPM with hysteresis and cooldown (pure JVM logic). */
    public AlertState evaluate(long nowMs, double speedKmh, double rpm) {
        boolean prevAny = speedLatched || rpmLatched;

        if (!speedAlertEnabled || !Double.isFinite(speedKmh)) {
            speedLatched = false;
        } else if (!speedLatched && speedKmh > speedLimitKmh) {
            speedLatched = true;
        } else if (speedLatched && speedKmh <= (speedLimitKmh - SPEED_HYSTERESIS_KMH)) {
            speedLatched = false;
        }

        if (!rpmAlertEnabled || !Double.isFinite(rpm)) {
            rpmLatched = false;
        } else if (!rpmLatched && rpm > rpmLimit) {
            rpmLatched = true;
        } else if (rpmLatched && rpm <= (rpmLimit - RPM_HYSTERESIS)) {
            rpmLatched = false;
        }

        boolean activeAny = speedLatched || rpmLatched;
        if (!activeAny) {
            lastBeepMs = 0L;
            return new AlertState(false, false, false, BeepType.NONE);
        }

        BeepType type = (speedLatched && rpmLatched)
                ? BeepType.BOTH
                : (speedLatched ? BeepType.SPEED : BeepType.RPM);

        boolean shouldBeep = false;
        if (soundEnabled) {
            boolean freshTrigger = !prevAny;
            boolean cooldownElapsed = (lastBeepMs == 0L) || ((nowMs - lastBeepMs) >= BEEP_COOLDOWN_MS);
            if (freshTrigger || cooldownElapsed) {
                shouldBeep = true;
                lastBeepMs = nowMs;
            }
        }
        return new AlertState(speedLatched, rpmLatched, shouldBeep, type);
    }

    /** Evaluates telemetry and automatically plays the warning beep when needed. */
    public AlertState checkAndBeep(long nowMs, double speedKmh, double rpm) {
        AlertState st = evaluate(nowMs, speedKmh, rpm);
        if (st.shouldBeep) {
            playBeep(st.beepType);
        }
        return st;
    }

    /** Plays a distinct warning tone; safely no-ops on headless emulators. */
    public void playBeep(BeepType type) {
        if (type == null || type == BeepType.NONE) return;
        try {
            ToneGenerator tg = ensureToneGenerator();
            if (tg == null) return;
            if (type == BeepType.BOTH) {
                tg.startTone(ToneGenerator.TONE_CDMA_ABBR_ALERT, 360);
            } else if (type == BeepType.SPEED) {
                tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 280);
            } else {
                tg.startTone(ToneGenerator.TONE_PROP_ACK, 180);
            }
        } catch (Throwable ignored) {
            // Safe on emulators or devices with muted/locked audio hardware
        }
    }

    private ToneGenerator ensureToneGenerator() {
        if (toneGenerator != null) return toneGenerator;
        try {
            toneGenerator = new ToneGenerator(AudioManager.STREAM_ALARM, 95);
        } catch (Throwable t1) {
            try {
                toneGenerator = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 95);
            } catch (Throwable t2) {
                toneGenerator = null;
            }
        }
        return toneGenerator;
    }

    /** Releases native ToneGenerator resources. Call from Activity onPause/onDestroy. */
    public void release() {
        if (toneGenerator != null) {
            try {
                toneGenerator.release();
            } catch (Throwable ignored) {}
            toneGenerator = null;
        }
    }

    /** Opens the Speed & RPM Warning configuration dialog with a Test Beep button. */
    public void showSettingsDialog(Context context, final Runnable onSaved) {
        reloadPreferences();

        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(18f * context.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, pad / 2);

        final CheckBox cbSpeed = new CheckBox(context);
        cbSpeed.setText("Enable Speed Warning");
        cbSpeed.setChecked(speedAlertEnabled);
        box.addView(cbSpeed);

        final TextView tvSpeedVal = new TextView(context);
        tvSpeedVal.setText(String.format(Locale.US, "Speed Limit: %d km/h", speedLimitKmh));
        box.addView(tvSpeedVal);

        // Speed slider: 20..160 km/h in 5 km/h increments
        final SeekBar sbSpeed = new SeekBar(context);
        sbSpeed.setMax(28);
        sbSpeed.setProgress(Math.max(0, Math.min(28, (speedLimitKmh - 20) / 5)));
        sbSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvSpeedVal.setText(String.format(Locale.US, "Speed Limit: %d km/h", 20 + progress * 5));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(sbSpeed);

        final CheckBox cbRpm = new CheckBox(context);
        cbRpm.setText("Enable RPM Warning");
        cbRpm.setChecked(rpmAlertEnabled);
        cbRpm.setPadding(0, pad / 2, 0, 0);
        box.addView(cbRpm);

        final TextView tvRpmVal = new TextView(context);
        tvRpmVal.setText(String.format(Locale.US, "RPM Limit: %d RPM", rpmLimit));
        box.addView(tvRpmVal);

        // RPM slider: 1500..6500 RPM in 100 RPM increments
        final SeekBar sbRpm = new SeekBar(context);
        sbRpm.setMax(50);
        sbRpm.setProgress(Math.max(0, Math.min(50, (rpmLimit - 1500) / 100)));
        sbRpm.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvRpmVal.setText(String.format(Locale.US, "RPM Limit: %d RPM", 1500 + progress * 100));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(sbRpm);

        final CheckBox cbSound = new CheckBox(context);
        cbSound.setText("Audible Beep Alert");
        cbSound.setChecked(soundEnabled);
        cbSound.setPadding(0, pad / 2, 0, 0);
        box.addView(cbSound);

        new AlertDialog.Builder(context)
                .setTitle("Speed & RPM Warning Limits")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    int newSpeed = 20 + sbSpeed.getProgress() * 5;
                    int newRpm = 1500 + sbRpm.getProgress() * 100;
                    setLimits(cbSpeed.isChecked(), newSpeed, cbRpm.isChecked(), newRpm, cbSound.isChecked());
                    Toast.makeText(context,
                            String.format(Locale.US, "Alerts saved: %d km/h | %d RPM", newSpeed, newRpm),
                            Toast.LENGTH_SHORT).show();
                    if (onSaved != null) onSaved.run();
                })
                .setNeutralButton("Test Beep", (d, w) -> playBeep(BeepType.SPEED))
                .setNegativeButton("Cancel", null)
                .show();
    }
}