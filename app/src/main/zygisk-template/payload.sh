#!/system/bin/sh

# Shared by the installer and post-fs-data. Pending packages live outside the
# module directory and are selected by the installed module's exact APK hash.
DATAPATH="/data/adb/xautodaily"

xa_hash() {
  sha256sum "$1" 2>/dev/null | cut -d ' ' -f1
}

xa_valid_hash() {
  [ "${#1}" -eq 64 ] || return 1
  case "$1" in *[!0-9a-f]*) return 1 ;; esac
}

xa_valid_injector_id() {
  case "$1" in
    XA_INJECTOR_ID_V1=*) xa_valid_hash "${1#XA_INJECTOR_ID_V1=}" ;;
    *) return 1 ;;
  esac
}

xa_injector_id() {
  XA_ID="$(LC_ALL=C grep -aoE 'XA_INJECTOR_ID_V1=[0-9a-f]{64}' "$1" 2>/dev/null)"
  xa_valid_injector_id "$XA_ID" || return 1
  printf '%s' "$XA_ID"
}

xa_publish_payload() {
  xa_valid_hash "$2" && [ "$(xa_hash "$1")" = "$2" ] || return 1
  cp "$1" "$DATAPATH/main.apk.tmp" || return 1
  [ "$(xa_hash "$DATAPATH/main.apk.tmp")" = "$2" ] || return 1
  printf '%s' "$2" > "$DATAPATH/main.apk.sha256.tmp" || return 1
  chmod 0644 "$DATAPATH/main.apk.tmp" "$DATAPATH/main.apk.sha256.tmp" || return 1
  # SCM_RIGHTS checks the Zygote's permission to read the payload FD.
  if [ -e /sys/fs/selinux/enforce ]; then
    chcon u:object_r:system_file:s0 "$DATAPATH/main.apk.tmp" || return 1
  else
    chcon u:object_r:system_file:s0 "$DATAPATH/main.apk.tmp" 2>/dev/null || true
  fi
  mv -f "$DATAPATH/main.apk.tmp" "$DATAPATH/main.apk" || return 1
  mv -f "$DATAPATH/main.apk.sha256.tmp" "$DATAPATH/main.apk.sha256" || return 1
}

xa_can_update_live() {
  xa_valid_injector_id "$1" || return 1
  XA_BOOT_ID="$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)"
  [ -n "$XA_BOOT_ID" ] &&
    [ "$(cat "$DATAPATH/boot-injector" 2>/dev/null)" = "$XA_BOOT_ID $1" ] &&
    [ "$(xa_injector_id "$2/zygisk/arm64-v8a.so")" = "$1" ] &&
    [ ! -e "$2/disable" ] && [ ! -e "$2/remove" ] && [ ! -e "$2/update" ]
}
