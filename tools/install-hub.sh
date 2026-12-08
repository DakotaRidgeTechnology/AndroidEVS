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
apt-get install -y -qq openjdk-21-jdk-headless openssl curl ca-certificates python3 adb >/dev/null
# AirPlay receivers for guests (UxPlay; Avahi announces them; GStreamer hands the video to
# the relay). Optional: the hub runs without them.
if apt-get install -y -qq uxplay avahi-daemon gstreamer1.0-rtsp gstreamer1.0-plugins-bad gstreamer1.0-plugins-good gstreamer1.0-plugins-ugly gstreamer1.0-libav >/dev/null; then
  systemctl enable --now --quiet avahi-daemon.service || true
  echo "   AirPlay receiver: $(uxplay -v 2>/dev/null | head -1)"
else
  echo "   AirPlay packages not available: AirPlay off"
fi
# HDMI inputs (USB capture cards): GStreamer's camera and sound sources, and v4l-utils
# (v4l2-ctl) for looking at a card by hand. Optional too.
apt-get install -y -qq gstreamer1.0-tools gstreamer1.0-plugins-base gstreamer1.0-plugins-good gstreamer1.0-plugins-ugly \
  gstreamer1.0-alsa gstreamer1.0-rtsp v4l-utils >/dev/null || echo "   HDMI input packages not available: HDMI inputs off"
echo "   Java $(java -version 2>&1 | head -1)"

# hub-cert.sh works with lego 5 and lego 4.
lego_major() { lego --version 2>/dev/null | grep -oE '[0-9]+\.[0-9]+\.[0-9]+' | head -1 | cut -d. -f1; }
if ! [[ "$(lego_major)" =~ ^[45]$ ]]; then
  say "lego (Let's Encrypt client)"
  arch="$(dpkg --print-architecture)"   # amd64 or arm64
  url="$(curl -fsSLI -o /dev/null -w '%{url_effective}' https://github.com/go-acme/lego/releases/latest || true)"
  tag="${url##*/}"
  if [[ "$tag" == v* ]] && curl -fsSL "https://github.com/go-acme/lego/releases/download/$tag/lego_${tag}_linux_${arch}.tar.gz" \
      | tar -xz -C /usr/local/bin lego; then
    echo "   lego $tag from GitHub"
  else
    echo "   GitHub unreachable; using Ubuntu's (older) lego package"
    rm -f /usr/local/bin/lego
    apt-get install -y -qq lego >/dev/null
  fi
  hash -r
fi
echo "   $(lego --version)"

# mediamtx: the live relay for guests' screen sharing. Only from GitHub; without it the
# hub runs and guests can still share videos, photos and links.
if ! [ -x /usr/local/bin/mediamtx ] || [ "${EVS_UPDATE_RELAY:-}" = 1 ]; then
  say "mediamtx (live relay)"
  arch="$(dpkg --print-architecture)"
  url="$(curl -fsSLI -o /dev/null -w '%{url_effective}' https://github.com/bluenviron/mediamtx/releases/latest || true)"
  tag="${url##*/}"
  got=""
  if [[ "$tag" == v* ]]; then
    for a in "$arch" "${arch/arm64/arm64v8}"; do
      if curl -fsSL "https://github.com/bluenviron/mediamtx/releases/download/$tag/mediamtx_${tag}_linux_${a}.tar.gz" \
          | tar -xz -C /usr/local/bin mediamtx 2>/dev/null; then got=1; break; fi
    done
  fi
  if [ -n "$got" ]; then echo "   mediamtx $tag"; else echo "   GitHub unreachable: screen sharing off until this is run again"; fi
fi

say "User and folders"
id evs >/dev/null 2>&1 || useradd --system --home-dir /var/lib/evs --shell /usr/sbin/nologin evs
# HDMI capture cards are video and sound devices.
usermod -aG video,audio evs
install -d -o evs -g evs /var/lib/evs /var/lib/evs/data /var/lib/evs/media /var/lib/evs/apps /var/lib/evs/provision-reports
# What the root helpers (hub-update.sh, hub-rename.sh) report to the admin page: root's folder,
# readable by the hub, so root never writes where the hub's own user could plant a link.
install -d -m 750 -g evs /var/log/evs
# The admin page re-provisions boxes with adb as the hub's user: give it the installer's adb
# key, which the boxes set up from this machine already trust (no prompt on the TV).
user_home="$(getent passwd "${SUDO_USER:-root}" | cut -d: -f6)"
if [ -f "$user_home/.android/adbkey" ]; then
  install -d -o evs -g evs -m 700 /var/lib/evs/.android
  install -o evs -g evs -m 600 "$user_home/.android/adbkey" /var/lib/evs/.android/adbkey
  [ -f "$user_home/.android/adbkey.pub" ] && install -o evs -g evs -m 644 "$user_home/.android/adbkey.pub" /var/lib/evs/.android/adbkey.pub
  echo "   adb key: shared with the hub (for re-provisioning from the admin page)"
fi
# The newest TV player and tablet app from the public apps-latest release (the admin page
# can update them later). If GitHub can't be reached, fall back to copies in dist/.
rel="https://github.com/DakotaRidgeTechnology/AndroidEVS/releases/download/apps-latest"
tmpapps="$(mktemp -d)"
if curl -fsSL -o "$tmpapps/tv-player.apk" "$rel/tv-player.apk" \
  && curl -fsSL -o "$tmpapps/controller-tablet.apk" "$rel/controller-tablet.apk"; then
  curl -fsSL -o "$tmpapps/BUILD.txt" "$rel/BUILD.txt" || rm -f "$tmpapps/BUILD.txt"
  curl -fsSL -o "$tmpapps/VERSION_CODE.txt" "$rel/VERSION_CODE.txt" || rm -f "$tmpapps/VERSION_CODE.txt"
  for f in tv-player.apk controller-tablet.apk BUILD.txt VERSION_CODE.txt; do
    if [ -f "$tmpapps/$f" ]; then install -o evs -g evs -m 644 "$tmpapps/$f" /var/lib/evs/apps/; fi
  done
  echo "   apps: latest build $(cat /var/lib/evs/apps/BUILD.txt 2>/dev/null || echo '(unknown)')"
else
  echo "   apps: couldn't download the latest build; use Apps & updates on the admin page"
  for f in tv-player.apk controller-tablet.apk; do
    if [ -f "$REPO/dist/$f" ] && [ ! -f "/var/lib/evs/apps/$f" ]; then install -o evs -g evs -m 644 "$REPO/dist/$f" /var/lib/evs/apps/; fi
  done
fi
rm -rf "$tmpapps"
install -d -m 700 /var/lib/evs/acme
install -d -m 755 /etc/evs
[ -f /etc/evs/hub.env ] || install -m 644 "$REPO/deploy/hub.env.example" /etc/evs/hub.env
[ -f /etc/evs/dns.env ] || install -m 600 "$REPO/deploy/dns.env.example" /etc/evs/dns.env
install -m 644 "$REPO/deploy/mediamtx.yml" /etc/evs/mediamtx.yml   # ours, not a setting: replaced on update
echo "   settings: /etc/evs/hub.env, /etc/evs/dns.env"

say "Build"
builder="${SUDO_USER:-root}"
sudo -u "$builder" -H bash -c "cd '$REPO' && ./gradlew -q :hub-server:installDist"
rm -rf /opt/evs-hub.new
cp -r "$REPO/hub-server/build/install/hub-server" /opt/evs-hub.new
install -m 755 "$REPO/tools/hub-cert.sh" "$REPO/tools/dns-record.py" \
  "$REPO/tools/hub-backup.sh" "$REPO/tools/hub-restore.sh" "$REPO/tools/hub-update.sh" \
  "$REPO/tools/hub-rollback.sh" "$REPO/tools/hub-rename.sh" /opt/evs-hub.new/
install -d /opt/evs-hub.new/tools/debloat
install -m 755 "$REPO/tools/provision-tv.sh" /opt/evs-hub.new/tools/
install -m 644 "$REPO"/tools/debloat/*.txt /opt/evs-hub.new/tools/debloat/
sudo -u "$builder" git -C "$REPO" describe --always --dirty --tags > /opt/evs-hub.new/VERSION 2>/dev/null || echo unknown > /opt/evs-hub.new/VERSION
# For "Update the hub" on the admin page: what this is, and where to update it from.
sudo -u "$builder" git -C "$REPO" rev-parse HEAD > /opt/evs-hub.new/COMMIT 2>/dev/null || rm -f /opt/evs-hub.new/COMMIT
# (During a rollback the checkout is on a past commit: the branch it came from.)
branch="$(sudo -u "$builder" git -C "$REPO" rev-parse --abbrev-ref HEAD 2>/dev/null || true)"
[ "$branch" = HEAD ] && branch="$(sudo -u "$builder" git -C "$REPO" config --get evs.rollbackBranch || true)"
if [ -n "$branch" ] && [ "$branch" != HEAD ]; then echo "$branch" > /opt/evs-hub.new/BRANCH; else rm -f /opt/evs-hub.new/BRANCH; fi
write_update_env() { printf 'REPO=%q\nOWNER=%q\n' "$REPO" "$builder" > /etc/evs/update.env; }
write_update_env
rm -rf /opt/evs-hub.old; [ -d /opt/evs-hub ] && mv /opt/evs-hub /opt/evs-hub.old
mv /opt/evs-hub.new /opt/evs-hub

say "Services"
install -m 644 "$REPO"/deploy/evs-{hub.service,relay.service,cert.service,cert.timer,backup.service,backup.timer,hub-update.service,hub-update.path,guest-name.service,guest-name.path} /etc/systemd/system/
systemctl daemon-reload
if [ -x /usr/local/bin/mediamtx ]; then
  systemctl enable --quiet evs-relay.service
  systemctl restart evs-relay.service
fi
systemctl enable --quiet evs-hub.service evs-cert.timer evs-backup.timer evs-hub-update.path evs-guest-name.path
rm -f /var/lib/evs/data/hub-update-requested   # (this run is the update)
systemctl start evs-hub-update.path evs-guest-name.path
systemctl restart evs-hub.service
systemctl start evs-cert.timer evs-backup.timer

if [ -n "$restore" ]; then
  say "Restore"
  /opt/evs-hub/hub-restore.sh "$restore"
  write_update_env   # this machine's checkout and user, not the old hub's
fi
sleep 3
if systemctl is-active --quiet evs-hub.service && curl -fsS "http://127.0.0.1:$(. /etc/evs/hub.env; echo "${EVS_PORT:-8080}")/health" >/dev/null; then
  echo "   evs-hub running"
else
  echo "   evs-hub did not start; see: journalctl -u evs-hub -n 50"; exit 1
fi
if [ -x /usr/local/bin/mediamtx ]; then
  if systemctl is-active --quiet evs-relay.service && curl -fsS http://127.0.0.1:9997/v3/paths/list >/dev/null; then
    echo "   evs-relay running (screen sharing)"
  else
    echo "   evs-relay did not start (screen sharing off); see: journalctl -u evs-relay -n 50"
  fi
fi

say "Next"
for i in 1 2 3 4 5; do [ -f /var/lib/evs/data/admin-setup-code ] || [ -f /var/lib/evs/data/admin.json ] && break; sleep 1; done
host="$(. /etc/evs/hub.env; echo "${EVS_PUBLIC_HOST:-}")"
ip="$(ip -4 route get 1.1.1.1 2>/dev/null | sed -n 's/.* src \([0-9.]*\).*/\1/p')"
echo "   This hub's address: ${ip:-unknown}. Reserve it in the router's DHCP so it never changes."
echo "   Admin page: http://${ip:-this-hub}:$(. /etc/evs/hub.env; echo "${EVS_PORT:-8080}")/admin"
if [ ! -f /var/lib/evs/data/admin.json ] && [ -f /var/lib/evs/data/admin-setup-code ]; then
  echo "   First visit asks for this setup code: $(cat /var/lib/evs/data/admin-setup-code)"
fi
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
