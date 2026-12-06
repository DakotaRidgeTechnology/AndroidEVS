package com.dakotaridge.evs.tv

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.JavascriptInterface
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
 * A YouTube video through YouTube's own player, kept on the hub's clock like a video file
 * (assets/youtube-sync.html does the timing). The page's origin names this app: YouTube
 * refuses an embed that doesn't say where it is ("Error 153").
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun YouTubeSurface(app: EvsTvApp, s: Screen.YouTube) = key(s) {
    val web = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<WebView?>(null) }
    MuteFollower(app, web.value)
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                // Honour the page's width=1920 viewport (YouTube sizes its quality to the player).
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                webViewClient = WebViewClient()
                webChromeClient = QuietChromeClient()
                addJavascriptInterface(HubClock(app.engine), "EVS")
                loadDataWithBaseURL(APP_ORIGIN, youTubeSyncPage(ctx, s, app.engine.muted.value), "text/html", "utf-8", null)
                web.value = this
            }
        },
        onRelease = { it.destroy() },
    )
}

/** What the page reads the hub's clock from. Only a number: harmless if YouTube's frame sees it. */
private class HubClock(private val engine: PlaybackEngine) {
    @JavascriptInterface fun hubNow(): Double = engine.hubNowMs().toDouble()
}

const val APP_ORIGIN = "https://com.dakotaridge.evs.tv"

fun youTubeSyncPage(ctx: android.content.Context, s: Screen.YouTube, muted: Boolean = false): String {
    val page = ctx.assets.open("youtube-sync.html").bufferedReader().use { it.readText() }
    val cfg = buildJsonObject {
        put("videoId", s.videoId); put("startAtHubMs", s.startAtHubMs); put("startPositionMs", s.startPositionMs)
        put("loop", s.loop); put("origin", APP_ORIGIN); put("muted", muted)
    }.toString()
    return page.replace(Regex("""/\*CONFIG\*/.*?/\*END\*/"""), Regex.escapeReplacement(cfg))
}
