package com.dakotaridge.evs.controller

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.provider.Settings
import android.view.WindowManager

/**
 * Keeping a wall-mounted tablet on EVS Control: pinned to the app (Android's app pinning),
 * the screen kept on while it charges, and the way out to Android's settings.
 * EVS Control can also be the tablet's home screen (see the manifest; chosen in Android's
 * settings), so it's there at power-on and Home comes back to it.
 */
object TabletLock {
    private const val PREFS = "evs-tablet"
    private const val KEEP_ON = "keep-on-charging"

    fun keepOnWhileCharging(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEEP_ON, false)

    fun setKeepOnWhileCharging(activity: Activity, on: Boolean) {
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEEP_ON, on).apply()
        apply(activity)
    }

    /** Screen kept on now if it's charging and that's what was chosen. */
    fun apply(activity: Activity) {
        val battery = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        if (charging && keepOnWhileCharging(activity)) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Follows the charger being plugged in and out while the app is open. */
    fun powerWatcher(activity: Activity) = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = apply(activity)
    }.also {
        activity.registerReceiver(it, IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
        })
    }

    /**
     * Pin the app: Android asks to confirm (app pinning must be on: Settings, Security, App
     * pinning). To leave: hold Back and Overview (or swipe up and hold), then unlock.
     */
    fun pin(activity: Activity) { runCatching { activity.startLockTask() } }

    fun openAndroidSettings(activity: Activity) {
        runCatching { activity.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Android's choice of home screen (where EVS Control can be picked). */
    fun openHomeSettings(activity: Activity) {
        runCatching { activity.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { openAndroidSettings(activity) }
    }
}
