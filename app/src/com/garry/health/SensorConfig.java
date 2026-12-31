// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.List;

/**
 * Discovers the raw optical PPG sensor and the HRM LED sysfs nodes.
 * Different Samsung SensorHub generations expose the raw sensor under
 * different type IDs and LED paths.
 */
public final class SensorConfig {
    /** Fallback raw optical PPG type used by the Note 4 / SensorHub HALs. */
    public static final int FALLBACK_RAW_SENSOR_TYPE = 65561;

    public static final String KEY_SENSOR_TYPE = "sensor_type";
    public static final String KEY_RED_LED_PATH = "red_led_path";
    public static final String KEY_IR_LED_PATH = "ir_led_path";

    private static final String SENSOR_DIR = "/sys/class/sensors/hrm_sensor/";
    private static final String DEFAULT_RED_LED = SENSOR_DIR + "led_current1";
    private static final String DEFAULT_IR_LED = SENSOR_DIR + "led_current2";

    // First existing candidate wins. led_current1 is verified for the RED
    // channel on treltexx; led_current is the single-red-channel node used by
    // some Exynos 7420 HAL revisions.
    private static final String[] RED_LED_CANDIDATES = {
            DEFAULT_RED_LED,
            SENSOR_DIR + "led_current",
            SENSOR_DIR + "led_current_red"
    };
    private static final String[] IR_LED_CANDIDATES = {
            DEFAULT_IR_LED,
            SENSOR_DIR + "led_current_ir"
    };

    // Sensor string types used by Samsung's raw bio/HRM sensors. Exclude
    // *_alc, hrm_led_* and derived heart-rate sensors.
    private static final String[] RAW_SENSOR_STRING_TYPES = {
            "com.samsung.sensor.bio",
            "com.samsung.sensor.bio_hrm"
    };

    public final Sensor sensor;
    public final int rawSensorType;
    public final String sensorName;
    public final String redLedPath;
    public final String irLedPath;

    private SensorConfig(Sensor sensor, int rawSensorType, String sensorName,
                         String redLedPath, String irLedPath) {
        this.sensor = sensor;
        this.rawSensorType = rawSensorType;
        this.sensorName = sensorName;
        this.redLedPath = redLedPath;
        this.irLedPath = irLedPath;
    }

    public static SensorConfig detect(Context context, SensorManager sensorManager) {
        int overrideType = ThemeHelper.prefs(context).getInt(KEY_SENSOR_TYPE, 0);
        Sensor sensor = null;
        if (overrideType > 0 && sensorManager != null) {
            sensor = sensorManager.getDefaultSensor(overrideType);
        }
        if (sensor == null && sensorManager != null) {
            sensor = findRawSensor(sensorManager);
        }
        int type = sensor != null ? sensor.getType()
                : (overrideType > 0 ? overrideType : FALLBACK_RAW_SENSOR_TYPE);
        String name = sensor != null && sensor.getName() != null ? sensor.getName() : "";

        String redOverride = ThemeHelper.prefs(context).getString(KEY_RED_LED_PATH, "");
        String irOverride = ThemeHelper.prefs(context).getString(KEY_IR_LED_PATH, "");
        String red = (redOverride != null && !redOverride.trim().isEmpty())
                ? redOverride.trim() : findExisting(RED_LED_CANDIDATES);
        String ir = (irOverride != null && !irOverride.trim().isEmpty())
                ? irOverride.trim() : findExisting(IR_LED_CANDIDATES);
        return new SensorConfig(sensor, type, name, red, ir);
    }

    private static Sensor findRawSensor(SensorManager sensorManager) {
        List<Sensor> list = sensorManager.getSensorList(Sensor.TYPE_ALL);
        if (list != null) {
            for (String wanted : RAW_SENSOR_STRING_TYPES) {
                for (Sensor s : list) {
                    String st = null;
                    try {
                        st = s.getStringType();
                    } catch (Exception ignored) {
                    }
                    if (st != null && st.equalsIgnoreCase(wanted)) return s;
                }
            }
        }
        return sensorManager.getDefaultSensor(FALLBACK_RAW_SENSOR_TYPE);
    }

    /** Returns the first candidate sysfs node that exists, or null if none do. */
    private static String findExisting(String[] candidates) {
        for (String candidate : candidates) {
            try {
                if (new File(candidate).exists()) return candidate;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /**
     * Re-probes any unresolved LED nodes through root. Some ROMs (e.g. the
     * Snapdragon Note 4) deny untrusted app processes access to
     * /sys/class/sensors, so File.exists() returns false even though the nodes
     * exist and are writable through su.
     */
    public static SensorConfig resolveLedPathsAsRoot(SensorConfig config) {
        if (config == null) return null;
        String red = config.redLedPath;
        String ir = config.irLedPath;
        if (red != null && ir != null) return config;
        String su = RootCheck.findSuBinary();
        if (su == null) return config;
        if (red == null) red = findExistingViaRoot(su, RED_LED_CANDIDATES);
        if (ir == null) ir = findExistingViaRoot(su, IR_LED_CANDIDATES);
        if (same(red, config.redLedPath) && same(ir, config.irLedPath)) return config;
        return new SensorConfig(config.sensor, config.rawSensorType, config.sensorName,
                red, ir);
    }

    private static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String findExistingViaRoot(String su, String[] candidates) {
        StringBuilder cmd = new StringBuilder();
        for (String candidate : candidates) {
            if (cmd.length() > 0) cmd.append("; ");
            cmd.append("if [ -e '").append(candidate).append("' ]; then echo '")
                    .append(candidate).append("'; fi");
        }
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder(su, "-c", cmd.toString())
                    .redirectErrorStream(true).start();
            long deadline = System.currentTimeMillis() + 3000L;
            boolean exited = false;
            while (System.currentTimeMillis() < deadline) {
                try {
                    process.exitValue();
                    exited = true;
                    break;
                } catch (IllegalThreadStateException stillRunning) {
                    try {
                        Thread.sleep(50L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
            }
            if (!exited) {
                process.destroy();
                return null;
            }
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    line = line.trim();
                    if (!line.isEmpty()) return line;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (process != null) process.destroy();
        }
        return null;
    }

    public static String displayPath(String path, String unavailable) {
        return path != null ? path : unavailable;
    }
}
