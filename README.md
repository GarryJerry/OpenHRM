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
    RootCheck.java        root/privileged-install detection
    RootSensorBridge.java root app_process fallback for blocked raw sensors
    AppLogs.java          opt-in logging, retention/clear and zip export helpers
    PpgAnalyzer.java      pure-Java HR/SpO2 estimator
  permission/AndroidManifest.xml  module-only helper app declaring SSENSOR normal
  module/                 Magisk/recovery payload embedded in Health.apk
    module.prop
    customize.sh
    post-fs-data.sh
    sysfs_sensors.rules
    META-INF/com/google/android/update-binary
    system/vendor/etc/permissions/com.samsung.permission.SSENSOR.xml
build_app.sh              builds the single hybrid Health.apk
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
unsigned. The Gradle build produces a plain APK; use `build_app.sh` to produce
the hybrid APK that also works as a Magisk module / recovery zip.

### Standalone script (single hybrid APK)

Requires Android SDK build-tools (`aapt2`, `d8`, `zipalign`, `apksigner`) on
`PATH` and an Android 11 (API 30) `android.jar` (tested with build-tools 37).
Set `ANDROID_JAR=/path/to/android.jar` (or `ANDROID_HOME` /
`ANDROID_SDK_ROOT` pointing at an SDK with `platforms/android-30/android.jar`).

```bash
./build_app.sh
```

The script produces:

- **`Health.apk`** - a single artifact that is both a normal signed APK and a
  Magisk/recovery module zip. If `app/health.jks` (or `HEALTH_KEYSTORE`) is
  missing, the script generates a local development key on demand (default
  password `android`, alias `health`). The generated key is for local testing
  only and is never included in a release tarball.

Install modes for the same file:

- **Normal APK install** (`adb install Health.apk` / package installer) - runs
  as a regular data app and uses `su` for the raw sensor fallback and LED sysfs
  writes.
- **Magisk** (rename `Health.apk` to `Health.zip`, install through the Magisk
  app or `magisk --install-module`) - installs a module that places the same
  APK at `/system/priv-app/Health/Health.apk`, installs a tiny helper system
  app (`/system/app/HealthPermission/HealthPermission.apk`) that declares the
  missing `com.samsung.permission.SSENSOR` as a normal permission, adds the
  SSENSOR permission XML that grants the `radio` group (for the sensor sysfs
  nodes) only if the ROM does not already provide that XML, and applies the
  `sysfs_sensors.rules` policy from `post-fs-data.sh` so the privileged app can
  access the LED sysfs nodes directly without root. Keeping the permission
  declaration in
  the module-only helper preserves the normal data-app root sensor fallback.
- **Recovery** (rename `Health.apk` to `Health.zip` and flash in TWRP-like
  recovery) - always installs directly to `/system` regardless of whether
  Magisk or KernelSU is present: writes the APK to `/system/priv-app/Health`,
  the helper app to `/system/app/HealthPermission`, and adds the missing
  SSENSOR permission XML to `/system/etc/permissions`. Both `/system` and
  system-as-root `/system_root/system` mount layouts are supported.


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


## Samsung / LineageOS compatibility research

These notes are based on inspecting public device trees/manifests and the
proprietary sensor HAL binaries referenced by them plus testing on the Note 4 (treltexx). They are estimates, not guarantees;
device variants and ROM builds can differ.

| Platform / devices | Raw sensor findings | LED control findings | Status |
| --- | --- | --- | --- |
| Exynos 5433 - Galaxy Note 4 | `com.samsung.sensor.bio`, type `65561` (`MAX86902`) | `/sys/class/sensors/hrm_sensor/led_current1` = RED, `led_current2` = IR; current 128; direct sysfs or `su` | Working |
| APQ8084 - Galaxy Note 4 | `sensors.vendor.apq8084.so` exposes `com.samsung.sensor.bio` / `MAX86902` (type `65561`) with `com.samsung.permission.SSENSOR` | `/sys/class/sensors/hrm_sensor/led_current1/2`; ROM lacks the `SSENSOR` permission definition and blocks sysfs probing. A normal install uses the root sensor-bridge + root LED fallback; the Magisk module installs the permission XML, priv-app APK and sysfs sepolicy so it runs without root | Working |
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
