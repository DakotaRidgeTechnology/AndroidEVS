# Network plan

The screens get their own network (a VLAN), as originally planned. This doc says what
goes where, which firewall rules to add, and how guests reach `connect.example.com`
without any port being opened to the internet.

## Three networks

| Network | What's on it | Can reach |
|---|---|---|
| **Screens** (e.g. VLAN 20, `10.20.0.0/24`) | Hub (fixed address, e.g. `10.20.0.10`), the 9 boxes (wired), the tablet (on a staff Wi-Fi name tied to this VLAN) | Internet; each other |
| **Guest Wi-Fi** | Visitors' phones and laptops | Internet; **the hub on TCP 443 only** |
| **Office** | Staff computers | Optional: the hub on TCP 8080, for admin |

Why a separate network:

* The hub has no login yet. Anyone who can reach port 8080 can control every TV, so only
  the screens network (and, optionally, the office) can reach it.
* The tablet and boxes find the hub by themselves (mDNS works within one network).
* Guests can only reach the guest page. The hub serves nothing else on 443: the control
  API, the TV connections and the media library all answer 404 there (tested).

Every box and the hub should be on **wired gigabit**. Nine boxes playing 4K from the hub
use about 225 Mbps in total; a gigabit switch has plenty of room. Give the hub a DHCP
reservation so its address never changes: the DNS record below points at it.

## Firewall rules

In this order, on the router or firewall that joins the networks:

| # | From | To | Port | Action |
|---|---|---|---|---|
| 1 | Guest | Hub (`10.20.0.10`) | TCP 443 | Allow |
| 2 | Guest | Screens network | any | Block |
| 3 | Office | Hub | TCP 8080 | Allow (optional) |
| 4 | Office | Screens network | any | Block |
| 5 | Screens | Office, Guest | any | Block (replies to allowed traffic still pass) |
| 6 | Screens | Internet | any | Allow |

**No port forwarding from the internet.** The certificate is obtained by DNS (below),
so nothing outside ever connects in.

If the tablet has to stay on office Wi-Fi rather than the screens Wi-Fi, keep rule 3 and set
the hub address on the tablet by hand (*Hub…* on the dashboard). Automatic discovery
doesn't cross networks.

## The guest page name: `connect.example.com`

**DNS record.** In the public DNS for `example.com`, add an A record:
`connect.example.com → 10.20.0.10` (the hub's private address).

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

**Changing the name later.**

1. Edit `EVS_PUBLIC_HOST` in `/etc/evs/hub.env`.
2. Add the new name's DNS record.
3. Run `sudo /opt/evs-hub/hub-cert.sh`. It gets a certificate for the new name and
   restarts the hub.

To turn the guest page off, leave `EVS_PUBLIC_HOST` empty.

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
