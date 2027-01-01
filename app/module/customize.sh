SKIPUNZIP=1

ui_print "- Installing Health system app"
mkdir -p "$MODPATH/system/priv-app/Health"
mkdir -p "$MODPATH/system/vendor/etc/permissions"
mkdir -p "$MODPATH/system/app/HealthPermission"

unzip -o "$ZIPFILE" module.prop post-fs-data.sh sysfs_sensors.rules \
    "system/vendor/etc/permissions/com.samsung.permission.SSENSOR.xml" \
    "system/app/HealthPermission/HealthPermission.apk" \
    -d "$MODPATH" >&2

# The outer zip is the APK itself; install it as the system app package.
cp -f "$ZIPFILE" "$MODPATH/system/priv-app/Health/Health.apk"

# Only add the SSENSOR permission XML when the ROM does not already provide
# its own definition.
SSENSOR_XML="$MODPATH/system/vendor/etc/permissions/com.samsung.permission.SSENSOR.xml"
# While a Magisk module is mounted, its files appear under /system as bind
# mounts from /data/adb/modules*. Ignore those when checking for a ROM-provided
# XML file, otherwise updating an installed Health module would mistake its own
# older copy for the ROM's definition.
is_module_overlay_file() {
    target=$(readlink -f "$1" 2>/dev/null || printf '%s' "$1")
    while read -r _mid _pid _dev root mount_point _rest; do
        if [ "$mount_point" = "$target" ]; then
            case "$root" in
                */modules/*|*/modules_update/*) return 0 ;;
            esac
            return 1
        fi
    done < /proc/self/mountinfo
    return 1
}
system_has_ssensor_xml() {
    for path in \
        /system/vendor/etc/permissions/com.samsung.permission.SSENSOR.xml \
        /vendor/etc/permissions/com.samsung.permission.SSENSOR.xml \
        /system/etc/permissions/com.samsung.permission.SSENSOR.xml \
        /system/product/etc/permissions/com.samsung.permission.SSENSOR.xml \
        /product/etc/permissions/com.samsung.permission.SSENSOR.xml; do
        [ -f "$path" ] || continue
        is_module_overlay_file "$path" && continue
        return 0
    done
    return 1
}
if system_has_ssensor_xml; then
    rm -f "$SSENSOR_XML"
    rmdir "$MODPATH/system/vendor/etc/permissions" \
        "$MODPATH/system/vendor/etc" "$MODPATH/system/vendor" 2>/dev/null || true
    ui_print "- Keeping existing SSENSOR permission definition"
else
    ui_print "- Adding missing SSENSOR permission definition"
fi

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/system/priv-app/Health/Health.apk" 0 0 0644
set_perm "$MODPATH/system/app/HealthPermission/HealthPermission.apk" 0 0 0644
set_perm "$MODPATH/module.prop" 0 0 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
set_perm "$MODPATH/sysfs_sensors.rules" 0 0 0644

ui_print "- Installed Health.apk to /system/priv-app/Health"
