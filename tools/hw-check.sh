#!/usr/bin/env bash
# Read-only survey of one box: what it is, what it can play, how HDMI-CEC sees the TV,
# and whether it can be provisioned. Changes nothing. Run before provision-tv.sh.
#
#   tools/hw-check.sh <tv-ip | adb-serial>      (saves a copy in provision-reports/)
set -uo pipefail

ADB="${ADB:-adb}"
HERE="$(cd "$(dirname "$0")" && pwd)"
TARGET="${1:-}"; [ -n "$TARGET" ] || { sed -n '2,6p' "$0"; exit 2; }
if [[ "$TARGET" =~ ^[0-9.]+(:[0-9]+)?$ ]]; then
  [[ "$TARGET" == *:* ]] || TARGET="$TARGET:5555"
  "$ADB" connect "$TARGET" >/dev/null
fi
sh() { "$ADB" -s "$TARGET" shell "$@" 2>&1 | tr -d '\r'; }
say() { printf '\n== %s\n' "$*"; }
prop() { printf '   %-28s %s\n' "$1" "$(sh getprop "$2")"; }

"$ADB" -s "$TARGET" wait-for-device
SERIAL="$(sh getprop ro.serialno)"
mkdir -p "$HERE/../provision-reports"
OUT="$HERE/../provision-reports/hwcheck-${SERIAL:-unknown}-$(date +%Y%m%d-%H%M%S).txt"

{
say "Device"
prop model ro.product.model
prop manufacturer ro.product.manufacturer
prop device ro.product.device
prop "Android version" ro.build.version.release
prop "API level" ro.build.version.sdk
prop "security patch" ro.build.version.security_patch
prop "build" ro.build.fingerprint
prop "SoC" ro.soc.model
printf '   %-28s %s\n' "RAM" "$(sh grep MemTotal /proc/meminfo | awk '{printf "%.1f GB", $2/1048576}')"
printf '   %-28s %s\n' "storage /data" "$(sh df -h /data | tail -1 | awk '{print $4" free of "$2}')"
printf '   %-28s %s\n' "uptime" "$(sh uptime)"

say "Display (what the TV told the box over HDMI)"
sh dumpsys display | grep -E "mDisplayInfos|DisplayDeviceInfo|supportedModes|mActiveMode|hdrCapabilities|HdrCapabilities" | head -12 | cut -c1-220
sh dumpsys display | grep -oE 'width=[0-9]+, height=[0-9]+, fps=[0-9.]+' | sort -u | head -8 | sed 's/^/   mode: /'

say "Video decoders (hardware)"
CODECS="$(sh dumpsys media.player 2>/dev/null; sh cat /vendor/etc/media_codecs*.xml 2>/dev/null)"
for c in avc hevc vp9 av01 dolby-vision; do
  n="$(grep -ciE "name=\"[^\"]*(${c})[^\"]*\"" <<<"$CODECS")"
  printf '   %-14s %s\n' "$c" "$([ "${n:-0}" -gt 0 ] && echo "present ($n entries)" || echo "not listed")"
done
sh dumpsys media.player 2>/dev/null | grep -oE 'Decoder "[^"]+"' | grep -viE "\.sw\.|google|android" | sort -u | head -16 | sed 's/^/   /'

say "HDMI-CEC"
if sh service check hdmi_control | grep -q "not found"; then
  echo "   no hdmi_control service: no CEC on this device"
else
  for k in hdmi_control_enabled hdmi_control_auto_device_off_enabled hdmi_control_auto_wakeup_enabled; do
    printf '   %-40s %s\n' "global $k" "$(sh settings get global $k)"
  done
  for k in hdmi_cec_enabled hdmi_cec_version power_control_mode power_state_change_on_active_source_lost set_menu_language system_audio_control; do
    printf '   %-40s %s\n' "cec_setting $k" "$(sh cmd hdmi_control cec_setting get $k | sed 's/.* = //' | head -1)"
  done
  echo "   -- devices on the HDMI bus (the TV should be logical address 0) --"
  sh dumpsys hdmi_control | grep -iE "physical|logical|vendor|power|osd|devicetype|DeviceInfo|mIsActive|active source|cec version" | head -30 | sed 's/^ */   /'
fi

say "Network"
sh ip -o -4 addr show | awk '{print "   "$2": "$4}'
sh cat /sys/class/net/eth0/speed | grep -E '^[0-9]+$' | sed 's/^/   eth0 link speed (Mb\/s): /'
printf '   %-28s %s\n' "Wi-Fi" "$(sh settings get global wifi_on)"
printf '   %-28s %s\n' "network adb (port)" "$(sh getprop service.adb.tcp.port)"
printf '   %-28s %s\n' "time zone" "$(sh getprop persist.sys.timezone)"
printf '   %-28s %s\n' "auto time" "$(sh settings get global auto_time)"

say "Power / standby behavior"
sh dumpsys power | grep -E "mWakefulness=|mStayOn|mScreenOffTimeoutSetting|mSleepTimeoutSetting|mAttentiveTimeoutSetting" | sed 's/^ */   /'
sh dumpsys power | grep -iE "LowPowerStandby|mIsEnabled|mIsActive" | head -3 | sed 's/^ */   /'
sh settings list global | grep -iE "standby|energy|(^|_)eco|power_mode" | sed 's/^/   global /'
sh settings list secure | grep -iE "standby|energy|(^|_)eco" | sed 's/^/   secure /'

say "Accounts and device owner"
sh dumpsys account | grep -E "Accounts:|Account \{" | sed 's/^ */   /'
sh dpm list-owners | sed 's/^/   /'
printf '   %-28s %s\n' "provisioned users" "$(sh pm list users | grep -c UserInfo)"
echo "   (device owner needs no Google account and a single user; see README)"

say "Home screen and launchers"
sh cmd role get-role-holders --user 0 android.app.role.HOME | sed 's/^/   HOME role: /'
sh cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1 | sed 's/^/   HOME resolves to: /'

say "Packages"
printf '   %-28s %s\n' "enabled" "$(sh pm list packages -e | wc -l)"
printf '   %-28s %s\n' "disabled" "$(sh pm list packages -d | wc -l)"
printf '   %-28s %s\n' "third-party" "$(sh pm list packages -3 | wc -l)"
for p in com.google.android.apps.mediashell com.google.android.youtube.tv com.google.android.webview com.google.android.apps.tv.launcherx com.android.vending; do
  v="$(sh dumpsys package $p | grep -m1 versionName | sed 's/.*=//')"
  printf '   %-44s %s\n' "$p" "${v:-not installed}"
done
echo "   -- third-party apps --"
sh pm list packages -3 | sed 's/^package:/   /'
} | tee "$OUT"

echo; echo "Saved: $OUT"
