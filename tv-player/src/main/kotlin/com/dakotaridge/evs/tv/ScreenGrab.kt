package com.dakotaridge.evs.tv

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import com.dakotaridge.evs.protocol.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * A small picture of what this screen shows, for the tablet's tiles and the admin page: taken
 * a few seconds after the screen changes and every 10 s, and sent to the hub (which passes it
 * on only when it differs). Not during live video: see [send]. Only this app's own window can be pictured: while another app
 * is in front (a guest casting) nothing is sent, and the tablet says so instead.
 */
object ScreenGrab {
    /** The video surface on screen (main player or standby video), drawn outside the window. */
    @Volatile var video: SurfaceView? = null

    private const val W = 480
    private const val H = 270

    private const val TAG = "EvsScreenGrab"
    private val busy = Mutex()
    /** Why the last picture wasn't sent, logged once per change (not every 10 s). */
    @Volatile private var lastSkip: String? = null

    /**
     * Runs while the activity is started: a picture every 10 s, and one 3 s after the screen
     * changes. The two are separate, so a screen that keeps changing can't hold pictures back.
     */
    suspend fun run(activity: Activity, app: EvsTvApp) = coroutineScope {
        launch { app.engine.screen.collectLatest { delay(3_000); grab(activity, app) } }
        while (true) { delay(10_000); grab(activity, app) }
    }

    private suspend fun grab(activity: Activity, app: EvsTvApp) {
        if (!busy.tryLock()) return
        try {
            val skip = try { send(activity, app) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; "failed: $e" }
            if (skip != lastSkip) {
                if (skip == null) Log.i(TAG, "sending pictures again") else Log.w(TAG, "no picture: $skip")
                lastSkip = skip
            }
        } finally { busy.unlock() }
    }

    /** Null when a picture was sent; otherwise why not. */
    private suspend fun send(activity: Activity, app: EvsTvApp): String? {
        if (!app.power.isOn) return "the box is asleep"
        if (!app.hub.connected.value) return "not connected to the hub"
        // Live video (HDMI inputs, AirPlay, shared screens) plays in a WebView: copying the
        // window makes it draw an extra frame mid-stream, and the picture hitched every 10 s.
        // The hub takes the picture of its HDMI inputs itself.
        if (app.engine.screen.value is Screen.Live) return "live video (the hub takes the picture)"
        // A copy that never answers must not stop the pictures for good.
        val bitmap = withTimeoutOrNull(5_000) { take(activity) } ?: return "PixelCopy gave no picture in time (video=${video != null})"
        val b64 = withContext(Dispatchers.Default) {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 70, out)
            bitmap.recycle()
            java.util.Base64.getEncoder().encodeToString(out.toByteArray())
        }
        app.hub.send(Message.Thumbnail(b64))
        return null
    }

    /** The video surface if one is showing, else the app's window; scaled down by PixelCopy. */
    private suspend fun take(activity: Activity): Bitmap? = suspendCancellableCoroutine { cont ->
        val bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val done = PixelCopy.OnPixelCopyFinishedListener { result ->
            if (cont.isActive) cont.resume(if (result == PixelCopy.SUCCESS) bitmap else null.also { bitmap.recycle() })
        }
        val main = Handler(Looper.getMainLooper())
        val surface = video?.takeIf { it.isAttachedToWindow && it.width > 0 && it.holder.surface?.isValid == true }
        try {
            when {
                surface != null -> PixelCopy.request(surface, bitmap, done, main)
                activity.window.decorView.width > 0 -> PixelCopy.request(activity.window, bitmap, done, main)
                else -> cont.resume(null)
            }
        } catch (e: IllegalArgumentException) { // the surface went away meanwhile
            if (cont.isActive) cont.resume(null)
        }
    }
}
