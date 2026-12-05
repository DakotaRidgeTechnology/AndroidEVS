package com.dakotaridge.evs.tv

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.dakotaridge.evs.protocol.HubConnection
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/** What the TV screen should show. */
sealed interface Screen {
    data object Idle : Screen
    data object Video : Screen
    data class Web(val url: String) : Screen
}

/**
 * Carries out the hub's commands on this TV. Video starts on the hub-clock instant the
 * hub chose, and is then kept on schedule: small drift is corrected by nudging the
 * playback speed, large drift by seeking.
 */
class PlaybackEngine(
    private val player: ExoPlayer,
    private val hub: HubConnection,
    private val hubLocator: HubLocator,
    private val scope: CoroutineScope, // must run on the main thread: ExoPlayer requires it
) {
    private data class Schedule(val startAtHubMs: Long, val startPositionMs: Long, val loop: Boolean)

    private val _screen = MutableStateFlow<Screen>(Screen.Idle)
    val screen: StateFlow<Screen> = _screen

    private var source: MediaSource? = null
    private var schedule: Schedule? = null
    private var startJob: Job? = null
    @Volatile var externalActivity: String? = null
        set(value) { field = value; report() }

    fun start() {
        scope.launch {
            hub.incoming.collect { msg ->
                when (msg) {
                    is Message.Play -> play(msg)
                    Message.StopPlayback -> stop()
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
            is MediaSource.HubFile -> playVideo("${hubHttpBase()}/media/${s.path}", cmd)
            is MediaSource.StreamUrl -> playVideo(s.url, cmd)
            is MediaSource.YouTube -> showWeb(
                "https://www.youtube.com/embed/${s.videoId}?autoplay=1&controls=0&rel=0" +
                    if (cmd.loop) "&loop=1&playlist=${s.videoId}" else ""
            )
            is MediaSource.WebPage -> showWeb(s.url)
        }
        report()
    }

    private fun hubHttpBase() = HubLocator.httpBase(hubLocator.url())

    private fun playVideo(url: String, cmd: Message.Play) {
        schedule = Schedule(cmd.startAtHubMs, cmd.startPositionMs, cmd.loop)
        player.setMediaItem(MediaItem.fromUri(url))
        player.repeatMode = if (cmd.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.playbackParameters = PlaybackParameters.DEFAULT
        player.playWhenReady = false
        player.prepare()
        val localStart = hub.clock.toLocal(cmd.startAtHubMs)
        val late = (System.currentTimeMillis() - localStart).coerceAtLeast(0)
        player.seekTo(cmd.startPositionMs + late)
        _screen.value = Screen.Video
        startJob = scope.launch {
            delay(localStart - System.currentTimeMillis())
            player.play()
        }
    }

    private fun showWeb(url: String) {
        schedule = null
        player.stop()
        _screen.value = Screen.Web(url)
    }

    private fun stop() {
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
        var expected = s.startPositionMs + (hub.clock.hubNow() - s.startAtHubMs)
        val duration = player.duration.takeIf { it > 0 }
        if (s.loop && duration != null) expected = Math.floorMod(expected, duration)
        var error = player.currentPosition - expected
        // Across a loop boundary, the short way round is the real error.
        if (s.loop && duration != null) error = Math.floorMod(error + duration / 2, duration) - duration / 2
        when {
            abs(error) > SEEK_THRESHOLD_MS -> {
                player.seekTo(expected)
                player.playbackParameters = PlaybackParameters.DEFAULT
            }
            abs(error) > SPEED_THRESHOLD_MS -> {
                // Ahead -> slow down, behind -> speed up, by at most 5%.
                val adjust = (error / 2_000f).coerceIn(-0.05f, 0.05f)
                player.playbackParameters = PlaybackParameters(1f - adjust)
            }
            else -> player.playbackParameters = PlaybackParameters.DEFAULT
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
                    atHubMs = hub.clock.hubNow(),
                    externalActivity = externalActivity,
                )
            )
        )
    }

    private companion object {
        const val SEEK_THRESHOLD_MS = 750L
        const val SPEED_THRESHOLD_MS = 25L
    }
}
