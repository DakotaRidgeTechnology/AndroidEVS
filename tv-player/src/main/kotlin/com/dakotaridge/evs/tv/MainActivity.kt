package com.dakotaridge.evs.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

class MainActivity : ComponentActivity() {
    private val app get() = application as EvsTvApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyHubExtra(intent)
        setContent { TvScreen(app) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyHubExtra(intent)
    }

    /** `adb shell am start -n com.dakotaridge.evs.tv/.MainActivity --es hub ws://10.0.0.5:8080/ws` */
    private fun applyHubExtra(intent: Intent?) {
        intent?.getStringExtra("hub")?.let { app.hubLocator.setManual(it) }
    }

    private var backPresses = 0
    private var firstBackAt = 0L

    /**
     * BACK does nothing on a kiosk screen, except 5 presses within 3 s, which opens Android
     * settings: the installer's way in once the player has replaced the home screen.
     */
    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - firstBackAt > 3_000) { firstBackAt = now; backPresses = 0 }
        if (++backPresses >= 5) {
            backPresses = 0
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    // When something else takes the screen (most often a guest casting), tell the hub.
    override fun onStart() { super.onStart(); app.engine.externalActivity = null }
    override fun onStop() { super.onStop(); app.engine.externalActivity = "Another app is on screen (e.g. guest casting)" }
}

@Composable
private fun TvScreen(app: EvsTvApp) {
    val screen by app.engine.screen.collectAsStateWithLifecycle()
    val connected by app.hub.connected.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        when (val s = screen) {
            Screen.Video -> VideoSurface(app)
            is Screen.Web -> WebSurface(s.url)
            Screen.Idle -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("EVS Player", color = Color.White, fontSize = 40.sp)
                Text(
                    if (connected) "Connected to hub. Waiting for content." else "Looking for the hub at ${app.hubLocator.url()}",
                    color = Color.Gray, fontSize = 20.sp,
                )
                Text(
                    if (Kiosk.isDeviceOwner(app)) "Kiosk mode on" else "Kiosk mode off (run tools/provision-tv.sh)",
                    color = Color.DarkGray, fontSize = 14.sp,
                )
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(app: EvsTvApp) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                player = app.player
            }
        },
        onRelease = { it.player = null },
    )
}

@SuppressLint("SetJavaScriptEnabled") // needed for YouTube's embedded player and most sites
@Composable
private fun WebSurface(url: String) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = WebViewClient()
                webChromeClient = WebChromeClient()
            }
        },
        update = { if (it.url != url) it.loadUrl(url) },
        onRelease = { it.destroy() },
    )
}
