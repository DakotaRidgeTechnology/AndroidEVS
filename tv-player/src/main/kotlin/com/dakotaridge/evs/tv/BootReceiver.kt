package com.dakotaridge.evs.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Opens the player after the TV boots. Starting an activity from the background needs
 * the "display over other apps" permission, granted once per device with:
 *   adb shell appops set com.dakotaridge.evs.tv SYSTEM_ALERT_WINDOW allow
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
