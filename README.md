# AndroidEVS

Synced video and screen control for an office's TVs, run from an Android tablet and a small
always-on hub on the local network. Each TV gets an inexpensive Google TV box running the EVS
player; the hub keeps them in step and the tablet controls them by zone.

* **Synced playback** across any number of screens: videos, playlists, YouTube, web pages,
  presentations (PDF drawings, renderings) and HDMI inputs.
* **Zones and scenes**: group the screens (for example a showcase wall, the front desk and
  a conference room) and change them all with one tap or on a schedule.
* **Guests** share a video, photo, link, their screen or AirPlay to the zones you allow,
  with a daily code.
* **Front desk**: welcome messages, a branded standby screen, displays on and off by
  schedule over HDMI-CEC.
* **Admin page** on the hub for screens, the video library, updates and alerts.

Tested with the onn 4K Pro (Google TV) and an Ubuntu Server mini PC as the hub. See
**[docs/PLAN.md](docs/PLAN.md)** for the design and roadmap.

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

### Admin page

`http://<hub address>:8080/admin`, from the screens or office network (never from guest
Wi-Fi). The first visit sets the admin password and asks for a one-time setup code that
`install-hub.sh` prints (`sudo cat /var/lib/evs/data/admin-setup-code`). On it:

* **Screens**: rename, move between zones, identify, **stop** (back to the standby screen,
  one or all), display on/off, **reboot** (one or all;
  a box in full kiosk restarts itself, others are restarted over adb), forget, and
  **re-provision** one or all (installs the hub's copy of the player and re-applies
  kiosk, settings, HDMI-CEC and de-bloat; progress shows live). The hub uses the adb key
  of the user who ran `install-hub.sh`, so boxes set up from the hub need no OK on screen.
  A brand-new box is still set up once with `tools/provision-tv.sh`.
* **Videos**: the video library (below), and per video *name* on screen: the video's
  name, and a QR code to a web page (e.g. the project's page) if a link is given, in the
  corner while it plays.
* **Playlists & scenes**: playlists, scenes and scene times (below).
* **Zones & guests**: add, rename, reorder, delete zones; which zones guests may share
  to; today's code, or a new one.
* **Logo & colours**: the standby logo or video; accent and background colours for the
  guest page and the screens' notes.
* **Apps & updates**: check GitHub for a new build, download it, install it on all
  screens. The page checks when you open it; no token is needed while the repository is
  public. An APK can also be uploaded by hand. The tablet can download its app from
  `http://<hub>:8080/apps/controller-tablet.apk`.
* **Hub**: version, certificate, the guest page's address, password, and **Update the hub**: checks GitHub for new
  changes on the hub's branch, lists them, and installs them (`git pull` and
  `install-hub.sh`, run as root by `evs-hub-update.service`; the log shows on the page).
  The same by hand: `sudo /opt/evs-hub/hub-update.sh`. The first time, run
  `install-hub.sh` by hand once to get the updater. Also **Alerts** (below).

### Alerts

The hub reports, by email and/or a web hook, a screen offline for more than a few minutes
(3 by default) and back again, its disk under 5 GB free, and the guest page's certificate
within 14 days of running out. Screens whose display was turned off, or whose zone's
display schedule has them asleep, aren't reported. Several at once come as one message.
Set it on the admin page's **Hub** tab:

* **Email**: the office's mail server (e.g. `smtp.office365.com`, port 587, STARTTLS, with
  a mailbox's user and password; Microsoft 365 needs *Authenticated SMTP* on for that
  mailbox). The password stays on the hub (`data/alerts.json`, readable by the hub only).
* **Web hook**: a Slack or Discord channel's incoming-webhook address, or an
  [ntfy](https://ntfy.sh) topic (`https://ntfy.sh/<a long random name>`) for
  notifications on phones with the ntfy app.

*Send a test* saves and sends one; the last alerts and how they went are listed below it.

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

**Changing the name later:** the admin page's **Hub** tab, *Guest page address*. It first
tries the new name against Let's Encrypt's test service (so a name the DNS key in
`dns.env` doesn't cover changes nothing), then saves it, gets the certificate and restarts
the hub; the log shows on the page. Run as root by `evs-guest-name.path`; by hand:
`sudo /opt/evs-hub/hub-rename.sh connect.example.com` (or `--off`).

GoDaddy only allows its API on some accounts. If it refuses, a one-time CNAME to a free
Cloudflare zone keeps everything automatic: see NETWORK.md, *GoDaddy without API access*.

### Guest sharing

On the page, a guest types the **4-digit code** shown along the bottom of the screens' standby
screen, picks a zone or one screen, and shares a **video or photo** from their phone or
laptop (synced across the zone) or a **link** (YouTube, a video URL, a web page). From a laptop they can also **share their screen** (Chrome, Edge, Firefox,
Safari): it shows on the chosen screens about half a second behind, until they stop
sharing or close the tab. Everything else stays on until they press *Stop* (or someone
sends something else).

**AirPlay:** iPhones, iPads and Macs see one AirPlay receiver per zone open to guests
(*Screen Mirroring* → "Perimeter", "Conference room") and are asked for the same code.
The mirrored screen, with its sound, shows on that zone's screens until the guest stops
mirroring (`EVS_AIRPLAY_SOUND=off` for the picture only). It needs the relay too, and on a separate guest Wi-Fi an mDNS
reflector and one more firewall rule (NETWORK.md, *AirPlay*).

Screen sharing uses a relay on the hub (mediamtx, installed by `install-hub.sh` as
`evs-relay.service`) and needs one more firewall rule: guest Wi-Fi → hub, **UDP and TCP
8189** (NETWORK.md).

* The code is the same on every screen, changes at midnight, and changes at once after 30
  wrong tries from anywhere; one device gets 5 tries per 5 minutes. A guest who typed it
  stays in until it changes.
* Guests can share only to zones that allow it: by default Perimeter and Conference room.
  The code shows only on those screens.
* Guest files are kept a day, under `/var/lib/evs/media/guest`. Videos up to 3 GB
  (MP4, MOV, WebM), photos up to 50 MB (JPEG, PNG, WebP, HEIC).

Until the tablet has it, from the hub:
```bash
curl localhost:8080/api/guest                                   # today's code, and which zones allow guests
curl -X POST localhost:8080/api/guest/rotate                    # new code now
curl -X POST 'localhost:8080/api/zones/front_desk/guests?on=true'   # let guests share to a zone (on=false: stop)
```

### HDMI inputs (capture cards)

For devices that can't share over the network: plug a **USB HDMI capture card** into the
hub (any card that works as a standard USB camera, "UVC": Elgato Cam Link 4K, Magewell USB
Capture, or the USB 3.0 "1080p60" dongles). The HDMI can reach the hub over a cable, an
HDMI-over-Ethernet extender, or a pair of AV-over-network bridges (e.g. UniFi EAV-Bridge, one
as transmitter at the device, one as receiver at the hub).

* Each card is an input (*HDMI 1*, *HDMI 2*… by USB port; rename them on the admin page's
  **Screens** tab). Show one on a zone from the admin page, or from the tablet by typing
  `hdmi` or `hdmi 2`. Stop it like anything else.
* The hub encodes the card's picture and its sound (from the card's own audio device) and
  sends it through the relay, like AirPlay: every screen in the zone plays the same stream,
  in step, a few tenths of a second behind the source. 1080p30 at 6 Mbit/s
  (`EVS_HDMI_BITRATE` in `/etc/evs/hub.env` to change; `EVS_HDMI=off` to turn inputs off).
* **Guests:** tick *Guests* next to an input on the admin page and it appears on the guest
  page as a button ("Show a connected device"), for the zones open to guests. Off by default.
* A card's pipeline runs only while a screen shows it, and stops 10 s after.
* Copy-protected video (HDCP: cable boxes, Blu-ray, Netflix and the like on a streaming
  stick) can't be captured: the card shows black or an error. Laptops, PCs and cameras are fine.
* Checking a card on the hub: `v4l2-ctl --list-devices`, and
  `v4l2-ctl -d /dev/video0 --list-formats-ext`.

### Backups, and replacing the hub

Every night at about 02:45 the hub backs up its settings and data to one small file in
`EVS_BACKUP_DIR` (default `/var/backups/evs`, newest 14 kept). That covers settings, DNS
access, the certificate, TV names, zones, schedules, the standby screen and the adb key
the TVs trust (so the new hub can re-provision them from the admin page). Point
`EVS_BACKUP_DIR` (in `/etc/evs/hub.env`) at a NAS share or another disk so a backup
outlives the hub. The file holds the DNS API key and the certificate key, so keep it private.

```bash
sudo /opt/evs-hub/hub-backup.sh            # a backup now (settings and data)
sudo /opt/evs-hub/hub-backup.sh --media    # everything, including the video library
```

**Building a replacement hub** (new hardware, a rebuilt disk, or moving off a test VM):

1. On the old hub, if it still runs: `sudo /opt/evs-hub/hub-backup.sh --media`.
   Otherwise use the latest nightly file, and copy the videos back afterwards.
2. **Shut the old hub down.** Two hubs on one network confuse the TVs.
3. Install Ubuntu on the new machine and clone the repo (hub setup steps above).
4. Copy the backup over and install from it:
   ```bash
   scp evs-backup-*.tar.gz you@new-hub:
   sudo tools/install-hub.sh --restore ~/evs-backup-....tar.gz
   ```

**Simplest: give the new machine the old hub's address** (move the DHCP reservation to its
network port). Then `EVS_LAN_IP`, firewall rules, the tablet and any box set up with a fixed
`--hub` address all keep working. With a new address, change `EVS_LAN_IP` in
`/etc/evs/hub.env` (the restore warns if it doesn't match) and the firewall rules
(docs/NETWORK.md). The apps and the updater come with `install-hub.sh`; the TVs don't
need re-provisioning.

The TVs and the tablet find the new hub by themselves within a minute, with their names,
zones and schedules as before. The guest page's DNS record moves to the new address
automatically (Cloudflare, GoDaddy), and the certificate comes along, so nothing is
re-issued. Whatever was on the new machine is moved to `/var/lib/evs/before-restore-…`,
not deleted. A box provisioned with a fixed `--hub` address keeps using that address:
give the new hub the same address, or re-run `provision-tv.sh` without `--hub`.

### Trying it on Proxmox first

A Proxmox VM runs the hub exactly like the mini PC does, and moves to the mini PC later
with the backup and restore steps above.

* **VM:** Ubuntu Server 26.04 ISO, 2 cores (CPU type `host`), 4 GB RAM, a 32 GB disk plus
  room for videos, *Start at boot* on, QEMU guest agent on.
* **Network:** a VirtIO NIC on a **bridge** (e.g. `vmbr0`) on the same network or VLAN as
  the TVs, with the VLAN tag set on the NIC if you use one. Not NAT: the TVs find the hub
  by multicast (mDNS), which needs the same network segment.
* **Install:** the same steps as on the mini PC: `install-hub.sh`, `dns.env`, `hub-cert.sh`.
  Use the Cloudflare test domain for the guest page while testing.
* **Moving to the mini PC:** `hub-backup.sh --media` on the VM, shut the VM down, then
  `install-hub.sh --restore` on the mini PC. Proxmox's own VM backups also work for
  the VM itself, but the hub backup file is what moves to other hardware.

For development, without installing: `./gradlew :hub-server:run`, or
`./gradlew :hub-server:installDist && hub-server/build/install/hub-server/bin/hub-server`.

## Content: formats and storage

**Video library:** the admin page's **Videos** tab keeps videos on the hub (e.g.
walkthroughs of homes): upload each once, name it, and play it on any screen, a zone or
all of them, on a loop. Those marked *on guest page* are listed there too: a guest picks a
screen, then a video, then the next screen and another video. On the tablet, **Videos**
(beside the link box) lists them all: pick one, then tap a zone's *Show here*, or tap TVs
and *Show on selected*. They are kept in the media
folder (`library/`), until deleted; the nightly backup leaves them out (`--media` adds them).

**Copies on the boxes:** each screen keeps its own copy of the library's videos and plays
from it, so a busy network can't stutter a walkthrough and the hub isn't streaming to every
screen at once. Copies are fetched in the background after a video is added (what the
screen is showing first); until a copy is there, the screen streams from the hub. A box
always keeps 1.5 GB free, dropping the copies played longest ago; a video deleted from the
library is deleted from the boxes too.

**Playlists:** on the admin page (*Playlists & scenes*), several library videos one after
another, round and round. Screens showing the same playlist change videos together and
stay in step, as with a single video; a screen that reconnects joins where the others
are. (WebM videos have no length the hub can read; a playlist with one plays, but its
screens may drift apart between videos.) On the tablet, playlists are at the top of
**Videos**.

**Scenes:** what every screen shows, saved under a name: e.g. *Client walkthroughs* (a
different home on each screen) and *After hours* (all on standby). Set the screens up,
then *Save what's showing as a new scene* on the tablet's **Scenes** or the admin page;
one tap puts every screen back. A scene can be changed screen by screen on the admin page;
screens left out of a scene keep what they show. **Scene times** recall a scene by itself,
e.g. *Client walkthroughs* at 8:00 on weekdays (displays on and off stay on the tablet's
*Display schedule*).

**Screen pictures:** each screen sends the hub a small picture of what it shows every 10
seconds (3 seconds after it changes), so the tablet's tiles and the admin page's Screens
tab show the real thing: the standby logo, the walkthrough playing, a web page. A guest
casting from another app can't be pictured; that tile says so instead.

**Quick controls:** tap one or more TVs on the tablet and a row appears under the link
box: *Display on/off*, *Mute*, *Vol −/+*, and *Input*, which shows one of the hub's HDMI
inputs (capture cards, by the names set on the admin page) on them, or the standby
screen. A TV's long-press menu has the same. (The boxes can't switch a TV to one of the
TV's own HDMI ports: a source plugged into the TV directly is chosen with the TV's remote.
Plug it into a capture card on the hub instead to show it on any screen.)

**Welcome messages:** *Welcome* at the top of the tablet puts "Welcome, the Johnson family"
(and a smaller line, e.g. the meeting) over everything on the chosen screens: the front desk
by default, a zone, the TVs tapped, or all. Now, or at a time typed as people say it ("2pm",
"9:30"), for 30 minutes up to 8 hours. It shows on the standby colours with the standby logo
(when the standby screen is a logo), and the screen's sound is off underneath while it's up.
Welcomes still to come are listed with *Cancel*; those up now with *Take down*. They're kept
on the hub, so a restart doesn't lose one booked for later.

**Presentations:** for client meetings, upload a PDF (drawings, renderings, material boards)
on the admin page's *Videos & presentations* tab: each page becomes a slide, drawn once on
the hub to fit the screens. Or pick several images at once to make one presentation, in name
order. On the tablet, *Library* lists them; pick one and show it like a video. To page
through it, tap the screen (‹ Page 7 / 24 Page ›), use the ‹ › arrows on its tile, or the
tile's long-press menu. Several screens showing the same presentation page together when
they're all selected. Presentations, like videos, are only in the `--media` backups.

**YouTube on the tablet:** *YouTube* at the top of the tablet opens YouTube's own site inside
the app. Search and browse as usual; with a video open, the bar at the bottom sends it to the
TVs tapped before opening it, a zone, or all TVs, and they play it in sync like a pasted link.
Videos don't play on the tablet itself, and only YouTube opens there, so it's no way out of
a pinned tablet. Some videos (mostly music from the big labels) only play on youtube.com: the
TVs show YouTube's "unavailable" message for those. Google may refuse sign-in inside an app,
so browse without signing in.

**Streaming apps (Netflix, Prime Video, YouTube TV):** these play only in their own apps
(their copy protection keeps them off the hub and out of HDMI capture cards), so a box can
open them itself. Select screens on the tablet, then *Open app ▾*; the tile then says which
app is on, and the TV's remote drives it. *Back to EVS* (or sending anything to that screen,
or Stop) brings the player back. Only boxes set up for it offer the apps: run
`tools/provision-tv.sh <tv-ip> --streaming` on those (it turns Netflix, Prime Video, YouTube
and the Play Store back on, and opens YouTube TV in the Play Store to install with the
remote). Boxes set up without `--streaming`, the default, keep them off and the tablet offers
nothing there. Sign in to each app once with the remote. Check that each service's terms
allow showing it in your office.

**Locking down the tablet** (on the wall, or where clients can reach it). Under *More → Hub and this tablet…*:
* **Keep the screen on while charging**, for a tablet on a wall mount with power.
* **Home screen…** opens Android's choice of home app: pick *EVS Control*. It then opens
  at power-on and Home always comes back to it. Android's settings stay reachable from the
  notification shade (swipe down, gear), or *Android settings* here.
* **Lock to EVS Control** pins the app (Android's *app pinning*; turn it on first in
  Settings → Security, *App pinning*, with "Ask for PIN before unpinning"). Nobody can leave
  the app until it's unpinned: hold Back and Overview together (on gesture navigation,
  swipe up and hold), then enter the tablet's PIN.
* Optional: a separate Google account (or none) on the tablet, and Play Store auto-updates
  off, so nothing else appears on it.

**Admin on the tablet:** *Admin* at the top of the tablet's screen opens the hub's admin
page inside the app: the same page, behind the same password. *Close* (or Back from the
first page) signs out, so the tablet never stays signed in.

**Updating the tablet app:** when the hub has a newer build (after *Apps & updates* on the
admin page), **Update app** appears at the top of the tablet's screen. *More → Hub and this tablet…* shows the
app's build and has *Check for updates* to ask straight away.
Tablets also update by themselves, but only after hours: inside the window set under
*Apps & updates → Tablet updates* (22:00–05:00 by default, the tablet's own clock), they
install a newer build from the hub without a tap. *Update tablets now* on the same card
sends the update to every connected tablet at any hour. Installing without a tap needs
Android 12 or newer and "Install unknown apps" allowed once. Otherwise Android still asks
for a tap, so the after-hours update leaves **Update app** waiting instead.

**Sound:** the tablet's **Sound** (and the admin page's Screens tab): louder, quieter and
mute, for all TVs, a zone or one screen. Louder and quieter change the TV's own volume over
HDMI-CEC, as with its remote (provisioning turns this on; screens provisioned before need
*Update* once); a TV that doesn't take volume over HDMI-CEC still mutes.

| | Recommended |
|---|---|
| Container | MP4 (`.mp4`), with *faststart* so playback begins at once |
| Video | **4K TVs:** HEVC (H.265), 3840×2160, 30 fps, 15–25 Mbps. **Safe default:** H.264, 1920×1080, 30 fps, 8–10 Mbps (the TVs upscale it well) |
| Audio | AAC stereo, or none for a silent wall |
| Loops | Cut the end to meet the start; the TVs in a zone stay in sync across loops |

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

## Building and signing the apps

GitHub Actions builds the TV player and the tablet app on every change, signs them with
the EVS key and publishes them as the **apps-latest** release. `provision-tv.sh`
downloads the player from there, so the hub needs no Android tools.

All builds must be signed with **one** key: a box only accepts an update signed like the
installed copy, and the player can't simply be uninstalled once it controls the box. The
key never goes in the repo. Create it once, on the hub, where Java is already installed:

```bash
sudo install -d -m 700 /etc/evs/signing
sudo keytool -genkeypair -keystore /etc/evs/signing/evs.keystore -storetype PKCS12 -alias evs \
     -keyalg RSA -keysize 3072 -validity 18250 -dname "CN=EVS, O=Dakota Ridge Technology"
     # choose a strong password when asked; store it in your password manager
sudo base64 -w0 /etc/evs/signing/evs.keystore | gh secret set EVS_SIGNING_KEYSTORE -R DakotaRidgeTechnology/AndroidEVS
gh secret set EVS_SIGNING_PASSWORD -R DakotaRidgeTechnology/AndroidEVS     # paste the password
gh workflow run apps.yml -R DakotaRidgeTechnology/AndroidEVS               # first build now
```

The key lives in `/etc/evs`, so the nightly hub backup keeps a copy; keep one in your
password manager too. **If the key is lost, the boxes can't be updated** without
re-provisioning each one from a factory reset.

The build takes about 10 minutes (*Actions* tab on GitHub). Then `provision-tv.sh` finds
it by itself. For the tablet:
download <https://github.com/DakotaRidgeTechnology/AndroidEVS/releases/download/apps-latest/controller-tablet.apk>
(or `http://<hub>:8080/apps/controller-tablet.apk`) and install it with `adb install -r controller-tablet.apk` (USB or wireless debugging on).

## Set up a TV (onn 4K Pro)

Each box takes about five minutes.

1. **Factory reset** the box (Settings → System → About → Reset) and go through setup.
   If it offers **Set up basic TV**, take it. The onn boxes don't: they require a Google
   account. Use one account made just for the screens (a new Gmail), not a personal one,
   since it will sit on every box. Skip every optional step (apps, services, payment).
2. Turn on developer access: Settings → System → About → click *Android TV OS build*
   7 times, then Settings → System → Developer options → **USB debugging** on. Note the
   box's IP address (Settings → Network & Internet).
3. **Optional, for full kiosk:** remove the account again (Settings → Accounts & sign-in
   → the account → Remove). If the box allows it, provisioning makes the player *device
   owner* (full kiosk). If it doesn't, leave the account: provisioning sets up a
   **limited kiosk** instead. Android also refuses full kiosk while the box has more
   than one Android *user*; provisioning then lists them (`adb shell pm list users`) and
   uses limited kiosk. Don't remove an extra user blindly: check what it is first.

   | | Full kiosk (no account) | Limited kiosk (account signed in) |
   |---|---|---|
   | Player is the home screen, Google TV home disabled | yes | yes |
   | Displays on/off, schedules (HDMI-CEC) | yes | yes |
   | Starts on boot, returns after a guest cast | yes | yes |
   | De-bloat | yes | yes |
   | System updates only 02:00–04:00 | yes | no: whenever Google pushes them |
   | Policies re-applied by the player itself at every start | yes | no: re-run the script if something drifts |

4. From a computer on the same network, in this repo:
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
5. Re-run the script after the first reboot: the stock home screen is only disabled
   once the player is confirmed as home. Running it again is always safe.
6. On the tablet, tap **More → Edit layout**, tap the new TV (under *Unassigned*), name it and
   pick its zone. Or give both when provisioning and skip this step:
   `tools/provision-tv.sh 192.168.1.58 --name "Perimeter 8" --zone Perimeter`.
   The zones to start with are Perimeter, Front desk and Conference room. A zone named
   that doesn't exist yet (`--zone "Break room"`) is created and appears on the tablet.

Before the first box: `tools/hw-check.sh <ip>` prints, without changing anything, what
the box is, which video codecs it decodes in hardware, what it sees of the TV over
HDMI-CEC, its standby/network behaviour and whether it can be provisioned.

### Changing the setup: zones, adding, removing and arranging TVs

Nothing about the office is fixed in code: on the tablet, **More → Edit layout** shows every zone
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

* **TV turns off but not on:** the box is waking and asking the TV to turn on, and the TV
  is ignoring it. On Roku TVs (Hisense, TCL…): take the TV out of **Store mode** (Settings
  → System → Advanced → Store mode → Home), then turn on **1-touch play** under Settings →
  System → Control other devices (CEC), and **Fast TV start** under Settings → System →
  Power.

### Picture: Dolby Vision off

onn boxes send everything to the TV as Dolby Vision, even the standby screen, so the TV
sits in its dim Dolby Vision picture mode. Provisioning turns this off: the box sends
plain SDR and the TV stays in a bright mode (pick Standard or Vivid on the TV). Keep it
with `provision-tv.sh --dolby-vision`. For boxes already set up, use the admin page →
Screens → *Dolby Vision: Off on all online screens* (or *Back on*). Each box restarts.

* Tablet: *Displays on / off* per zone, *Turn display on/off* on a TV's menu, and
  *Display schedule…* for daily on/off times per zone.
* Scripts: `curl -X POST "http://hub:8080/api/power?on=false&zone=perimeter"`
  (or `&tv=<id>`, or neither for all TVs).
* A box that was offline (or the hub was restarting) when its zone's schedule turned the
  displays on or off is put in that state when it comes back. One that missed nothing is
  left alone, so a display turned on by hand after hours stays on through a network blip.
* Schedules go by the **hub's** clock and time zone, shown on the admin page (Zones →
  Display schedule). A hub left on UTC turns the displays off hours early or late: set
  its zone once with `sudo timedatectl set-timezone America/Chicago` (your zone; list them
  with `timedatectl list-timezones`), then `sudo systemctl restart evs-hub`.
* Check a box + TV pair: `tools/cec-test.sh <ip> --hub http://hub:8080` walks through
  sleep, wake, input switching and the hub path, asking you what the TV did.

`--dry-run` shows what would change without changing anything.

**Getting into settings later:** press BACK 5 times within 3 seconds on the player.
**Undo everything:** `tools/restore-tv.sh <ip>` re-enables the apps, brings back the
Google TV home screen and releases kiosk mode.
