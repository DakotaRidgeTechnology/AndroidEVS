# Sandbox test findings (before hardware)

Everything below was run in the cloud sandbox: unit and simulation tests, a real hub
with simulated TVs over the network, and Android emulators running **Google TV on
Android 14** (the onn 4K Pro's OS) and a **10" Android tablet**. The emulators had no
hardware acceleration, so they test behaviour, not speed or video smoothness.

## Bugs found and fixed

| # | Problem | How it was found | Fix | Result |
|---|---|---|---|---|
| 1 | Screens drifted **200–600 ms apart over 2 h** (860 ms with cheap clocks); a clock correction on one box was never recovered | 7-TV sync simulation | Clock sync uses a sliding window of recent samples, pings every 2 s | **15–17 ms p95** apart over 2 h; recovers from clock steps in seconds |
| 2 | OS time corrections could jump the sync clock | Code review prompted by #1 | Hub and TVs use monotonic clocks; TVs wait for clock sync before a synced start | Covered by simulation |
| 3 | **Seek storm**: a box that re-buffers slowly after a seek lands behind, seeks again, forever | Google TV emulator log (repeated decoder flushes), then simulated | Seeks aim ahead by the measured re-buffer time; at most one seek per 5 s | Simulated slow box: **724 seeks → 2**, 1–2 s off → ~20 ms |
| 4 | A tablet tap made while disconnected was queued and fired when the link returned | Network resilience test | Commands are dropped while offline | Tested |
| 5 | Tablet showed TVs "online" while the hub was down | Network resilience test | All TVs shown offline when the hub link drops | Tested |
| 6 | A hung TV stayed "online" for up to 45 s | Network resilience test | Offline after 5 s without a status report | ~6 s, tested |
| 7 | **Device-owner policy alone did not make the player the home screen** on Google TV; HOME still opened Google TV | Emulator: pressed HOME | Provisioning assigns Android's HOME role to the player | HOME → player; boots straight into player |
| 8 | Kiosk policies could be skipped on first start (app starts before ownership is granted) | Emulator log timing | Applied when ownership is granted and on every resume | Tested |
| 9 | Box names with spaces were cut ("Perimeter 1" → "Perimeter") | Emulator dry run | Quote values for the box's shell | Tested |
| 11 | **Display-on did nothing on Android 14**: the standard "wake the screen" wake lock is silently ignored for current apps | Emulator: display off → on left the box asleep | Wake through a tiny activity marked "turn screen on" (the supported way) | Off → on cycles reliably; wakes to the standby screen, no extra permission needed |
| 10 | Provisioning checks reported success as failure (`grep -q` + `pipefail`), so the stock launcher was never removed | Emulator: false "Chromecast disabled" | Read all output before matching | All checks pass |

## Verified on the Google TV emulator

* Provisioning: installs player, device owner, HOME role, settings, de-bloat, report — re-runnable.
* After reboot: boots **straight into the player**; Google TV launcher, ambient mode,
  Assistant, Play Store and others stay disabled; **Chromecast built-in stays enabled**.
* Standby: logo uploaded to the hub appears on the TV; play → video; stop → back to the
  logo (pixel-identical).
* Display power: hub "off" puts the box to sleep (device-owner lock) and it **stays online**
  to the hub while asleep (it holds the network awake); hub "on" wakes it to the player.
  Tablet shows "Display off" on that TV. Schedules fire once per transition, catch up
  within 30 min after a hub restart, and survive restarts (unit-tested).
* Hub restart: all 9 TVs + tablet reconnect in ~1.3 s (resilience test).

## Guest page over HTTPS (the office's guest page name)

Tested here:
* The real hub (Netty) served the guest page over HTTPS with a certificate the script
  installed. curl, checking the certificate by name, got 200 over HTTP/2. A different
  name was refused (certificate mismatch).
* On the HTTPS port, `/api/fleet`, `/api/power`, `/ws` and `/media/…` all answer 404.
  The LAN port is unchanged. This is also covered by an automated test (`GuestTest`).
* With no certificate yet, the hub starts on the LAN port only and logs why the guest page
  is off.
* `hub-cert.sh` was run with a stand-in for lego that writes files the way lego does.
  Covered: staging dry run (nothing installed), first issue, unchanged renewal, forced
  renewal, empty name (guest page off), invalid name, quoted settings. The key was
  converted to PKCS#8, installed with 640 permissions, and settings were read without
  executing them.
* The hub builds on a machine with no Android SDK (as on the mini PC).
* lego 5 (5.9.0 on the hub) changed its command line; `hub-cert.sh` now supports lego 5
  and lego 4. It was tested with a strict stand-in for each that accepts only the flags in
  the real `run --help`. Covered: staging, first issue, "not due" (nothing reinstalled),
  forced renewal, and refusal of an unknown major version.
* `dns-record.py` (the automatic A record) was tested against a local mock of the
  Cloudflare and GoDaddy APIs, using their documented request and response formats.
  Covered: create, already right (no write), address changed (update), dry run (no
  write), bad Cloudflare token, a name in no zone, a wrong GoDaddy key (401), and GoDaddy
  refusing API access (403). `hub-cert.sh` was then run end to end with each provider.
  With GoDaddy refusing, it stops with a pointer to the CNAME fallback.

Confirmed on the real hub (Ubuntu, lego 5.9.0, Cloudflare): staging run, then a real
Let's Encrypt certificate for the guest page name. The DNS record was created
automatically, and the page loads with a padlock on a phone on the LAN.

Not tested here:
* The real GoDaddy API, and a real Let's Encrypt DNS-01 run from this sandbox. The sandbox blocks downloading lego, and a real run
  needs the DNS provider's API token. The first run on the hub should use `--staging`.
* `tools/install-hub.sh` on a real Ubuntu machine. This sandbox has no systemd. The unit
  files pass `systemd-analyze verify`.

## Backup and restore

* A hub was given real data: a TV connected, and the tablet added a zone and renamed and
  moved the TV. It was then backed up: nightly-style backups with rotation, and a full
  backup with media.
* The full backup was restored onto a second machine that already had other data. Every
  file came back byte-identical: assignments, zones, DNS access, TLS key, ACME account and
  video. Permissions were reset (dns.env 600, key 640, acme 700). The second machine's
  old data was moved aside, not deleted.
* The hub then started on the restored data, showed the TV with its new name and zone, and
  served the guest page over HTTPS with the restored certificate.
* A file that isn't a backup is refused before anything changes.
* Not tested here: the systemd timer and `install-hub.sh --restore` on real Ubuntu (no
  systemd in this sandbox); the scripts ran against scratch directories instead.

## Boxes that require a Google account (limited kiosk)

The onn box would not finish setup without a Google account, so "Set up basic TV" isn't an
option on it, and Android refuses device owner while an account is signed in.
`provision-tv.sh` now falls back to a **limited kiosk** instead of stopping. Tested on the
Google TV emulator, with the script seeing one signed-in account (through an adb wrapper):

* It detected the account, explained the choice, and made the player device admin.
* Player set as home screen; the Google TV launchers disabled on the next run.
* Display off and on from the hub worked with device admin only (the box went to sleep,
  then woke into the player).
* `restore-tv.sh` released device admin. Handing the home screen back to the stock
  launcher timed out on this emulator: its role service times out on every call under
  software emulation (this worked on it earlier). restore now retries.
* Also found and fixed: right after a refused `set-device-owner`, Android needs a few
  seconds before the app can become device admin (retry added).

Not tested: a real onn box with a real Google account; whether the onn lets you remove
the account after setup (which would allow full kiosk); a reboot in limited kiosk (slow on
this emulator).

## Not verifiable without hardware

* **HDMI-CEC itself**: the emulator has no HDMI, so no CEC service. The code path up to
  "box sleeps / box wakes" is verified; that the TV follows over CEC (standby, power on,
  input switch) is what `tools/cec-test.sh` checks on the real boxes and TVs. TV brands
  name CEC differently (Anynet+, SimpLink, Bravia Sync, …) and it is often off by default.
* Whether an onn box asleep for hours keeps its Ethernet up (some firmware drops the
  network in deep sleep, which would stop "displays on" from reaching it).

* Real 4K playback smoothness and actual frame sync between boxes (emulator decodes in software).
* Whether onn firmware honours the 02:00–04:00 update window.
* Guest casting (Chromecast) while the player is the home screen, and returning to the
  player afterwards.
* onn-specific preinstalled apps: send the first box's `provision-reports/` file.
* Basic TV setup with the onn firmware, and `dpm set-device-owner` on it.
