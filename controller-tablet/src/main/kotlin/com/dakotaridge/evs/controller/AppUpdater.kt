package com.dakotaridge.evs.controller

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

/**
 * Updates this app from the hub. The hub keeps the newest tablet app (Apps & updates on the
 * admin page) and says which build it is at /apps/tablet.json; when that's newer than this
 * app, the control screen offers "Update app". Android then asks for one tap on Install
 * (an ordinary tablet can't install without asking).
 */
class AppUpdater(private val context: Context, private val hubHttp: () -> String) {
    /** This app's build number (the Actions run that built it; 1 for a local build). */
    val installed: Long = context.packageManager.getPackageInfo(context.packageName, 0).let {
        if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
    }

    /** The hub's tablet build, if it's newer than this one. */
    suspend fun check(): Int? = withContext(Dispatchers.IO) {
        val c = URL("${hubHttp()}/apps/tablet.json").openConnection() as HttpURLConnection
        c.connectTimeout = 5_000; c.readTimeout = 5_000
        try {
            if (c.responseCode != 200) return@withContext null
            val o = Json.parseToJsonElement(c.inputStream.bufferedReader().readText()).jsonObject
            val available = o["available"]?.jsonPrimitive?.content == "true"
            val code = o["versionCode"]?.jsonPrimitive?.intOrNull
            code?.takeIf { available && it > installed }
        } finally { c.disconnect() }
    }

    /** Can this app hand Android an update? (A one-time "Install unknown apps" switch.) */
    fun mayInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Open the "Install unknown apps" switch for this app. */
    fun askToMayInstall() {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Download the hub's tablet app into an install session and hand it to Android, which
     * shows its Install screen ([UpdateReceiver]). Once installed, Android restarts the app.
     * With [auto] (the after-hours update), nothing is shown: if Android wants a tap, the
     * update is dropped and the "Update app" button stays for the next person.
     */
    suspend fun install(auto: Boolean = false) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                val c = URL("${hubHttp()}/apps/controller-tablet.apk").openConnection() as HttpURLConnection
                c.connectTimeout = 5_000; c.readTimeout = 60_000
                try {
                    check(c.responseCode == 200) { "The hub doesn't have the tablet app (update the apps on the admin page)" }
                    val size = c.contentLengthLong
                    session.openWrite("app.apk", 0, size).use { out -> c.inputStream.use { it.copyTo(out) }; session.fsync(out) }
                } finally { c.disconnect() }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val done = PendingIntent.getBroadcast(context, id, Intent(context, UpdateReceiver::class.java).putExtra(UpdateReceiver.AUTO, auto), flags)
                session.commit(done.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }
}

/** Android's answers about the update: show its Install screen, or say what went wrong. */
class UpdateReceiver : BroadcastReceiver() {
    companion object { const val AUTO = "evs.auto" }

    override fun onReceive(context: Context, intent: Intent) {
        val auto = intent.getBooleanExtra(AUTO, false)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (auto && status != PackageInstaller.STATUS_SUCCESS) {
            // Nobody is at the tablet: don't pop up Android's Install screen or an error.
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (id >= 0) runCatching { context.packageManager.packageInstaller.abandonSession(id) }
            }
            return
        }
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // Android restarts the updated app
            PackageInstaller.STATUS_FAILURE_ABORTED -> Toast.makeText(context, "Update cancelled", Toast.LENGTH_SHORT).show()
            else -> Toast.makeText(context, "Update failed: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown"),
                Toast.LENGTH_LONG).show()
        }
    }
}
