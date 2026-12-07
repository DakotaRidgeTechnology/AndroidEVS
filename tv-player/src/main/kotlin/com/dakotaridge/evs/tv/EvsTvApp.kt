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
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.VideoCache
import android.media.AudioManager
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
    lateinit var apps: AppLauncher
    /** The streaming apps last told to the hub (on connecting). */
    @Volatile private var appsSaid: List<String>? = null
    /** Set by the tablet's "Identify": this TV's name, shown big for a few seconds. */
    val identity = MutableStateFlow<Message.ShowIdentity?>(null)
    /** A welcome over everything ("Welcome, the Johnson family"), from the tablet; null: none. */
    val welcome = MutableStateFlow<Message.ShowWelcome?>(null)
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
    /** This box's copies of the hub's library videos (played from here when present). */
    lateinit var videos: VideoCache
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
        videos = VideoCache(File(filesDir, "videos")) { url, into ->
            http.prepareGet(url).execute { resp ->
                check(resp.status.isSuccess()) { "HTTP ${resp.status}" }
                into.outputStream().use { resp.bodyAsChannel().copyTo(it) }
            }
        }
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
                    apps = apps.installed().also { appsSaid = it },
                    fullKiosk = Kiosk.isDeviceOwner(this),
                ))
            },
            scope = scope,
            now = SystemClock::elapsedRealtime,
        )
        player = ExoPlayer.Builder(this).build()
        power = DisplayPower(this) { engine.stop() }
        apps = AppLauncher(this, power)
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        engine = PlaybackEngine(player, hub, hubLocator, scope, displayOn = { power.isOn },
            localCopy = { path -> videos.local(path)?.let { android.net.Uri.fromFile(it).toString() } },
            // On a playback box with HDMI-CEC volume control (set at provisioning), Android
            // passes this to the TV: the TV's own volume, as with its remote.
            adjustVolume = { up ->
                runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0) }
            })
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
            hub.incoming.filterIsInstance<Message.ShowWelcome>().collect { w ->
                welcome.value = w.takeIf { it.text != null }
                engine.setCovered(welcome.value != null)
            }
        }
        // Netflix and the like (from the tablet), and back to the player.
        scope.launch {
            hub.incoming.filterIsInstance<Message.LaunchApp>().collect { apps.launch(it.app) }
        }
        // "Reboot" on the admin page. Only the device owner may; otherwise the hub uses adb.
        scope.launch {
            hub.incoming.filterIsInstance<Message.Reboot>().collect {
                runCatching {
                    getSystemService(android.app.admin.DevicePolicyManager::class.java)?.reboot(Kiosk.admin(this@EvsTvApp))
                }.onFailure { android.util.Log.w("EvsTvApp", "Couldn't reboot", it) }
            }
        }
        // An app installed or turned on (provision-tv.sh --streaming): tell the hub by reconnecting.
        scope.launch {
            while (true) {
                delay(60_000)
                if (hub.connected.value && appsSaid != null && apps.installed() != appsSaid) hub.reconnect()
            }
        }
        // Something sent to (or Stop on) a screen showing an app the tablet opened: the player back.
        scope.launch {
            hub.incoming.collect { m -> if ((m is Message.Play || m == Message.StopPlayback) && apps.opened != null) apps.backToPlayer() }
        }
        // The library's videos, copied to this box in the background (what's on screen first).
        scope.launch {
            hub.incoming.filterIsInstance<Message.Library>().collectLatest { lib ->
                delay(5_000) // let playback start first; a newer list cancels this one
                val onScreen = when (val s = engine.source) {
                    is MediaSource.HubFile -> listOf(s.path)
                    is MediaSource.Playlist -> s.items.map { it.path }
                    else -> emptyList()
                }
                withContext(Dispatchers.IO) { runCatching { videos.sync(lib.videos, HubLocator.httpBase(hubLocator.url()), onScreen) } }
            }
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
