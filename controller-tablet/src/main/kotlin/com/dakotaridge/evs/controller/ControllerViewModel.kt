package com.dakotaridge.evs.controller

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import com.dakotaridge.evs.protocol.StandbyInfo
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.OutgoingContent
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dakotaridge.evs.protocol.HubConnection
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PowerSchedule
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.ZoneInfo
import com.dakotaridge.evs.protocol.Zones
import com.dakotaridge.evs.protocol.LibraryVideo
import com.dakotaridge.evs.protocol.fleetView
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class ControllerViewModel(app: Application) : AndroidViewModel(app), ControlActions {
    val hubLocator = HubLocator(app).also { it.startDiscovery() }
    private val client = HttpClient(OkHttp) { install(WebSockets) }
    private val hub = HubConnection(
        client = client,
        url = hubLocator::url,
        hello = { Message.ControllerConnect("${Build.MANUFACTURER} ${Build.MODEL}") },
        scope = viewModelScope,
    ).also { it.start() }

    val connected: StateFlow<Boolean> = hub.connected
    val connectionError: StateFlow<String?> = hub.lastError

    val fleet: StateFlow<List<TvStatus>> = hub.fleetView(viewModelScope)

    /** The current standby screen as announced by the hub. */
    val standby: StateFlow<StandbyInfo?> = hub.incoming.filterIsInstance<Message.Standby>()
        .map { it.info }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Display power schedules, as the hub last announced them. */
    val schedules: StateFlow<List<PowerSchedule>> = hub.incoming.filterIsInstance<Message.Schedules>()
        .map { it.schedules }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The zone list, as the hub last announced it. */
    val zones: StateFlow<List<ZoneInfo>> = hub.incoming.filterIsInstance<Message.Zones>()
        .map { it.zones }.stateIn(viewModelScope, SharingStarted.Eagerly, Zones.defaults)

    /** The standby logo for the dashboard tiles: fetched from the hub, decoded small. */
    private val standbyImage: StateFlow<ImageBitmap?> = standby.mapLatest { info ->
        if (info?.kind != StandbyInfo.Kind.IMAGE) return@mapLatest null
        runCatching {
            val bytes = client.get("${hubHttp()}${info.path}").bodyAsBytes()
            withContext(Dispatchers.Default) { decodeSmall(bytes, 640)?.asImageBitmap() }
        }.getOrNull()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // ---- updating this app from the hub ----
    private val updater = AppUpdater(app) { hubHttp() }
    private val _update = MutableStateFlow<AppUpdateOffer?>(null)

    private suspend fun checkForUpdate(say: Boolean = false) {
        if (_update.value?.busy == true) return
        runCatching { updater.check() }
            .onSuccess { code ->
                _update.value = code?.let { AppUpdateOffer(it) }
                if (say) _errors.emit(if (code != null) "Build $code is on the hub: tap Update app at the top" else "This is the newest build the hub has (${updater.installed})")
            }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; if (say) _errors.emit("Couldn't reach the hub: ${it.message}") }
    }

    override fun checkForAppUpdate() { viewModelScope.launch { checkForUpdate(say = true) } }

    init {
        // On every (re)connection to the hub, and every half hour.
        viewModelScope.launch { connected.collect { if (it) checkForUpdate() } }
        viewModelScope.launch { while (true) { kotlinx.coroutines.delay(30 * 60_000L); if (connected.value) checkForUpdate() } }
    }

    override fun updateApp() {
        val offer = _update.value ?: return
        if (offer.busy) return
        if (!updater.mayInstall()) {
            _errors.tryEmit("Allow \"Install unknown apps\" for EVS Control, then tap Update app again")
            updater.askToMayInstall()
            return
        }
        viewModelScope.launch { install(offer, auto = false) }
    }

    private suspend fun install(offer: AppUpdateOffer, auto: Boolean) {
        _update.value = offer.copy(busy = true)
        runCatching { updater.install(auto) }
            .onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (!auto) _errors.emit("Update failed: ${e.message}")
            }
        // Android takes it from here (its Install screen); the app restarts when it's done.
        _update.value = offer.copy(busy = false)
    }

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val errors: SharedFlow<String> = _errors

    // ---- after-hours updates, and "Update tablets now" from the admin page ----
    /** When this tablet may update by itself (set on the admin page; the tablet's own clock). */
    private val updateWindow: StateFlow<Message.TabletUpdates> = hub.incoming.filterIsInstance<Message.TabletUpdates>()
        .stateIn(viewModelScope, SharingStarted.Eagerly, Message.TabletUpdates())
    /** The build last tried by itself, and on which day: each build gets one quiet try a night. */
    private var autoTried: Pair<Int, java.time.LocalDate>? = null

    private suspend fun updateIfAfterHours() {
        if (!connected.value || !updater.mayInstall()) return
        val now = java.time.LocalTime.now()
        if (!updateWindow.value.includes(now.hour * 60 + now.minute)) return
        checkForUpdate()
        val offer = _update.value ?: return
        val today = java.time.LocalDate.now()
        if (offer.busy || autoTried == offer.versionCode to today) return
        autoTried = offer.versionCode to today
        install(offer, auto = true)
    }

    init {
        viewModelScope.launch {
            while (true) { updateIfAfterHours(); kotlinx.coroutines.delay(15 * 60_000L) }
        }
        viewModelScope.launch {
            hub.incoming.filterIsInstance<Message.UpdateTabletApp>().collect {
                checkForUpdate()
                val offer = _update.value
                when {
                    offer == null -> Unit // already the newest build the hub has
                    offer.busy -> Unit
                    !updater.mayInstall() -> _errors.emit("The hub sent an app update: allow \"Install unknown apps\" for EVS Control, then tap Update app")
                    else -> install(offer, auto = false)
                }
            }
        }
    }

    init {
        viewModelScope.launch {
            hub.incoming.filterIsInstance<Message.Error>().collect { _errors.emit(it.message) }
        }
    }

    private data class Rest(val zones: List<ZoneInfo>, val standbyImage: ImageBitmap?, val update: AppUpdateOffer?, val library: Message.Library, val scenes: List<com.dakotaridge.evs.protocol.Scene>)

    /** The hub's video library and playlists, for the Videos list. */
    val library: StateFlow<Message.Library> = hub.incoming.filterIsInstance<Message.Library>()
        .stateIn(viewModelScope, SharingStarted.Eagerly, Message.Library(emptyList()))
    val scenes: StateFlow<List<com.dakotaridge.evs.protocol.Scene>> = hub.incoming.filterIsInstance<Message.Scenes>()
        .map { it.scenes }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The latest picture of each TV's screen, fetched from the hub when a TV sends a new one. */
    private val thumbnails = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())
    private val inputs: StateFlow<List<com.dakotaridge.evs.protocol.InputInfo>> = hub.incoming.filterIsInstance<Message.Inputs>()
        .map { it.inputs }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val thumbLoaded = HashMap<String, Long>()
    private val presentations: StateFlow<List<com.dakotaridge.evs.protocol.Presentation>> = hub.incoming.filterIsInstance<Message.Presentations>()
        .map { it.presentations }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val welcomes: StateFlow<List<com.dakotaridge.evs.protocol.Welcome>> = hub.incoming.filterIsInstance<Message.Welcomes>()
        .map { it.welcomes }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch {
            fleet.collect { tvs ->
                for (tv in tvs) {
                    if (tv.thumbVersion == 0L || thumbLoaded[tv.tvId] == tv.thumbVersion) continue
                    thumbLoaded[tv.tvId] = tv.thumbVersion
                    val id = tv.tvId
                    viewModelScope.launch {
                        runCatching {
                            val bytes = client.get("${hubHttp()}/api/thumb/${java.net.URLEncoder.encode(id, "UTF-8")}?v=${tv.thumbVersion}").bodyAsBytes()
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { decodeSmall(bytes, 480)?.asImageBitmap() }
                        }.getOrNull()?.let { img -> thumbnails.value = thumbnails.value + (id to img) }
                    }
                }
            }
        }
    }

    val uiState: StateFlow<ControlUiState> = combine(
        combine(connected, connectionError, fleet, ::Triple),
        standby, schedules, combine(zones, standbyImage, _update, library, scenes, ::Rest),
    ) { (c, err, f), sb, sch, r ->
        ControlUiState(c, err, hubLocator.url(), f, sb, sch, r.zones, r.standbyImage, r.update, r.library.videos, r.library.playlists, r.scenes,
            appBuild = updater.installed)
    }.combine(combine(thumbnails, inputs, presentations, welcomes, ::Quad)) { st, q ->
        st.copy(thumbnails = q.a, inputs = q.b, presentations = q.c, welcomes = q.d)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ControlUiState(hubUrl = hubLocator.url()))

    override fun send(target: Target, source: MediaSource, loop: Boolean) {
        hub.send(Message.SendContent(target, source, synced = true, loop = loop))
    }

    override fun move(fromTvId: String, to: Target, stopSource: Boolean) {
        hub.send(Message.MoveContent(fromTvId, to, stopSource))
    }

    override fun stop(target: Target) { hub.send(Message.Stop(target)) }

    override fun recallScene(id: String) { hub.send(Message.RecallScene(id)) }

    override fun saveScene(name: String, id: String?) {
        hub.send(Message.SaveScene(name, id))
        _errors.tryEmit("Scene “$name” saved")
    }

    override fun setVolume(target: Target, change: com.dakotaridge.evs.protocol.VolumeChange) { hub.send(Message.SetVolume(target, change)) }
    override fun openApp(target: Target, app: String?) { hub.send(Message.OpenApp(target, app)) }
    override fun saveWelcome(welcome: com.dakotaridge.evs.protocol.Welcome) { hub.send(Message.SaveWelcome(welcome)) }
    override fun deleteWelcome(id: String) { hub.send(Message.DeleteWelcome(id)) }
    override fun showSlide(target: Target, deckId: String, page: Int) {
        hub.send(Message.SendContent(target, MediaSource.Slide(deckId, page), synced = false))
    }

    override fun assign(tvId: String, name: String, zone: String?) { hub.send(Message.AssignTv(tvId, name, zone)) }

    override fun saveZones(zones: List<ZoneInfo>) { hub.send(Message.SaveZones(zones)) }

    override fun arrange(zone: String?, tvIds: List<String>) { hub.send(Message.ArrangeZone(zone, tvIds)) }

    override fun forget(tvId: String) { hub.send(Message.ForgetTv(tvId)) }

    override fun identify(tvId: String) { hub.send(Message.Identify(tvId)) }

    override fun setHubAddress(url: String?) { hubLocator.setManual(url) }

    override fun setPower(target: Target, on: Boolean) { hub.send(Message.SetPower(target, on)) }

    override fun setSchedules(schedules: List<PowerSchedule>) { hub.send(Message.SetSchedules(schedules)) }

    private fun hubHttp() = HubLocator.httpBase(hubLocator.url())

    override fun onCleared() {
        hub.stop()
        client.close()
    }
}

/** Decode an image no wider than [maxWidth] px: a logo can be a 4K PNG; a tile needs far less. */
internal fun decodeSmall(bytes: ByteArray, maxWidth: Int): android.graphics.Bitmap? {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2
    return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
        android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
