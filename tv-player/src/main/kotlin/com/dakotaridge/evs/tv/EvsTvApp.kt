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
import com.dakotaridge.evs.protocol.StandbyCache
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Holds the hub connection and player for the life of the process, not of one activity. */
class EvsTvApp : Application() {
    lateinit var hubLocator: HubLocator
    lateinit var hub: HubConnection
    lateinit var engine: PlaybackEngine
    lateinit var player: ExoPlayer
    lateinit var power: DisplayPower
    /** Set by the tablet's "Identify": this TV's name, shown big for a few seconds. */
    val identity = MutableStateFlow<Message.ShowIdentity?>(null)
    /** Name and zone given at provisioning (`--name`, `--zone`); offered to the hub. */
    private val setup by lazy { getSharedPreferences("setup", MODE_PRIVATE) }

    /** Store the provisioning name/zone; reconnects so the hub hears them. */
    fun setSuggestedPlacement(name: String?, zone: String?) {
        if (name == null && zone == null) return
        setup.edit().apply {
            name?.let { putString("name", it) }
            zone?.let { putString("zone", it) }
        }.commit()
        if (placement.value == null && name != null) placement.value = Message.Placement(name, zone)
        hub.reconnect()
    }
    /** This TV's name and zone as the hub knows them, kept so they show before it connects. */
    val placement = MutableStateFlow<Message.Placement?>(null)
    /** Guest page address and code, when guests may share to this TV's zone. */
    val guestInfo = MutableStateFlow<Message.GuestInfo?>(null)
    /** Colours chosen on the admin page. */
    val theme = MutableStateFlow(Message.Theme())
    var kioskStatus: List<String> = emptyList()
        private set
    lateinit var standbyCache: StandbyCache
    /** The company standby screen, from local storage first so it shows at boot. */
    val standby = MutableStateFlow<StandbyCache.Cached?>(null)

    @SuppressLint("HardwareIds") // a stable per-device id is exactly what we want here
    override fun onCreate() {
        super.onCreate()
        kioskStatus = Kiosk.apply(this)
        val scope = MainScope()
        val deviceId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        hubLocator = HubLocator(this).also { it.startDiscovery() }
        val http = HttpClient(OkHttp) { install(WebSockets) }
        standbyCache = StandbyCache(File(filesDir, "standby")) { url, into ->
            http.prepareGet(url).execute { resp ->
                check(resp.status.isSuccess()) { "HTTP ${resp.status}" }
                into.outputStream().use { resp.bodyAsChannel().copyTo(it) }
            }
        }
        standby.value = standbyCache.current()
        // Until the hub says otherwise: the last name it gave, else the one given at provisioning.
        (setup.getString("shown_name", null)?.let { Message.Placement(it, setup.getString("shown_zone", null)) }
            ?: setup.getString("name", null)?.let { Message.Placement(it, setup.getString("zone", null)) })
            ?.let { placement.value = it }
        hub = HubConnection(
            client = http,
            url = hubLocator::url,
            hello = {
                Message.TvConnect(TvHello(
                    deviceId, "${Build.MANUFACTURER} ${Build.MODEL}", version,
                    suggestedName = setup.getString("name", null),
                    suggestedZone = setup.getString("zone", null),
                ))
            },
            scope = scope,
            now = SystemClock::elapsedRealtime,
        )
        player = ExoPlayer.Builder(this).build()
        power = DisplayPower(this) { engine.stop() }
        engine = PlaybackEngine(player, hub, hubLocator, scope, displayOn = { power.isOn })
        hub.start()
        engine.start()
        scope.launch {
            hub.incoming.filterIsInstance<Message.ShowIdentity>().collectLatest { msg ->
                identity.value = msg
                delay(msg.seconds * 1_000L)
                identity.value = null
            }
        }
        scope.launch {
            hub.incoming.filterIsInstance<Message.Placement>().collect { p ->
                placement.value = p
                setup.edit().putString("shown_name", p.name).putString("shown_zone", p.zone).apply()
            }
        }
        scope.launch {
            hub.incoming.filterIsInstance<Message.GuestInfo>().collect { guestInfo.value = it }
        }
        scope.launch {
            hub.incoming.filterIsInstance<Message.Theme>().collect { theme.value = it }
        }
        scope.launch {
            hub.incoming.filterIsInstance<Message.Power>().collect { power.set(it.on) }
        }
        scope.launch {
            hub.incoming.filterIsInstance<Message.Standby>().collect { msg ->
                standby.value = withContext(Dispatchers.IO) {
                    standbyCache.sync(msg.info, HubLocator.httpBase(hubLocator.url()))
                }
            }
        }
    }
}
