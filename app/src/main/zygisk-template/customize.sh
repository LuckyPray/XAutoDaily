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

ui_print "- Extracting module files"
unzip -o "$ZIPFILE" -x 'META-INF/*' -d "$MODPATH" >&2 || abort "! Failed to extract module files"

. "$MODPATH/payload.sh"
ui_print "- Staging XAutoDaily package"
mkdir -p "$DATAPATH/pending" || abort "! Failed to create payload staging directory"
APK_HASH="$(cat "$MODPATH/payload.sha256")"
xa_valid_hash "$APK_HASH" && [ "$(xa_hash "$MODPATH/main.apk")" = "$APK_HASH" ] ||
  abort "! Invalid XAutoDaily payload"
SO_HASH="$(cat "$MODPATH/injector.sha256")"
xa_valid_hash "$SO_HASH" && [ "$(xa_hash "$MODPATH/zygisk/arm64-v8a.so")" = "$SO_HASH" ] ||
  abort "! Invalid XAutoDaily injector"
PENDING_APK="$DATAPATH/pending/$APK_HASH.apk"
set_perm "$MODPATH/main.apk" 0 0 0644
mv -f "$MODPATH/main.apk" "$PENDING_APK" || abort "! Failed to stage XAutoDaily payload"

ui_print "- Setting permissions"
set_perm_recursive "$MODPATH/zygisk" 0 0 0755 0644
set_perm "$MODPATH/module.prop" 0 0 0644
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm "$MODPATH/hotinstall.sh" 0 0 0755
set_perm "$MODPATH/payload.sh" 0 0 0644
set_perm "$MODPATH/payload.sha256" 0 0 0644
set_perm "$MODPATH/injector.sha256" 0 0 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755

ui_print "- Fixing SELinux contexts"
chcon -R u:object_r:system_file:s0 "$MODPATH" 2>/dev/null || true
chcon u:object_r:system_lib_file:s0 "$MODPATH/zygisk/arm64-v8a.so" 2>/dev/null || true

LIVE_MODPATH="/data/adb/modules/zygisk_xautodaily"
NEW_INJECTOR_ID="$(xa_injector_id "$MODPATH/zygisk/arm64-v8a.so")"
if xa_can_update_live "$NEW_INJECTOR_ID" "$LIVE_MODPATH"; then
  xa_publish_payload "$PENDING_APK" "$APK_HASH" || abort "! Failed to publish XAutoDaily package"
  rm -f "$PENDING_APK"
  if [ "${KSU:-}" = "true" ] && [ "${KSU_HAS_HOT_INSTALL:-}" = "true" ]; then
    export MODULE_HOT_INSTALL_REQUEST=true
    export MODULE_HOT_RUN_SCRIPT=hotinstall.sh
    ui_print "- 已请求 KernelSU 热安装；若热安装成功，完全结束 QQ/TIM 后重新打开即可生效"
  else
    ui_print "- 载荷已更新，完全结束 QQ/TIM 后重新打开即可加载新版"
    ui_print "- 模块目录更新仍需按管理器提示重启设备"
  fi
else
  ui_print "- 新版载荷已暂存，请重启设备后生效"
fi

ui_print "! 请勿同时在 LSPosed 和 Zygisk 中启用 XAutoDaily。"
ui_print "- XAutoDaily Zygisk installed"
