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

1. Settings → System → About → click *Android TV OS build* 7 times; then enable
   *USB debugging* / *Network debugging* in Developer options.
2. From a computer on the same network:
   ```bash
   adb connect <tv-ip>:5555
   adb install -r tv-player/build/outputs/apk/debug/tv-player-debug.apk
   adb shell appops set com.dakotaridge.evs.tv SYSTEM_ALERT_WINDOW allow   # start on boot
   adb shell am start -n com.dakotaridge.evs.tv/.MainActivity               # first launch
   ```
3. If the hub isn't found automatically, give its address:
   `adb shell am start -n com.dakotaridge.evs.tv/.MainActivity --es hub ws://<hub-ip>:8080/ws`
4. On the tablet, long-press the new TV's card → *Assign to Perimeter* (or another zone).
