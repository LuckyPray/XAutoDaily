#!/system/bin/sh

SKIPUNZIP=1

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

[ -f "$MODPATH/zygisk/arm64-v8a.so" ] || abort "! Missing zygisk/arm64-v8a.so"
[ -f "$MODPATH/xautodaily.apk" ] || abort "! Missing xautodaily.apk"

ui_print "- Setting permissions"
set_perm_recursive "$MODPATH/zygisk" 0 0 0755 0644
set_perm "$MODPATH/module.prop" 0 0 0644
set_perm "$MODPATH/xautodaily.apk" 0 0 0644

ui_print "- Setting SELinux contexts"
chcon -R u:object_r:system_file:s0 "$MODPATH" 2>/dev/null || true
chcon u:object_r:system_lib_file:s0 "$MODPATH/zygisk/arm64-v8a.so" 2>/dev/null || true
if [ -e /sys/fs/selinux/enforce ]; then
  chcon u:object_r:system_file:s0 "$MODPATH/xautodaily.apk" || abort "! Failed to set SELinux context on xautodaily.apk"
fi

ui_print "- 无需挂载（不依赖元模块），仅注入 QQ（com.tencent.mobileqq），重启设备后生效"
ui_print "! 请勿同时在 LSPosed 等 Xposed 框架中启用 XAutoDaily"
ui_print "- XAutoDaily Zygisk installed"
