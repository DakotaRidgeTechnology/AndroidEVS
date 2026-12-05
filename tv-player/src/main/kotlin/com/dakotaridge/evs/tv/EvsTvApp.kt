package com.dakotaridge.evs.tv

import android.annotation.SuppressLint
import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.exoplayer.ExoPlayer
import com.dakotaridge.evs.protocol.HubConnection
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.TvHello
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.MainScope

/** Holds the hub connection and player for the life of the process, not of one activity. */
class EvsTvApp : Application() {
    lateinit var hubLocator: HubLocator
    lateinit var hub: HubConnection
    lateinit var engine: PlaybackEngine
    lateinit var player: ExoPlayer
    var kioskStatus: List<String> = emptyList()
        private set

    @SuppressLint("HardwareIds") // a stable per-device id is exactly what we want here
    override fun onCreate() {
        super.onCreate()
        kioskStatus = Kiosk.apply(this)
        val scope = MainScope()
        val deviceId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        hubLocator = HubLocator(this).also { it.startDiscovery() }
        hub = HubConnection(
            client = HttpClient(OkHttp) { install(WebSockets) },
            url = hubLocator::url,
            hello = { Message.TvConnect(TvHello(deviceId, "${Build.MANUFACTURER} ${Build.MODEL}", version)) },
            scope = scope,
            now = SystemClock::elapsedRealtime,
        )
        player = ExoPlayer.Builder(this).build()
        engine = PlaybackEngine(player, hub, hubLocator, scope)
        hub.start()
        engine.start()
    }
}
