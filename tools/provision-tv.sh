#!/usr/bin/env bash
# Sets up one onn 4K Pro (or any Google TV) as an EVS display.
#
#   tools/provision-tv.sh <tv-ip | adb-serial> [options]
#
#   --name "Perimeter 1"   Name on the tablet, and the name guests see when casting
#   --zone "Front desk"    Zone to join, by name or id. A zone that doesn't exist yet is
#                          created. Without it the TV shows as Unassigned
#   --apk <file>           Player APK (default: a local build, else the latest release,
#                          downloaded with gh into dist/)
#   --hub ws://h:8080/ws   Hub address, if mDNS discovery isn't available
#   --dry-run              Show what would change; change nothing
#   --keep-wifi            Leave Wi-Fi on (default: off when the box has a wired connection)
#   --no-owner             Limited kiosk only, even when full kiosk is possible
#   --streaming            Keep Netflix, Prime Video, YouTube TV and the Play Store on, for
#                          the tablet's "Open app" (tools/debloat/streaming.txt). Without it
#                          they are turned off
#   --dolby-vision         Leave Dolby Vision on. Without it the box sends plain SDR, so
#                          the TV stays in a bright picture mode (applies after a restart)
#
# Before running: factory reset and set up the box (choose "Set up basic TV" if offered;
# the onn boxes require a Google account instead: use one made for the screens), then
# turn on Developer options -> USB debugging. With an account signed in you get limited
# kiosk; remove the account first for full kiosk (see README).
# Safe to run again: every step checks the current state first.
set -euo pipefail

ADB="${ADB:-adb}"
HERE="$(cd "$(dirname "$0")" && pwd)"
PKG=com.dakotaridge.evs.tv
ADMIN="$PKG/.EvsDeviceAdmin"
APK=""
NAME="" ZONE="" HUB="" DRY=0 KEEP_WIFI=0 OWNER=1 STREAMING=0 DOLBY=0

TARGET="${1:-}"; [ -n "$TARGET" ] || { sed -n '2,20p' "$0"; exit 2; }; shift
while [ $# -gt 0 ]; do
  case "$1" in
    --name) NAME="$2"; shift 2 ;;
    --zone) ZONE="$2"; shift 2 ;;
    --apk) APK="$2"; shift 2 ;;
    --hub) HUB="$2"; shift 2 ;;
    --dry-run) DRY=1; shift ;;
    --keep-wifi) KEEP_WIFI=1; shift ;;
    --no-owner) OWNER=0; shift ;;
    --streaming) STREAMING=1; shift ;;
    --dolby-vision) DOLBY=1; shift ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done

command -v "$ADB" >/dev/null || { echo "adb is not installed. On Ubuntu: sudo apt install adb (or re-run tools/install-hub.sh)" >&2; exit 1; }

# The player: --apk; else a local signed release build; else the signed build GitHub
# Actions publishes as the "apps-latest" release (downloaded into dist/); else a local
# debug build. (An unsigned release build is named *-unsigned.apk and is never used.)
if [ -z "$APK" ]; then
  [ -f "$HERE/../tv-player/build/outputs/apk/release/tv-player-release.apk" ] \
    && APK="$HERE/../tv-player/build/outputs/apk/release/tv-player-release.apk"
  if [ -z "$APK" ]; then
    echo "Getting the player from the apps-latest release..."
    mkdir -p "$HERE/../dist"
    url="https://github.com/DakotaRidgeTechnology/AndroidEVS/releases/download/apps-latest/tv-player.apk"
    if curl -fsSL -o "$HERE/../dist/tv-player.apk.part" "$url"; then
      mv "$HERE/../dist/tv-player.apk.part" "$HERE/../dist/tv-player.apk"; APK="$HERE/../dist/tv-player.apk"
    else
      rm -f "$HERE/../dist/tv-player.apk.part"; echo "   couldn't download it ($url)"
    fi
  fi
  if [ -z "$APK" ] && [ -f "$HERE/../dist/tv-player.apk" ]; then APK="$HERE/../dist/tv-player.apk"; fi
  if [ -z "$APK" ] && [ -f "$HERE/../tv-player/build/outputs/apk/debug/tv-player-debug.apk" ]; then
    APK="$HERE/../tv-player/build/outputs/apk/debug/tv-player-debug.apk"
    echo "Note: using a debug build signed with this computer's own key. Later updates must come"
    echo "from this computer too; for boxes in service use the signed release (see README)."
  fi
fi

# An IP address means network adb; anything else is an adb serial (USB or emulator).
if [[ "$TARGET" =~ ^[0-9.]+(:[0-9]+)?$ ]]; then
  [[ "$TARGET" == *:* ]] || TARGET="$TARGET:5555"
  "$ADB" connect "$TARGET" >/dev/null
fi
a() { "$ADB" -s "$TARGET" "$@"; }
sh() { a shell "$@" | tr -d '\r'; }
say() { printf '\n== %s\n' "$*"; }
# "| has X": true if the input contains X. Reads all input first: "| grep -q" stops
# early, and with pipefail the writer's SIGPIPE turns a match into a failure.
has() { local out; out="$(cat)"; [[ "$out" == *"$1"* ]]; }
do_() { if [ "$DRY" = 1 ]; then echo "   would run: ${*:3}" >&2; else "$@"; fi; }
# adb shell joins its arguments into one command line for the box's shell, so values
# with spaces (box names) must be quoted for that shell.
q() { local s=${1//\'/\'\\\'\'}; printf "'%s'" "$s"; }
VERB=""; [ "$DRY" = 1 ] && VERB="would be "

a wait-for-device
MODEL="$(sh getprop ro.product.model)"; SDK="$(sh getprop ro.build.version.sdk)"
SERIAL="$(sh getprop ro.serialno)"
echo "Device: $MODEL (Android API $SDK), serial $SERIAL"
[[ "$MODEL" == *onn* ]] || echo "   note: not an onn box; continuing anyway"

REPORT_DIR="${EVS_REPORT_DIR:-$HERE/../provision-reports}"; mkdir -p "$REPORT_DIR"
REPORT="$REPORT_DIR/${SERIAL:-unknown}-$(date +%Y%m%d-%H%M%S).txt"
sh pm list packages -f -u > "$REPORT.before" || true

say "Install player"
if [ -f "$APK" ]; then
  do_ a install -r -g "$APK" >/dev/null && echo "   installed $(basename "$APK"): build $(sh dumpsys package "$PKG" | sed -n 's/^ *versionName=//p' | head -1)"
else
  sh pm path "$PKG" >/dev/null 2>&1 || { echo "No player app found. Publish one with GitHub Actions (README, 'Building and signing the apps') or pass --apk <file>."; exit 1; }
  echo "   APK not found; keeping installed version"
fi
do_ a shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow
do_ a shell cmd package compile -m speed -f "$PKG" >/dev/null && echo "   compiled ahead of time for fast start"

say "Kiosk"
# Full kiosk = device owner, which Android only allows with no accounts on the box. The
# onn boxes insist on a Google account during setup; if it's still there, fall back to a
# limited kiosk (player is home screen + device admin for display power), which needs none.
accounts="$(sh dumpsys account | sed -n 's/^ *Accounts: *\([0-9]*\).*/\1/p' | head -1)"
# Device owner also needs a single Android user. Google TV adds users for profiles.
users="$(sh pm list users | grep -c 'UserInfo{')"
is_admin() { sh dumpsys device_policy | grep -qF "$ADMIN:"; }
MODE=limited
if sh dpm list-owners 2>/dev/null | has "$PKG"; then
  echo "   full kiosk: already device owner"; MODE=owner
elif [ "$OWNER" = 0 ]; then
  echo "   --no-owner: limited kiosk"
elif [ "${accounts:-0}" != 0 ]; then
  cat <<MSG
   $accounts account(s) signed in, so full kiosk (device owner) isn't possible:
   using limited kiosk. For full kiosk, remove the account on the box (Settings ->
   Accounts & sign-in -> the account -> Remove) and run this script again.
MSG
elif [ "${users:-1}" -gt 1 ]; then
  echo "   $users Android users on the box, so full kiosk (device owner) isn't possible:"
  sh pm list users | grep 'UserInfo{' | sed 's/^[[:space:]]*/     /'
  echo "   using limited kiosk. See README, 'Full kiosk' for removing the extra user(s)."
elif [ "$DRY" = 1 ]; then
  echo "   would: dpm set-device-owner $ADMIN"; MODE=owner
elif a shell dpm set-device-owner "$ADMIN"; then
  echo "   full kiosk: player is device owner"; MODE=owner
else
  echo "   device owner refused (see above): using limited kiosk"
  # Android takes a few seconds to remove the admin it half set up; don't mistake that
  # leftover for a working admin.
  sleep 6
fi
if [ "$MODE" = limited ]; then
  for try in 1 2 3 4 5 6; do
    if is_admin; then echo "   player is device admin (display power)"; break; fi
    if [ "$DRY" = 1 ]; then echo "   would: dpm set-active-admin $ADMIN"; break; fi
    a shell dpm set-active-admin "$ADMIN" >/dev/null 2>&1 && sleep 1 && is_admin && { echo "   player made device admin (display power)"; break; }
    [ "$try" = 6 ] && { echo "   could not make the player device admin: display on/off won't work"; break; }
    sleep 3
  done
  echo "   limited kiosk: no update window, no lock-task; the stock home screen is disabled below"
fi

say "Home screen"
if sh cmd role get-role-holders --user 0 android.app.role.HOME | has "$PKG"; then
  echo "   player already holds the HOME role"
else
  for try in 1 2 3; do
    if do_ a shell cmd role add-role-holder --user 0 android.app.role.HOME "$PKG" >/dev/null 2>&1; then echo "   player ${VERB}set as home screen"; break; fi
    [ "$try" = 3 ] && echo "   could not set the player as home screen; re-run this script"
    sleep 5
  done
fi

say "Settings: always on, no screensaver, fast"
put() { # namespace key value
  local cur; cur="$(sh settings get "$1" "$2")"
  if [ "$cur" != "$3" ]; then do_ a shell settings put "$1" "$2" "$(q "$3")"; echo "   $1 $2: $cur -> $3"; fi
}
put global stay_on_while_plugged_in 7
put system screen_off_timeout 2147483647
put secure sleep_timeout -1
put secure attentive_timeout -1
put secure screensaver_enabled 0
put secure screensaver_activate_on_sleep 0
put secure screensaver_activate_on_dock 0
put global window_animation_scale 0.0
put global transition_animation_scale 0.0
put global animator_duration_scale 0.5
put global verifier_verify_adb_installs 0
put global auto_time 1
if [ -n "$NAME" ]; then
  put global device_name "$NAME"
  do_ a shell cmd bluetooth_manager set-name "$(q "$NAME")" >/dev/null 2>&1 || true
fi
if [ "$KEEP_WIFI" = 0 ]; then
  # Only with a working wired connection: on a Wi-Fi-only box (no port, or unplugged)
  # turning Wi-Fi off would cut this very connection.
  if ! sh ip -o -4 addr show 2>/dev/null | grep -qE '^[0-9]+: eth[0-9]+ .*inet '; then
    echo "   Wi-Fi kept on: no wired connection on this box"
  elif [ "$(sh settings get global wifi_on)" != 0 ]; then
    do_ a shell cmd wifi set-wifi-enabled disabled >/dev/null; echo "   Wi-Fi ${VERB}off (Ethernet only)"
  fi
fi

say "HDMI-CEC (TV power and input follow the box)"
# Box asleep -> TV standby; box awake -> TV on and switched to this input (One Touch Play).
# Names differ by Android version: Android 12+ uses "cmd hdmi_control cec_setting", older
# versions use global settings. Unknown names are skipped, never fatal.
if sh service check hdmi_control | has "not found"; then
  echo "   no HDMI-CEC service on this device (emulator?); skipping"
else
  put global hdmi_control_enabled 1
  put global hdmi_control_auto_device_off_enabled 1   # Android 11 and older
  put global hdmi_control_volume_control_enabled 1    # volume from the tablet goes to the TV
  cec() { # name value
    local cur; cur="$(sh cmd hdmi_control cec_setting get "$1" 2>/dev/null | sed 's/.* = //')"
    if [ -z "$cur" ] || [[ "$cur" == *rror* || "$cur" == *nknown* || "$cur" == *nvalid* ]]; then echo "   (no CEC setting $1 on this firmware)"; return 0; fi
    if [ "${cur##* }" != "$2" ]; then do_ a shell cmd hdmi_control cec_setting set "$1" "$2" >/dev/null; echo "   cec $1: ${cur##* } -> $2"; fi
  }
  cec hdmi_cec_enabled 1
  cec power_control_mode to_tv                            # sleep turns the TV off (not the soundbar)
  cec power_state_change_on_active_source_lost none       # another input taking over must not sleep the box
  cec set_menu_language 0                                 # the TV must not change the box's language
  cec volume_control_enabled 1                            # volume up/down sent on to the TV (Android 12+)
fi

say "Picture: Dolby Vision"
# onn boxes send everything (even the standby screen) as Dolby Vision, which puts the TV
# in its dim Dolby Vision mode. Forcing SDR out keeps the TV in a bright mode. Android
# reads these at boot: the box restarts at the end if they changed. Same as the hub's
# admin page (Rebooter.DV_OFF / DV_ON).
DV_BEFORE="$(sh settings get global hdr_conversion_mode)"
if [ "$DOLBY" = 1 ]; then
  put global hdr_conversion_mode 2
  [ "$(sh settings get global user_disabled_hdr_formats)" = null ] || { do_ a shell settings delete global user_disabled_hdr_formats >/dev/null; echo "   Dolby Vision ${VERB}allowed again"; }
  do_ a shell settings delete global are_user_disabled_hdr_formats_allowed >/dev/null
else
  put global hdr_conversion_mode 3
  put global hdr_force_conversion_type -1
  put global user_disabled_hdr_formats 1
  put global are_user_disabled_hdr_formats_allowed 0
fi
DV_RESTART=0; [ "$DRY" = 0 ] && [ "$(sh settings get global hdr_conversion_mode)" != "$DV_BEFORE" ] && DV_RESTART=1

say "De-bloat"
strip() { sed -e 's/#.*//' -e 's/[[:space:]]//g' "$1" | grep -v '^$'; }
KEEP="$(strip "$HERE/debloat/keep.txt")"
DISABLED_NOW="$(sh pm list packages -d | sed 's/^package://')"
if [ "$STREAMING" = 1 ]; then
  # Streaming apps on (a run without --streaming turned them off): kept, and turned back on.
  STREAM="$(strip "$HERE/debloat/streaming.txt")"
  KEEP="$KEEP"$'\n'"$STREAM"
  for p in $STREAM; do
    grep -qx "$p" <<<"$DISABLED_NOW" || continue
    do_ a shell pm enable --user 0 "$p" >/dev/null && echo "   ${VERB}turned back on $p (--streaming)"
  done
  DISABLED_NOW="$(sh pm list packages -d | sed 's/^package://')"
fi
ENABLED="$(sh pm list packages -e | sed 's/^package://')"
HOME_OK=0
if sh cmd role get-role-holders --user 0 android.app.role.HOME | has "$PKG"; then HOME_OK=1; fi
count=0
for p in $(strip "$HERE/debloat/disable.txt"); do
  if grep -qx "$p" <<<"$KEEP"; then echo "   skip $p (on keep list)"; continue; fi
  grep -qx "$p" <<<"$DISABLED_NOW" && continue
  grep -qx "$p" <<<"$ENABLED" || continue
  # Never remove the stock home screen until the player is confirmed as home.
  if [[ "$p" == *launcher* && "$HOME_OK" = 0 && "$DRY" = 0 ]]; then
    echo "   keeping $p: player is not the home screen yet (re-run after a reboot)"; continue
  fi
  do_ a shell pm disable-user --user 0 "$p" >/dev/null && echo "   ${VERB}disabled $p" && count=$((count+1))
done
echo "   $count package(s) ${VERB}disabled this run"

if [ "$STREAMING" = 1 ]; then
  say "Streaming apps"
  INSTALLED="$(sh pm list packages | sed 's/^package://')"
  for p in $(strip "$HERE/debloat/streaming.txt"); do
    if grep -qx "$p" <<<"$INSTALLED"; then echo "   $p: installed"; else echo "   $p: not installed"; fi
  done
  echo "   Sign in to each app once: open it from the tablet (select the screen, Open app) and use the remote."
  echo "   The tablet offers an app within a minute of it being installed."
fi

if [ -n "$HUB$NAME$ZONE" ]; then
  say "Hub address and placement"
  EXTRAS=()
  [ -n "$HUB" ] && EXTRAS+=(--es hub "$HUB")
  [ -n "$NAME" ] && EXTRAS+=(--es name "$(q "$NAME")")
  [ -n "$ZONE" ] && EXTRAS+=(--es zone "$(q "$ZONE")")
  do_ a shell am start -n "$PKG/.MainActivity" "${EXTRAS[@]}" >/dev/null
  [ -n "$HUB" ] && echo "   hub: $HUB"
  [ -n "$NAME$ZONE" ] && echo "   ${VERB}shown on the tablet as \"${NAME:-New TV}\" in ${ZONE:-Unassigned} (if the hub doesn't know this TV yet)"
fi

say "Start player"
do_ a shell am start -n "$PKG/.MainActivity" >/dev/null || true

say "Verify"
fail=0
check() { if eval "$2"; then echo "   ok   $1"; else echo "   FAIL $1"; fail=1; fi; }
if [ "$DRY" = 0 ]; then
  sleep 3
  check "player installed" "sh pm path $PKG | has apk"
  [ "$MODE" = owner ] && check "player is device owner" "sh dpm list-owners | has $PKG"
  [ "$MODE" = limited ] && check "player is device admin" "sh dumpsys device_policy | grep -qF '$ADMIN:'"
  check "player holds the HOME role" "sh cmd role get-role-holders --user 0 android.app.role.HOME | has $PKG"
  check "Chromecast built-in present and enabled" "sh pm list packages -e | has package:com.google.android.apps.mediashell"
  sh service check hdmi_control | has "not found" || check "HDMI-CEC on" "[ \"\$(sh settings get global hdmi_control_enabled)\" != 0 ]"
  check "screensaver off" "[ \"\$(sh settings get secure screensaver_enabled)\" = 0 ]"
  check "player in front" "sh dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | has $PKG"
fi

{
  echo "EVS provisioning report: $MODEL, API $SDK, serial $SERIAL, $(date)"
  echo; echo "## Disabled packages"; sh pm list packages -d | sed 's/^package:/  /' | sort
  echo; echo "## Still-enabled packages not on the keep list (review: candidates for disable.txt)"
  for p in $(sh pm list packages -e | sed 's/^package://' | sort); do
    grep -qx "$p" <<<"$KEEP" || echo "  $p"
  done
} > "$REPORT"
echo; echo "Report: $REPORT"
if [ "$DV_RESTART" = 1 ]; then
  # Before the Play Store step below, which needs the box up.
  echo "Restarting the box so the picture setting takes effect (about a minute)..."
  a shell reboot >/dev/null 2>&1 || true
  sleep 10
  for _ in $(seq 1 30); do
    [[ "$TARGET" == *:* ]] && "$ADB" connect "$TARGET" >/dev/null 2>&1
    [ "$(sh getprop sys.boot_completed 2>/dev/null)" = 1 ] && { echo "   back up"; break; }
    sleep 4
  done
fi
if [ "$STREAMING" = 1 ] && [ "$DRY" = 0 ] && sh pm list packages -e | has package:com.android.vending \
   && ! sh pm list packages | has package:com.google.android.youtube.tvunplugged; then
  # Last, so nothing above brings the player back over it. The Play Store needs the box's
  # Google account; the install is finished with the remote.
  a shell am start -a android.intent.action.VIEW -d "market://details?id=com.google.android.youtube.tvunplugged" >/dev/null \
    && echo "YouTube TV is open in the Play Store on the TV: choose Install with the remote, then press HOME."
fi
[ "$fail" = 0 ] && echo "Done." || { echo "Finished with failures (see above)."; exit 1; }
