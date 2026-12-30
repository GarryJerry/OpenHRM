#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
APP="$ROOT/app"
OUT="$ROOT/Health.apk"
PRIV_OUT="$ROOT/Health-priv.apk"
PRIV_ZIP="$ROOT/Health-priv.zip"
BUILD="$APP/build"
MANIFEST="$APP/AndroidManifest.xml"
SDK_LINE='    <uses-sdk android:minSdkVersion="23" android:targetSdkVersion="30" />'
VERSION_NAME="1.1"
VERSION_CODE="2"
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

# Dev signing key: never shipped in source tarballs. Generated on demand or
# supplied through HEALTH_KEYSTORE / HEALTH_STORE_PASSWORD / HEALTH_KEY_ALIAS /
# HEALTH_KEY_PASSWORD.
KS="${HEALTH_KEYSTORE:-$APP/health.jks}"
STORE_PASS="${HEALTH_STORE_PASSWORD:-android}"
KEY_ALIAS="${HEALTH_KEY_ALIAS:-health}"
KEY_PASS="${HEALTH_KEY_PASSWORD:-android}"

# Privileged platform key/cert are optional and never shipped in tarballs.
# Supply via HEALTH_PLATFORM_KEY / HEALTH_PLATFORM_CERT (or PLATFORM_KEY /
# PLATFORM_CERT); local app/keys/ files are used when present.
PLATFORM_KEY="${HEALTH_PLATFORM_KEY:-${PLATFORM_KEY:-$APP/keys/platform.pk8}}"
PLATFORM_CERT="${HEALTH_PLATFORM_CERT:-${PLATFORM_CERT:-$APP/keys/platform.x509.pem}}"

rm -rf "$BUILD"
rm -f "$PRIV_OUT" "$PRIV_ZIP"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen" "$BUILD/gen-priv"

if [ ! -f "$KS" ]; then
    mkdir -p "$(dirname "$KS")"
    keytool -genkeypair -keystore "$KS" -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 \
        -validity 10000 -storepass "$STORE_PASS" -keypass "$KEY_PASS" \
        -dname "CN=Health" >/dev/null 2>&1
    echo "Generated development signing key: $KS"
fi

# The source manifest is Gradle-compatible (package/uses-sdk/version live in
# build.gradle); inject them into temporary copies for the standalone aapt2 build.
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

# --- Standard user-installed APK (root fallback for LED sysfs) ---
(cd "$BUILD" && \
    zip -q base.apk classes.dex && \
    zipalign -f 4 base.apk aligned.apk && \
    apksigner sign --ks "$KS" --ks-key-alias "$KEY_ALIAS" \
        --ks-pass "pass:$STORE_PASS" --key-pass "pass:$KEY_PASS" \
        --out "$OUT" aligned.apk)

# --- Privileged /system/priv-app variant ---
# Signed with the ROM platform key and sharing android.uid.system so it can
# write the sensor LED sysfs nodes directly (owner system) without root.
if [ -f "$PLATFORM_KEY" ] && [ -f "$PLATFORM_CERT" ]; then
    sed "s|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"com.garry.health\" android:sharedUserId=\"android.uid.system\" $VERSION_ATTR>\n$SDK_LINE|" \
        "$MANIFEST" > "$BUILD/priv-manifest.xml"
    aapt2 link -o "$BUILD/priv-base.apk" -I "$AJ" \
        --manifest "$BUILD/priv-manifest.xml" \
        "$BUILD/res.zip" --java "$BUILD/gen-priv"
    (cd "$BUILD" && \
        zip -q priv-base.apk classes.dex && \
        zipalign -f 4 priv-base.apk priv-aligned.apk && \
        apksigner sign --key "$PLATFORM_KEY" --cert "$PLATFORM_CERT" \
            --out "$PRIV_OUT" priv-aligned.apk)

    # --- Flashable privileged package ---
    # Works as a Magisk module (Magisk app or recovery with Magisk installed) and
    # as a recovery /system install when no Magisk module directory exists.
    MODSTAGE="$BUILD/priv-zip"
    mkdir -p "$MODSTAGE/system/priv-app/Health" \
        "$MODSTAGE/META-INF/com/google/android"
    cp "$PRIV_OUT" "$MODSTAGE/system/priv-app/Health/Health.apk"
    chmod 0644 "$MODSTAGE/system/priv-app/Health/Health.apk"

    cat > "$MODSTAGE/module.prop" <<EOF
id=health
name=Health
version=$VERSION_NAME
versionCode=$VERSION_CODE
author=Health contributors
description=Privileged Health app in /system/priv-app with direct sensor LED sysfs access
EOF
    chmod 0644 "$MODSTAGE/module.prop"

    cat > "$MODSTAGE/META-INF/com/google/android/updater-script" <<'EOF'
#MAGISK
EOF
    chmod 0644 "$MODSTAGE/META-INF/com/google/android/updater-script"

    cat > "$MODSTAGE/META-INF/com/google/android/update-binary" <<'UPDATE_BINARY_EOF'
#!/sbin/sh
umask 022

OUTFD="$2"
ZIPFILE="$3"

ui_print() {
  if [ -n "$OUTFD" ] && [ -e "/proc/self/fd/$OUTFD" ]; then
    printf 'ui_print %s\nui_print\n' "$1" >> "/proc/self/fd/$OUTFD"
  else
    printf '%s\n' "$1"
  fi
}

fail() {
  ui_print "! $1"
  exit 1
}

if [ -z "$ZIPFILE" ] || [ ! -f "$ZIPFILE" ]; then
  fail "ZIP file not found: $ZIPFILE"
fi

# Make /data visible so Magisk's module directory can be detected.
if [ ! -d /data/adb/modules ]; then
  mount /data 2>/dev/null || true
fi

install_as_magisk_module() {
  ui_print "- Magisk detected (/data/adb/modules exists)"
  ui_print "- Installing Health as a Magisk module"

  if [ -f /data/adb/magisk/util_functions.sh ]; then
    . /data/adb/magisk/util_functions.sh
    if command -v install_module >/dev/null 2>&1; then
      install_module
      return $?
    fi
  fi

  ui_print "- Magisk util_functions unavailable; extracting module directly"
  MODDIR=/data/adb/modules/health
  rm -rf "$MODDIR"
  mkdir -p "$MODDIR" || return 1
  unzip -o "$ZIPFILE" module.prop "system/*" -d "$MODDIR" >/dev/null || return 1
  rm -f "$MODDIR/disable" "$MODDIR/remove" 2>/dev/null || true
  chown -R 0:0 "$MODDIR" 2>/dev/null || true
  chmod 0755 "$MODDIR" \
    "$MODDIR/system" \
    "$MODDIR/system/priv-app" \
    "$MODDIR/system/priv-app/Health" 2>/dev/null || true
  chmod 0644 "$MODDIR/module.prop" \
    "$MODDIR/system/priv-app/Health/Health.apk" 2>/dev/null || true
  return 0
}

install_as_system_app() {
  ui_print "- Magisk not detected (/data/adb/modules absent)"
  ui_print "- Installing Health to /system/priv-app"

  mount /system 2>/dev/null || true
  mount -o rw,remount /system 2>/dev/null || \
    mount -o remount,rw /system 2>/dev/null || true

  SYS=/system
  if [ ! -d "$SYS/priv-app" ] && [ -d /system_root/system ]; then
    SYS=/system_root/system
    mount -o rw,remount "$SYS" 2>/dev/null || \
      mount -o remount,rw "$SYS" 2>/dev/null || true
  fi
  if [ ! -d "$SYS/priv-app" ]; then
    fail "Could not find mounted /system/priv-app"
  fi

  TMPDIR=/tmp/health_install
  rm -rf "$TMPDIR"
  mkdir -p "$TMPDIR" || fail "Could not create temporary directory"
  unzip -o "$ZIPFILE" "system/priv-app/Health/Health.apk" -d "$TMPDIR" >/dev/null || {
    rm -rf "$TMPDIR"
    fail "Could not extract Health.apk"
  }
  SRC="$TMPDIR/system/priv-app/Health/Health.apk"
  if [ ! -f "$SRC" ]; then
    rm -rf "$TMPDIR"
    fail "Health.apk missing from ZIP"
  fi

  DEST="$SYS/priv-app/Health"
  mkdir -p "$DEST" || {
    rm -rf "$TMPDIR"
    fail "Could not create $DEST"
  }
  cp -f "$SRC" "$DEST/Health.apk" || {
    rm -rf "$TMPDIR"
    fail "Could not copy Health.apk to $DEST"
  }
  chmod 0755 "$DEST" 2>/dev/null || true
  chmod 0644 "$DEST/Health.apk" 2>/dev/null || true
  chown 0:0 "$DEST" "$DEST/Health.apk" 2>/dev/null || true
  if command -v chcon >/dev/null 2>&1; then
    chcon -R u:object_r:system_file:s0 "$DEST" 2>/dev/null || true
  fi

  rm -rf "$TMPDIR"
  sync 2>/dev/null || true
  ui_print "- Installed $DEST/Health.apk"
  return 0
}

if [ -d /data/adb/modules ]; then
  install_as_magisk_module || fail "Magisk module installation failed"
else
  install_as_system_app || fail "System installation failed"
fi

ui_print "- Done. Reboot to apply."
exit 0
UPDATE_BINARY_EOF
    chmod 0755 "$MODSTAGE/META-INF/com/google/android/update-binary"

    (cd "$MODSTAGE" && zip -q -r "$PRIV_ZIP" module.prop system META-INF)
    echo "Created flashable privileged ZIP: $PRIV_ZIP"
else
    echo "Platform key/cert not found; skipping Health-priv.apk and Health-priv.zip."
    echo "Set HEALTH_PLATFORM_KEY and HEALTH_PLATFORM_CERT to build them."
fi

for f in "$OUT" "$PRIV_OUT" "$PRIV_ZIP"; do
    if [ -f "$f" ]; then
        ls -l "$f"
    fi
done
