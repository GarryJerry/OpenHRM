# OpenHRM

Heart-rate and SpO2 app. It reads a raw optical PPG sensor directly
through Android's `SensorManager`.

> This is a wellness estimator, not a medical device.

## Layout

```
app/
  AndroidManifest.xml
  res/values/themes.xml          System-derived DeviceDefault.Settings theme
  res/values/strings.xml         All user-visible UI strings
  res/mipmap/ic_launcher.xml     legacy launcher icon (API < 26)
  res/mipmap-anydpi-v26/ic_launcher.xml  adaptive launcher icon
  res/drawable/ic_launcher_foreground.xml  adaptive icon foreground
  res/values/colors.xml          adaptive icon background color
  res/drawable/ic_settings.xml   monochrome Material gear (24dp)
  res/drawable/ic_arrow_back.xml
  src/com/garry/health/
    MainActivity.java     sensor lifecycle, LED setup, UI state machine, logging
    SettingsActivity.java Material settings screen
    HealthView.java       responsive canvas UI, theme colors, smoothed bars
    HealthRanges.java     MedlinePlus/FDA reference ranges and assessment
    ThemeHelper.java      preferences, theme selection, system bar colors
    SensorConfig.java     raw sensor + LED sysfs discovery and overrides
    AppLogs.java          opt-in logging, retention/clear and zip export helpers
    PpgAnalyzer.java      pure-Java HR/SpO2 estimator
build_app.sh              builds Health.apk and optional privileged APK + flashable ZIP
build.gradle              root Gradle build file
settings.gradle           Gradle project settings
gradle.properties         Gradle/AGP properties
gradlew, gradle/wrapper/  Gradle wrapper (9.9.4)
LICENSE                   GNU GPL v3
```

## License

The app source in this repository is licensed under the GNU General Public
License, version 3 only (GPL-3.0-only). See `LICENSE` for the full text.

## Build

### Gradle

Requirements: JDK 17+ (tested with JDK 27), Android SDK Platform 30, and
Android SDK Build-Tools 37.0.0. Point Gradle at your SDK with `ANDROID_HOME`
or a `local.properties` file containing `sdk.dir=/path/to/android-sdk`.

```bash
./gradlew :app:assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

The Gradle build signs the release APK with a local signing key when one is
present (`app/health.jks`, or `HEALTH_KEYSTORE=/path/to/key.jks`; passwords and
alias can be supplied with `HEALTH_STORE_PASSWORD`, `HEALTH_KEY_ALIAS`,
`HEALTH_KEY_PASSWORD`). If no local key exists, the release APK is left
unsigned. The Gradle build does not build the privileged variant; use
`build_app.sh` for that.

### Standalone script (user + optional privileged APK)

Requires Android SDK build-tools (`aapt2`, `d8`, `zipalign`, `apksigner`) on
`PATH` and an Android 11 (API 30) `android.jar` (tested with build-tools 37).
Set `ANDROID_JAR=/path/to/android.jar` (or `ANDROID_HOME` /
`ANDROID_SDK_ROOT` pointing at an SDK with `platforms/android-30/android.jar`).

```bash
./build_app.sh
```

The script produces:

- **`Health.apk`** - normal user-installed app. If `app/health.jks` (or
  `HEALTH_KEYSTORE`) is missing, the script generates a local development key
  on demand (default password `android`, alias `health`). The generated key is
  for local testing only and is never included in a release tarball.
- **`Health-priv.apk`** (optional) - same code signed with a ROM platform key
  and declaring `android:sharedUserId="android.uid.system"`. Supply the key
  and certificate with `HEALTH_PLATFORM_KEY` / `HEALTH_PLATFORM_CERT` (or
  `PLATFORM_KEY` / `PLATFORM_CERT`), or place them at
  `app/keys/platform.pk8` and `app/keys/platform.x509.pem`. If they are not
  available, the script skips the privileged APK and ZIP. Use the platform key
  that matches your ROM; the app does not ship one.
- **`Health-priv.zip`** (optional, automatic) - flashable package containing
  `Health-priv.apk` at `system/priv-app/Health/Health.apk`, a Magisk module
  descriptor, and a dual-mode recovery installer. It is generated
  automatically whenever the privileged APK is built.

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

## Usage

1. Launch **Health**. The idle screen shows `--` for both readings. Age is
   optional and starts unset (`--`), so assessment range bars are hidden until
   an age is entered.
2. Tap **Start**. The graph area shows a pulsing prompt:
   "Rest fingertip lightly on the rear heart-rate sensor / Cover the sensor and
   hold still".
3. Place a fingertip lightly over the sensor window and hold still. A finger is
   detected when reflected IR DC rises above 45,000 counts and the IR channel
   shows pulsatile modulation.
4. If the finger is lifted, the RED LED turns off, the countdown pauses and the
   prompt returns. Tap **Stop** to cancel at any time (both LEDs turn off).
5. After the configured duration (default 30 s) the measurement completes:
   heart rate and SpO2 are shown together (median of recent valid estimates)
   and the waveform is displayed. If an age is set, both assessment bars update.
6. Tap **Age** on the main screen to set an age or clear it (blank field or
   **Clear**), or tap the gear to open Settings.

## Settings screen

- **Theme** - Follow system (default), Dark, or Light.
- **User age** - Optional integer years (0-120). Leave blank (or clear the
  value) to hide range bars.
- **Measurement duration** - Slider from 10 to 120 seconds, default 30 seconds.
- **Detailed waveform** - Off by default. Off shows a simplified single pulse
  trace; On shows both IR and RED traces with a legend.
- **Logging & privacy** - Off by default. "Save session logs" opts in to writing
  `session.log` and `raw_session.csv`; Buttons let you export the
  diagnostics and any saved logs as a zip via Android's document picker, or
  delete saved logs. Turning logging off stops new logs but keeps existing files
  until deleted.
- **Sensor override** - Advanced fields for raw sensor type, RED LED path and
  IR LED path. Leave blank for automatic detection; overrides apply when you
  return to the main screen.
- **Diagnostics data** - Sensor type/name, sampling, resolved LED paths, LED
  setup/access/currents, raw IR/RED/temperature, event count, finger/stable/SNR,
  AC/DC/modulation, HR/SpO2 values, theme/mode, age state, reference range,
  duration, waveform, logging state, saved log sizes and sensor overrides.
- **Normal resting ranges** - Current age band summary (or "Age not set —
  range bars are hidden") and the full reference table.

## Assessment ranges

The assessment bars are wellness interpretations, not diagnoses. Bar markers
glide to new positions with a short ease instead of jumping, and the waveform is
recomputed ~20 times per second with smoothed amplitude normalization. When no
age is set, both range bars are hidden. The ranges use the resting pulse and
SpO2 table sourced from MedlinePlus (https://medlineplus.gov/) and the U.S. FDA
(https://www.fda.gov/):

| Age range | Normal resting SpO2 | Resting pulse (bpm) |
| --- | --- | --- |
| Newborn (0-3 months) | 95-100% | 100-160 |
| Infant (4-12 months) | 95-100% | 80-140 |
| Toddler (1-2 years) | 95-100% | 80-130 |
| Preschool (3-5 years) | 95-100% | 80-120 |
| School age (6-10 years) | 95-100% | 70-110 |
| Adolescent (11-14 years) | 95-100% | 60-105 |
| Teen and adult (15-64 years) | 95-100% | 60-100 |
| Older adult (65+) | 95-100% | 60-100 |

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

## Samsung / LineageOS compatibility research

These notes are based on inspecting public device trees/manifests and the
proprietary sensor HAL binaries referenced by them plus testing on the Note 4 (treltexx). They are estimates, not guarantees;
device variants and ROM builds can differ.

| Platform / devices | Raw sensor findings | LED control findings | Status in Health v1.1 |
| --- | --- | --- | --- |
| Exynos 5433 - Galaxy Note 4 | `com.samsung.sensor.bio`, type `65561` (`MAX86902`) | `/sys/class/sensors/hrm_sensor/led_current1` = RED, `led_current2` = IR; current 128; direct sysfs or `su` | **Verified working** on the test device |
| APQ8084 - Galaxy Note 4 (`apq8084`) | `sensors.vendor.apq8084.so` exposes `com.samsung.sensor.bio`, `com.samsung.sensor.bio_hrm`, `android.sensor.heart_rate`; `HrmSensor` | HAL binary shows `hrm_sensor/hrm_flush` and SensorHub enable nodes but **no `led_current*` strings**; LED sysfs path unverified and likely variant/driver-specific | Raw sensor auto-discovery should find the string-typed bio sensor if exposed; LED writes require device testing / manual override; **unverified** |
| Exynos 7420 - Galaxy S6 / Note 5 (`universal7420`) | `sensors.universal7420.so` has `HrmSpO2Sensor` using type `65561` and `HrmLedSensor` types starting at `65571`; string type `com.samsung.sensor.bio` | Sysfs strings include `hrm_sensor/led_current` and `hrm_sensor/led_current1` (HAL selects the node per board); `part_type`, `alc_enable`, `hrm_flush`; no `led_current2` string found | Sensor discovery should work; RED candidate fallback covers `led_current1`/`led_current`, but IR LED path mapping is uncertain - **needs device testing** |
| Exynos 8890 - Galaxy S7 / Note 7 (`universal8890`) and Exynos 8895 - Galaxy S8 / Note 8 (`universal8895`) | `sensors.bio.so` exposes `com.samsung.sensor.bio`, `bio_alc`, `hrm_led_ir`, `hrm_led_red`; `HrmSensor_common` uses type `65561` | LED/HRM control uses `/dev/max_hrm`; `hrm_sensor` sysfs only shows `name`, `threshold`, `osc_trim`, `eol_test`, `hrm_flush` (no `led_current*` nodes) | Raw sensor discovery likely works, but current sysfs LED control is **not compatible**; a `/dev/max_hrm` backend would be needed - research only |
| Exynos 9810 - Galaxy S9 / Note 9 (`universal9810`) | Device tree/HAL config lists `sensors.sensorhub.so`, `sensors.grip.so`, `sensors.bio.so`; the proprietary `sensors.sensorhub.so` binary could not be reliably fetched/analyzed during research | Unknown from available research; likely SensorHub-based and possibly different from sysfs LED nodes | **Unverified**; inspect Settings > Diagnostics and use Sensor override if the raw sensor is exposed, otherwise needs device testing |

For any device where the automatic result is wrong, **Settings > Diagnostics**
shows the resolved raw sensor type/name and LED paths, and **Settings > Sensor
override** lets you set explicit values without rebuilding. The app never
crashes if a sysfs node is missing; it reports LED setup failure and unavailable
LED currents.

## Logs and privacy

Logging is **off by default**. Nothing is written (and event lines are not sent
to logcat) until "Save session logs" is enabled in Settings > Logging & privacy.
When enabled, each measurement writes two files in the app's private data
directory:

- `files/session.log` - state transitions, LED setup result, and a 2 Hz line
  with filter outputs (DC/AC/modulation, R, correlation, SNR, HR, SpO2).
- `files/raw_session.csv` - every raw sample (`ts_ns,ir,red,temp`, ~100 Hz).

These files can reveal sensitive health information. They are never uploaded;
the Settings button "Export diagnostics & logs" opens Android's document picker
and writes a zip containing `diagnostics.txt` plus whichever log files exist.
"Delete saved logs" removes both files. On first launch of this version with
logging disabled, any logs left from older always-logging builds are deleted.
