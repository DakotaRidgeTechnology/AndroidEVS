#!/usr/bin/env bash
# Changes the guest page's name (EVS_PUBLIC_HOST) when the admin page asks: the hub writes
# the new name to /var/lib/evs/data/guest-name-requested and evs-guest-name.path (systemd,
# as root) runs this. Can also be run by hand:
#   sudo /opt/evs-hub/hub-rename.sh connect.example.com
#   sudo /opt/evs-hub/hub-rename.sh --off             guest page off
#
# 1. A dry run against Let's Encrypt's test service, so a name the DNS key doesn't cover
#    changes nothing. 2. The name goes into /etc/evs/hub.env. 3. The real certificate
#    (hub-cert.sh, which also points the name at the hub and restarts it). If step 3 fails,
#    hub.env gets its old name back.
# The progress goes to /var/log/evs/guest-name.log, which the admin page shows. That folder is
# root's (readable by the hub): root never writes, or reads, where the hub's user could plant a link.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
CONF_DIR="${EVS_CONF_DIR:-/etc/evs}"
DATA="${EVS_DATA_DIR_ROOT:-/var/lib/evs/data}"
SERVICE="${EVS_SERVICE:-evs-hub.service}"
OUT="${EVS_STATUS_DIR:-/var/log/evs}"
flag="$DATA/guest-name-requested" log="$OUT/guest-name.log" status="$OUT/guest-name.status"
group() { getent group evs >/dev/null && echo evs || id -gn; }
[ -L "$OUT" ] && rm -f "$OUT"
install -d -m 750 -g "$(group)" "$OUT"

if [ $# -gt 0 ]; then
  name="$1"; [ "$name" = --off ] && name=""
  by_hand=1
else
  # Written by the hub (a less trusted user): moved into root's folder first (a link moves as
  # a link), read only if it's a plain file, and only a plain host name is taken from it.
  req="$OUT/guest-name.request"
  rm -f "$req"
  mv -f "$flag" "$req" 2>/dev/null || exit 0
  if [ -L "$req" ] || [ ! -f "$req" ]; then rm -f "$req"; exit 0; fi
  name="$(head -c 300 "$req" | head -1 | tr -d '\r')"
  rm -f "$req"
  by_hand=""
fi
name="$(printf '%s' "$name" | tr 'A-Z' 'a-z')"; name="${name%.}"

finish() { # status, message
  echo "== $2" >> "$log"
  echo "$1 $(date +%s)" > "$status"
  chgrp "$(group)" "$log" "$status" 2>/dev/null; chmod 640 "$log" "$status"
  [ -n "$by_hand" ] && cat "$log"
  [ "$1" = ok ]
  exit
}

rm -f "$log" "$status"
: > "$log"
echo "running $(date +%s)" > "$status"; chgrp "$(group)" "$log" "$status" 2>/dev/null; chmod 640 "$log" "$status"
if [ -n "$name" ]; then
  if ! [[ ${#name} -le 253 && "$name" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$ ]]; then
    finish failed "'$name' is not a host name (like connect.example.com)"
  fi
fi

env_file="$CONF_DIR/hub.env"
old="$(grep -E '^[[:space:]]*EVS_PUBLIC_HOST=' "$env_file" 2>/dev/null | tail -1 | cut -d= -f2- | tr -d "\"' ")"
set_name() { # the EVS_PUBLIC_HOST line in hub.env, everything else as it was
  local tmp; tmp="$(mktemp "$env_file.XXXX")"
  if grep -qE '^[[:space:]]*EVS_PUBLIC_HOST=' "$env_file"; then
    sed -E "s|^[[:space:]]*EVS_PUBLIC_HOST=.*|EVS_PUBLIC_HOST=$1|" "$env_file" > "$tmp"
  else
    cat "$env_file" > "$tmp"; echo "EVS_PUBLIC_HOST=$1" >> "$tmp"
  fi
  chmod --reference="$env_file" "$tmp"; chown --reference="$env_file" "$tmp"
  mv "$tmp" "$env_file"
}

{
  echo "== $(date '+%F %T')  guest page name: ${old:-(none)} -> ${name:-(off)}"
} >> "$log"

if [ -z "$name" ]; then
  set_name ""
  systemctl restart "$SERVICE" >> "$log" 2>&1
  finish ok "Guest page turned off; the hub restarted"
fi

echo "== 1. Trying it against Let's Encrypt's test service (changes nothing)" >> "$log"
if ! "$HERE/hub-cert.sh" --staging --host "$name" >> "$log" 2>&1; then
  finish failed "The test didn't pass, so nothing was changed. Usually the DNS key in $CONF_DIR/dns.env doesn't cover $name's domain."
fi
echo "== 2. Saving the name in $env_file" >> "$log"
set_name "$name"
echo "== 3. Getting the real certificate (the hub restarts at the end)" >> "$log"
if ! "$HERE/hub-cert.sh" --force >> "$log" 2>&1; then
  set_name "$old"
  finish failed "Getting the certificate failed, so the name is back to ${old:-(none)}"
fi
# (hub-cert.sh restarted the hub with the new certificate and name.)
finish ok "The guest page is now https://$name"
