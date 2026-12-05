# AndroidEVS

Synced video and screen control for nine onn 4K Pro Google TV boxes, run from an Android
tablet. Zones: Perimeter (7), Front desk (1), Conference room (1).
See **[docs/PLAN.md](docs/PLAN.md)** for the design and roadmap.

## Build

Requires JDK 21 and the Android SDK (platform 37.1, build tools 36.0.0).

```bash
./gradlew :protocol:test :hub-server:test        # JVM tests
./gradlew :tv-player:assembleDebug :controller-tablet:assembleDebug
```

## Install the hub (Ubuntu Server)

On the mini PC, with this repo checked out:

```bash
sudo tools/install-hub.sh
```

It installs Java and the Let's Encrypt client (lego), builds the hub, and runs it as the
`evs-hub` service (starts on boot, restarts if it stops). Run it again to update; settings
and data are kept.

| Where | What |
|---|---|
| `/etc/evs/hub.env` | Settings below; `sudo systemctl restart evs-hub` after editing |
| `/etc/evs/dns.env` | DNS provider access for the certificate (root only) |
| `/var/lib/evs/media` | Video library: files here play on the TVs by name (type `reel.mp4` on the tablet) |
| `/var/lib/evs/data` | TV names, zones, schedules, standby screen |
| `journalctl -u evs-hub -f` | Logs |

| Setting | Default | |
|---|---|---|
| `EVS_PORT` | `8080` | LAN port for the TVs and tablet |
| `EVS_MEDIA_DIR` | `./media` | Video files served at `/media/…` |
| `EVS_DATA_DIR` | `./data` | TV names and zones |
| `EVS_MDNS` | on | `off` disables the LAN advertisement |
| `EVS_PUBLIC_HOST` | (none) | Guest page name, e.g. `connect.example.com`; empty = off |
| `EVS_HTTPS_PORT` | `443` | Guest page port; serves only the guest page |
| `EVS_TLS_CERT`, `EVS_TLS_KEY` | `/etc/evs/tls/…` | Kept up to date by `hub-cert.sh` |

### Guest page and its certificate

Guests open `https://connect.example.com` (the name is a setting). The certificate comes
from Let's Encrypt by **DNS challenge**: no port is opened to the internet. Network
layout, DNS record and firewall rules: **[docs/NETWORK.md](docs/NETWORK.md)**.

1. Put your DNS provider and an API key in `/etc/evs/dns.env`. **Cloudflare** and
   **GoDaddy** are filled in for; any of [lego's ~150 providers](https://go-acme.github.io/lego/dns/)
   works for the certificate.
2. `sudo /opt/evs-hub/hub-cert.sh --staging`: a dry run against Let's Encrypt's test
   service that checks the DNS access and changes nothing.
3. `sudo /opt/evs-hub/hub-cert.sh`: points the name at the hub's LAN address (Cloudflare,
   GoDaddy; others by hand) and gets the certificate. From then on the daily
   `evs-cert.timer` renews it, restarts the hub to load it, and keeps the record correct.

GoDaddy only allows its API on some accounts. If it refuses, a one-time CNAME to a free
Cloudflare zone keeps everything automatic: see NETWORK.md, *GoDaddy without API access*.

The page itself is a placeholder until the share portal is built (see PLAN, phase 6).

For development, without installing: `./gradlew :hub-server:run`, or
`./gradlew :hub-server:installDist && hub-server/build/install/hub-server/bin/hub-server`.

## Content: formats and storage

| | Recommended |
|---|---|
| Container | MP4 (`.mp4`), with *faststart* so playback begins at once |
| Video | **4K TVs:** HEVC (H.265), 3840×2160, 30 fps, 15–25 Mbps. **Safe default:** H.264, 1920×1080, 30 fps, 8–10 Mbps (the TVs upscale it well) |
| Audio | AAC stereo, or none for a silent wall |
| Loops | Cut the end to meet the start; the 7 Perimeter TVs stay in sync across loops |

The onn 4K Pro decodes H.264, HEVC, VP9 and AV1 in hardware; `tools/hw-check.sh`
confirms it on the first box. Synced playback is most reliable with files from the hub
(rather than YouTube).

**Storage:** 4K HEVC at 20 Mbps is about 9 GB per hour; 1080p H.264 at 8 Mbps about
3.6 GB per hour. A typical library of a few hours of loops fits in under 50 GB, so a
256 GB SSD is plenty and 512 GB leaves room to keep originals beside converted copies.

Until the hub converts uploads by itself (planned), convert with ffmpeg:

```bash
# 4K HEVC
ffmpeg -i input.mov -c:v libx265 -crf 22 -preset medium -tag:v hvc1 -r 30 \
       -c:a aac -b:a 160k -movflags +faststart reel-4k.mp4
# 1080p H.264
ffmpeg -i input.mov -vf scale=1920:-2 -c:v libx264 -crf 20 -preset slow -r 30 \
       -c:a aac -b:a 160k -movflags +faststart reel-1080p.mp4
```

## Set up a TV (onn 4K Pro)

Each box takes about five minutes.

1. **Factory reset** the box (Settings → System → About → Reset), and on the setup
   screen choose **Set up basic TV**. Don't sign in to a Google account: with no account
   the Play Store can't install or update anything, and the player can take over as
   device owner (kiosk mode).
2. Turn on developer access: Settings → System → About → click *Android TV OS build*
   7 times, then Settings → System → Developer options → **USB debugging** on. Note the
   box's IP address (Settings → Network & Internet).
3. From a computer on the same network, in this repo:
   ```bash
   ./gradlew :tv-player:assembleDebug
   tools/provision-tv.sh 192.168.1.51 --name "Perimeter 1"
   ```
   Accept the "Allow USB debugging?" prompt on the TV the first time. The script:
   * installs the player and compiles it ahead of time for fast start;
   * makes the player **device owner**: it becomes the home screen (no Google TV
     launcher, no ads), system updates only install 02:00–04:00, the screen never
     sleeps and there is no lock screen;
   * turns off the screensaver/ambient mode, sleep timers, most animations, and Wi-Fi
     (Ethernet only); sets the name guests see when casting;
   * **de-bloats**: disables everything in `tools/debloat/disable.txt` (Google TV home,
     recommendations, Assistant, Play Store, preinstalled streaming apps…) and never
     touches `tools/debloat/keep.txt` (Chromecast built-in, Play services, WebView,
     YouTube for guest casting, Settings…). Nothing is deleted;
   * verifies the result and writes a report to `provision-reports/`, listing anything
     still enabled that isn't on the keep list. Send the first box's report back so
     the lists can be tuned for the onn firmware.
4. Re-run the script after the first reboot: the stock home screen is only disabled
   once the player is confirmed as home. Running it again is always safe.
5. On the tablet, tap **Edit layout**, tap the new TV (under *Unassigned*), name it and
   pick its zone. Or give both when provisioning and skip this step:
   `tools/provision-tv.sh 192.168.1.58 --name "Perimeter 8" --zone perimeter`

Before the first box: `tools/hw-check.sh <ip>` prints, without changing anything, what
the box is, which video codecs it decodes in hardware, what it sees of the TV over
HDMI-CEC, its standby/network behaviour and whether it can be provisioned.

### Changing the setup: zones, adding, removing and arranging TVs

Nothing about the office is fixed in code: on the tablet, **Edit layout** shows every zone
and TV, and changes apply to the hub at once (saved in `EVS_DATA_DIR`).

* **Add a zone:** *+ Add zone*, e.g. "Break room". **Rename / Move left / Move right /
  Delete** sit under each zone's name. Deleting a zone moves its TVs to *Unassigned* and
  removes its display schedule; nothing on the TVs changes.
* **Arrange TVs:** the ← → arrows on each TV set its order in the zone (left to right as
  on the dashboard). To move a TV to another zone, tap it and pick the zone.
* **Find a TV:** tap it → *Identify*: its name shows in large type on that TV for 10 s.
* **Add a TV:** provision the box (above). It appears under *Unassigned*, or straight in
  its zone with `--name`/`--zone`.
* **Remove a TV:** unplug it, then tap it → *Remove this TV*. (One still plugged in comes
  back under *Unassigned*.)
* **Replace a box:** provision the new one with the old one's `--name` and `--zone`,
  then remove the old one.

### TV power (HDMI-CEC)

The boxes turn their TVs on and off over HDMI-CEC: box asleep → TV standby; box awake →
TV on and switched to the box's input. Turn on CEC in each **TV's** settings (Samsung
*Anynet+*, LG *SimpLink*, Sony *Bravia Sync*, Vizio *CEC*, TCL/Hisense/Roku TV
*HDMI-CEC* or *T-Link*). Provisioning sets up the box side.

* Tablet: *Displays on / off* per zone, *Turn display on/off* on a TV's menu, and
  *Display schedule…* for daily on/off times per zone.
* Scripts: `curl -X POST "http://hub:8080/api/power?on=false&zone=perimeter"`
  (or `&tv=<id>`, or neither for all TVs).
* Check a box + TV pair: `tools/cec-test.sh <ip> --hub http://hub:8080` walks through
  sleep, wake, input switching and the hub path, asking you what the TV did.

`--dry-run` shows what would change without changing anything.

**Getting into settings later:** press BACK 5 times within 3 seconds on the player.
**Undo everything:** `tools/restore-tv.sh <ip>` re-enables the apps, brings back the
Google TV home screen and releases kiosk mode.
