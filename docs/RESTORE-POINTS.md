# Restore points

Versions known to work well on the real hub and screens, to go back to if a later
update misbehaves. Each has the hub software (a commit) and the apps (TV player and
tablet app) that went with it.

The history was rewritten on 2026-12-07 (to take a domain name out of it), so every commit
has a new ID; the ones below are the new IDs.

| Name | Commit | Date | What's in it |
|---|---|---|---|
| stable-2026-12-06 | `81c07cd` | 2026-12-06 | Video library (admin page, guest page, tablet), AirPlay with sound, HDMI inputs, guest sharing, the review pass. Apps build 30 (from `81c07cd`). |
| stable-2026-12-06b | `a692181` | 2026-12-06 | Open app (streaming apps), welcome messages, presentations (PDF drawings), tablet lockdown. Tablet still has the Standby button. |
| stable-2026-12-06c | `d8760cd` | 2026-12-06 | As above, with the standby screen changed on the admin page only (tablet button and open upload address removed). |
| stable-2026-12-07 | `04cdc0a` | 2026-12-07 | As above, plus the YouTube browser on the tablet, the general README, and the history without the domain. Apps from `04cdc0a`. |
| stable-2026-12-07b | `db9e27f` | 2026-12-07 | As above, plus Reboot on the admin page, the guest strip along the bottom of the standby screen (name at the top right), update notes and picture ages on the Screens tab, and current screen pictures after a hub restart. Apps from `f54c5fc`. |
| stable-2026-12-08 | `e0ec473` | 2026-12-08 | As above, plus tablets updating themselves after hours (window on the admin page) and *Update tablets now*, the tablet's *More* menu, the guest page address on the Hub tab, and smooth live video again (the TVs no longer picture their screen mid-stream; the hub pictures HDMI inputs). Apps from `e0ec473`. |

## Making one

On the hub, once things work well:

```bash
sudo /opt/evs-hub/hub-backup.sh --apps      # settings, data and the apps the hub installs
```

This writes `/var/backups/evs/evs-backup-<hub>-<time>-apps.tar.gz`. Copy it off the hub
(a USB stick or a NAS). Add the commit to the table above:
`git -C ~/androidevs rev-parse --short HEAD`.

## Going back

1. **Hub software:**

   ```bash
   sudo /opt/evs-hub/hub-rollback.sh 81c07cd
   ```

   This keeps settings and data. To return to the newest later, run
   `sudo /opt/evs-hub/hub-rollback.sh --latest` or use *Update the hub* on the admin page.

2. **Settings, data and the apps**, if those need to go back too:

   ```bash
   sudo /opt/evs-hub/hub-restore.sh /var/backups/evs/evs-backup-...-apps.tar.gz
   ```

   What was there is moved aside, not deleted.

3. **Screens:** on the admin page, Screens → *Update all online screens*. This installs
   the hub's copy of the TV player, the one from the backup.

4. **Tablet:** Android won't install an older build over a newer one. Uninstall the app,
   then install it again from `http://<hub>:8080/apps/controller-tablet.apk`. The hub
   address and layout come back from the hub by themselves.
