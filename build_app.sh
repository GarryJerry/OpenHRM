#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
APP="$ROOT/app"
MODULE="$APP/module"
OUT="$ROOT/Health.apk"
BUILD="$APP/build"
MANIFEST="$APP/AndroidManifest.xml"
SDK_LINE='    <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="30" />'
VERSION_NAME="1.2"
VERSION_CODE="3"
VERSION_ATTR="android:versionCode=\"$VERSION_CODE\" android:versionName=\"$VERSION_NAME\""

# Resolve android.jar: explicit ANDROID_JAR, then ANDROID_HOME/ANDROID_SDK_ROOT,
# then the local development SDK path used on the original test machine.
if [ -n "${ANDROID_JAR:-}" ]; then
    AJ="$ANDROID_JAR"
elif [ -n "${ANDROID_HOME:-}" ] && [ -f "$ANDROID_HOME/platforms/android-30/android.jar" ]; then
    AJ="$ANDROID_HOME/platforms/android-30/android.jar"
elif [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -f "$ANDROID_SDK_ROOT/platforms/android-30/android.jar" ]; then
    AJ="$ANDROID_SDK_ROOT/platforms/android-30/android.jar"
elif [ -f "$HOME/sdk/android-11/android.jar" ]; then
    AJ="$HOME/sdk/android-11/android.jar"
else
    echo "Set ANDROID_JAR=/path/to/android-30/android.jar (or ANDROID_HOME)." >&2
    exit 1
fi

# Dev signing key. Generated on demand or supplied through
# HEALTH_KEYSTORE / HEALTH_STORE_PASSWORD / HEALTH_KEY_ALIAS /
# HEALTH_KEY_PASSWORD.
KS="${HEALTH_KEYSTORE:-$APP/health.jks}"
STORE_PASS="${HEALTH_STORE_PASSWORD:-android}"
KEY_ALIAS="${HEALTH_KEY_ALIAS:-health}"
KEY_PASS="${HEALTH_KEY_PASSWORD:-android}"

rm -rf "$BUILD"
rm -f "$OUT" "$ROOT/Health-priv.apk" "$ROOT/Health-priv.zip"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen"

if [ ! -f "$KS" ]; then
    mkdir -p "$(dirname "$KS")"
    keytool -genkeypair -keystore "$KS" -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 \
        -validity 10000 -storepass "$STORE_PASS" -keypass "$KEY_PASS" \
        -dname "CN=Health" >/dev/null 2>&1
    echo "Generated development signing key: $KS"
fi

# The source manifest is Gradle-compatible (package/uses-sdk/version live in
# build.gradle); inject them into a temporary copy for the standalone aapt2 build.
sed "s|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"com.garry.health\" $VERSION_ATTR>\n$SDK_LINE|" \
    "$MANIFEST" > "$BUILD/manifest.xml"

aapt2 compile --dir "$APP/res" -o "$BUILD/res.zip"
aapt2 link -o "$BUILD/base.apk" -I "$AJ" \
    --manifest "$BUILD/manifest.xml" \
    "$BUILD/res.zip" --java "$BUILD/gen"

javac -source 8 -target 8 -bootclasspath "$AJ" -d "$BUILD/classes" \
    $(find "$APP/src" "$BUILD/gen" -name '*.java')

d8 --lib "$AJ" --output "$BUILD/dex" $(find "$BUILD/classes" -name '*.class')
cp "$BUILD/dex/classes.dex" "$BUILD/classes.dex"

# Tiny module-only helper system app declaring com.samsung.permission.SSENSOR
# as a normal permission. It is embedded in the module payload so the plain
# data-app install keeps using the root sensor bridge on ROMs lacking it.
aapt2 link -o "$BUILD/HealthPermission-unsigned.apk" -I "$AJ" \
    --manifest "$APP/permission/AndroidManifest.xml"
zipalign -f 4 "$BUILD/HealthPermission-unsigned.apk" "$BUILD/HealthPermission-aligned.apk"
apksigner sign --ks "$KS" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$STORE_PASS" --key-pass "pass:$KEY_PASS" \
    --out "$BUILD/HealthPermission.apk" "$BUILD/HealthPermission-aligned.apk"

# Single hybrid artifact: a valid APK that is also a Magisk/recovery zip.
# Flashing it (renamed to .zip) installs the same APK to /system/priv-app;
# installing the .apk normally keeps it a regular app that uses root.
rm -rf "$BUILD/module"
mkdir -p "$BUILD/module/system/app/HealthPermission"
cp -a "$MODULE/." "$BUILD/module/"
cp "$BUILD/HealthPermission.apk" \
    "$BUILD/module/system/app/HealthPermission/HealthPermission.apk"
chmod 0755 "$BUILD/module/META-INF/com/google/android/update-binary"
(cd "$BUILD" && zip -q base.apk classes.dex)
(cd "$BUILD/module" && zip -q -r "$BUILD/base.apk" \
    module.prop customize.sh post-fs-data.sh sysfs_sensors.rules META-INF system)

zipalign -f 4 "$BUILD/base.apk" "$BUILD/aligned.apk"
apksigner sign --ks "$KS" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$STORE_PASS" --key-pass "pass:$KEY_PASS" \
    --out "$OUT" "$BUILD/aligned.apk"
