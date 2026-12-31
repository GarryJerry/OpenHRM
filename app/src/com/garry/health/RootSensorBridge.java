// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Looper;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

/**
 * Standalone sensor reader launched as root through app_process.
 *
 * Some Samsung ROMs (notably the Snapdragon Note 4) expose the raw bio sensor
 * with com.samsung.permission.SSENSOR but omit the permission definition, so
 * the app UID cannot enable it even after the runtime BODY_SENSORS grant. A
 * root process passes SensorService's permission check and streams raw events
 * over stdout to the app.
 */
public final class RootSensorBridge implements SensorEventListener {
    private static final int DEFAULT_SENSOR_TYPE = SensorConfig.FALLBACK_RAW_SENSOR_TYPE;

    private RootSensorBridge() {
    }

    public static void main(String[] args) {
        int type = DEFAULT_SENSOR_TYPE;
        if (args.length >= 1) {
            try {
                type = Integer.parseInt(args[0]);
            } catch (NumberFormatException ignored) {
            }
        }
        try {
            Looper.prepareMainLooper();
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method systemMain = activityThread.getMethod("systemMain");
            Object thread = systemMain.invoke(null);
            Method getSystemContext = activityThread.getMethod("getSystemContext");
            Context context = (Context) getSystemContext.invoke(thread);
            SensorManager sm = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
            if (sm == null) {
                emit("ERROR no_sensor_manager");
                return;
            }
            Sensor sensor = sm.getDefaultSensor(type);
            if (sensor == null) {
                List<Sensor> list = sm.getSensorList(Sensor.TYPE_ALL);
                if (list != null) {
                    for (Sensor s : list) {
                        if (s.getType() == type) {
                            sensor = s;
                            break;
                        }
                    }
                }
            }
            if (sensor == null) {
                emit("ERROR sensor_not_found " + type);
                return;
            }
            RootSensorBridge bridge = new RootSensorBridge();
            if (!sm.registerListener(bridge, sensor, 10000)) {
                emit("ERROR register_failed");
                return;
            }
            emit("READY");
            Thread stdinWatch = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        while (System.in.read() != -1) {
                        }
                    } catch (Exception ignored) {
                    }
                    System.exit(0);
                }
            }, "stdin-watch");
            stdinWatch.setDaemon(true);
            stdinWatch.start();
            Looper.loop();
        } catch (Throwable t) {
            emit("ERROR " + t);
        }
    }

    private static void emit(String line) {
        System.out.println(line);
        System.out.flush();
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        float v0 = event.values.length > 0 ? event.values[0] : 0f;
        float v1 = event.values.length > 1 ? event.values[1] : 0f;
        float v2 = event.values.length > 2 ? event.values[2] : 0f;
        emit(String.format(Locale.US, "EVENT %d %.4f %.4f %.4f",
                event.timestamp, v0, v1, v2));
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
