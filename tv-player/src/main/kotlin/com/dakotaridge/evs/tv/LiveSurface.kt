package com.dakotaridge.evs.tv

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A live stream from the hub's relay (screen share, AirPlay, HDMI input), played over WebRTC
 * by the app's own page (assets/live-player.html). The page's origin is the relay, so it
 * can talk to it; it is laid out 1920 pixels wide, and it reports what the box receives.
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun LiveSurface(app: EvsTvApp, s: Screen.Live) = key(s) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                webViewClient = WebViewClient()
                webChromeClient = WebChromeClient()
                addJavascriptInterface(LiveStats(app.engine), "EVS")
                val origin = java.net.URI(s.whepUrl).resolve("/").toString()
                loadDataWithBaseURL(origin, livePlayerPage(ctx, s), "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() },
    )
}

private class LiveStats(private val engine: PlaybackEngine) {
    private val main = Handler(Looper.getMainLooper())
    @JavascriptInterface fun stats(text: String) { main.post { engine.liveStats(text) } }
}

fun livePlayerPage(ctx: android.content.Context, s: Screen.Live): String {
    val page = ctx.assets.open("live-player.html").bufferedReader().use { it.readText() }
    val cfg = buildJsonObject { put("whep", s.whepUrl) }.toString()
    return page.replace(Regex("""/\*CONFIG\*/.*?/\*END\*/"""), Regex.escapeReplacement(cfg))
}
