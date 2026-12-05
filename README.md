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

## Run the hub

```bash
./gradlew :hub-server:installDist
EVS_MEDIA_DIR=/srv/evs/media EVS_DATA_DIR=/srv/evs/data hub-server/build/install/hub-server/bin/hub-server
```

| Variable | Default | |
|---|---|---|
| `EVS_PORT` | `8080` | |
| `EVS_MEDIA_DIR` | `./media` | Video files served at `/media/…` |
| `EVS_DATA_DIR` | `./data` | TV names and zones |
| `EVS_MDNS` | on | `off` disables the LAN advertisement |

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
5. On the tablet, long-press the new TV → *Assign to Perimeter* (or another zone).

`--dry-run` shows what would change without changing anything.

**Getting into settings later:** press BACK 5 times within 3 seconds on the player.
**Undo everything:** `tools/restore-tv.sh <ip>` re-enables the apps, brings back the
Google TV home screen and releases kiosk mode.
