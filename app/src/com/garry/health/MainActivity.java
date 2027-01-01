// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements SensorEventListener, HealthView.Listener {
    private static final String TAG = "Health";
    private static final int PERM_REQUEST = 42;
    private static final int LED_CURRENT = 128;
    private static final long ANALYZE_INTERVAL_MS = 50L;

    // Internal LED access state values; displayed through localized strings.
    private static final String ACCESS_NOT_CONFIGURED = "not configured";
    private static final String ACCESS_PENDING = "pending";
    private static final String ACCESS_FAILED = "failed";
    private static final String ACCESS_DIRECT = "direct sysfs";
    private static final String ACCESS_ROOT = "root (su)";

    private SensorManager sensorManager;
    private Sensor rawSensor;
    private int rawSensorType = SensorConfig.FALLBACK_RAW_SENSOR_TYPE;
    private volatile SensorConfig sensorConfig;
    private HealthView view;
    private PpgAnalyzer analyzer = new PpgAnalyzer();
    private SharedPreferences prefs;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean sensorRegistered = false;
    private java.lang.Process rootSensorProcess;
    private int rootSensorGeneration = 0;
    private boolean rootSensorReady = false;
    private int state = HealthView.STATE_IDLE;
    private int age = ThemeHelper.NO_AGE;
    private long measureDurationMs = ThemeHelper.DEFAULT_DURATION_SEC * 1000L;
    private boolean detailedWaveform = false;
    private String currentTheme = ThemeHelper.THEME_SYSTEM;

    private long remainingMs = measureDurationMs;
    private long lastTickMs = 0;
    private long lastAnalyzeMs = 0;
    private long lastLogMs = 0;
    private long sessionStartUptime = 0;
    private boolean lastFingerPresent = false;

    private boolean displayHrValid = false;
    private float displayHr = 0f;
    private boolean spo2Valid = false;
    private float displaySpo2 = 0f;
    private final List<Float> hrHistory = new ArrayList<Float>();
    private final List<Float> spo2History = new ArrayList<Float>();
    private long lastHrValidAt = 0L;
    private long lastSpo2ValidAt = 0L;

    private float rawIr = 0f, rawRed = 0f, rawTemp = 0f;
    private long rawEventCount = 0;
    private PpgAnalyzer.Analysis lastAnalysis;

    private boolean ledOk = false;
    private String ledMessage = ACCESS_NOT_CONFIGURED;
    private String ledAccess = ACCESS_NOT_CONFIGURED;
    private String ledReadIr = "?";
    private String ledReadRed = "?";
    private boolean ledRetryAttempted = false;
    private boolean redLedRequested = false;
    private final ExecutorService ledExecutor = Executors.newSingleThreadExecutor();
    private boolean loggingEnabled = false;
    private boolean sensorMissing = false;
    private boolean pendingStartAfterPermission = false;

    private PrintWriter sessionLog;
    private BufferedWriter rawLog;
    private int rawFlushCounter = 0;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.uptimeMillis();
            if (state == HealthView.STATE_MEASURING) {
                long dt = now - lastTickMs;
                lastTickMs = now;
                if (dt < 0 || dt > 2000) dt = 100;
                if (lastFingerPresent) {
                    remainingMs -= dt;
                    if (remainingMs <= 0) {
                        remainingMs = 0;
                        completeMeasurement();
                        return;
                    }
                }
            } else if (state == HealthView.STATE_WAITING) {
                lastTickMs = now;
            }
            updateStatus();
            view.invalidate();
            if (state == HealthView.STATE_WAITING || state == HealthView.STATE_MEASURING) {
                handler.postDelayed(this, 100);
            }
        }
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(ThemeHelper.wrapBaseContext(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        // Keep the screen on while the app is open, but keep the status and
        // navigation bars visible (regular, non-fullscreen window).
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        prefs = ThemeHelper.prefs(this);
        // Logging is opt-in and off by default. Remove any logs left behind by
        // older always-logging builds the first time this preference is seen.
        if (!prefs.contains(ThemeHelper.KEY_LOGGING_ENABLED)) {
            AppLogs.clearAll(this);
            prefs.edit().putBoolean(ThemeHelper.KEY_LOGGING_ENABLED, false).apply();
        }
        loggingEnabled = AppLogs.isEnabled(this);
        currentTheme = ThemeHelper.getTheme(this);
        age = ThemeHelper.getAge(this);
        measureDurationMs = ThemeHelper.getDurationSec(this) * 1000L;
        detailedWaveform = ThemeHelper.getDetailedWaveform(this);

        view = new HealthView(this);
        view.setListener(this);
        view.setAge(age);
        view.setDetailedWaveform(detailedWaveform);
        setContentView(view);
        applySystemBarColors();

        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        sensorConfig = SensorConfig.detect(this, sensorManager);
        rawSensor = sensorConfig.sensor;
        rawSensorType = sensorConfig.rawSensorType;
        sensorMissing = rawSensor == null;
        view.setState(state);
        resetDisplay();
        updateEstimate();
        updateStatus();

        if (sensorMissing) {
            Log.e(TAG, "Raw optical sensor not found (fallback type " + rawSensorType + ")");
        } else {
            Log.i(TAG, "Raw sensor type=" + rawSensorType + " name=" + sensorConfig.sensorName
                    + " redLed=" + sensorConfig.redLedPath + " irLed=" + sensorConfig.irLedPath);
        }
        if (!hasBodySensorPermission()) {
            requestPermissions(new String[]{Manifest.permission.BODY_SENSORS}, PERM_REQUEST);
        }
        checkRootAccess();
    }

    /**
     * Checks on launch that the app can control the LED sysfs nodes, either as
     * a privileged system app or through root (su). Shows a warning popup when
     * neither is available. The su probe runs off the UI thread since granting
     * root may wait on a root manager prompt.
     */
    private void checkRootAccess() {
        if (RootCheck.isPrivilegedSystemApp(this)) return;
        if (RootCheck.hasWritableLedNode(sensorConfig)) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean root = RootCheck.isRootAvailable();
                if (root) {
                    // Some ROMs hide /sys/class/sensors from untrusted apps, so
                    // resolve the LED paths through su when direct probing fails.
                    SensorConfig resolved = SensorConfig.resolveLedPathsAsRoot(sensorConfig);
                    if (resolved != null) sensorConfig = resolved;
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        showRootWarning();
                    }
                });
            }
        }, "root-check").start();
    }

    private void showRootWarning() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_root_title)
                .setMessage(R.string.dialog_root_message)
                .setPositiveButton(R.string.dialog_ok, null)
                .show();
    }

    /** Match the status/navigation bars to the active app theme. */
    private void applySystemBarColors() {
        ThemeHelper.applySystemBars(this, view.getThemeBackgroundColor(), view.isDarkTheme());
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Settings may have changed the theme, age, duration or waveform style.
        String prefTheme = ThemeHelper.getTheme(this);
        if (!prefTheme.equals(currentTheme)) {
            currentTheme = prefTheme;
            recreate();
            return;
        }
        int newAge = ThemeHelper.getAge(this);
        if (newAge != age) {
            age = newAge;
            view.setAge(age);
        }
        // Sensor override fields in Settings take effect when returning here.
        if (sensorManager != null) {
            SensorConfig newConfig = SensorConfig.detect(this, sensorManager);
            boolean changed = sensorConfig == null
                    || newConfig.sensor != rawSensor
                    || newConfig.rawSensorType != rawSensorType
                    || !samePath(newConfig.redLedPath, sensorConfig.redLedPath)
                    || !samePath(newConfig.irLedPath, sensorConfig.irLedPath);
            if (changed) {
                sensorConfig = newConfig;
                rawSensor = newConfig.sensor;
                rawSensorType = newConfig.rawSensorType;
                sensorMissing = rawSensor == null;
                ledOk = false;
                ledMessage = ACCESS_NOT_CONFIGURED;
                ledAccess = ACCESS_NOT_CONFIGURED;
                ledReadIr = "?";
                ledReadRed = "?";
                Log.i(TAG, "Sensor config updated: type=" + rawSensorType
                        + " name=" + sensorConfig.sensorName
                        + " redLed=" + sensorConfig.redLedPath
                        + " irLed=" + sensorConfig.irLedPath);
            }
        }
        measureDurationMs = ThemeHelper.getDurationSec(this) * 1000L;
        loggingEnabled = AppLogs.isEnabled(this);
        boolean newDetailed = ThemeHelper.getDetailedWaveform(this);
        if (newDetailed != detailedWaveform) {
            detailedWaveform = newDetailed;
            view.setDetailedWaveform(detailedWaveform);
        }
        view.applyTheme();
        applySystemBarColors();
        updateEstimate();
        updateStatus();
        view.invalidate();
    }

    private static boolean samePath(String a, String b) {
        if (a == null) return b == null;
        return a.equals(b);
    }

    private boolean hasBodySensorPermission() {
        return checkSelfPermission(Manifest.permission.BODY_SENSORS) == PackageManager.PERMISSION_GRANTED;
    }

    private void resetDisplay() {
        displayHrValid = false;
        displayHr = 0f;
        spo2Valid = false;
        displaySpo2 = 0f;
        view.setReadings(false, 0f, false, 0f);
        view.setWaveform(false, null, null);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERM_REQUEST) {
            if (hasBodySensorPermission()) {
                if (pendingStartAfterPermission) {
                    pendingStartAfterPermission = false;
                    startMeasurement();
                }
            } else {
                pendingStartAfterPermission = false;
                view.setStatus(getString(R.string.status_sensor_permission_required));
            }
        }
    }

    @Override
    public void onAgeClicked() {
        showAgeDialog();
    }

    private void showAgeDialog() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(age >= 0 ? String.valueOf(age) : "");
        et.setSelectAllOnFocus(true);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(et);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.dialog_user_age_title)
                .setView(wrap)
                .setPositiveButton(R.string.dialog_set, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        String text = et.getText().toString().trim();
                        if (text.isEmpty()) {
                            applyAge(ThemeHelper.NO_AGE);
                            return;
                        }
                        try {
                            int a = Integer.parseInt(text);
                            applyAge(a);
                        } catch (Exception ignored) {
                        }
                    }
                })
                .setNegativeButton(R.string.dialog_cancel, null);
        if (age >= 0) {
            builder.setNeutralButton(R.string.dialog_clear,
                    new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface dialog, int which) {
                            applyAge(ThemeHelper.NO_AGE);
                        }
                    });
        }
        builder.show();
    }

    private void applyAge(int newAge) {
        if (newAge < 0) {
            age = ThemeHelper.NO_AGE;
            ThemeHelper.clearAge(this);
        } else {
            age = Math.max(ThemeHelper.MIN_AGE, Math.min(ThemeHelper.MAX_AGE, newAge));
            ThemeHelper.setAge(this, age);
        }
        view.setAge(age);
        updateEstimate();
        view.invalidate();
    }

    @Override
    public void onSettingsClicked() {
        Intent i = new Intent(this, SettingsActivity.class);
        i.putExtra(SettingsActivity.EXTRA_DIAGNOSTICS, buildDiagnostics());
        startActivity(i);
    }

    private String buildDiagnostics() {
        PpgAnalyzer.Analysis a = lastAnalysis;
        StringBuilder sb = new StringBuilder();
        String sensorName = (sensorConfig != null && !sensorConfig.sensorName.isEmpty())
                ? sensorConfig.sensorName : getString(R.string.diag_unknown);
        sb.append(String.format(Locale.US, getString(R.string.diag_sensor_line),
                rawSensorType, sensorName));
        sb.append(getString(R.string.diag_sampling_line));
        String unavailable = getString(R.string.led_access_none);
        String redPath = sensorConfig != null && sensorConfig.redLedPath != null
                ? sensorConfig.redLedPath : unavailable;
        String irPath = sensorConfig != null && sensorConfig.irLedPath != null
                ? sensorConfig.irLedPath : unavailable;
        sb.append(String.format(Locale.US, getString(R.string.diag_led_paths), redPath, irPath));
        if (ACCESS_NOT_CONFIGURED.equals(ledMessage)) {
            sb.append(getString(R.string.diag_led_setup_not_run));
        } else if (ACCESS_PENDING.equals(ledMessage)) {
            sb.append(getString(R.string.diag_led_setup_pending));
        } else {
            sb.append(String.format(Locale.US, getString(R.string.diag_led_setup_line),
                    getString(ledOk ? R.string.diag_ok : R.string.diag_failed), ledMessage));
        }
        sb.append(String.format(Locale.US, getString(R.string.diag_led_access),
                ledAccessLabel(ledAccess)));
        if (ACCESS_NOT_CONFIGURED.equals(ledMessage) || ACCESS_PENDING.equals(ledMessage)) {
            sb.append(getString(R.string.diag_led_currents_not_configured));
        } else {
            String redState = redLedRequested ? getString(R.string.diag_red_on)
                    : (state == HealthView.STATE_WAITING
                    ? getString(R.string.diag_red_off_waiting) : getString(R.string.diag_red_off));
            sb.append(String.format(Locale.US, getString(R.string.diag_led_currents),
                    ledReadIr, ledReadRed, redState));
        }

        sb.append(String.format(Locale.US, getString(R.string.diag_raw_line),
                rawIr, rawRed, rawTemp));
        sb.append(String.format(Locale.US, getString(R.string.diag_sensor_events), rawEventCount));
        if (a != null) {
            sb.append(String.format(Locale.US, getString(R.string.diag_finger_line),
                    a.fingerPresent ? getString(R.string.diag_yes) : getString(R.string.diag_no),
                    a.stable ? getString(R.string.diag_yes) : getString(R.string.diag_no),
                    a.snr));
            sb.append(String.format(Locale.US, getString(R.string.diag_acdc_line),
                    a.irAc, a.irDc, a.irMod * 100.0, a.redAc, a.redDc, a.redMod * 100.0));
            sb.append(String.format(Locale.US, getString(R.string.diag_hr_line),
                    a.hr, a.hrValid ? getString(R.string.diag_valid) : getString(R.string.diag_invalid),
                    a.spo2, a.spo2Valid ? getString(R.string.diag_valid) : getString(R.string.diag_invalid),
                    a.ratio));
        }
        return sb.toString();
    }

    private String ledAccessLabel(String access) {
        if (ACCESS_DIRECT.equals(access)) return getString(R.string.led_access_direct);
        if (ACCESS_ROOT.equals(access)) return getString(R.string.led_access_root);
        if (ACCESS_FAILED.equals(access)) return getString(R.string.led_access_failed);
        if (ACCESS_PENDING.equals(access)) return getString(R.string.led_access_pending);
        if (ACCESS_NOT_CONFIGURED.equals(access)) return getString(R.string.led_access_not_configured);
        return access == null || access.isEmpty() ? getString(R.string.led_access_none) : access;
    }

    @Override
    public void onStartStopClicked() {
        if (state == HealthView.STATE_WAITING || state == HealthView.STATE_MEASURING) {
            stopMeasurement();
        } else {
            startMeasurement();
        }
    }

    private void startMeasurement() {
        if (!hasBodySensorPermission()) {
            pendingStartAfterPermission = true;
            requestPermissions(new String[]{Manifest.permission.BODY_SENSORS}, PERM_REQUEST);
            return;
        }
        if (rawSensor == null) {
            view.setStatus(getString(R.string.status_raw_sensor_unavailable));
            return;
        }
        closeSessionLog();
        closeRawLog();
        analyzer.reset();
        resetDisplay();
        hrHistory.clear();
        spo2History.clear();
        lastHrValidAt = 0L;
        lastSpo2ValidAt = 0L;
        lastAnalysis = null;
        rawEventCount = 0;
        rawIr = rawRed = rawTemp = 0f;
        lastFingerPresent = false;
        ledOk = false;
        ledMessage = ACCESS_PENDING;
        ledAccess = ACCESS_PENDING;
        ledReadIr = "?";
        ledReadRed = "?";
        ledRetryAttempted = false;
        redLedRequested = false;
        analyzer.setRedLedOn(false);

        remainingMs = measureDurationMs;
        lastAnalyzeMs = 0;
        lastLogMs = 0;
        lastTickMs = SystemClock.uptimeMillis();
        sessionStartUptime = lastTickMs;

        openSessionLog();
        openRawLog();
        logEvent("SESSION START age=" + (age < 0 ? "unset" : String.valueOf(age))
                + " sensorType=" + rawSensorType
                + " redLed=" + (sensorConfig != null ? sensorConfig.redLedPath : null)
                + " irLed=" + (sensorConfig != null ? sensorConfig.irLedPath : null)
                + " ledCurrent=" + LED_CURRENT + " measureSec=" + (measureDurationMs / 1000));

        state = HealthView.STATE_WAITING;
        view.setState(state);
        view.resetAnimation();
        updateEstimate();
        updateStatus();
        view.invalidate();

        boolean ok = sensorManager != null && rawSensor != null
                && sensorManager.registerListener(this, rawSensor, 10000, 0);
        sensorRegistered = ok;
        if (!ok) {
            logEvent("DIRECT REGISTER FAILED");
            // A system-installed app must not ask for root. A data app falls
            // back to a root helper process (e.g. ROM missing SSENSOR perms).
            boolean startedRoot = !RootCheck.isPrivilegedSystemApp(this) && startRootSensor();
            if (!startedRoot) {
                logEvent("REGISTER FAILED");
                state = HealthView.STATE_IDLE;
                view.setState(state);
                view.setStatus(getString(R.string.status_could_not_start));
                closeSessionLog();
                closeRawLog();
                return;
            }
            logEvent("STARTING ROOT SENSOR BRIDGE");
        } else {
            logEvent("REGISTER OK name=" + rawSensor.getName() + " minDelay=" + rawSensor.getMinDelay());
            scheduleLedSetup();
        }

        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    /** Let the sensor power up, then enable the IR LED; RED waits for a finger. */
    private void scheduleLedSetup() {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (state != HealthView.STATE_WAITING && state != HealthView.STATE_MEASURING) {
                    return;
                }
                applyLedStateAsync(LED_CURRENT, 0, "start", true);
            }
        }, 280);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if ((state == HealthView.STATE_WAITING || state == HealthView.STATE_MEASURING)
                        && !ledOk && !ledRetryAttempted) {
                    ledRetryAttempted = true;
                    applyLedStateAsync(LED_CURRENT, redLedRequested ? LED_CURRENT : 0,
                            "retry", true);
                }
            }
        }, 1400);
    }

    private boolean startRootSensor() {
        stopRootSensor();
        final int gen = rootSensorGeneration;
        String sourceDir = getApplicationInfo() != null ? getApplicationInfo().sourceDir : null;
        String su = RootCheck.findSuBinary();
        if (sourceDir == null || su == null) return false;
        final String escaped = sourceDir.replace("'", "'\\''");
        final String cmd = "export CLASSPATH='" + escaped
                + "'; exec app_process /system/bin com.garry.health.RootSensorBridge "
                + rawSensorType;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final java.lang.Process p = new ProcessBuilder(su, "-c", cmd)
                            .redirectErrorStream(true).start();
                    if (gen != rootSensorGeneration) {
                        p.destroy();
                        return;
                    }
                    rootSensorProcess = p;
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(p.getInputStream()))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (gen != rootSensorGeneration) break;
                            if (line.startsWith("READY")) {
                                handler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (gen != rootSensorGeneration) return;
                                        if (state != HealthView.STATE_WAITING
                                                && state != HealthView.STATE_MEASURING) return;
                                        if (rootSensorReady) return;
                                        rootSensorReady = true;
                                        logEvent("REGISTER OK (root bridge) type=" + rawSensorType);
                                        scheduleLedSetup();
                                    }
                                });
                            } else if (line.startsWith("EVENT ")) {
                                String[] parts = line.split(" ");
                                if (parts.length < 5) continue;
                                try {
                                    final long ts = Long.parseLong(parts[1]);
                                    final float v0 = Float.parseFloat(parts[2]);
                                    final float v1 = Float.parseFloat(parts[3]);
                                    final float v2 = Float.parseFloat(parts[4]);
                                    handler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (gen != rootSensorGeneration) return;
                                            processRawSample(ts, v0, v1, v2);
                                        }
                                    });
                                } catch (NumberFormatException ignored) {
                                }
                            } else if (line.startsWith("ERROR")) {
                                logEvent("ROOT SENSOR ERROR " + line);
                            }
                        }
                    }
                } catch (Exception e) {
                    logEvent("ROOT SENSOR EXCEPTION " + e);
                }
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != rootSensorGeneration) return;
                        onRootSensorFailed();
                    }
                });
            }
        }, "root-sensor").start();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen != rootSensorGeneration || rootSensorReady) return;
                stopRootSensor();
                onRootSensorFailed();
            }
        }, 6000);
        return true;
    }

    private void stopRootSensor() {
        rootSensorGeneration++;
        rootSensorReady = false;
        java.lang.Process p = rootSensorProcess;
        rootSensorProcess = null;
        if (p != null) {
            try {
                p.getOutputStream().close();
            } catch (Exception ignored) {
            }
            try {
                p.destroy();
            } catch (Exception ignored) {
            }
        }
    }

    private void onRootSensorFailed() {
        if (state != HealthView.STATE_WAITING && state != HealthView.STATE_MEASURING) return;
        if (rootSensorReady) {
            logEvent("ROOT SENSOR BRIDGE STOPPED");
            stopMeasurement();
            view.setStatus(getString(R.string.status_raw_sensor_unavailable));
            view.invalidate();
            return;
        }
        logEvent("REGISTER FAILED (root bridge)");
        stopRootSensor();
        closeSessionLog();
        closeRawLog();
        state = HealthView.STATE_IDLE;
        view.setState(state);
        updateStatus();
        view.setStatus(getString(R.string.status_could_not_start));
        view.invalidate();
    }

    private void stopMeasurement() {
        handler.removeCallbacks(ticker);
        turnOffLedsAsync("stop");
        unregisterSensor();
        logEvent("SESSION STOPPED");
        closeSessionLog();
        closeRawLog();
        state = HealthView.STATE_IDLE;
        lastFingerPresent = false;
        analyzer.reset();
        resetDisplay();
        hrHistory.clear();
        spo2History.clear();
        view.setState(state);
        view.resetAnimation();
        updateEstimate();
        updateStatus();
        view.invalidate();
    }

    private void completeMeasurement() {
        handler.removeCallbacks(ticker);
        turnOffLedsAsync("complete");
        unregisterSensor();
        long now = SystemClock.uptimeMillis();
        // Final readings are a robust median of the last valid estimates, and only
        // count if they were measured recently (not stale transient values).
        if (displayHrValid && !hrHistory.isEmpty()) {
            displayHr = medianLast(hrHistory, 15);
        }
        if (spo2Valid && !spo2History.isEmpty()) {
            displaySpo2 = medianLast(spo2History, 15);
        }
        if (displayHrValid && now - lastHrValidAt > 3500L) {
            displayHrValid = false;
            displayHr = 0f;
        }
        if (spo2Valid && now - lastSpo2ValidAt > 3500L) {
            spo2Valid = false;
            displaySpo2 = 0f;
        }
        view.setReadings(displayHrValid, displayHr, spo2Valid, displaySpo2);

        state = HealthView.STATE_COMPLETE;
        lastFingerPresent = false;
        view.setState(state);
        updateEstimate();
        updateStatus();
        view.invalidate();
        logEvent(String.format(Locale.US, "SESSION COMPLETE hr=%.1f/%s spo2=%.1f/%s age=%s",
                displayHr, displayHrValid, displaySpo2, spo2Valid,
                age < 0 ? "unset" : String.valueOf(age)));
        closeSessionLog();
        closeRawLog();
    }

    private void unregisterSensor() {
        if (sensorRegistered && sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
        sensorRegistered = false;
        stopRootSensor();
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != rawSensorType) return;
        float v0 = event.values.length > 0 ? event.values[0] : 0f;
        float v1 = event.values.length > 1 ? event.values[1] : 0f;
        float v2 = event.values.length > 2 ? event.values[2] : 0f;
        processRawSample(event.timestamp, v0, v1, v2);
    }

    private void processRawSample(long timestamp, float v0, float v1, float v2) {
        if (state != HealthView.STATE_WAITING && state != HealthView.STATE_MEASURING) return;
        rawIr = v0;
        rawRed = v1;
        rawTemp = v2;
        rawEventCount++;
        logRaw(timestamp, v0, v1, v2);
        analyzer.addSample(timestamp, v0, v1, v2);

        long now = SystemClock.uptimeMillis();
        if (now - lastAnalyzeMs >= ANALYZE_INTERVAL_MS) {
            lastAnalyzeMs = now;
            PpgAnalyzer.Analysis a = analyzer.analyze();
            handleAnalysis(a, now);
        }
    }

    private void handleAnalysis(PpgAnalyzer.Analysis a, long now) {
        lastAnalysis = a;
        lastFingerPresent = a.fingerPresent;

        // If the IR LED setup did not succeed yet, try once more after the sensor is warm.
        if (!ledOk && !ledRetryAttempted && state != HealthView.STATE_IDLE
                && (now - sessionStartUptime) > 1000) {
            ledRetryAttempted = true;
            applyLedStateAsync(LED_CURRENT, redLedRequested ? LED_CURRENT : 0, "retry", true);
        }

        // The RED LED is only lit while a finger is detected on the sensor.
        if (state == HealthView.STATE_WAITING || state == HealthView.STATE_MEASURING) {
            if (a.fingerPresent && !redLedRequested) {
                setRedLed(true);
            } else if (!a.fingerPresent && redLedRequested) {
                setRedLed(false);
            }
        } else if (redLedRequested) {
            setRedLed(false);
        }

        if (state == HealthView.STATE_WAITING && a.fingerPresent) {
            state = HealthView.STATE_MEASURING;
            remainingMs = measureDurationMs;
            lastTickMs = now;
            view.setState(state);
            logEvent(String.format(Locale.US, "FINGER DETECTED t=%.2f IRmod=%.5f REDmod=%.5f",
                    (now - sessionStartUptime) / 1000.0, a.irMod, a.redMod));
        }

        if (state == HealthView.STATE_MEASURING) {
            if (a.hrValid && a.hr >= 35f && a.hr <= 210f) {
                hrHistory.add(a.hr);
                lastHrValidAt = now;
                displayHrValid = true;
                displayHr = medianLast(hrHistory, 7);
            }
            if (a.spo2Valid && a.spo2 >= 60f && a.spo2 <= 100f) {
                spo2History.add(a.spo2);
                lastSpo2ValidAt = now;
                spo2Valid = true;
                displaySpo2 = medianLast(spo2History, 7);
            }
            if (displayHrValid && now - lastHrValidAt > 3000L) {
                displayHrValid = false;
                displayHr = 0f;
            }
            if (spo2Valid && now - lastSpo2ValidAt > 3000L) {
                spo2Valid = false;
                displaySpo2 = 0f;
            }
        }

        view.setReadings(displayHrValid, displayHr, spo2Valid, displaySpo2);
        view.setWaveform(a.fingerPresent, a.waveIr, a.waveRed);
        updateEstimate();
        updateStatus();
        view.invalidate();

        if (now - lastLogMs >= 500L) {
            lastLogMs = now;
            logAnalysis(a, now);
        }
    }

    private void logAnalysis(PpgAnalyzer.Analysis a, long now) {
        logEvent(String.format(Locale.US,
                "t=%.2f state=%d finger=%b stable=%b sat=%b hr=%.1f/%b spo2=%.1f/%b R=%.3f snr=%.1f "
                        + "IRdc=%.0f IRac=%.1f IRmod=%.5f REDdc=%.0f REDac=%.1f REDmod=%.5f corr=%.2f "
                        + "raw=%.0f/%.0f/%.0f n=%d fs=%.1f span=%.1f",
                (now - sessionStartUptime) / 1000.0, state, a.fingerPresent, a.stable, a.saturated,
                a.hr, a.hrValid, a.spo2, a.spo2Valid, a.ratio, a.snr,
                a.irDc, a.irAc, a.irMod, a.redDc, a.redAc, a.redMod, a.corr,
                rawIr, rawRed, rawTemp, a.samples, a.sampleRate, a.span));
    }

    private void updateEstimate() {
        String noData = state == HealthView.STATE_COMPLETE
                ? getString(R.string.estimate_not_enough_signal)
                : getString(R.string.estimate_measurement_needed);
        if (age >= 0 && displayHrValid && displayHr > 0f) {
            // Resting pulse is graded against the normal range for the user's
            // age from the MedlinePlus/FDA reference table.
            HealthRanges.Assessment hr = HealthRanges.assessHr(this, displayHr, age);
            view.setHrEstimate(true, hr.position, hr.label);
        } else {
            view.setHrEstimate(false, 0.5f, noData);
        }

        String noSpo2 = state == HealthView.STATE_COMPLETE
                ? getString(R.string.estimate_spo2_unavailable)
                : getString(R.string.estimate_measurement_needed);
        if (age >= 0 && spo2Valid && displaySpo2 > 0f) {
            // Normal resting SpO2 is 95-100 % in the reference table.
            HealthRanges.Assessment o2 = HealthRanges.assessSpo2(this, displaySpo2);
            view.setSpo2Estimate(true, o2.position, o2.label);
        } else {
            view.setSpo2Estimate(false, 0.5f, noSpo2);
        }
    }

    private static float medianLast(List<Float> values, int maxCount) {
        if (values == null || values.isEmpty()) return 0f;
        int from = Math.max(0, values.size() - maxCount);
        List<Float> copy = new ArrayList<Float>(values.subList(from, values.size()));
        Collections.sort(copy);
        int n = copy.size();
        if ((n & 1) == 1) return copy.get(n / 2);
        return 0.5f * (copy.get(n / 2 - 1) + copy.get(n / 2));
    }

    private void updateStatus() {
        String status;
        if (state == HealthView.STATE_IDLE) {
            status = sensorMissing
                    ? getString(R.string.status_raw_sensor_unavailable)
                    : getString(R.string.status_idle);
        } else if (state == HealthView.STATE_WAITING) {
            status = getString(R.string.status_waiting);
        } else if (state == HealthView.STATE_MEASURING) {
            if (!lastFingerPresent) {
                status = getString(R.string.status_finger_removed);
            } else {
                int sec = (int) Math.ceil(remainingMs / 1000.0);
                status = getString(R.string.status_hold_still, sec);
            }
        } else {
            status = getString(R.string.status_complete);
        }
        view.setStatus(status);
    }

    // ---------------- LED setup (direct sysfs, root fallback) ----------------

    private static class LedResult {
        boolean ok;
        String access;
        String message;
        String readIr;
        String readRed;
    }

    /** Request the RED LED on/off; the IR LED stays on while a session is active. */
    private void setRedLed(final boolean on) {
        if (redLedRequested == on) return;
        redLedRequested = on;
        analyzer.setRedLedOn(on);
        applyLedStateAsync(LED_CURRENT, on ? LED_CURRENT : 0,
                on ? "red on" : "red off", false);
    }

    /** Switch both LEDs off when a session stops or completes. */
    private void turnOffLedsAsync(final String reason) {
        redLedRequested = false;
        if (analyzer != null) analyzer.setRedLedOn(false);
        applyLedStateAsync(0, 0, reason, false);
    }

    /**
     * Writes the LED currents on a single background executor so rapid finger
     * on/off transitions cannot race each other. In a privileged priv-app
     * install the sysfs write succeeds directly; otherwise it falls back to su.
     */
    private void applyLedStateAsync(final int irTarget, final int redTarget,
                                    final String reason, final boolean isSetup) {
        final String accessSnapshot = ledAccess;
        ledExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final LedResult res = writeLeds(irTarget, redTarget, accessSnapshot);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        ledReadIr = res.readIr;
                        ledReadRed = res.readRed;
                        if (isSetup) {
                            ledOk = res.ok;
                            ledAccess = res.ok ? res.access : ACCESS_FAILED;
                            ledMessage = res.message;
                            logEvent("LED setup [" + reason + "]: "
                                    + (res.ok ? "OK" : "FAILED") + " " + res.message);
                        } else {
                            if (res.ok) ledAccess = res.access;
                            logEvent("LED [" + reason + "]: "
                                    + (res.ok ? "OK" : "FAILED") + " " + res.message);
                        }
                    }
                });
            }
        });
    }

    private LedResult writeLeds(int irTarget, int redTarget, String knownAccess) {
        LedResult res = new LedResult();
        res.ok = false;
        res.access = ACCESS_FAILED;
        StringBuilder msg = new StringBuilder();
        boolean systemApp = RootCheck.isPrivilegedSystemApp(this);
        SensorConfig cfg = sensorConfig;
        if (!systemApp && cfg != null
                && (cfg.redLedPath == null || cfg.irLedPath == null)) {
            SensorConfig resolved = SensorConfig.resolveLedPathsAsRoot(cfg);
            if (resolved != null && resolved != cfg) {
                sensorConfig = resolved;
                cfg = resolved;
            }
        }
        String redPath = cfg != null ? cfg.redLedPath : null;
        String irPath = cfg != null ? cfg.irLedPath : null;
        boolean hasNode = redPath != null || irPath != null;
        boolean useSuDirect = ACCESS_ROOT.equals(knownAccess);
        boolean wroteDirect = false;
        if (!useSuDirect && hasNode) {
            // Preferred path: a privileged /system/priv-app install can write
            // sysfs directly with no root process.
            boolean wIr = irPath == null || writeSysfsDirect(irPath, irTarget);
            boolean wRed = redPath == null || writeSysfsDirect(redPath, redTarget);
            if (wIr && wRed) {
                wroteDirect = true;
                res.ok = true;
                res.access = ACCESS_DIRECT;
                msg.append(getString(R.string.led_msg_direct_write));
            } else {
                msg.append(getString(R.string.led_msg_direct_failed));
            }
        } else if (!useSuDirect) {
            msg.append(getString(R.string.led_msg_no_nodes));
        }
        if (!wroteDirect && hasNode && !systemApp) {
            // User-installed APK fallback: ask root (Magisk su).
            try {
                StringBuilder cmd = new StringBuilder();
                if (irPath != null) {
                    cmd.append("echo ").append(irTarget).append(" > ").append(irPath);
                }
                if (redPath != null) {
                    if (cmd.length() > 0) cmd.append("; ");
                    cmd.append("echo ").append(redTarget).append(" > ").append(redPath);
                }
                String suPath = RootCheck.findSuBinary();
                if (suPath == null) suPath = "/system/bin/su";
                Process p = new ProcessBuilder(suPath, "-c", cmd.toString())
                        .redirectErrorStream(true).start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (out.length() > 0) out.append(' ');
                        out.append(line);
                    }
                }
                int code = p.waitFor();
                if (code == 0) {
                    res.ok = true;
                    res.access = ACCESS_ROOT;
                }
                if (msg.length() > 0) msg.append(' ');
                msg.append(getString(R.string.led_msg_su_exit, code));
                if (out.length() > 0) {
                    msg.append(' ').append(getString(R.string.led_msg_su_out,
                            out.toString().trim()));
                }
            } catch (Exception e) {
                if (msg.length() > 0) msg.append(' ');
                msg.append(getString(R.string.led_msg_su_error, e.toString()));
            }
        }
        res.readIr = irPath != null ? readSysfs(irPath) : "n/a";
        res.readRed = redPath != null ? readSysfs(redPath) : "n/a";
        if (msg.length() > 0) msg.append(' ');
        msg.append(getString(R.string.led_msg_reads, res.readRed, res.readIr));
        res.message = msg.toString();
        if (!res.ok) res.access = ACCESS_FAILED;
        return res;
    }

    private boolean writeSysfsDirect(String path, int value) {
        try (FileOutputStream fos = new FileOutputStream(path)) {
            fos.write((value + "\n").getBytes());
            fos.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String readSysfs(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line = br.readLine();
            return line != null ? line.trim() : "?";
        } catch (Exception e) {
            return "?";
        }
    }

    // ---------------- Session logging ----------------

    private void openSessionLog() {
        closeSessionLog();
        if (!loggingEnabled) return;
        try {
            File f = new File(getFilesDir(), "session.log");
            sessionLog = new PrintWriter(new FileWriter(f, false), true);
        } catch (Exception e) {
            Log.e(TAG, "open log", e);
        }
    }

    private void closeSessionLog() {
        if (sessionLog != null) {
            try {
                sessionLog.flush();
                sessionLog.close();
            } catch (Exception ignored) {
            }
            sessionLog = null;
        }
    }

    private void logEvent(String line) {
        if (!loggingEnabled) return;
        Log.i(TAG, line);
        if (sessionLog != null) {
            sessionLog.println(line);
            sessionLog.flush();
        }
    }

    private void openRawLog() {
        closeRawLog();
        if (!loggingEnabled) return;
        try {
            File f = new File(getFilesDir(), "raw_session.csv");
            rawLog = new BufferedWriter(new FileWriter(f, false));
            rawLog.write("ts_ns,ir,red,temp\n");
            rawFlushCounter = 0;
        } catch (Exception e) {
            Log.e(TAG, "open raw log", e);
            rawLog = null;
        }
    }

    private void logRaw(long tsNs, float v0, float v1, float v2) {
        if (!loggingEnabled || rawLog == null) return;
        try {
            rawLog.write(Long.toString(tsNs));
            rawLog.write(',');
            rawLog.write(Float.toString(v0));
            rawLog.write(',');
            rawLog.write(Float.toString(v1));
            rawLog.write(',');
            rawLog.write(Float.toString(v2));
            rawLog.write('\n');
            if (++rawFlushCounter >= 100) {
                rawFlushCounter = 0;
                rawLog.flush();
            }
        } catch (Exception e) {
            Log.e(TAG, "raw log", e);
            closeRawLog();
        }
    }

    private void closeRawLog() {
        if (rawLog != null) {
            try {
                rawLog.flush();
                rawLog.close();
            } catch (Exception ignored) {
            }
            rawLog = null;
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    @Override
    protected void onPause() {
        if (state == HealthView.STATE_WAITING || state == HealthView.STATE_MEASURING) {
            stopMeasurement();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        unregisterSensor();
        closeSessionLog();
        closeRawLog();
        ledExecutor.shutdown();
        super.onDestroy();
    }
}
