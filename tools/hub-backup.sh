#!/usr/bin/env bash
# Backs up the hub to one file: settings, DNS access, certificate, TV names, zones,
# schedules, the standby screen, and the adb key the TVs trust (so a new hub can
# re-provision them from the admin page). With --apps, the TV and tablet apps the hub
# installs (to go back to them later); with --media, those and the video library too.
# evs-backup.timer runs it nightly (without media) and keeps the newest 14.
#
#   sudo /opt/evs-hub/hub-backup.sh                 settings and data (small)
#   sudo /opt/evs-hub/hub-backup.sh --apps          also the apps: a restore point to come back to
#   sudo /opt/evs-hub/hub-backup.sh --media         everything, e.g. to move to new hardware
#   sudo /opt/evs-hub/hub-backup.sh --to /mnt/nas   somewhere else than EVS_BACKUP_DIR
#
# Restore on a new or rebuilt hub:  sudo tools/install-hub.sh --restore <file>
# The file holds the DNS API key and the certificate's private key: keep it private.
set -euo pipefail
ROOT="${EVS_ROOT:-}"          # for testing: operate under another root
media="" apps="" dest=""
while [ $# -gt 0 ]; do
  case "$1" in
    --media) media=1; apps=1; shift ;;
    --apps) apps=1; shift ;;
    --to) dest="$2"; shift 2 ;;
    *) sed -n '2,14p' "$0"; exit 2 ;;
  esac
done

# Settings, read without executing anything (see hub-cert.sh).
setting() { sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" "$ROOT/etc/evs/hub.env" 2>/dev/null | tail -1 | tr -d '"'"'"; }
dest="${dest:-$(setting EVS_BACKUP_DIR)}"; dest="${dest:-$ROOT/var/backups/evs}"
keep="$(setting EVS_BACKUP_KEEP)"; keep="${keep:-14}"
[[ "$keep" =~ ^[0-9]+$ ]] || keep=14

[ -f "$ROOT/etc/evs/hub.env" ] || { echo "No hub here ($ROOT/etc/evs/hub.env missing)" >&2; exit 1; }
parts=(etc/evs var/lib/evs/data)
[ -d "$ROOT/var/lib/evs/acme" ] && parts+=(var/lib/evs/acme)
[ -f "$ROOT/var/lib/evs/.android/adbkey" ] && parts+=(var/lib/evs/.android)
[ -n "$media" ] && parts+=(var/lib/evs/media)
[ -n "$apps" ] && [ -d "$ROOT/var/lib/evs/apps" ] && parts+=(var/lib/evs/apps)

umask 077
mkdir -p "$dest"
kind="$(if [ -n "$media" ]; then echo full; elif [ -n "$apps" ]; then echo apps; else echo config; fi)"
file="$dest/evs-backup-$(hostname -s)-$(date +%Y%m%d-%H%M%S)-$kind.tar.gz"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp" "$file.part"' EXIT

# What this is, for the restore script and for people.
{
  echo "evs_backup=1"
  echo "created=$(date -Is)"
  echo "host=$(hostname)"
  echo "media=$([ -n "$media" ] && echo yes || echo no)"
  echo "apps=$([ -n "$apps" ] && echo yes || echo no)"
  echo "hub_version=$(cat "$ROOT/opt/evs-hub/VERSION" 2>/dev/null || echo unknown)"
} > "$tmp/EVS-BACKUP"

# The hub writes its files atomically, so a backup while it runs is consistent.
# update.env says where this machine's checkout is: it belongs to the machine, not the backup.
tar -czf "$file.part" --exclude=etc/evs/update.env -C "$tmp" EVS-BACKUP -C "${ROOT:-/}" "${parts[@]}"
mv "$file.part" "$file"
echo "Backup: $file ($(du -h "$file" | cut -f1))"

# Keep the newest $keep of each kind.
mapfile -t old < <(ls -1t "$dest"/evs-backup-*-"$kind".tar.gz 2>/dev/null | tail -n +"$((keep + 1))")
for f in "${old[@]}"; do rm -f -- "$f"; done
[ "${#old[@]}" -gt 0 ] && echo "Removed ${#old[@]} older $kind backup(s), keeping $keep."
exit 0
