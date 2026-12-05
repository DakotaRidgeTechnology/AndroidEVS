#!/usr/bin/env python3
"""Keeps the guest page's DNS record pointed at this hub: an A record
EVS_PUBLIC_HOST -> the hub's LAN address, through the DNS provider's API.

Run by hub-cert.sh (daily) when EVS_DNS_RECORD=auto. Changes nothing when the record is
already right. Supports Cloudflare and GoDaddy; for other providers, set the record by hand.

Settings come from the environment (hub-cert.sh loads /etc/evs/hub.env and dns.env):
  EVS_PUBLIC_HOST, EVS_DNS_PROVIDER, the provider's API variables,
  EVS_LAN_IP (optional: the address to publish; found automatically otherwise).
  --dry-run: say what would change, change nothing.
"""
import ipaddress
import json
import os
import socket
import sys
import urllib.error
import urllib.request

TTL = 600


class Failed(Exception):
    pass


def lan_ip():
    override = os.environ.get("EVS_LAN_IP", "").strip()
    if override:
        ipaddress.IPv4Address(override)
        return override
    # The address of the interface that would carry traffic out: no packet is sent.
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.connect(("1.1.1.1", 53))
        return s.getsockname()[0]


def call(method, url, headers, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method,
                                 headers={**headers, "Content-Type": "application/json", "Accept": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            text = r.read().decode()
            return r.status, (json.loads(text) if text else None)
    except urllib.error.HTTPError as e:
        text = e.read().decode(errors="replace")
        try:
            return e.code, json.loads(text)
        except ValueError:
            return e.code, text


def candidates(host):
    """connect.a.example.com -> a.example.com, example.com (the zone is one of these)."""
    parts = host.split(".")
    return [".".join(parts[i:]) for i in range(1, len(parts) - 1)]


def cloudflare(host, ip, dry):
    token = os.environ.get("CLOUDFLARE_DNS_API_TOKEN") or os.environ.get("CF_DNS_API_TOKEN")
    if not token:
        raise Failed("CLOUDFLARE_DNS_API_TOKEN is empty in dns.env")
    api = os.environ.get("EVS_CLOUDFLARE_API", "https://api.cloudflare.com/client/v4")
    h = {"Authorization": f"Bearer {token}"}
    zone = None
    for name in candidates(host):
        st, body = call("GET", f"{api}/zones?name={name}", h)
        if st != 200:
            raise Failed(f"Cloudflare zone lookup: HTTP {st} {body} (the token needs Zone:Read and DNS:Edit)")
        if body.get("result"):
            zone = body["result"][0]["id"]
            break
    if not zone:
        raise Failed(f"no Cloudflare zone found for {host} with this token")
    st, body = call("GET", f"{api}/zones/{zone}/dns_records?type=A&name={host}", h)
    if st != 200:
        raise Failed(f"Cloudflare record lookup: HTTP {st} {body}")
    records = body.get("result") or []
    if len(records) == 1 and records[0]["content"] == ip:
        return f"{host} already points at {ip}"
    if dry:
        return f"would set {host} -> {ip} (now: {', '.join(r['content'] for r in records) or 'no record'})"
    record = {"type": "A", "name": host, "content": ip, "ttl": TTL, "proxied": False,
              "comment": "EVS hub guest page (set by the hub)"}
    if records:
        st, body = call("PUT", f"{api}/zones/{zone}/dns_records/{records[0]['id']}", h, record)
        for extra in records[1:]:
            call("DELETE", f"{api}/zones/{zone}/dns_records/{extra['id']}", h)
    else:
        st, body = call("POST", f"{api}/zones/{zone}/dns_records", h, record)
    if st not in (200, 201):
        raise Failed(f"Cloudflare update: HTTP {st} {body}")
    return f"set {host} -> {ip}"


def godaddy(host, ip, dry):
    key, secret = os.environ.get("GODADDY_API_KEY"), os.environ.get("GODADDY_API_SECRET")
    if not key or not secret:
        raise Failed("GODADDY_API_KEY / GODADDY_API_SECRET are empty in dns.env")
    api = os.environ.get("EVS_GODADDY_API", "https://api.godaddy.com")
    h = {"Authorization": f"sso-key {key}:{secret}"}
    domain = None
    for name in candidates(host):
        st, body = call("GET", f"{api}/v1/domains/{name}", h)
        if st == 200:
            domain = name
            break
        if st == 401:
            raise Failed(f"GoDaddy didn't accept the key (HTTP 401: {body}). Check GODADDY_API_KEY and "
                         "GODADDY_API_SECRET, and that the key was made for Production, not OTE.")
        if st == 403:
            raise Failed(f"GoDaddy refused API access (HTTP {st}: {body}). GoDaddy limits its API to some "
                         "accounts; see docs/NETWORK.md, 'GoDaddy without API access'.")
    if not domain:
        raise Failed(f"{host} is not under a domain in this GoDaddy account")
    sub = host[: -len(domain) - 1]
    url = f"{api}/v1/domains/{domain}/records/A/{sub}"
    st, body = call("GET", url, h)
    if st != 200:
        raise Failed(f"GoDaddy record lookup: HTTP {st} {body}")
    if len(body) == 1 and body[0].get("data") == ip:
        return f"{host} already points at {ip}"
    if dry:
        return f"would set {host} -> {ip} (now: {', '.join(r.get('data', '?') for r in body) or 'no record'})"
    st, body = call("PUT", url, h, [{"data": ip, "ttl": TTL}])
    if st != 200:
        raise Failed(f"GoDaddy update: HTTP {st} {body}")
    return f"set {host} -> {ip}"


def main():
    dry = "--dry-run" in sys.argv[1:]
    host = os.environ.get("EVS_PUBLIC_HOST", "").strip().rstrip(".").lower()
    provider = os.environ.get("EVS_DNS_PROVIDER", "").strip().lower()
    if not host:
        return 0
    try:
        ip = lan_ip()
        if not ipaddress.IPv4Address(ip).is_private:
            print(f"Note: {ip} is not a private address; publishing it anyway.")
        update = {"cloudflare": cloudflare, "godaddy": godaddy}.get(provider)
        if not update:
            print(f"DNS record: set {host} -> {ip} by hand at your DNS provider "
                  f"(automatic only for cloudflare and godaddy).")
            return 0
        print(f"DNS record: {update(host, ip, dry)}")
        return 0
    except (Failed, OSError, ValueError) as e:
        print(f"DNS record not updated: {e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
