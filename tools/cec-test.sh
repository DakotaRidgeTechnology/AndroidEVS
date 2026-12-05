#!/usr/bin/env bash
# Guided HDMI-CEC test for one box and its TV. Someone watches the TV and answers y/n.
# Tests the box's own CEC first, then the full path through the hub and the player.
#
#   tools/cec-test.sh <tv-ip | adb-serial> [--hub http://hub:8080] [--tv-id <id>]
#
# Results are appended to provision-reports/cec-<serial>.txt.
set -uo pipefail

ADB="${ADB:-adb}"
HERE="$(cd "$(dirname "$0")" && pwd)"
TARGET="${1:-}"; [ -n "$TARGET" ] || { sed -n '2,8p' "$0"; exit 2; }; shift
HUB="" TVID=""
while [ $# -gt 0 ]; do
  case "$1" in
    --hub) HUB="$2"; shift 2 ;;
    --tv-id) TVID="$2"; shift 2 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
if [[ "$TARGET" =~ ^[0-9.]+(:[0-9]+)?$ ]]; then
  [[ "$TARGET" == *:* ]] || TARGET="$TARGET:5555"
  "$ADB" connect "$TARGET" >/dev/null
fi
sh() { "$ADB" -s "$TARGET" shell "$@" 2>&1 | tr -d '\r'; }
SERIAL="$(sh getprop ro.serialno)"
mkdir -p "$HERE/../provision-reports"
LOG="$HERE/../provision-reports/cec-${SERIAL:-unknown}.txt"
echo "== $(date) $(sh getprop ro.product.model) $SERIAL" >> "$LOG"

pass=0 fail=0
ask() { # question
  local a; read -r -p "   $1 [y/n] " a
  if [[ "$a" == y* ]]; then echo "   PASS"; pass=$((pass+1)); echo "PASS $1" >> "$LOG"
  else echo "   FAIL"; fail=$((fail+1)); echo "FAIL $1" >> "$LOG"; fi
}
step() { printf '\n-- %s\n' "$*"; }
awake() { sh dumpsys power | grep -q "mWakefulness=Awake"; }
wait_for() { for _ in $(seq 1 "$2"); do eval "$1" && return 0; sleep 1; done; return 1; }

if sh service check hdmi_control | grep -q "not found"; then echo "No HDMI-CEC on this device."; exit 1; fi
echo "TV as seen over CEC:"
sh dumpsys hdmi_control | grep -iE "logical address 0|vendor|osd|power status" | head -6 | sed 's/^/   /'

step "1. Box sleep turns the TV off"
sh input keyevent KEYCODE_WAKEUP; sleep 3
sh input keyevent KEYCODE_SLEEP
ask "Within ~5 s, did the TV turn off (standby)?"

step "2. Box wake turns the TV on and switches to this input"
sleep 5; sh input keyevent KEYCODE_WAKEUP
ask "Did the TV turn on AND show this box (EVS standby screen or video)?"

step "3. One Touch Play pulls the TV back from another input"
read -r -p "   Switch the TV to another input with its own remote, then press Enter. " _
sh cmd hdmi_control onetouchplay >/dev/null
ask "Did the TV switch back to this box's input?"

step "4. The TV's remote turning the TV off must not leave the player broken"
read -r -p "   Turn the TV off with its own remote, wait 10 s, turn it back on, then press Enter. " _
wait_for awake 10 && echo "   box is awake" || echo "   box went to sleep with the TV (ok if it wakes with the TV)"
ask "Is the EVS screen showing again on the TV?"

if [ -n "$HUB" ]; then
  if [ -z "$TVID" ]; then
    TVID="$(curl -s "$HUB/api/fleet" | python3 -c 'import json,sys; t=[x for x in json.load(sys.stdin) if x["online"]]; print(t[0]["tvId"] if len(t)==1 else "")')"
    [ -n "$TVID" ] || { echo "   more than one TV online: pass --tv-id (see $HUB/api/fleet)"; exit 1; }
  fi
  step "5. Hub turns this display off (the app path: player -> device-owner sleep -> CEC standby)"
  curl -s -X POST "$HUB/api/power?on=false&tv=$TVID"; echo
  wait_for '! awake' 15 && echo "   box asleep" || echo "   box did NOT sleep (is the player device owner?)"
  ask "Did the TV turn off?"
  sleep 20
  step "6. While off, the box is still on the network (needed to turn it back on)"
  curl -s "$HUB/api/fleet" | python3 -c "import json,sys; t=[x for x in json.load(sys.stdin) if x['tvId']=='$TVID'][0]; print('   online:', t['online'], ' displayOn:', t['playback'].get('displayOn', True))"
  step "7. Hub turns this display on"
  curl -s -X POST "$HUB/api/power?on=true&tv=$TVID"; echo
  wait_for awake 15 && echo "   box awake" || echo "   box did NOT wake"
  ask "Did the TV turn on and show this box's input?"
  echo "   For overnight testing: leave it off for 1+ hour, then repeat step 7. Deep sleep"
  echo "   can drop the network on some firmware; this is the case most worth checking."
fi

printf '\n%d passed, %d failed. Log: %s\n' "$pass" "$fail" "$LOG"
[ "$fail" = 0 ]
