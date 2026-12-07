# AndroidEVS — plan

Inexpensive Google TV boxes (wired Ethernet), one per TV, controlled from an Android
tablet, giving an "enterprise" video-sharing experience without enterprise hardware. Any
number of TVs, grouped into zones; the zones to start with (renamed, added or removed on
the admin page):

| Zone | Typical behaviour |
|---|---|
| Perimeter | Synced loop of the company's content on a schedule (the showcase) |
| Front desk | Welcome / branding loop; tablet can take it over |
| Conference room | On demand from the tablet; guests cast here |

## Core decision: our own player app, not Chromecast

Google Cast cannot sync video across devices (cast groups sync audio only), and Android
will not let one app capture another app's screen without on-TV consent each time.
So every TV runs **EVS Player**, which only plays what the hub tells it. That makes
frame-level sync and an accurate dashboard possible. Built-in Chromecast stays available
for guests.

## Architecture

```
Tablet (EVS Control) ──WebSocket──► Hub (always-on box) ◄──WebSocket── N × EVS Player
                                    • media library (/media, range requests)
                                    • fleet, zones, assignments
                                    • hub clock for sync
                                    • schedules, guest share portal (planned)
```

* Hub advertises itself over mDNS as `_evshub._tcp`; apps find it with no setup.
  Fallback: set the address by hand (see README).
* Tablet only issues commands. The show keeps running with the tablet off.

## Sync design

1. Each TV estimates `hub clock − local clock` NTP-style (`ClockSync`).
2. For synced content the hub picks `startAtHubMs = now + 2 s` and sends the same
   instant to every target TV; each preloads, seeks, and starts on that instant.
3. Once a second each TV compares its position with the schedule: drift over 25 ms is
   corrected by changing speed by up to 5%; over 750 ms by seeking. Loops are handled
   modulo the video length.

Expected accuracy on wired Ethernet: within a few frames for hub files and direct video
URLs. YouTube plays in YouTube's own player on each screen, kept on the hub's clock
through its player API (within about 0.1 s, a few seconds after the start); web pages are not time-based.

## Content sources

| Source | How it plays | Synced across TVs |
|---|---|---|
| Client video files | Hub library → ExoPlayer, cached on each TV (planned) | Yes, frame-level |
| Direct video URLs (MP4/HLS/DASH) | ExoPlayer | Yes |
| YouTube | Official embedded player in a WebView, timed through the IFrame API (stays within YouTube's terms; ads can't be removed and pause the sync) | ~0.1 s |
| Web pages | Full-screen WebView | n/a |

## Guest sharing

* **Single TV:** the box's built-in Chromecast. When something else takes the screen the
  player tells the hub, and the dashboard shows "Another app is on screen".
* **"Perimeter" (all 7):** cannot appear in the phone's Cast menu (Cast devices need
  Google-issued certificates). Instead, a **guest share page** on the hub, reached by
  QR code:
  * laptop screen/tab share → WebRTC to the hub → relayed to all 7 TVs (LiveKit, self-hosted);
    ~0.3–0.5 s behind the laptop, TVs within a fraction of a second of each other;
  * upload a video/photo → hub library → synced playback;
  * paste/share a YouTube or web link (installable as a PWA share target on Android).
  * Tablet can require approval, set time limits, and take the Perimeter back in one tap.
* Browser screen sharing needs HTTPS: the page is at `https://connect.example.com` (a
  setting), served by the hub on 443 with a Let's Encrypt certificate obtained by DNS
  challenge. No inbound ports. **Done:** listener, certificate automation, guest-only port.
* Guests are on their own Wi-Fi and reach only the hub's 443. Chromecast to the conference
  room box across networks is optional (mDNS reflector + one rule): see
  [NETWORK.md](NETWORK.md).

## Decisions so far

| Question | Decision |
|---|---|
| Google account on the boxes | None: set up as *Basic TV*, developer options on, provisioned as device owner and de-bloated by script |
| Display hours | Set per zone on the tablet (*Display schedule…*), plus manual on/off; zones are editable |
| Network | Own VLAN for hub, boxes and tablet; guest Wi-Fi separate, allowed only to the hub's 443 ([NETWORK.md](NETWORK.md)) |
| Content | MP4: HEVC 4K or H.264 1080p, 30 fps (README *Content*); hub-side conversion planned |
| Hub OS | Ubuntu Server, installed by `tools/install-hub.sh` as a systemd service |
| Guest page name | `connect.example.com` (an example), changeable in `/etc/evs/hub.env`; Let's Encrypt DNS-01, renewed daily by timer; Cloudflare and GoDaddy also get the A record set automatically |

## Hub hardware

Use a **mini PC**: Intel N100/N150 class, 16 GB RAM, 256–512 GB NVMe SSD, gigabit
Ethernet (about $150–220), running Ubuntu Server. Set *power on after AC loss* in the BIOS.

* Uploaded videos will need converting to formats every box plays smoothly. The N100's
  hardware video encoder does that quickly; a Raspberry Pi 5 has no hardware encoder.
* Storage: the media library on an SSD, not an SD card that can corrupt on power loss.
* Headroom for the guest-sharing relay (WebRTC) and future features.
* Power is similar to a Pi (6–10 W idle). A Pi 5 with an NVMe hat would run the core hub
  but leaves no room for conversion or screen-share relaying.

## Modules

| Module | What |
|---|---|
| `:protocol` | Messages, `ClockSync`, `HubConnection` (reconnecting client), `ContentParser`. Kotlin/JVM, used by everything. |
| `:hub-server` | Ktor server: `/ws`, `/media`, `/api/fleet`, mDNS advert, TV zone assignments in `data/tv-assignments.json`. |
| `:tv-player` | Android TV app: boot start, hub discovery, synced ExoPlayer, WebView for YouTube/web, status reports. |
| `:controller-tablet` | Tablet app: TVs grouped by zone, send to zone/selected TVs, move/copy, stop, assign zones, Android share target. |

## Phases

| # | Phase | Status |
|---|---|---|
| 0 | Hardware spike on 1–2 onn Pro boxes: boot start, staying in front, 4K playback, measure sync drift | **Next — needs the hardware** |
| 1 | Hub + player basics: discovery, play on command, status | Scaffolded |
| 2 | Tablet dashboard: zones, send, move, stop, assign | Scaffolded |
| 3 | Sync engine | First version in place; tune on hardware |
| 4 | Live thumbnails on the dashboard (player captures its own video surface) | Planned |
| 5 | Scenes and schedules ("Client visit", "Normal day"), playlists, per-TV caching | Done: playlists (in step across videos), scenes with times, copies of the library on each box; also overlays (name + QR), sound/mute over HDMI-CEC, offline alerts |
| 6 | Guest share portal + WebRTC relay to Perimeter | Portal done: screen code, per-zone guest setting, upload and link sharing, browser screen share via mediamtx relay, AirPlay mirroring (UxPlay) with sound |
| 6b | Admin web page (screens, zones, guests, logo, colours, app updates, re-provisioning) | Done |
| 7 | Hardening: device-owner kiosk mode, watchdog, return-to-player after casts, fleet install script, auth on the hub | Planned |

## Risks to settle in phase 0

* **Staying in front.** Google TV makes replacing the home screen hard. Best option:
  provision each box as *device owner* via adb on a fresh reset (enables lock-task
  mode and returning to the player after a guest cast). Must be proven on the onn Pro.
* **Background start after boot** needs `SYSTEM_ALERT_WINDOW` granted by adb (see README).
* **Hub security.** The hub trusts everyone who can reach port 8080; the screens VLAN and
  firewall rules (NETWORK.md) are what keep guests out. Guests reach only 443, which
  serves only the guest page. A pairing token for the tablet is still worth adding.
