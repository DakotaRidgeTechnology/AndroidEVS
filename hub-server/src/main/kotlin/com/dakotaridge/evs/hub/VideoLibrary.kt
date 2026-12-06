package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Overlay
import com.dakotaridge.evs.protocol.PlaylistItem
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom

/**
 * Videos kept on the hub for the screens (e.g. walkthroughs of homes): uploaded once on the
 * admin page, kept until deleted there, and played on any screen from the guest page (those
 * marked for guests) on a loop. Files live in [dir] (media/library, served to the screens
 * at /media/library/...), their titles and settings in library.json beside them.
 */
class VideoLibrary(private val dir: File) {
    @Serializable
    data class Video(
        val id: String,
        val title: String,
        val type: String,
        val size: Long,
        val addedAt: Long,
        /** On the guest page. */
        val guests: Boolean = true,
        /** Length, from the file's header (0: unknown, e.g. WebM). Playlists need it to stay in step. */
        val durationMs: Long = 0,
        /** Show the title, and a QR code for [link] if there is one, over the video on the screens. */
        val overlay: Boolean = false,
        /** E.g. the project's page: shown as a QR code with the overlay. */
        val link: String? = null,
    ) {
        val fileName: String get() = "$id.${extensions[type] ?: "mp4"}"
        /** The file, relative to the media folder (the library is its "library" folder). */
        val path: String get() = "library/$fileName"
        val shownOverlay: Overlay? get() = if (overlay) Overlay(title, link) else null
        val source: MediaSource.HubFile get() = MediaSource.HubFile(path, title, shownOverlay)
        val item: PlaylistItem get() = PlaylistItem(path, title, durationMs, shownOverlay)
        /** Is a screen showing this video (whatever its title was when it was sent)? */
        fun isShownBy(s: MediaSource?): Boolean = (s as? MediaSource.HubFile)?.path == path
    }

    class Rejected(message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val meta = File(dir, "library.json")
    private val random = SecureRandom()
    /** Called with the new list after every change (the tablet's list follows it). */
    var onChange: ((List<Video>) -> Unit)? = null

    private var videos: List<Video> = runCatching {
        json.decodeFromString(ListSerializer(Video.serializer()), meta.readText())
    }.getOrDefault(emptyList()).let { list ->
        // Videos from before lengths were kept: read them once.
        if (list.none { it.durationMs == 0L && it.type != "video/webm" }) list
        else list.map { v -> if (v.durationMs == 0L && v.type != "video/webm") v.copy(durationMs = Mp4Duration.read(File(dir, v.fileName))) else v }
            .also { runCatching { writeMeta(it) } }
    }

    @Synchronized fun list(): List<Video> = videos.filter { file(it).exists() }
    @Synchronized fun get(id: String): Video? = list().firstOrNull { it.id == id }
    fun file(v: Video) = File(dir, v.fileName)
    fun freeBytes(): Long = dir.also { it.mkdirs() }.usableSpace

    /** Stream an upload to disk. Throws [Rejected] for a wrong type, a full disk or an empty file. */
    suspend fun add(contentType: String, fileName: String, length: Long?, body: ByteReadChannel): Video {
        val type = contentType.substringBefore(';').trim().lowercase()
        val ext = extensions[type] ?: throw Rejected("MP4, MOV or WebM videos only")
        if (length != null && length > MAX_BYTES) throw Rejected("That file is over ${MAX_BYTES / GB} GB")
        dir.mkdirs()
        // Leave room for everything else on the hub.
        if (length != null && dir.usableSpace - length < 2 * GB) throw Rejected("Not enough space left on the hub for that file")
        val id = ByteArray(6).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val part = File(dir, "$id.part")
        try {
            part.outputStream().use { out -> LimitedOutput(out, MAX_BYTES).use { body.copyTo(it) } }
            if (part.length() == 0L) throw Rejected("The file is empty")
            val duration = if (type == "video/webm") 0L else Mp4Duration.read(part)
            val v = Video(id, titleFrom(fileName), type, part.length(), System.currentTimeMillis(), durationMs = duration)
            if (!part.renameTo(File(dir, "$id.$ext"))) throw Rejected("Couldn't save the file")
            synchronized(this) { videos = videos + v; save() }
            return v
        } catch (e: LimitedOutput.TooBig) {
            throw Rejected("That file is over ${MAX_BYTES / GB} GB")
        } finally {
            part.delete()
        }
    }

    @Synchronized fun rename(id: String, title: String): Boolean = update(id) { it.copy(title = title.trim().take(80).ifEmpty { it.title }) }
    @Synchronized fun setGuests(id: String, on: Boolean): Boolean = update(id) { it.copy(guests = on) }
    @Synchronized fun setOverlay(id: String, on: Boolean, link: String?): Boolean = update(id) {
        it.copy(overlay = on, link = link?.trim()?.take(500)?.ifEmpty { null })
    }

    /** Moves a video up (-1) or down (+1) in the list, which is the guest page's order too. */
    @Synchronized fun move(id: String, by: Int): Boolean {
        val i = videos.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return false
        val j = (i + by).coerceIn(0, videos.size - 1)
        videos = videos.toMutableList().apply { add(j, removeAt(i)) }
        save(); return true
    }

    @Synchronized fun delete(id: String): Video? {
        val v = videos.firstOrNull { it.id == id } ?: return null
        file(v).delete()
        videos = videos - v; save()
        return v
    }

    private fun update(id: String, change: (Video) -> Video): Boolean {
        if (videos.none { it.id == id }) return false
        videos = videos.map { if (it.id == id) change(it) else it }
        save(); return true
    }

    private fun save() {
        writeMeta(videos)
        runCatching { onChange?.invoke(list()) } // saved either way: never fail the edit over a tablet
    }

    private fun writeMeta(list: List<Video>) {
        dir.mkdirs()
        val t = File(dir, "library.json.tmp")
        t.writeText(json.encodeToString(ListSerializer(Video.serializer()), list))
        t.renameTo(meta)
    }

    companion object {
        private const val GB = 1024L * 1024 * 1024
        const val MAX_BYTES = 20 * GB
        val extensions = mapOf("video/mp4" to "mp4", "video/quicktime" to "mov", "video/webm" to "webm")

        /** "lake-house_walkthrough_v3.mp4" -> "lake house walkthrough v3" */
        fun titleFrom(fileName: String): String =
            fileName.substringAfterLast('/').substringBeforeLast('.').replace(Regex("[_-]+"), " ").trim().take(80).ifEmpty { "Video" }
    }
}
