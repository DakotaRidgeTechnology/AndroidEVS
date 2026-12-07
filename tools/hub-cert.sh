#!/usr/bin/env bash
# Gets and renews the guest page's HTTPS certificate from Let's Encrypt with a DNS-01
# challenge: ownership is proven by a TXT record added through the DNS provider's API,
# so no port is ever opened to the internet. evs-cert.timer runs this daily; it does
# nothing until the certificate is due for renewal. Works with lego 5 (and lego 4).
#
#   sudo /opt/evs-hub/hub-cert.sh             get or renew; restart the hub if it changed
#   sudo /opt/evs-hub/hub-cert.sh --staging   try against Let's Encrypt's test service first
#   sudo /opt/evs-hub/hub-cert.sh --force     get a new certificate now
#   ... --host NAME                           for NAME instead of EVS_PUBLIC_HOST (hub-rename.sh)
#
# Settings: EVS_PUBLIC_HOST etc. in /etc/evs/hub.env, provider access in /etc/evs/dns.env.
# With EVS_DNS_RECORD=auto (Cloudflare, GoDaddy) it also keeps the name's A record
# pointed at this hub's LAN address, so the address never has to be typed in anywhere.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
CONF_DIR="${EVS_CONF_DIR:-/etc/evs}"
STATE_DIR="${EVS_ACME_DIR:-/var/lib/evs/acme}"
LEGO="${EVS_LEGO:-lego}"
GROUP="${EVS_GROUP:-evs}"
SERVICE="${EVS_SERVICE:-evs-hub.service}"

staging="" force="" host_override=""
while [ $# -gt 0 ]; do
  case "$1" in
    --staging) staging=1 ;;
    --force) force=1 ;;
    --host) shift; host_override="${1:-}"; [ -n "$host_override" ] || { echo "--host needs a name" >&2; exit 2; } ;;
    *) sed -n '2,13p' "$0"; exit 2 ;;
  esac
  shift
done

# Read KEY=value lines the way systemd's EnvironmentFile does: nothing is executed.
load() {
  local line k v
  while IFS= read -r line || [ -n "$line" ]; do
    [[ "$line" =~ ^[[:space:]]*(#|$) ]] && continue
    k="${line%%=*}"; v="${line#*=}"
    k="${k//[[:space:]]/}"
    [[ "$k" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]] || { echo "$1: can't read line: $line" >&2; exit 1; }
    v="${v#"${v%%[![:space:]]*}"}"; v="${v%"${v##*[![:space:]]}"}"
    [[ "$v" =~ ^\"(.*)\"$ || "$v" =~ ^\'(.*)\'$ ]] && v="${BASH_REMATCH[1]}"
    export "$k=$v"
  done < "$1"
}
load "$CONF_DIR/hub.env"
[ -r "$CONF_DIR/dns.env" ] || { echo "Can't read $CONF_DIR/dns.env (run as root)" >&2; exit 1; }
load "$CONF_DIR/dns.env"
[ -n "$host_override" ] && export EVS_PUBLIC_HOST="$host_override"

HOST="${EVS_PUBLIC_HOST:-}"
if [ -z "$HOST" ]; then echo "EVS_PUBLIC_HOST is empty in $CONF_DIR/hub.env: guest page off, nothing to do."; exit 0; fi
[[ "$HOST" =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ && "$HOST" == *.* ]] || { echo "EVS_PUBLIC_HOST '$HOST' is not a host name" >&2; exit 1; }
PROVIDER="${EVS_DNS_PROVIDER:?set EVS_DNS_PROVIDER in $CONF_DIR/dns.env}"
CERT="${EVS_TLS_CERT:-$CONF_DIR/tls/cert.pem}"
KEY="${EVS_TLS_KEY:-$CONF_DIR/tls/key.pem}"
command -v "$LEGO" >/dev/null || { echo "lego is not installed: run tools/install-hub.sh again" >&2; exit 1; }
lego_version="$("$LEGO" --version 2>/dev/null | grep -oE '[0-9]+\.[0-9]+\.[0-9]+' | head -1)"
major="${lego_version%%.*}"
case "$major" in
  4|5) ;;
  *) echo "lego ${lego_version:-?} is not supported (4.x or 5.x needed)" >&2; exit 1 ;;
esac

server="${EVS_ACME_SERVER:-}"
if [ -n "$staging" ]; then
  server="https://acme-staging-v02.api.letsencrypt.org/directory"
  STATE_DIR="$STATE_DIR/staging"
fi

# Shared by lego 4 (global flags) and lego 5 (flags of "run").
args=(--path "$STATE_DIR" --accept-tos --dns "$PROVIDER" --domains "$HOST")
[ -n "${EVS_ACME_EMAIL:-}" ] && args+=(--email "$EVS_ACME_EMAIL")
[ -n "$server" ] && args+=(--server "$server")
# Check the TXT record through public resolvers, not a local DNS that may answer the
# name with the hub's LAN address (split DNS).
args+=(--dns.resolvers "${EVS_DNS_RESOLVERS:-1.1.1.1:53}")

tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT

# The name -> this hub's address. Not needed for the certificate, only for guests.
if [ "${EVS_DNS_RECORD:-auto}" = auto ]; then
  python3 "$HERE/dns-record.py" ${staging:+--dry-run} || echo "(continuing: the certificate doesn't depend on it)"
fi

umask 077
mkdir -p "$STATE_DIR"
# lego names the files after the certificate; find them wherever this version keeps them.
# The staging (test) data lives in $STATE_DIR/staging: never pick it up for the real one.
find_file() {
  find "$STATE_DIR" \( -path "$STATE_DIR/staging" -prune \) -o -type f -name "$HOST.$1" -printf '%T@ %p\n' 2>/dev/null \
    | sort -n | tail -1 | cut -d' ' -f2-
}

if [ "$major" = 5 ]; then
  # lego 5: "run" gets a certificate or renews it when due (it picks the date itself).
  # "lego migrate" (for lego 4 data) asks for confirmation, so it isn't run here: if lego 5
  # can't use old data it just gets a new certificate, which is harmless.
  cmd=(run "${args[@]}" --key-type EC384 --cert.name "$HOST")
  [ -n "$force" ] && cmd+=(--renew-force)
  # Run by hand: no random pause before a renewal (the daily timer keeps it).
  [ -t 1 ] && cmd+=(--no-random-sleep)
  [ -n "$(find_file crt)" ] || echo "Requesting a certificate for $HOST via $PROVIDER DNS (takes 1-3 minutes)..."
else
  if [ -n "$(find_file crt)" ] && [ -z "$force" ]; then
    cmd=("${args[@]}" --key-type ec384 renew --days 30)
  else
    echo "Requesting a certificate for $HOST via $PROVIDER DNS (takes 1-3 minutes)..."
    cmd=("${args[@]}" --key-type ec384 run)
  fi
fi
if ! "$LEGO" "${cmd[@]}" 2>&1 | tee "$tmp/lego.log"; then
  if [ "$PROVIDER" = godaddy ] && grep -qiE "ACCESS_DENIED|not allowed access" "$tmp/lego.log"; then
    echo >&2
    echo "GoDaddy refused API access. GoDaddy only allows its DNS API on some accounts." >&2
    echo "Use the one-time CNAME setup instead: docs/NETWORK.md, 'GoDaddy without API access'." >&2
  elif [ "$PROVIDER" = godaddy ] && grep -qiE "UNABLE_TO_AUTHENTICATE|401" "$tmp/lego.log"; then
    echo "GoDaddy didn't accept the key: check GODADDY_API_KEY/SECRET (Production key, not OTE)." >&2
  fi
  exit 1
fi
crt="$(find_file crt)"; keyfile="$(find_file key)"
[ -n "$crt" ] && [ -n "$keyfile" ] || { echo "lego finished but no $HOST.crt/.key under $STATE_DIR" >&2; exit 1; }

if [ -n "$staging" ]; then
  echo "Staging certificate OK (not trusted by browsers, not installed). Now run without --staging."
  exit 0
fi

# Install where the hub reads it: the chain as is, the key as PKCS#8.
cp "$crt" "$tmp/cert.pem"
openssl pkey -in "$keyfile" -out "$tmp/key.pem"
expires="$(openssl x509 -noout -enddate -in "$tmp/cert.pem" | cut -d= -f2)"
if cmp -s "$tmp/cert.pem" "$CERT" && cmp -s "$tmp/key.pem" "$KEY"; then
  echo "Certificate for $HOST unchanged (expires $expires)."
  exit 0
fi
getent group "$GROUP" >/dev/null || GROUP="$(id -gn)"
install -d -m 750 -g "$GROUP" "$(dirname "$CERT")" "$(dirname "$KEY")"
install -m 644 -g "$GROUP" "$tmp/cert.pem" "$CERT"
install -m 640 -g "$GROUP" "$tmp/key.pem" "$KEY"
echo "Installed certificate for $HOST (expires $expires)."

if command -v systemctl >/dev/null && systemctl is-active --quiet "$SERVICE" 2>/dev/null; then
  systemctl restart "$SERVICE"   # the TVs and tablet reconnect within seconds
  echo "Restarted $SERVICE."
fi
