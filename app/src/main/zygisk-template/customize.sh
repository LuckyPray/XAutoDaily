#!/system/bin/sh

SKIPUNZIP=1

export MODULE_HOT_INSTALL_REQUEST=false
unset MODULE_HOT_RUN_SCRIPT

if [ "$BOOTMODE" != "true" ]; then
  ui_print "*********************************************************"
  ui_print "! Install from recovery is not supported"
  ui_print "! Please install from KernelSU, APatch, or Magisk app"
  abort    "*********************************************************"
fi

ui_print "- Installing XAutoDaily Zygisk"

if [ "$ARCH" != "arm64" ]; then
  abort "! Unsupported platform: $ARCH (only arm64-v8a)"
fi

XA_API="$(getprop ro.build.version.sdk)"
case "$XA_API" in
  33|34|35|36|37) ;;
  *) abort "! Unsupported Android API: $XA_API (requires Android 13-17 / API 33-37)" ;;
esac

xa_hash() {
  sha256sum "$1" 2>/dev/null | cut -d ' ' -f1
}

xa_valid_hash() {
  [ "${#1}" -eq 64 ] || return 1
  case "$1" in *[!0-9a-f]*) return 1 ;; esac
}

xa_valid_injector_id() {
  [ "${#1}" -eq 80 ] || return 1
  case "$1" in
    XAD_INJ_BOUNDV1=*) xa_valid_hash "${1#XAD_INJ_BOUNDV1=}" ;;
    *) return 1 ;;
  esac
}

xa_injector_id() {
  [ -f "$1" ] || return 1
  XA_ID="$(LC_ALL=C grep -aoE 'XAD_INJ_BOUNDV1=[0-9a-f]{64}' "$1" 2>/dev/null)"
  xa_valid_injector_id "$XA_ID" || return 1
  printf '%s' "$XA_ID"
}

ui_print "- Extracting module files"
unzip -o "$ZIPFILE" -x 'META-INF/*' -d "$MODPATH" >&2 || abort "! Failed to extract module files"

[ -f "$MODPATH/zygisk/arm64-v8a.so" ] || abort "! Missing zygisk/arm64-v8a.so"
[ -f "$MODPATH/xautodaily.apk" ] || abort "! Missing xautodaily.apk"
[ -f "$MODPATH/xautodaily.sha256" ] || abort "! Missing xautodaily.sha256"
[ -f "$MODPATH/hotinstall.sh" ] || abort "! Missing hotinstall.sh"

APK_HASH="$(tr -d '\r\n' < "$MODPATH/xautodaily.sha256")"
xa_valid_hash "$APK_HASH" && [ "$(xa_hash "$MODPATH/xautodaily.apk")" = "$APK_HASH" ] ||
  abort "! Invalid XAutoDaily payload hash"

NEW_INJ_ID="$(xa_injector_id "$MODPATH/zygisk/arm64-v8a.so")" ||
  abort "! Missing or invalid injector seal"

ui_print "- Setting permissions"
set_perm_recursive "$MODPATH/zygisk" 0 0 0755 0644
set_perm "$MODPATH/module.prop" 0 0 0644
set_perm "$MODPATH/xautodaily.apk" 0 0 0644
set_perm "$MODPATH/xautodaily.sha256" 0 0 0644
set_perm "$MODPATH/hotinstall.sh" 0 0 0755

ui_print "- Setting SELinux contexts"
chcon -R u:object_r:system_file:s0 "$MODPATH" 2>/dev/null || true
chcon u:object_r:system_lib_file:s0 "$MODPATH/zygisk/arm64-v8a.so" 2>/dev/null || true
if [ -e /sys/fs/selinux/enforce ]; then
  chcon u:object_r:system_file:s0 "$MODPATH/xautodaily.apk" || abort "! Failed to set SELinux context on xautodaily.apk"
  chcon u:object_r:system_file:s0 "$MODPATH/xautodaily.sha256" || abort "! Failed to set SELinux context on xautodaily.sha256"
fi

LIVE_MODPATH="/data/adb/modules/zygisk_xautodaily"
LIVE_INJ_ID=""
if [ -d "$LIVE_MODPATH" ] && [ ! -e "$LIVE_MODPATH/disable" ] && [ ! -e "$LIVE_MODPATH/remove" ] && [ ! -e "$LIVE_MODPATH/update" ]; then
  LIVE_INJ_ID="$(xa_injector_id "$LIVE_MODPATH/zygisk/arm64-v8a.so" 2>/dev/null || true)"
fi

if [ -n "$LIVE_INJ_ID" ] && [ "$LIVE_INJ_ID" = "$NEW_INJ_ID" ]; then
  if [ "${KSU:-}" = "true" ] && [ "${KSU_HAS_HOT_INSTALL:-}" = "true" ]; then
    export MODULE_HOT_INSTALL_REQUEST=true
    export MODULE_HOT_RUN_SCRIPT=hotinstall.sh
    ui_print "- 注入器兼容，已请求 KernelSU 热安装；完成后完全结束 QQ 并重新打开即可生效"
  else
    ui_print "- 注入器兼容，当前管理器不支持模块热安装，请重启设备后生效"
  fi
else
  ui_print "- 无需挂载（不依赖元模块），仅注入 QQ（com.tencent.mobileqq），重启设备后生效"
fi

ui_print "! 请勿同时在 LSPosed 等 Xposed 框架中启用 XAutoDaily"
ui_print "- XAutoDaily Zygisk installed"
