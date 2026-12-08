# Network plan

The screens get their own network (a VLAN), as originally planned. This doc says what
goes where, which firewall rules to add, and how guests reach `connect.example.com`
without any port being opened to the internet.

## Three networks

| Network | What's on it | Can reach |
|---|---|---|
| **Screens** (e.g. VLAN 20, `10.20.0.0/24`) | Hub (fixed address, e.g. `10.20.0.10`), the 9 boxes (wired), the tablet (on a staff Wi-Fi name tied to this VLAN) | Internet; each other |
| **Guest Wi-Fi** | Visitors' phones and laptops | Internet; **the hub on TCP 443**, and **UDP+TCP 8189** for screen sharing |
| **Office** | Staff computers | Optional: the hub on TCP 8080, for admin |

Why a separate network:

* The admin page has a password, but the tablet's and the boxes' connection (port 8080)
  doesn't: any device that can reach it can control every TV, so only the screens network
  (and, optionally, the office) can reach it. Web pages can't use it: the hub refuses
  requests from other sites, so a guest's link on a screen or a site open in an office
  browser can't drive the hub.
* The tablet and boxes find the hub by themselves (mDNS works within one network).
* Guests can only reach the guest page. The hub serves nothing else on 443: the control
  API, the TV connections and the media library all answer 404 there (tested).
* Port 8189 carries a guest's shared screen to the relay. Nothing can be sent there without
  first going through the guest page (which checks the screen code): the relay accepts a
  new stream only when the hub asks for it.

Every box and the hub should be on **wired gigabit**. Each box playing 4K from the hub
uses about 25 Mbps (ten use about 250 Mbps); a gigabit switch has plenty of room. Give the hub a DHCP
reservation so its address never changes: the DNS record below points at it.

## Firewall rules

In this order, on the router or firewall that joins the networks:

| # | From | To | Port | Action |
|---|---|---|---|---|
| 1 | Guest | Hub (`10.20.0.10`) | TCP 443 | Allow |
| 1b | Guest | Hub | UDP 8189, TCP 8189 | Allow (screen sharing: the video itself) |
| 1c | Guest | Hub | TCP and UDP 7000–7099 | Allow (AirPlay; also needs the mDNS reflector below) |
| 2 | Guest | Screens network | any | Block |
| 3 | Office | Hub | TCP 8080 | Allow (optional) |
| 4 | Office | Screens network | any | Block |
| 5 | Screens | Office, Guest | any | Block (replies to allowed traffic still pass) |
| 6 | Screens | Internet | any | Allow |

**No port forwarding from the internet.** The certificate is obtained by DNS (below),
so nothing outside ever connects in.

If the tablet has to stay on office Wi-Fi rather than the screens Wi-Fi, keep rule 3 and set
the hub address on the tablet by hand (*More → Hub and this tablet…* on the dashboard). Automatic discovery
doesn't cross networks.

## The guest page name: `connect.example.com`

**DNS record.** The public DNS holds an A record `connect.example.com → <hub's LAN address>`,
for example `10.20.0.10`. **You don't need to know the address in advance:** with
Cloudflare or GoDaddy, `hub-cert.sh` creates the record from the hub's own address and
checks it daily (`EVS_DNS_RECORD=auto` in `dns.env`). Still reserve the hub's address in
the router's DHCP, so guests' phones never hold a stale one. With other DNS providers,
add the record by hand; `install-hub.sh` prints the address.

* It works for every guest device, including phones that use their own DNS (Android's
  Private DNS, iCloud Private Relay, a browser's secure DNS) and ignore the router's.
* It reveals only a private address that nothing on the internet can reach.
* Some routers drop DNS answers that point at private addresses ("DNS rebinding
  protection"). If the page doesn't load on guest Wi-Fi, add an exception for
  `connect.example.com` (dnsmasq: `rebind-domain-ok=/connect.example.com/`; pfSense and
  OPNsense: *Private domains* / *rebind exceptions*; other routers have a similar setting).

A local-only DNS entry on the router is not enough by itself, because of the
private-DNS phones above.

**Certificate.** Let's Encrypt with a DNS-01 challenge, renewed automatically:

1. `tools/hub-cert.sh` asks Let's Encrypt for a certificate for the name.
2. It adds a TXT record `_acme-challenge.connect.example.com` through your DNS provider's
   API.
3. Let's Encrypt checks the record, issues the certificate, and the record is removed.

The hub only makes outgoing HTTPS connections: to Let's Encrypt and to the DNS
provider. The certificate is checked daily, renewed 30 days before it expires (they last
90 days), and the hub restarts to load it, which takes a few seconds; the TVs keep playing
and reconnect. Certificates are logged publicly (Certificate Transparency), so the name
`connect.example.com` becomes visible; nothing else about the setup does.

The name and the provider are independent: `example.com` can be at GoDaddy and a test
domain at Cloudflare. Each hub's `dns.env` names the provider of its own name.

**Changing the name later.**

1. Edit `EVS_PUBLIC_HOST` in `/etc/evs/hub.env`.
2. Add the new name's DNS record.
3. Run `sudo /opt/evs-hub/hub-cert.sh`. It gets a certificate for the new name and
   restarts the hub.

To turn the guest page off, leave `EVS_PUBLIC_HOST` empty.

## GoDaddy without API access

GoDaddy only allows its DNS API on some accounts (in 2024 it limited the API to larger
accounts). If `hub-cert.sh --staging` stops with *GoDaddy refused API access*, keep the
domain at GoDaddy and let a free Cloudflare zone answer the certificate challenge instead.
This is a one-time setup and nothing moves:

1. Use any domain already on Cloudflare (the free plan is enough), e.g. your test
   domain, here `example-test.com`.
2. In GoDaddy's DNS for `example.com`, add two records by hand, once:

   | Type | Name | Value |
   |---|---|---|
   | A | `connect` | the hub's address (reserve it in DHCP) |
   | CNAME | `_acme-challenge.connect` | `_acme-challenge.connect-example-com.example-test.com` |

3. In `/etc/evs/dns.env`: `EVS_DNS_PROVIDER=cloudflare`, a Cloudflare token for
   `example-test.com`, and `EVS_DNS_RECORD=off` (the A record lives at GoDaddy).

Let's Encrypt follows the CNAME, so the challenge TXT record is written in Cloudflare and
renewals stay automatic. The certificate is still for `connect.example.com`.

## AirPlay from guests' iPhones, iPads and Macs

The hub runs an AirPlay receiver for each zone open to guests, named after the zone
("Perimeter", "Conference room"); the phone asks for the code shown on the screens. For a
phone on the guest Wi-Fi to see them in *Screen Mirroring*:

* turn on the router's **mDNS reflector** ("mDNS" / "Bonjour gateway"; pfSense/OPNsense:
  Avahi) between the guest and screens networks, and
* allow **Guest → hub, TCP and UDP 7000–7099** (rule 1c). Zone *n* in the zone list uses
  ports 7000+10*n* to 7002+10*n*.

On one network (as while testing) neither is needed.

## Guest casting with Chromecast

Casting from a phone to one box (e.g. the conference room) needs the phone to *find*
the box and *connect* to it. Across networks, that means:

* an **mDNS reflector** between the guest and screens networks (most routers: an
  "mDNS" / "multicast DNS" / "Bonjour gateway" switch; pfSense/OPNsense: Avahi), and
* a firewall rule above rule 2: **Guest → conference room box, TCP 8008–8009 and 8443,
  allow**, for that one box only. Mirroring a whole Android screen also needs UDP
  32768–61000 to that box.

Guests could then cast to that box, and see it in their Cast menu, but nothing else. It's
optional: the guest page will cover sharing to any zone (screen, video or link) without
touching the boxes' Cast settings, and works the same on every phone and laptop.
To see how a box behaves before deciding, enable it for the conference room box only.

## Other layouts considered

* **Everything on the office network.** Simplest wiring, discovery just works, but
  anyone on the office network can control the TVs until the hub has a login. Fine for
  a first test with the first box or two; move to the screens network before going live.
* **Screens on the guest network.** No: every visitor could control the TVs.
