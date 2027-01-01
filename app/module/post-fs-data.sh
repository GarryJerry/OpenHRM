#!/system/bin/sh
# Apply the sysfs sensor policy at boot. Using a module script instead of
# Magisk's preinit sepolicy.rule path avoids the "Unable to find preinit dir"
# installation warning and ensures the rules are loaded on every boot.
MODDIR="${0%/*}"
[ "$MODDIR" = "$0" ] && MODDIR=/data/adb/modules/health

RULES="$MODDIR/sysfs_sensors.rules"
[ -f "$RULES" ] || exit 0

POLICY=
if command -v magiskpolicy >/dev/null 2>&1; then
    POLICY=magiskpolicy
else
    for candidate in \
        /debug_ramdisk/magiskpolicy \
        /sbin/magiskpolicy \
        /data/adb/magisk/magiskpolicy; do
        if [ -x "$candidate" ]; then
            POLICY="$candidate"
            break
        fi
    done
fi
[ -n "$POLICY" ] || exit 0

"$POLICY" --live --apply "$RULES" >/dev/null 2>&1 || true
exit 0
