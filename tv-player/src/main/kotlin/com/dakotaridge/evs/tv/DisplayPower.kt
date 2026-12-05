package com.dakotaridge.evs.tv

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log

/**
 * Turns the TV on and off through the box, over HDMI-CEC.
 *
 * Off: the box goes to sleep (device-admin lockNow). With CEC "power control" set to the TV
 * (provision-tv.sh does this), Android sends <Standby> to the TV as it sleeps.
 * On: [WakeActivity] (turnScreenOn) wakes the box; a wake lock with ACQUIRE_CAUSES_WAKEUP
 * is a fallback for older Android, where it still works (Android 14 ignores it for us). Waking a playback device makes
 * Android send One Touch Play (<Image View On> + <Active Source>): the TV turns on and
 * switches to the box's HDMI input.
 *
 * While asleep we hold a partial wake lock so the CPU and network stay up and the box can
 * still hear the hub's "on" command. A few watts per box; worth it to wake on schedule.
 */
class DisplayPower(private val context: Context, private val onSleep: () -> Unit) {
    private val pm = context.getSystemService(PowerManager::class.java)
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val keepAlive = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "evs:listen-while-off")
        .apply { setReferenceCounted(false) }

    /** Whether the box (and so, normally, the TV) is on. */
    val isOn: Boolean get() = pm.isInteractive

    fun set(on: Boolean) {
        if (on) wake() else sleep()
    }

    private fun sleep() {
        if (!pm.isInteractive) return
        onSleep() // stop video so nothing plays to a dark screen
        keepAlive.acquire()
        if (Kiosk.isAdmin(context)) {
            dpm.lockNow() // device admin is enough; device owner isn't needed for this
            Log.i(TAG, "display off: box asleep, CEC standby sent to TV")
        } else {
            // Without device admin nothing ordinary can put the box to sleep.
            keepAlive.release()
            Log.w(TAG, "display off ignored: player is not device admin (run tools/provision-tv.sh)")
        }
    }

    @Suppress("DEPRECATION") // still the only way for an app to turn the screen on
    private fun wake() {
        keepAlive.release()
        if (!pm.isInteractive) {
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "evs:display-on",
            ).acquire(5_000)
            context.startActivity(Intent(context, WakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Log.i(TAG, "display on: waking box; One Touch Play turns the TV on")
        } else {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        }
    }

    private companion object { const val TAG = "EvsPower" }
}
