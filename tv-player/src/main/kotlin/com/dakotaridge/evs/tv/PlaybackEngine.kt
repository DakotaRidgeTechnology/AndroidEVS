package com.dakotaridge.evs.tv

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.dakotaridge.evs.protocol.Correction
import com.dakotaridge.evs.protocol.DriftCorrector
import com.dakotaridge.evs.protocol.HubConnection
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.Overlay
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.PlaylistClock
import com.dakotaridge.evs.protocol.SyncSchedule
import com.dakotaridge.evs.protocol.VolumeChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the TV screen should show. */
sealed interface Screen {
    data object Idle : Screen
    data object Video : Screen
    data class Web(val url: String) : Screen
    /** A live stream from the relay (WHEP), in the app's own player page. */
    data class Live(val whepUrl: String, val title: String = "", val soundUrl: String? = null) : Screen {
        /** An HDMI input on the hub (relay path hdmi-N). */
        val isHdmi: Boolean get() = Regex("/hdmi-\\d+/whep$").containsMatchIn(whepUrl)
    }
    data class Image(val url: String) : Screen
    /** YouTube, kept on the hub's clock by the page (assets/youtube-sync.html). */
    data class YouTube(val videoId: String, val startAtHubMs: Long, val startPositionMs: Long, val loop: Boolean) : Screen
}

/**
 * Carries out the hub's commands on this TV. Video starts on the hub-clock instant the
 * hub chose and is kept there by [DriftCorrector] (tested in SyncSimulationTest).
 * All timing uses [HubConnection.now], a monotonic clock, never wall time.
 */
class PlaybackEngine(
    private val player: ExoPlayer,
    private val hub: HubConnection,
    private val hubLocator: HubLocator,
    private val scope: CoroutineScope, // must run on the main thread: ExoPlayer requires it
    private val newCorrector: () -> DriftCorrector = { DriftCorrector() },
    private val displayOn: () -> Boolean = { true },
    /** This box's own copy of a hub file, if it has one (VideoCache). */
    private val localCopy: (path: String) -> String? = { null },
    /** Volume up (true) or down by one step: on to the TV over HDMI-CEC where it can. */
    private val adjustVolume: (up: Boolean) -> Unit = {},
) {
    private var corrector = newCorrector()
    private val _screen = MutableStateFlow<Screen>(Screen.Idle)
    val screen: StateFlow<Screen> = _screen

    /** What the hub asked this screen to show. */
    var source: MediaSource? = null
        private set
    private var schedule: SyncSchedule? = null
    private var startJob: Job? = null
    /** The playlist playing, when its items' lengths are known (kept in step across items). */
    private var playlist: Pair<MediaSource.Playlist, PlaylistClock>? = null
    private var playlistStartHubMs = 0L

    private val _overlay = MutableStateFlow<Overlay?>(null)
    /** Project name and QR code over the video now on screen. */
    val overlay: StateFlow<Overlay?> = _overlay

    /** Muted from the tablet or admin page (what the hub is told). */
    private var userMuted = false
    /** Something covers the screen (a welcome): no sound from under it. */
    private var covered = false
    private val _muted = MutableStateFlow(false)
    /** Sound off (Message.Volume mute, or covered); every surface follows it. */
    val muted: StateFlow<Boolean> = _muted

    private fun applySound() {
        _muted.value = userMuted || covered
        player.volume = if (_muted.value) 0f else 1f
    }

    /** A welcome (or anything else) over the whole screen: sound off underneath while it's up. */
    fun setCovered(on: Boolean) {
        covered = on
        applySound()
    }

    init {
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { updateOverlay() }
        })
    }

    private fun updateOverlay() {
        _overlay.value = when (val s = source) {
            is MediaSource.HubFile -> s.overlay
            is MediaSource.Playlist -> s.items.getOrNull(player.currentMediaItemIndex)?.overlay
            else -> null
        }
    }

    private fun volume(msg: Message.Volume) {
        when (msg.change) {
            VolumeChange.MUTE -> userMuted = true
            VolumeChange.UNMUTE -> userMuted = false
            VolumeChange.UP, VolumeChange.DOWN -> {
                if (msg.change == VolumeChange.UP) userMuted = false
                repeat(msg.steps.coerceIn(1, 20)) { adjustVolume(msg.change == VolumeChange.UP) }
            }
        }
        applySound()
        report()
    }
    var externalActivity: String? = null
        set(value) { field = value; report() }

    fun start() {
        scope.launch {
            hub.incoming.collect { msg ->
                when (msg) {
                    is Message.Play -> play(msg)
                    Message.StopPlayback -> stop()
                    is Message.Volume -> volume(msg)
                    is Message.LiveSync -> _liveSyncMs.value = msg.targetMs
                    is Message.LiveSignal -> (_screen.value as? Screen.Live)?.takeIf { it.whepUrl.endsWith("/${msg.path}/whep") }
                        ?.let { _liveSignal.value = msg.signal }
                    else -> Unit
                }
            }
        }
        scope.launch {
            while (isActive) {
                correctDrift()
                report()
                delay(1_000)
            }
        }
    }

    private fun play(cmd: Message.Play) {
        startJob?.cancel()
        source = cmd.source
        playlist = null
        when (val s = cmd.source) {
            is MediaSource.HubFile -> playVideo(hubFileUrl(s.path), cmd)
            is MediaSource.Playlist -> playPlaylist(s, cmd)
            is MediaSource.StreamUrl -> playVideo(s.url, cmd)
            is MediaSource.YouTube -> {
                schedule = null
                player.stop()
                _screen.value = Screen.YouTube(s.videoId, cmd.startAtHubMs, cmd.startPositionMs, cmd.loop)
            }
            is MediaSource.WebPage -> showWeb(s.url)
            is MediaSource.LiveStream -> {
                // WebRTC from the relay, in the app's own page (live-player.html): 1080p-sized,
                // retries until the stream is there, and reports what it gets (liveStats).
                val host = HubLocator.httpBase(hubLocator.url()).substringAfter("://").substringBeforeLast(':')
                schedule = null
                player.stop()
                liveStats = null
                _liveSignal.value = true
                _screen.value = Screen.Live("http://$host:${s.port}/${s.path}/whep", s.title,
                    s.soundPath?.let { "http://$host:${s.port}/$it/whep" })
            }
            is MediaSource.HubImage -> {
                schedule = null
                player.stop()
                _screen.value = Screen.Image("${HubLocator.httpBase(hubLocator.url())}/media/${s.path}")
            }
            is MediaSource.Slide -> {
                schedule = null
                player.stop()
                _screen.value = Screen.Image("${HubLocator.httpBase(hubLocator.url())}/media/${s.path}")
            }
        }
        updateOverlay()
        report()
    }

    /** From the box's own storage when it has a copy, else streamed from the hub. */
    private fun hubFileUrl(path: String): String =
        localCopy(path) ?: "${HubLocator.httpBase(hubLocator.url())}/media/$path"

    /**
     * The playlist's videos one after another. With every length known, all screens work
     * out the same item and position from the hub clock ([PlaylistClock]), so they change
     * videos together and a screen that joins late lands where the others are.
     * [Message.Play.startPositionMs] is how far into the whole list to start.
     */
    private fun playPlaylist(p: MediaSource.Playlist, cmd: Message.Play) {
        val clockStart = cmd.startAtHubMs - cmd.startPositionMs
        val clock = PlaylistClock(clockStart, p.items.map { it.durationMs })
        playlist = if (clock.timed) p to clock else null
        playlistStartHubMs = clockStart
        schedule = null
        corrector = newCorrector()
        player.setMediaItems(p.items.map { MediaItem.fromUri(hubFileUrl(it.path)) })
        player.repeatMode = if (cmd.loop) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        player.playbackParameters = PlaybackParameters.DEFAULT
        player.playWhenReady = false
        player.prepare()
        _screen.value = Screen.Video
        startJob = scope.launch {
            withTimeoutOrNull(3_000) { while (!hub.clock.isReady) delay(50) }
            val localStart = hub.clock.toLocal(cmd.startAtHubMs)
            val late = (hub.now() - localStart).coerceAtLeast(0)
            clock.at(cmd.startAtHubMs + late)?.let { player.seekTo(it.index, it.offsetMs) }
            delay(localStart - hub.now())
            player.play()
        }
    }

    private fun playVideo(url: String, cmd: Message.Play) {
        val sched = SyncSchedule(cmd.startAtHubMs, cmd.startPositionMs, cmd.loop)
        schedule = sched
        corrector = newCorrector() // fresh seek learning per schedule
        player.setMediaItem(MediaItem.fromUri(url))
        player.repeatMode = if (cmd.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.playbackParameters = PlaybackParameters.DEFAULT
        player.playWhenReady = false
        player.prepare() // buffer during the hub's lead time
        _screen.value = Screen.Video
        startJob = scope.launch {
            // A start time is only meaningful once we know the hub's clock.
            withTimeoutOrNull(3_000) { while (!hub.clock.isReady) delay(50) }
            val localStart = hub.clock.toLocal(sched.startAtHubMs)
            val late = (hub.now() - localStart).coerceAtLeast(0)
            player.seekTo(sched.startPositionMs + late)
            delay(localStart - hub.now())
            player.play() // if still buffering it starts late; drift correction catches up
        }
    }

    private fun showWeb(url: String) {
        schedule = null
        player.stop()
        _screen.value = Screen.Web(url)
    }

    @Volatile private var liveStats: String? = null

    private val _liveSyncMs = MutableStateFlow(Message.LiveSync.DEFAULT_MS)
    /** Live video sync target from the hub (Message.LiveSync; 0 = off). */
    val liveSyncMs: StateFlow<Int> = _liveSyncMs

    private val _liveSignal = MutableStateFlow(true)
    /** For an HDMI input: does the hub see a picture on the card? (Message.LiveSignal) */
    val liveSignal: StateFlow<Boolean> = _liveSignal

    /** From the live player page, every few seconds: passed on to the hub (admin page). */
    fun liveStats(text: String) {
        if (_screen.value !is Screen.Live) return
        liveStats = text.take(200)
        report()
    }

    /** The hub's clock now, for the YouTube page. */
    fun hubNowMs(): Long = hub.clock.hubNow(hub.now())

    fun stop() {
        startJob?.cancel()
        schedule = null
        playlist = null
        source = null
        _overlay.value = null
        player.stop()
        player.clearMediaItems()
        _screen.value = Screen.Idle
        report()
    }

    private fun correctDrift() {
        if (!player.isPlaying) return
        val now = hub.now()
        playlist?.let { (p, clock) ->
            // In step across items: on the wrong item (one ran long, or this screen joined
            // late), jump to the right one; within an item, the usual nudging.
            val spot = clock.at(hub.clock.hubNow(now)) ?: return
            if (player.currentMediaItemIndex != spot.index) {
                val next = (spot.index + 1) % p.items.size
                val left = p.items[spot.index].durationMs - spot.offsetMs
                // Just changing over, a little early or late: let it settle.
                val changing = spot.offsetMs < 1_500 || (player.currentMediaItemIndex == next && left < 1_500)
                if (!changing) { player.seekTo(spot.index, spot.offsetMs); player.playbackParameters = PlaybackParameters.DEFAULT }
                return
            }
            val item = SyncSchedule(spot.itemStartHubMs, 0, loop = false)
            when (val c = corrector.correct(item, hub.clock.hubNow(now), player.currentPosition, null, now)) {
                is Correction.Seek -> { player.seekTo(spot.index, c.positionMs); player.playbackParameters = PlaybackParameters.DEFAULT }
                is Correction.Speed -> if (player.playbackParameters.speed != c.speed) player.playbackParameters = PlaybackParameters(c.speed)
                Correction.None -> Unit
            }
            return
        }
        val s = schedule ?: return
        val duration = player.duration.takeIf { it > 0 }
        when (val c = corrector.correct(s, hub.clock.hubNow(now), player.currentPosition, duration, now)) {
            is Correction.Seek -> { player.seekTo(c.positionMs); player.playbackParameters = PlaybackParameters.DEFAULT }
            is Correction.Speed -> if (player.playbackParameters.speed != c.speed) player.playbackParameters = PlaybackParameters(c.speed)
            Correction.None -> Unit
        }
    }

    private fun report() {
        val isVideo = _screen.value == Screen.Video
        hub.send(
            Message.StatusReport(
                PlaybackState(
                    source = source,
                    playing = if (isVideo) player.isPlaying else source != null,
                    positionMs = when {
                        !isVideo -> 0
                        // A playlist: how far into the whole list (so it can move to another screen in step).
                        playlist != null -> hub.clock.hubNow(hub.now()) - playlistStartHubMs
                        else -> player.currentPosition
                    },
                    atHubMs = hub.clock.hubNow(hub.now()),
                    externalActivity = externalActivity,
                    displayOn = displayOn(),
                    liveStats = liveStats.takeIf { _screen.value is Screen.Live },
                    muted = userMuted,
                )
            )
        )
    }

}
