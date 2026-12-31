### Sensor and LED discovery

`SensorConfig` discovers the raw optical PPG sensor and LED control nodes at
startup instead of assuming only one device:

- Raw sensor string types tried first:
  `com.samsung.sensor.bio`, then `com.samsung.sensor.bio_hrm`; fallback numeric
  type `65561`. Derived heart-rate/LED/ALC sensors are not selected.
- LED paths tried in order:
  - RED: `/sys/class/sensors/hrm_sensor/led_current1`,
    `/sys/class/sensors/hrm_sensor/led_current`,
    `/sys/class/sensors/hrm_sensor/led_current_red`
  - IR: `/sys/class/sensors/hrm_sensor/led_current2`,
    `/sys/class/sensors/hrm_sensor/led_current_ir`
- On the verified Galaxy Note 4 (treltexx, LineageOS 18.1), the resolved
  mapping is raw type `65561` / `MAX86902`, with:

```
/sys/class/sensors/hrm_sensor/led_current1   # RED LED -> values[1] (0 or 128)
/sys/class/sensors/hrm_sensor/led_current2   # IR LED  -> values[0] (128 while active)
```

These are `system:radio` `0664` files. On Start the app enables only the IR LED
(`led_current2=128`, `led_current1=0`) so it can detect a finger. The RED LED is
turned on (`led_current1=128`) only after a finger is detected, and turned off
again when the finger is lifted or the measurement stops; both LEDs are zeroed
when a session stops or completes.

The LED writes go through a single background queue. Each write:

1. Tries to write the detected sysfs files directly (`direct sysfs`). This
   succeeds in the privileged `/system/priv-app` install with no root
   requirement.
2. If direct write fails (user-installed APK), falls back to root:

```sh
su -c 'echo 128 > /sys/class/sensors/hrm_sensor/led_current2; echo 0 > /sys/class/sensors/hrm_sensor/led_current1'
```

If the resolved diagnostic paths are wrong for a device, open **Settings >
Sensor override** and enter an explicit raw sensor type, RED LED path, and/or IR
LED path. Overrides apply when you return to the main screen; diagnostics show
the resolved type/name, LED paths, current override values, setup result and
LED access (`direct sysfs`, `root (su)`, or `failed`). Without usable LED nodes
the sensor cannot reliably detect a finger.

On some ROMs (the Snapdragon Note 4 / `trlte` is one) the raw bio sensor
advertises `com.samsung.permission.SSENSOR`, but the ROM does not define that
permission, and SELinux blocks untrusted apps from probing
`/sys/class/sensors`. In that case `MainActivity` falls back to a root helper
process (`RootSensorBridge`, launched through `su` + `app_process`) that enables
the sensor as uid 0 and streams raw samples back to the app, while LED paths are
resolved through `su`. If direct sensor registration works (e.g. Exynos Note 4 or
the privileged install), no helper process is used.

## Sensor and estimator notes

- Raw optical sensor is auto-detected (verified: type `65561`, `MAX86902`,
  string type `com.samsung.sensor.bio`), ~100 Hz. Channels: `values[0]` = IR,
  `values[1]` = RED, `values[2]` = temperature (~332-400). Only this raw
  sensor is registered; derived HRM/LED sensors are excluded.
- With LED current 128 on the tested Note 4, the bare-sensor baseline is IR DC
  ~29,270 / RED DC ~26,270 with ~1 count RMS noise. A finger raises this to IR
  DC ~94,000 / RED DC ~108,000 with IR AC RMS ~45-55 counts. Clean live data
  showed IR/RED pulse correlation of 0.97-0.99 and HR SNR of 20-140.
- `PpgAnalyzer` keeps a ring buffer, tracks separate clean segments for IR and
  RED (a finger contact/removal resets both; turning the RED LED on restarts only
  the RED segment), resamples to 50 Hz over an 8 s window, applies a
  0.6-4.0 Hz RBJ band-pass, finds HR via a harmonic-weighted DFT peak (harmonic
  contributions capped at the fundamental power to avoid subharmonic errors;
  parabolic interpolation; SNR >= 10; 40-190 bpm range), and computes SpO2 from
  the red/IR normalized-AC ratio over a common clean window gated by red AC
  level and IR/RED waveform correlation (>= 0.45). Finger detection is IR-only,
  so the RED LED can stay off until a finger is present. HR and SpO2 are
  median-smoothed.
- SpO2 uses the empirical curve `110 - 25 * (R + 0.12)` clamped to 70-100 %.
  The +0.12 R offset is a sensor-specific uncalibrated adjustment: at LED
  current 128 the clean resting red/IR ratio sits around 0.31-0.34, which the
  offset maps to ~99 %. There is no independent reference oximeter, so treat
  SpO2 as an uncalibrated wellness estimate.
