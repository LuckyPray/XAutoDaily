#!/system/bin/sh

MODDIR=${0%/*}
. "$MODDIR/payload.sh"
[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0

umask 077
mkdir -p "$DATAPATH" || exit 1
exec > "$DATAPATH/activation.log" 2>&1
fail() { echo "XA_ACTIVATION_ERROR: $1"; exit 1; }
echo "XAutoDaily payload activation: $(date '+%F %T')"

APK_HASH="$(cat "$MODDIR/payload.sha256" 2>/dev/null)"
SO_HASH="$(xa_hash "$MODDIR/zygisk/arm64-v8a.so")"
INJECTOR_ID="$(xa_injector_id "$MODDIR/zygisk/arm64-v8a.so")"
echo "expected_payload=$APK_HASH"
echo "current_payload=$(xa_hash "$DATAPATH/main.apk")"
echo "injector=$INJECTOR_ID"
xa_valid_hash "$APK_HASH" && xa_valid_hash "$SO_HASH" || fail 'invalid package/library hash'
[ "$SO_HASH" = "$(cat "$MODDIR/injector.sha256")" ] || fail 'installed library differs from selected package'
xa_valid_injector_id "$INJECTOR_ID" || fail 'missing or duplicate injector identity'

PENDING_APK="$DATAPATH/pending/$APK_HASH.apk"

if [ -f "$PENDING_APK" ]; then
  xa_publish_payload "$PENDING_APK" "$APK_HASH" || fail 'payload copy/hash/SELinux publication failed'
  rm -f "$PENDING_APK"
else
  [ "$(xa_hash "$DATAPATH/main.apk")" = "$APK_HASH" ] || fail 'pending package missing and active payload hash differs'
fi

XA_BOOT_ID="$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)"
[ -n "$XA_BOOT_ID" ] || fail 'boot ID unavailable'
printf '%s %s' "$XA_BOOT_ID" "$INJECTOR_ID" > "$DATAPATH/boot-injector.tmp" || fail 'cannot write boot identity'
chmod 0600 "$DATAPATH/boot-injector.tmp" || fail 'cannot protect boot identity'
mv -f "$DATAPATH/boot-injector.tmp" "$DATAPATH/boot-injector" || fail 'cannot publish boot identity'
echo 'XA_ACTIVATION_OK'
