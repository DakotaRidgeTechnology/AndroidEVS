#!/usr/bin/env bash
# Undoes provision-tv.sh on one box: re-enables everything in debloat/disable.txt,
# turns the screensaver and Wi-Fi back on, and releases kiosk mode, so the stock
# Google TV home screen returns. Usage: tools/restore-tv.sh <tv-ip | adb-serial>
set -euo pipefail
ADB="${ADB:-adb}"; HERE="$(cd "$(dirname "$0")" && pwd)"; PKG=com.dakotaridge.evs.tv
TARGET="${1:?usage: restore-tv.sh <tv-ip | adb-serial>}"
if [[ "$TARGET" =~ ^[0-9.]+(:[0-9]+)?$ ]]; then [[ "$TARGET" == *:* ]] || TARGET="$TARGET:5555"; "$ADB" connect "$TARGET" >/dev/null; fi
a() { "$ADB" -s "$TARGET" "$@"; }
for p in $(sed -e 's/#.*//' -e 's/[[:space:]]//g' "$HERE/debloat/disable.txt" | grep -v '^$'); do
  a shell pm enable "$p" >/dev/null 2>&1 && echo "enabled $p" || true
done
a shell settings put secure screensaver_enabled 1
a shell cmd wifi set-wifi-enabled enabled >/dev/null 2>&1 || true
# Give the home screen back to the stock launcher (HOME has one holder, so this replaces
# the player). The role service can be slow right after the launcher is re-enabled: retry.
for home in com.google.android.apps.tv.launcherx com.google.android.tvlauncher; do
  a shell pm path "$home" >/dev/null 2>&1 || continue
  for try in 1 2 3 4; do
    a shell cmd role add-role-holder --user 0 android.app.role.HOME "$home" >/dev/null 2>&1 && { echo "home screen: $home"; break 2; }
    sleep 5
  done
  echo "could not hand the home screen back to $home; choose it in Settings -> Apps -> Default apps"
  break
done
# Device owner/admin can only be released by the app itself; this broadcast is restricted to adb.
a shell am broadcast -a com.dakotaridge.evs.tv.RELEASE_KIOSK -n "$PKG/.KioskReleaseReceiver" >/dev/null
sleep 2
if a shell dpm list-owners | grep -q "$PKG"; then echo "Kiosk still on"; exit 1; fi
echo "Kiosk released. To remove the player too: adb uninstall $PKG"
