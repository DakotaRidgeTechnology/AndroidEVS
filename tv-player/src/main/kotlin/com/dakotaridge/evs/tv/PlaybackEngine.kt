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
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.SyncSchedule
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
) {
    private var corrector = newCorrector()
    private val _screen = MutableStateFlow<Screen>(Screen.Idle)
    val screen: StateFlow<Screen> = _screen

    private var source: MediaSource? = null
    private var schedule: SyncSchedule? = null
    private var startJob: Job? = null
    var externalActivity: String? = null
        set(value) { field = value; report() }

    fun start() {
        scope.launch {
            hub.incoming.collect { msg ->
                when (msg) {
                    is Message.Play -> play(msg)
                    Message.StopPlayback -> stop()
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
        when (val s = cmd.source) {
            is MediaSource.HubFile -> playVideo("${HubLocator.httpBase(hubLocator.url())}/media/${s.path}", cmd)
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
        }
        report()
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
        source = null
        player.stop()
        player.clearMediaItems()
        _screen.value = Screen.Idle
        report()
    }

    private fun correctDrift() {
        val s = schedule ?: return
        if (!player.isPlaying) return
        val duration = player.duration.takeIf { it > 0 }
        val now = hub.now()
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
                    positionMs = if (isVideo) player.currentPosition else 0,
                    atHubMs = hub.clock.hubNow(hub.now()),
                    externalActivity = externalActivity,
                    displayOn = displayOn(),
                    liveStats = liveStats.takeIf { _screen.value is Screen.Live },
                )
            )
        )
    }

}
