#!/usr/bin/env bash
# Installs or updates the EVS hub on Ubuntu Server (22.04 or later), from this checkout.
# Runs as a systemd service that starts on boot and restarts if it stops.
#
#   sudo tools/install-hub.sh                     new hub, or update this one
#   sudo tools/install-hub.sh --restore <file>    replacement hub from a hub-backup.sh file
#
# Safe to run again to update: settings in /etc/evs and data in /var/lib/evs are kept.
#   /opt/evs-hub          the hub
#   /etc/evs/hub.env      settings (ports, guest page name)
#   /etc/evs/dns.env      DNS provider access for the certificate (root only)
#   /var/lib/evs          TV names, zones, schedules, standby screen, media library
set -euo pipefail
[ "$(id -u)" = 0 ] || exec sudo -- "$0" "$@"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
say() { printf '\n== %s\n' "$*"; }
restore=""
case "${1:-}" in
  "") ;;
  --restore) restore="$(realpath "${2:?--restore needs a backup file}")"; [ -f "$restore" ] || { echo "No such file: $2" >&2; exit 2; } ;;
  *) sed -n '2,13p' "$0"; exit 2 ;;
esac

say "Packages"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq openjdk-21-jdk-headless openssl curl ca-certificates python3 >/dev/null
echo "   Java $(java -version 2>&1 | head -1)"

# hub-cert.sh uses lego 4's command line; lego 5 changed it. Install the newest 4.x.
lego_major() { lego --version 2>/dev/null | grep -oE '[0-9]+\.[0-9]+\.[0-9]+' | head -1 | cut -d. -f1; }
if [ "$(lego_major)" != 4 ]; then
  say "lego 4 (Let's Encrypt client)"
  arch="$(dpkg --print-architecture)"   # amd64 or arm64
  tag="$(curl -fsSL 'https://api.github.com/repos/go-acme/lego/releases?per_page=100' 2>/dev/null \
    | grep -oE '"tag_name": *"v4\.[0-9]+\.[0-9]+"' | grep -oE 'v4\.[0-9]+\.[0-9]+' | sort -V | tail -1 || true)"
  tag="${tag:-v4.21.0}"
  if curl -fsSL "https://github.com/go-acme/lego/releases/download/$tag/lego_${tag}_linux_${arch}.tar.gz" \
      | tar -xz -C /usr/local/bin lego; then
    echo "   lego $tag from GitHub"
  else
    echo "   GitHub unreachable; using Ubuntu's (older) lego 4 package"
    rm -f /usr/local/bin/lego
    apt-get install -y -qq lego >/dev/null
  fi
  hash -r
fi
echo "   $(lego --version)"

say "User and folders"
id evs >/dev/null 2>&1 || useradd --system --home-dir /var/lib/evs --shell /usr/sbin/nologin evs
install -d -o evs -g evs /var/lib/evs /var/lib/evs/data /var/lib/evs/media
install -d -m 700 /var/lib/evs/acme
install -d -m 755 /etc/evs
[ -f /etc/evs/hub.env ] || install -m 644 "$REPO/deploy/hub.env.example" /etc/evs/hub.env
[ -f /etc/evs/dns.env ] || install -m 600 "$REPO/deploy/dns.env.example" /etc/evs/dns.env
echo "   settings: /etc/evs/hub.env, /etc/evs/dns.env"

say "Build"
builder="${SUDO_USER:-root}"
sudo -u "$builder" -H bash -c "cd '$REPO' && ./gradlew -q :hub-server:installDist"
rm -rf /opt/evs-hub.new
cp -r "$REPO/hub-server/build/install/hub-server" /opt/evs-hub.new
install -m 755 "$REPO/tools/hub-cert.sh" "$REPO/tools/dns-record.py" \
  "$REPO/tools/hub-backup.sh" "$REPO/tools/hub-restore.sh" /opt/evs-hub.new/
git -C "$REPO" describe --always --dirty --tags > /opt/evs-hub.new/VERSION 2>/dev/null || echo unknown > /opt/evs-hub.new/VERSION
rm -rf /opt/evs-hub.old; [ -d /opt/evs-hub ] && mv /opt/evs-hub /opt/evs-hub.old
mv /opt/evs-hub.new /opt/evs-hub

say "Services"
install -m 644 "$REPO"/deploy/evs-{hub.service,cert.service,cert.timer,backup.service,backup.timer} /etc/systemd/system/
systemctl daemon-reload
systemctl enable --quiet evs-hub.service evs-cert.timer evs-backup.timer
systemctl restart evs-hub.service
systemctl start evs-cert.timer evs-backup.timer

if [ -n "$restore" ]; then
  say "Restore"
  /opt/evs-hub/hub-restore.sh "$restore"
fi
sleep 3
if systemctl is-active --quiet evs-hub.service && curl -fsS "http://127.0.0.1:$(. /etc/evs/hub.env; echo "${EVS_PORT:-8080}")/health" >/dev/null; then
  echo "   evs-hub running"
else
  echo "   evs-hub did not start; see: journalctl -u evs-hub -n 50"; exit 1
fi

say "Next"
host="$(. /etc/evs/hub.env; echo "${EVS_PUBLIC_HOST:-}")"
ip="$(ip -4 route get 1.1.1.1 2>/dev/null | sed -n 's/.* src \([0-9.]*\).*/\1/p')"
echo "   This hub's address: ${ip:-unknown}. Reserve it in the router's DHCP so it never changes."
if [ -n "$host" ] && [ ! -f /etc/evs/tls/cert.pem ]; then
  cat <<EOF
   Guest page ($host):
   1. Fill in your DNS provider (Cloudflare or GoDaddy):  sudo nano /etc/evs/dns.env
   2. sudo /opt/evs-hub/hub-cert.sh --staging   (dry run: checks DNS access, changes nothing)
   3. sudo /opt/evs-hub/hub-cert.sh             (points $host at ${ip:-this hub}, gets the certificate)
   After that, renewal and the DNS record are kept up to date automatically.
EOF
else
  echo "   Done. Logs: journalctl -u evs-hub -f"
fi
