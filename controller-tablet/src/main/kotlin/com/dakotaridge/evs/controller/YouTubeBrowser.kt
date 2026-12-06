package com.dakotaridge.evs.controller

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.dakotaridge.evs.protocol.ContentParser
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Target
import kotlinx.coroutines.delay

/**
 * YouTube inside the app: search and browse YouTube's own mobile site, and send the video
 * that's open to the TVs. Only YouTube (and Google's sign-in) opens here, so it's no way out
 * of the pinned app; and videos never play on the tablet itself, so the front desk stays quiet.
 * [page] stands in for the web page in tests (a WebView draws nothing there).
 */
@Composable
fun YouTubeBrowser(
    state: ControlUiState,
    actions: ControlActions,
    selected: Set<String>,
    loop: Boolean,
    onClose: () -> Unit,
    initialVideo: MediaSource.YouTube? = null,
    page: (@Composable (Modifier) -> Unit)? = null,
) {
    val web = remember { mutableStateOf<WebView?>(null) }
    var video by remember { mutableStateOf(initialVideo) }
    var sentTo by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sentTo) { if (sentTo != null) { delay(4000); sentTo = null } }
    BackHandler { if (web.value?.canGoBack() == true) web.value?.goBack() else onClose() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("YouTube", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.width(16.dp))
                Text("Open a video, then send it to the TVs", style = MaterialTheme.typography.bodyMedium, color = EvsColors.muted)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { web.value?.loadUrl(HOME) }) { Text("Home") }
                Button(onClick = onClose) { Text("Close") }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (page != null) page(Modifier.fillMaxSize())
                else YouTubePage(
                    Modifier.fillMaxSize(),
                    onReady = { web.value = it },
                    onVideo = { v -> if (v?.videoId != video?.videoId || v?.title != video?.title) video = v },
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SendRow(state, selected, video, sentTo) { target, name ->
                video?.let { actions.send(target, it, loop); sentTo = name }
            }
        }
    }
}

/** What's open, and where it can go. */
@Composable
private fun SendRow(state: ControlUiState, selected: Set<String>, video: MediaSource.YouTube?, sentTo: String?, send: (Target, String) -> Unit) {
    Row(Modifier.fillMaxWidth().height(80.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(
                when { sentTo != null -> "Sent to $sentTo"; video != null -> "Send this video"; else -> "No video open" },
                style = MaterialTheme.typography.labelLarge, color = if (sentTo != null) EvsColors.playing else EvsColors.muted,
            )
            Text(video?.title ?: "Search or tap a video", style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val ready = video != null
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (selected.isNotEmpty()) {
                val name = "${selected.size} selected TV" + if (selected.size == 1) "" else "s"
                Button(enabled = ready, onClick = { send(Target.Tvs(selected.toList()), name) }) { Text(name) }
            }
            for (z in state.zones) if (state.tvsIn(z.id).isNotEmpty()) {
                OutlinedButton(enabled = ready, onClick = { send(Target.InZone(z.id), z.name) }) { Text(z.name) }
            }
            FilledTonalButton(enabled = ready, onClick = { send(Target.All, "all TVs") }) { Text("All TVs") }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubePage(modifier: Modifier, onReady: (WebView) -> Unit, onVideo: (MediaSource.YouTube?) -> Unit) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = true
                fun report(view: WebView) = onVideo(videoAt(view.url, view.title))
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !allowed(request.url)
                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { view.evaluateJavascript(NO_PLAYBACK, null) }
                    override fun onPageFinished(view: WebView, url: String?) { view.evaluateJavascript(NO_PLAYBACK, null); report(view) }
                    // YouTube changes page without loading one: this sees every change of address.
                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                        view.evaluateJavascript(NO_PLAYBACK, null); report(view)
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onReceivedTitle(view: WebView, title: String?) = report(view)
                }
                loadUrl(HOME)
                onReady(this)
            }
        },
        onRelease = { it.destroy() },
    )
}

private const val HOME = "https://m.youtube.com/"

/**
 * Keeps videos from playing on the tablet: any that starts is paused and muted at once.
 * Installed once per page (YouTube keeps one page while you browse).
 */
private const val NO_PLAYBACK = """(function(){
  if (window.__evsQuiet) return; window.__evsQuiet = true;
  var stop = function(v){ try { v.muted = true; v.pause(); } catch(e){} };
  document.addEventListener('play', function(e){ if (e.target && e.target.tagName === 'VIDEO') stop(e.target); }, true);
  document.addEventListener('playing', function(e){ if (e.target && e.target.tagName === 'VIDEO') stop(e.target); }, true);
  setInterval(function(){ document.querySelectorAll('video').forEach(function(v){ if (!v.paused || !v.muted) stop(v); }); }, 500);
})();"""

/** Sites the browser opens: YouTube, and Google's sign-in and cookie pages that YouTube sends you to. */
private val allowedHosts = setOf("youtube.com", "youtu.be", "accounts.google.com", "accounts.youtube.com", "consent.youtube.com", "consent.google.com")

internal fun allowed(url: Uri): Boolean = allowedUrl(url.scheme, url.host)

internal fun allowedUrl(scheme: String?, host: String?): Boolean {
    if (scheme != "https") return false
    val h = host?.lowercase() ?: return false
    return allowedHosts.any { h == it || h.endsWith(".$it") }
}

/** The video at [url], titled from the page ("Title - YouTube"); null when it isn't a video. */
internal fun videoAt(url: String?, pageTitle: String?): MediaSource.YouTube? {
    val yt = ContentParser.parse(url ?: return null) as? MediaSource.YouTube ?: return null
    val title = pageTitle?.trim()?.removeSuffix("- YouTube")?.trim()
        ?.takeIf { it.isNotEmpty() && it != "YouTube" && !it.startsWith("http") && !it.contains("youtube.com") }
    return if (title != null) yt.copy(title = title) else yt
}
