package com.dakotaridge.evs.tv

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.app.admin.SystemUpdatePolicy
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import android.util.Log

/**
 * Device-admin receiver; made device owner once per box by tools/provision-tv.sh.
 * Applies the kiosk policies the moment ownership is granted: the app process is often
 * started *before* that (to deliver this broadcast), so start-up alone can miss it.
 */
class EvsDeviceAdmin : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        Kiosk.apply(context)
    }
}

/**
 * Policies applied at every start when the player is device owner. Each is re-applied
 * each time so a box drifts back to the intended state after anything changes it.
 */
object Kiosk {
    private const val TAG = "EvsKiosk"

    /** System (OTA) updates may only install between these minutes after midnight. */
    const val UPDATE_WINDOW_START = 2 * 60
    const val UPDATE_WINDOW_END = 4 * 60

    fun admin(context: Context) = ComponentName(context, EvsDeviceAdmin::class.java)

    fun isDeviceOwner(context: Context): Boolean =
        context.getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(context.packageName) == true

    /** Device admin: enough to put the box to sleep (display off). True for device owner too. */
    fun isAdmin(context: Context): Boolean =
        context.getSystemService(DevicePolicyManager::class.java)?.isAdminActive(admin(context)) == true

    /** Returns a short description of what was applied, for the status screen and logs. */
    fun apply(context: Context): List<String> {
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return listOf("no device policy service")
        if (!dpm.isDeviceOwnerApp(context.packageName)) return listOf("not device owner: kiosk policies off")
        val admin = admin(context)
        val done = mutableListOf<String>()
        fun step(name: String, block: () -> Unit) {
            runCatching(block).onSuccess { done += name }.onFailure { Log.w(TAG, "$name failed", it); done += "$name FAILED: ${it.message}" }
        }

        // The player is the home screen: no Google TV launcher, no ads, no recommendations,
        // and HOME or the end of a guest cast always comes back here.
        step("player is home screen") {
            val home = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
            }
            dpm.addPersistentPreferredActivity(admin, home, ComponentName(context, MainActivity::class.java))
        }
        step("OTA updates only 02:00-04:00") {
            dpm.setSystemUpdatePolicy(admin, SystemUpdatePolicy.createWindowedInstallPolicy(UPDATE_WINDOW_START, UPDATE_WINDOW_END))
        }
        step("screen stays on when powered") {
            // AC | USB | wireless: the box is always powered.
            dpm.setGlobalSetting(admin, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "7")
        }
        step("network time on") { dpm.setGlobalSetting(admin, Settings.Global.AUTO_TIME, "1") }
        step("no lock screen") { dpm.setKeyguardDisabled(admin, true) }
        // Read back what the system now resolves HOME to, rather than trusting the call.
        val home = context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName
        done += "HOME resolves to $home"
        Log.i(TAG, done.joinToString())
        return done
    }
}

/**
 * Releases kiosk mode (used by tools/restore-tv.sh). Protected by the DUMP permission,
 * which only adb and the system hold, so no app on the box can trigger it.
 */
class KioskReleaseReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return
        val admin = Kiosk.admin(context)
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            // Limited kiosk: only device admin to give up.
            if (dpm.isAdminActive(admin)) dpm.removeActiveAdmin(admin)
            Log.i("EvsKiosk", "device admin released")
            return
        }
        runCatching { dpm.clearPackagePersistentPreferredActivities(admin, context.packageName) }
        runCatching { dpm.setKeyguardDisabled(admin, false) }
        runCatching { dpm.setSystemUpdatePolicy(admin, null) }
        @Suppress("DEPRECATION") dpm.clearDeviceOwnerApp(context.packageName)
        Log.i("EvsKiosk", "kiosk released")
    }

    companion object { const val ACTION = "com.dakotaridge.evs.tv.RELEASE_KIOSK" }
}
