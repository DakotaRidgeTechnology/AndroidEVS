#!/usr/bin/env bash
# Restores a hub-backup.sh file onto this hub, replacing its settings and data.
# Usually run for you by:  sudo tools/install-hub.sh --restore <file>
#
#   sudo /opt/evs-hub/hub-restore.sh <evs-backup-....tar.gz>
#
# What is here now is moved aside first (to /var/lib/evs/before-restore-<time>), not
# deleted. Afterwards the hub restarts, and the guest page's DNS record is pointed at
# this machine's address (Cloudflare, GoDaddy). The TVs and the tablet find the new hub
# by themselves within a minute, unless they were given a fixed hub address.
set -euo pipefail
ROOT="${EVS_ROOT:-}"          # for testing: operate under another root
OWNER="${EVS_USER:-evs}"
SERVICE="${EVS_SERVICE:-evs-hub.service}"
file="${1:-}"
[ -n "$file" ] && [ -f "$file" ] || { sed -n '2,10p' "$0"; exit 2; }
has_systemd() { command -v systemctl >/dev/null && [ -d /run/systemd/system ]; }

# Check it's ours and see what it holds, before touching anything.
list="$(tar -tzf "$file" 2>/dev/null)" || { echo "Not a readable backup: $file" >&2; exit 1; }
grep -qx "EVS-BACKUP" <<<"$list" && grep -qx "etc/evs/hub.env" <<<"$list" \
  || { echo "$file is not an EVS hub backup" >&2; exit 1; }
info="$(tar -xzOf "$file" EVS-BACKUP)"
echo "Backup from $(sed -n 's/^host=//p' <<<"$info"), $(sed -n 's/^created=//p' <<<"$info"); media: $(sed -n 's/^media=//p' <<<"$info")"

if has_systemd; then systemctl stop "$SERVICE" 2>/dev/null || true; fi

# Move what is here aside.
stamp="$(date +%Y%m%d-%H%M%S)"
aside="$ROOT/var/lib/evs/before-restore-$stamp"
mkdir -p "$aside"
for p in etc/evs var/lib/evs/data var/lib/evs/acme var/lib/evs/.android var/lib/evs/apps; do
  [ -e "$ROOT/$p" ] && grep -q "^$p/" <<<"$list" && mkdir -p "$aside/$(dirname "$p")" && mv "$ROOT/$p" "$aside/$p"
done
if grep -q "^var/lib/evs/media/" <<<"$list" && [ -d "$ROOT/var/lib/evs/media" ]; then
  mkdir -p "$aside/var/lib/evs" && mv "$ROOT/var/lib/evs/media" "$aside/var/lib/evs/media"
fi
chmod 700 "$aside"
echo "Previous settings and data moved to $aside"

tar -xzf "$file" -C "${ROOT:-/}" --exclude=EVS-BACKUP --exclude=etc/evs/update.env --no-same-owner
# This machine's updater settings (install-hub.sh wrote them) stay as they were.
[ -f "$aside/etc/evs/update.env" ] && cp -p "$aside/etc/evs/update.env" "$ROOT/etc/evs/update.env"
mkdir -p "$ROOT/var/lib/evs/media"

# Ownership: user and group ids differ between machines.
grp="$OWNER"; getent group "$grp" >/dev/null || grp="$(id -gn)"
id "$OWNER" >/dev/null 2>&1 || OWNER="$(id -un)"
chown -R "$OWNER:$grp" "$ROOT/var/lib/evs/data" "$ROOT/var/lib/evs/media"
[ -d "$ROOT/var/lib/evs/apps" ] && chown -R "$OWNER:$grp" "$ROOT/var/lib/evs/apps"
chown root:root "$ROOT/etc/evs" 2>/dev/null || true
chmod 755 "$ROOT/etc/evs"; chmod 644 "$ROOT/etc/evs/hub.env"
[ -f "$ROOT/etc/evs/dns.env" ] && chmod 600 "$ROOT/etc/evs/dns.env"
if [ -d "$ROOT/etc/evs/tls" ]; then
  chgrp -R "$grp" "$ROOT/etc/evs/tls"; chmod 750 "$ROOT/etc/evs/tls"
  chmod 644 "$ROOT"/etc/evs/tls/*.pem; [ -f "$ROOT/etc/evs/tls/key.pem" ] && chmod 640 "$ROOT/etc/evs/tls/key.pem"
fi
[ -d "$ROOT/var/lib/evs/acme" ] && chmod -R go-rwx "$ROOT/var/lib/evs/acme"
# The adb key the TVs trust (re-provisioning from the admin page without an OK on each TV).
if [ -d "$ROOT/var/lib/evs/.android" ]; then
  chown -R "$OWNER:$grp" "$ROOT/var/lib/evs/.android"; chmod 700 "$ROOT/var/lib/evs/.android"
  chmod 600 "$ROOT/var/lib/evs/.android/adbkey" 2>/dev/null || true
fi
# A fixed LAN address from the old hub that this machine doesn't have would make the hub
# announce the wrong address to the TVs.
lan="$(sed -n 's/^[[:space:]]*EVS_LAN_IP[[:space:]]*=[[:space:]]*//p' "$ROOT/etc/evs/hub.env" | tail -1 | tr -d '"'"'"' ')"
if [ -n "$lan" ] && [ -z "$ROOT" ] && ! ip -4 -o addr show 2>/dev/null | grep -q " $lan/"; then
  echo "WARNING: /etc/evs/hub.env has EVS_LAN_IP=$lan, which isn't an address of this machine."
  echo "         Give this machine that address, or change or empty EVS_LAN_IP, then: sudo systemctl restart evs-hub"
fi
echo "Restored settings, DNS access, certificate, TVs, zones, schedules and standby screen."

if has_systemd; then
  systemctl start "$SERVICE"
  echo "Started $SERVICE."
fi
# Point the guest page name at this machine (and renew the certificate if due).
here="$(cd "$(dirname "$0")" && pwd)"
if [ -z "$ROOT" ] && [ -x "$here/hub-cert.sh" ]; then
  "$here/hub-cert.sh" || echo "Certificate/DNS step failed; the hub runs anyway. Re-run: sudo $here/hub-cert.sh"
fi
