# Restore points

Versions known to work well on the real hub and screens, to go back to if a later
update misbehaves. Each has the hub software (a commit) and the apps (TV player and
tablet app) that went with it.

| Name | Commit | Date | What's in it |
|---|---|---|---|
| stable-2026-12-06 | `ba402a0` | 2026-12-06 | Video library (admin page, guest page, tablet), AirPlay with sound, HDMI inputs, guest sharing, the review pass. Apps build 30 (from `ba402a0`). |
| stable-2026-12-06b | `7af9487` | 2026-12-06 | Open app (streaming apps), welcome messages, presentations (PDF drawings), tablet lockdown. Tablet still has the Standby button. |
| stable-2026-12-06c | `21dccc4` | 2026-12-06 | As above, with the standby screen changed on the admin page only (tablet button and open upload address removed). |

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
   sudo /opt/evs-hub/hub-rollback.sh ba402a0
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
