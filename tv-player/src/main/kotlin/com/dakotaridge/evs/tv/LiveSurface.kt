package com.dakotaridge.evs.tv

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    // The page says when there's no picture (not connected, or an HDMI input sending no
    // frames, for 3 s): then a slate in the company's colours says so, instead of black.
    val picture = remember { mutableStateOf(true) }
    // The hub's word on an HDMI input's signal (it looks at the card's picture).
    val signal by app.engine.liveSignal.collectAsStateWithLifecycle()
    val web = remember { mutableStateOf<WebView?>(null) }
    androidx.compose.runtime.LaunchedEffect(signal, web.value) { web.value?.evaluateJavascript("hubSignal($signal)", null) }
    val sync by app.engine.liveSyncMs.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(sync, web.value) { web.value?.evaluateJavascript("setSync($sync)", null) }
    MuteFollower(app, web.value)
    Box(Modifier.fillMaxSize()) {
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
                    webChromeClient = QuietChromeClient()
                    addJavascriptInterface(LiveBridge(app.engine, s) { picture.value = it }, "EVS")
                    val origin = java.net.URI(s.whepUrl).resolve("/").toString()
                    loadDataWithBaseURL(origin, livePlayerPage(ctx, s, app.engine.muted.value), "text/html", "utf-8", null)
                    web.value = this
                }
            },
            onRelease = { it.destroy() },
        )
        if (!picture.value || !signal) NoPicture(app, s)
    }
}

/** "HDMI 1 — No signal", or "Waiting for the picture" for a share that hasn't started. */
@Composable
private fun NoPicture(app: EvsTvApp, s: Screen.Live) {
    val theme by app.theme.collectAsStateWithLifecycle()
    val background = parseColor(theme.background, Color(0xFF0B1120))
    val accent = parseColor(theme.accent, Color(0xFF2563EB))
    Box(Modifier.fillMaxSize().background(background), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.width(96.dp).height(6.dp).background(accent, RoundedCornerShape(3.dp)))
            Text(s.title.ifEmpty { if (s.isHdmi) "HDMI" else "Live" }, color = Color.White, fontSize = 56.sp,
                modifier = Modifier.padding(top = 28.dp))
            Text(if (s.isHdmi) "No signal" else "Waiting for the picture\u2026", color = Color(0xFFCBD5E1), fontSize = 32.sp,
                modifier = Modifier.padding(top = 8.dp))
            if (s.isHdmi) Text("Turn on the device connected to this input, or check its cable.",
                color = Color(0xFF94A3B8), fontSize = 20.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 20.dp))
        }
    }
}

private class LiveBridge(private val engine: PlaybackEngine, private val screen: Screen.Live, private val onPicture: (Boolean) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @JavascriptInterface fun stats(text: String) { main.post { engine.liveStats(text) } }
    @JavascriptInterface fun picture(on: Boolean) { main.post { onPicture(on) } }
    /** The stream is gone for good: back to standby (if this stream is still what's shown). */
    @JavascriptInterface fun end() { main.post { if (engine.screen.value == screen) engine.stop() } }
}

fun livePlayerPage(ctx: android.content.Context, s: Screen.Live, muted: Boolean = false): String {
    val page = ctx.assets.open("live-player.html").bufferedReader().use { it.readText() }
    val cfg = buildJsonObject { put("whep", s.whepUrl); put("hdmi", s.isHdmi); put("muted", muted); s.soundUrl?.let { put("sound", it) } }.toString()
    return page.replace(Regex("""/\*CONFIG\*/.*?/\*END\*/"""), Regex.escapeReplacement(cfg))
}

/** Sound off/on from the tablet, passed to the page shown (best effort for other sites). */
@Composable
fun MuteFollower(app: EvsTvApp, web: WebView?) {
    val muted by app.engine.muted.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(muted, web) { web?.let { muteWeb(it, muted) } }
}

fun muteWeb(web: WebView, muted: Boolean) = web.evaluateJavascript(
    "(function(m){if(window.evsMute){evsMute(m);return;}" +
        "document.querySelectorAll('video,audio').forEach(function(v){v.muted=m;});})($muted)", null)
