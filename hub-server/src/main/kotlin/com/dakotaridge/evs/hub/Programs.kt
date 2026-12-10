package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.EvsJson
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaylistInfo
import com.dakotaridge.evs.protocol.Scene
import com.dakotaridge.evs.protocol.SceneSchedule
import com.dakotaridge.evs.protocol.SceneScreen
import com.dakotaridge.evs.protocol.Target
import kotlinx.serialization.Serializable
import java.io.File
import java.security.SecureRandom
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Playlists (library videos one after another), scenes (what every screen shows, saved
 * under a name and recalled with one tap) and the times scenes are recalled on their own.
 * Kept in [file] (data/programs.json).
 *
 * Never holds its lock while calling the fleet or the library, so it can be called from
 * either without lock-order trouble.
 */
class Programs(private val file: File?, private val fleet: Fleet, private val library: VideoLibrary) {
    @Serializable
    data class State(
        val playlists: List<PlaylistInfo> = emptyList(),
        val scenes: List<Scene> = emptyList(),
        val schedules: List<SceneSchedule> = emptyList(),
    )

    @Volatile var state: State = file?.takeIf { it.exists() }?.let {
        runCatching { EvsJson.decodeFromString(State.serializer(), it.readText()) }.getOrNull()
    } ?: State()
        private set

    private val random = SecureRandom()
    private fun newId() = ByteArray(5).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    /** Tell the tablets and the TVs (library and playlists), and the tablets (scenes). */
    fun announce() {
        fleet.setLibrary(library.list().map { it.toLibraryVideo() }, state.playlists)
        fleet.scenes = state.scenes
    }

    // ---- playlists ----

    /** The playlist as the screens get it: its videos that still exist, in order. Null if none do. */
    fun resolve(id: String): MediaSource.Playlist? {
        val p = state.playlists.firstOrNull { it.id == id } ?: return null
        val items = p.videoIds.mapNotNull { library.get(it)?.item }.ifEmpty { return null }
        return MediaSource.Playlist(p.id, p.name, items)
    }

    /** New ([id] null) or changed playlist. Returns it, or throws [IllegalArgumentException]. */
    fun savePlaylist(id: String?, name: String, videoIds: List<String>): PlaylistInfo {
        val n = name.trim().take(80).ifEmpty { throw IllegalArgumentException("A playlist needs a name") }
        val known = library.list().map { it.id }.toSet()
        val ids = videoIds.filter { it in known }
        val p = PlaylistInfo(id ?: newId(), n, ids)
        change { s ->
            if (id != null && s.playlists.none { it.id == id }) throw IllegalArgumentException("That playlist is gone")
            if (s.playlists.any { it.id != p.id && it.name.equals(n, ignoreCase = true) }) throw IllegalArgumentException("There's already a playlist called $n")
            s.copy(playlists = if (id == null) s.playlists + p else s.playlists.map { if (it.id == id) p else it })
        }
        refreshPlaying()
        return p
    }

    fun deletePlaylist(id: String) {
        // Screens playing it go back to standby first.
        val showing = fleet.snapshot().filter { it.online && (it.playback.source as? MediaSource.Playlist)?.id == id }.map { it.tvId }
        if (showing.isNotEmpty()) fleet.handleControl(Message.Stop(Target.Tvs(showing)))
        change { s -> s.copy(playlists = s.playlists.filter { it.id != id }) }
    }

    // ---- scenes ----

    /**
     * Save what every online screen shows now as a scene. Guests' shares and uploads (gone
     * soon) are left out; so is a screen showing something from outside the app. Replacing
     * an existing scene keeps what it had for screens that are offline now.
     */
    fun saveCurrent(name: String, id: String? = null): Scene {
        val n = name.trim().take(60).ifEmpty { throw IllegalArgumentException("A scene needs a name") }
        val tvs = fleet.snapshot()
        val now = tvs.filter { it.online && it.playback.externalActivity == null }.mapNotNull { tv ->
            val src = tv.playback.source
            if (src != null && isPassing(src)) null else SceneScreen(tv.tvId, src?.let(::fresh) ?: src, loop = true)
        }
        var saved: Scene? = null
        change { s ->
            val old = id?.let { i -> s.scenes.firstOrNull { it.id == i } ?: throw IllegalArgumentException("That scene is gone") }
            if (s.scenes.any { it.id != id && it.name.equals(n, ignoreCase = true) }) throw IllegalArgumentException("There's already a scene called $n")
            val onlineIds = now.map { it.tvId }.toSet()
            val kept = old?.screens.orEmpty().filter { it.tvId !in onlineIds && tvs.none { t -> t.tvId == it.tvId && t.online } }
            val scene = Scene(old?.id ?: newId(), n, now + kept)
            saved = scene
            s.copy(scenes = if (old == null) s.scenes + scene else s.scenes.map { if (it.id == old.id) scene else it })
        }
        return saved!!
    }

    fun renameScene(id: String, name: String) {
        val n = name.trim().take(60).ifEmpty { throw IllegalArgumentException("A scene needs a name") }
        change { s ->
            if (s.scenes.any { it.id != id && it.name.equals(n, ignoreCase = true) }) throw IllegalArgumentException("There's already a scene called $n")
            s.copy(scenes = s.scenes.map { if (it.id == id) it.copy(name = n) else it })
        }
    }

    /** Set what one screen shows in a scene ([remove]: leave that screen alone). */
    fun setSceneScreen(id: String, screen: SceneScreen, remove: Boolean = false) = change { s ->
        s.copy(scenes = s.scenes.map { sc ->
            if (sc.id != id) sc
            else sc.copy(screens = sc.screens.filter { it.tvId != screen.tvId } + listOfNotNull(screen.takeUnless { remove }))
        })
    }

    fun moveScene(id: String, by: Int) = change { s ->
        val i = s.scenes.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return@change s
        val j = (i + by).coerceIn(0, s.scenes.size - 1)
        s.copy(scenes = s.scenes.toMutableList().apply { add(j, removeAt(i)) })
    }

    fun deleteScene(id: String) = change { s ->
        s.copy(scenes = s.scenes.filter { it.id != id }, schedules = s.schedules.filter { it.sceneId != id })
    }

    /**
     * Recall a scene: each screen in it shows what was saved, as it is now (a renamed
     * video's new title, a playlist's current videos). Screens with the same thing start
     * together, in step. Returns an error, or null.
     */
    fun recall(id: String): String? {
        val scene = state.scenes.firstOrNull { it.id == id } ?: return "That scene is gone"
        val online = fleet.snapshot().filter { it.online }.map { it.tvId }.toSet()
        val groups = scene.screens.filter { it.tvId in online }.mapNotNull { sc ->
            val src = sc.source
            if (src == null) sc else fresh(src)?.let { sc.copy(source = it) }
        }.groupBy { it.source to it.loop }
        if (groups.isEmpty()) return "None of that scene's screens are online"
        for ((key, screens) in groups) {
            val target = Target.Tvs(screens.map { it.tvId })
            val (source, loop) = key
            if (source == null) fleet.handleControl(Message.Stop(target))
            else fleet.handleControl(Message.SendContent(target, source, synced = true, loop = loop))
        }
        return null
    }

    // ---- scene schedules ----

    fun setSchedules(list: List<SceneSchedule>) {
        list.firstOrNull { PowerScheduler.parse(it.at) == null }?.let { throw IllegalArgumentException("Times are HH:mm (got ${it.at})") }
        change { s ->
            list.firstOrNull { sch -> s.scenes.none { it.id == sch.sceneId } }?.let { throw IllegalArgumentException("Unknown scene") }
            s.copy(schedules = list.map { if (it.id.isBlank()) it.copy(id = newId()) else it })
        }
    }

    /**
     * The library or a playlist changed: screens showing a library video or a playlist
     * whose content changed get it again (a deleted video's playlist without it, a new
     * overlay). Screens showing the same thing restart together, in step.
     */
    fun refreshPlaying() {
        val tvs = fleet.snapshot().filter { it.online }
        tvs.mapNotNull { tv -> tv.playback.source?.let { tv.tvId to it } }
            .filter { (_, src) -> src is MediaSource.Playlist || (src is MediaSource.HubFile && src.path.startsWith("library/")) }
            .groupBy({ it.second }, { it.first })
            .forEach { (shown, ids) ->
                val now = fresh(shown)
                when {
                    now != null && sameShow(shown, now) -> Unit
                    now == null -> fleet.handleControl(Message.Stop(Target.Tvs(ids)))
                    else -> fleet.handleControl(Message.SendContent(Target.Tvs(ids), now, synced = true, loop = true))
                }
            }
    }

    /** A source as it should be now: library videos and playlists as the library has them. Null: gone. */
    fun fresh(src: MediaSource): MediaSource? = when {
        src is MediaSource.Playlist -> resolve(src.id)
        src is MediaSource.HubFile && src.path.startsWith("library/") -> library.list().firstOrNull { it.path == src.path }?.source
        else -> src
    }

    /** Would look the same on screen: a new title alone doesn't restart a video. */
    private fun sameShow(a: MediaSource, b: MediaSource): Boolean = when {
        a is MediaSource.HubFile && b is MediaSource.HubFile -> a.path == b.path && a.overlay == b.overlay
        a is MediaSource.Playlist && b is MediaSource.Playlist ->
            a.items.map { it.path to it.overlay } == b.items.map { it.path to it.overlay }
        else -> a == b
    }

    /** Guests' shares and uploads, AirPlay: not kept in a scene. */
    private fun isPassing(src: MediaSource) = when (src) {
        is MediaSource.LiveStream -> !HdmiInputs.isInput(src.path)
        is MediaSource.HubFile -> src.path.startsWith("guest/")
        is MediaSource.HubImage -> src.path.startsWith("guest/")
        else -> false
    }

    private fun change(f: (State) -> State) {
        synchronized(this) {
            val next = f(state)
            if (next == state) return
            state = next
            file?.let { writeAtomically(it, EvsJson.encodeToString(State.serializer(), next)) }
        }
        announce()
    }

    private fun writeAtomically(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(f)
    }
}

internal fun VideoLibrary.Video.toLibraryVideo() =
    com.dakotaridge.evs.protocol.LibraryVideo(id, title, path, size, durationMs, shownOverlay)

/** When scene schedules fire: once a day each, at their time or within [catchUp] after it. */
class SceneScheduler(private val catchUp: Duration = Duration.ofMinutes(10)) {
    /** Fired today: by id and time, so moving a time later today fires it again. */
    private val fired = HashSet<Triple<String, LocalDate, java.time.LocalTime>>()

    fun due(schedules: List<SceneSchedule>, now: LocalDateTime): List<SceneSchedule> {
        val today = now.toLocalDate()
        fired.removeIf { it.second.isBefore(today.minusDays(1)) }
        return schedules.filter { s ->
            val at = PowerScheduler.parse(s.at) ?: return@filter false
            val start = today.atTime(at)
            s.enabled && now.dayOfWeek.value in s.days && !now.isBefore(start) && now.isBefore(start.plus(catchUp)) && fired.add(Triple(s.id, today, at))
        }
            // Two at the same minute: the later in the list wins, so it goes last.
            .sortedBy { PowerScheduler.parse(it.at) }
    }
}
