package com.dakotaridge.evs.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.dakotaridge.evs.protocol.StandbyInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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
        // Pictures of this screen for the tablet's tiles, while the player is in front.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { ScreenGrab.run(this@MainActivity, app) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyHubExtra(intent)
    }

    /**
     * Set up from provisioning: `adb shell am start -n com.dakotaridge.evs.tv/.MainActivity
     * --es hub ws://10.0.0.5:8080/ws --es name "Perimeter 8" --es zone perimeter`
     */
    private fun applyHubExtra(intent: Intent?) {
        intent ?: return
        intent.getStringExtra("hub")?.let { app.hubLocator.setManual(it) }
        val name = intent.getStringExtra("name")
        val zone = intent.getStringExtra("zone")
        if (name != null || zone != null) app.setSuggestedPlacement(name, zone)
        else if (intent.hasExtra("hub")) app.hub.reconnect()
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
    override fun onStart() { super.onStart(); app.apps.playerShown(); app.engine.externalActivity = null }
    override fun onResume() { super.onResume(); Kiosk.apply(this) } // idempotent; cheap
    override fun onStop() {
        super.onStop()
        app.engine.externalActivity = app.apps.opened ?: "Another app is on screen (e.g. guest casting)"
    }
}

@Composable
private fun TvScreen(app: EvsTvApp) {
    val screen by app.engine.screen.collectAsStateWithLifecycle()
    val connected by app.hub.connected.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        when (val s = screen) {
            Screen.Video -> { VideoSurface(app); VideoOverlay(app) }
            is Screen.Web -> WebSurface(app, s.url)
            is Screen.Live -> LiveSurface(app, s)
            is Screen.YouTube -> YouTubeSurface(app, s)
            is Screen.Image -> RemoteImage(s.url)
            Screen.Idle -> StandbyScreen(app, connected)
        }
        WelcomeOverlay(app)
        IdentityOverlay(app)
    }
}

/**
 * A welcome from the tablet, over whatever the screen shows: the company's colours, its logo
 * (when the standby screen is a logo), and the words, big enough to read from the door.
 */
@Composable
private fun WelcomeOverlay(app: EvsTvApp) {
    val w by app.welcome.collectAsStateWithLifecycle()
    val msg = w ?: return
    val theme by app.theme.collectAsStateWithLifecycle()
    val standby by app.standby.collectAsStateWithLifecycle()
    val logo = standby?.takeIf { it.info?.kind == StandbyInfo.Kind.IMAGE }?.file
    val bitmap by produceState<ImageBitmap?>(null, logo) {
        value = logo?.let { f -> withContext(Dispatchers.IO) { decodeForScreen(f, 960, 540)?.asImageBitmap() } }
    }
    WelcomeCard(msg.text.orEmpty(), msg.subtitle, parseColor(theme.background, Color.Black), parseColor(theme.accent, Color(0xFF2563EB)), bitmap)
}

/** The welcome itself: the company's colours, its logo (not a full-screen slide), the words. */
@Composable
internal fun WelcomeCard(text: String, subtitle: String?, background: Color, accent: Color, logo: ImageBitmap?) {
    Box(Modifier.fillMaxSize().background(background), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(0.86f),
        ) {
            logo?.takeIf { !isFullScreenSlide(it.width, it.height) }?.let {
                Image(it, contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth(0.32f).fillMaxHeight(0.22f).padding(bottom = 40.dp))
            }
            // Big from across the room; smaller as it gets longer, so it stays in two or three lines.
            val size = when { text.length <= 34 -> 76; text.length <= 64 -> 60; else -> 46 }
            androidx.compose.material3.Text(
                text, color = Color.White, fontSize = size.sp, lineHeight = (size * 1.16f).sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Box(Modifier.padding(vertical = 28.dp).fillMaxWidth(0.12f).height(6.dp).background(accent))
            subtitle?.let {
                androidx.compose.material3.Text(it, color = Color(0xFFCBD5E1), fontSize = 36.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

/** "Identify" from the tablet: which TV is this? Big enough to read across a room. */
@Composable
private fun IdentityOverlay(app: EvsTvApp) {
    val id by app.identity.collectAsStateWithLifecycle()
    val msg = id ?: return
    Box(Modifier.fillMaxSize().background(Color(0xF5000000)), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.material3.Text(msg.name, color = Color.White, fontSize = 96.sp)
            androidx.compose.material3.Text(msg.zone ?: "Not in a zone yet", color = Color(0xFF94A3B8), fontSize = 40.sp)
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
                ScreenGrab.video = videoSurfaceView as? android.view.SurfaceView
            }
        },
        onRelease = { if (ScreenGrab.video === it.videoSurfaceView) ScreenGrab.video = null; it.player = null },
    )
}

@SuppressLint("SetJavaScriptEnabled") // needed for YouTube's embedded player and most sites
@Composable
private fun WebSurface(app: EvsTvApp, url: String) {
    val web = remember { androidx.compose.runtime.mutableStateOf<WebView?>(null) }
    MuteFollower(app, web.value)
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                // Sound off from the tablet: applied again on each page the site opens.
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) { if (app.engine.muted.value) muteWeb(view, true) }
                }
                webChromeClient = QuietChromeClient()
                web.value = this
            }
        },
        update = { view ->
            if (view.tag != url) {
                view.tag = url
                view.loadUrl(url)
            }
        },
        onRelease = { it.destroy() },
    )
}


/**
 * The project's name, and a QR code to its page, in the corner of a walkthrough (set per
 * video on the admin page). Small enough to leave the picture alone, big enough to scan
 * from a few steps away.
 */
@Composable
private fun VideoOverlay(app: EvsTvApp) {
    val overlay by app.engine.overlay.collectAsStateWithLifecycle()
    val o = overlay ?: return
    val link = o.link?.takeIf { it.isNotBlank() }
    val qr = remember(link) { link?.let { qrBitmap(it, 320)?.asImageBitmap() } }
    Box(Modifier.fillMaxSize().padding(32.dp)) {
        androidx.compose.foundation.layout.Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.align(Alignment.BottomStart)
                .background(Color(0xB3000000), androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(16.dp),
        ) {
            qr?.let {
                Image(it, contentDescription = null, modifier = Modifier.padding(end = 16.dp).size(140.dp)
                    .background(Color.White, androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).padding(6.dp))
            }
            Column {
                o.caption?.takeIf { it.isNotBlank() }?.let { Text(it, color = Color.White, fontSize = 34.sp) }
                if (qr != null) Text("Scan for more", color = Color(0xFFCBD5E1), fontSize = 18.sp)
            }
        }
    }
}

/** A QR code for [text], black on white, [size] pixels square. */
private fun qrBitmap(text: String, size: Int): Bitmap? = runCatching {
    val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size,
        mapOf(com.google.zxing.EncodeHintType.MARGIN to 1))
    val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.RGB_565)
}.getOrNull()

/** Shown whenever nothing is playing, and right after boot. */
@Composable
private fun StandbyScreen(app: EvsTvApp, connected: Boolean) {
    val standby by app.standby.collectAsStateWithLifecycle()
    val placement by app.placement.collectAsStateWithLifecycle()
    val guest by app.guestInfo.collectAsStateWithLifecycle()
    val theme by app.theme.collectAsStateWithLifecycle()
    val background = parseColor(theme.background, Color.Black)
    Box(Modifier.fillMaxSize().background(background), contentAlignment = Alignment.Center) {
        when (standby?.info?.kind) {
            StandbyInfo.Kind.IMAGE -> StandbyImage(standby!!.file)
            StandbyInfo.Kind.VIDEO -> StandbyVideo(standby!!.file)
            null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("EVS Player", color = Color.White, fontSize = 40.sp)
                Text("Upload a standby logo or video on the hub's admin page", color = Color.Gray, fontSize = 20.sp)
            }
        }
        // How guests share here: one slim strip along the bottom, out of the way of the logo.
        guest?.let { g ->
            val code = g.code
            if (code != null && (g.host != null || g.airplay != null)) {
                GuestFooter(g.host, g.airplay, code, Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp))
            }
        }
        // Which screen this is, so installers and staff can tell the boxes apart. Just the
        // name: zones are for the admin page and the tablet.
        placement?.let { p ->
            Text(
                p.name, color = Color(0xCCFFFFFF), fontSize = 16.sp,
                modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)
                    .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        // Installer hints stay small and only show when something needs attention.
        val hints = buildList {
            if (!connected) add("Looking for the hub at ${app.hubLocator.url()}")
            when {
                Kiosk.isDeviceOwner(app) -> {}
                Kiosk.isAdmin(app) -> add("Limited kiosk (full kiosk needs no account and a single user on this box)")
                else -> add("Kiosk mode off (run tools/provision-tv.sh)")
            }
        }
        if (hints.isNotEmpty()) {
            Text(
                hints.joinToString("  ·  "), color = Color.Gray, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.TopStart).background(Color(0x99000000)).padding(8.dp),
            )
        }
    }
}

/** "Share to this screen · connect.example.com · AirPlay "Perimeter" · Code 4821", in one strip. */
@Composable
internal fun GuestFooter(host: String?, airplay: String?, code: String, modifier: Modifier = Modifier) {
    val dot = @Composable { Text("\u00b7", color = Color(0xFF64748B), fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp)) }
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .background(Color(0x17FFFFFF), shape)
            .border(1.dp, Color(0x29FFFFFF), shape)
            .padding(horizontal = 26.dp, vertical = 10.dp),
    ) {
        Text("Share to this screen", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        host?.let { dot(); Text(it, color = Color(0xFFE2E8F0), fontSize = 18.sp) }
        airplay?.let { dot(); Text("AirPlay \u201c$it\u201d", color = Color(0xFFE2E8F0), fontSize = 18.sp) }
        dot()
        Text("Code ", color = Color(0xFF94A3B8), fontSize = 18.sp)
        Text(code, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

/** A photo from the hub (guest upload), fitted to the screen. */
@Composable
private fun RemoteImage(url: String) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, url) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val tmp = File(context.cacheDir, "shown-image")
                java.net.URL(url).openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                decodeForScreen(tmp)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        bitmap?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun StandbyImage(file: File) {
    // Decode off the main thread, scaled down to screen size so a huge logo can't run the box out of memory.
    val bitmap by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { decodeForScreen(file)?.asImageBitmap() }
    }
    bitmap?.let {
        // A full-screen slide (16:9, HD or more) fills the screen; anything else is a logo,
        // shown centred with room around it rather than blown up edge to edge.
        val modifier = if (isFullScreenSlide(it.width, it.height)) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth(0.6f).fillMaxHeight(0.5f)
        Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = modifier)
    }
}

internal fun isFullScreenSlide(w: Int, h: Int): Boolean = h > 0 && w >= 1280 && (w.toFloat() / h) in 1.6f..1.9f

/** Decoded no bigger than the screen needs, and turned the right way up (phone photos). */
private fun decodeForScreen(file: File, maxW: Int = 1920, maxH: Int = 1080): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxW || bounds.outHeight / (sample * 2) >= maxH) sample *= 2
    val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val degrees = runCatching {
        when (android.media.ExifInterface(file.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    }.getOrDefault(0f)
    if (degrees == 0f) return bitmap
    val m = android.graphics.Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true).also { if (it !== bitmap) bitmap.recycle() }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun StandbyVideo(file: File) {
    val context = LocalContext.current
    // A separate, muted, looping player so the main player is untouched and ready for content.
    val player = remember(file) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            playWhenReady = true
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { PlayerView(it).apply {
            useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; this.player = player
            ScreenGrab.video = videoSurfaceView as? android.view.SurfaceView
        } },
        onRelease = { if (ScreenGrab.video === it.videoSurfaceView) ScreenGrab.video = null; it.player = null },
    )
}

/** "#rrggbb" from the admin page; [fallback] if it doesn't parse. */
internal fun parseColor(hex: String, fallback: Color): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)
