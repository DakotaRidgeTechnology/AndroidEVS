package com.dakotaridge.evs.tv

import android.content.Context
import android.content.Intent
import android.util.Log
import com.dakotaridge.evs.protocol.StreamingApps
import kotlinx.coroutines.delay

/**
 * Opens a streaming app (Netflix and the like) in front of the player, and brings the
 * player back. Only the apps in [StreamingApps] can be opened.
 */
class AppLauncher(private val context: Context, private val power: DisplayPower) {
    /** The app this box opened and that is (or was last) in front: its name, else null. */
    @Volatile var opened: String? = null
        private set

    /** The [StreamingApps] installed and enabled here (a disabled app has no launch intent). */
    fun installed(): List<String> = StreamingApps.all.map { it.id }.filter { launchIntent(it) != null }

    private fun launchIntent(pkg: String): Intent? = runCatching {
        context.packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: context.packageManager.getLaunchIntentForPackage(pkg)
    }.getOrNull()

    /** Open [app], or (null) bring the player back. */
    suspend fun launch(app: String?) {
        if (app == null) { backToPlayer(); return }
        if (!StreamingApps.known(app)) return
        val intent = launchIntent(app) ?: run { Log.w(TAG, "$app isn't installed or is disabled"); return }
        if (!power.isOn) { power.set(true); delay(2_000) } // wake the TV first
        opened = StreamingApps.name(app)
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { opened = null; Log.w(TAG, "couldn't open $app", it) }
    }

    /** The player in front again (the streaming app keeps running behind it, paused). */
    fun backToPlayer() {
        opened = null
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        }.onFailure { Log.w(TAG, "couldn't bring the player back", it) }
    }

    /** Called when the player is in front again (however it got there). */
    fun playerShown() { opened = null }

    private companion object { const val TAG = "EvsApps" }
}
