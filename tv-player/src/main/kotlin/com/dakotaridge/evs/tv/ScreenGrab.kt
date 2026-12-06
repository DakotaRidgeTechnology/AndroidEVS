package com.dakotaridge.evs.tv

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import com.dakotaridge.evs.protocol.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * A small picture of what this screen shows, for the tablet's tiles: taken a few seconds
 * after the screen changes and every 10 s after that, and sent to the hub (which passes it
 * on only when it differs). Only this app's own window can be pictured: while another app
 * is in front (a guest casting) nothing is sent, and the tablet says so instead.
 */
object ScreenGrab {
    /** The video surface on screen (main player or standby video), drawn outside the window. */
    @Volatile var video: SurfaceView? = null

    private const val W = 480
    private const val H = 270

    /** Runs while the activity is started. */
    suspend fun run(activity: Activity, app: EvsTvApp) {
        app.engine.screen.collectLatest {
            delay(3_000) // let the new picture settle
            while (true) {
                runCatching { send(activity, app) }
                delay(10_000)
            }
        }
    }

    private suspend fun send(activity: Activity, app: EvsTvApp) {
        if (!app.power.isOn || !app.hub.connected.value) return
        val bitmap = take(activity) ?: return
        val b64 = withContext(Dispatchers.Default) {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 70, out)
            bitmap.recycle()
            java.util.Base64.getEncoder().encodeToString(out.toByteArray())
        }
        app.hub.send(Message.Thumbnail(b64))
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
