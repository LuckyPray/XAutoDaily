#!/system/bin/sh

for user_dir in /data/user/*/com.tencent.mobileqq/files/.xautodaily /data/user/*/com.tencent.tim/files/.xautodaily
do
  rm -rf "$user_dir" 2>/dev/null
done

rm -rf /data/adb/xautodaily 2>/dev/null

exit 0
