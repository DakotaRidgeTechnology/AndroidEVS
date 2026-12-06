package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.EvsJson
import com.dakotaridge.evs.protocol.StandbyInfo
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.io.File
import java.security.MessageDigest

/** The uploaded standby image/video, kept on disk under the hub's data directory. */
class StandbyStore(private val dir: File) {
    private val meta = File(dir, "standby.json")

    init { dir.mkdirs() }

    @Volatile var current: StandbyInfo? = runCatching {
        EvsJson.decodeFromString(StandbyInfo.serializer(), meta.readText())
    }.getOrNull()?.takeIf { fileFor(it).exists() }
        private set

    fun fileFor(info: StandbyInfo) = File(dir, "standby-${info.version}")

    class Rejected(message: String) : Exception(message)

    /** Stream an upload to disk, hashing as it goes. Throws [Rejected] for bad input. */
    suspend fun save(contentType: String, fileName: String, body: ByteReadChannel): StandbyInfo {
        val type = contentType.substringBefore(';').trim().lowercase()
        val kind = StandbyInfo.allowedTypes[type]
            ?: throw Rejected("Use a PNG, JPEG or WebP image, or an MP4 or WebM video (got $type)")
        val tmp = File.createTempFile("upload", ".part", dir)
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            var size = 0L
            val buf = ByteArray(64 * 1024)
            val head = java.io.ByteArrayOutputStream()
            tmp.outputStream().use { out ->
                while (true) {
                    val n = body.readAvailable(buf, 0, buf.size)
                    if (n == -1) break
                    if (n == 0) continue
                    size += n
                    if (size > StandbyInfo.MAX_BYTES) throw Rejected("File is over ${StandbyInfo.MAX_BYTES / 1024 / 1024} MB")
                    if (head.size() < 16) head.write(buf, 0, minOf(n, 16 - head.size()))
                    sha.update(buf, 0, n); out.write(buf, 0, n)
                }
            }
            if (size == 0L) throw Rejected("Empty file")
            // What the screens would show: a mislabelled file (an SVG called .png) would be a blank screen.
            if (!looksLike(type, head.toByteArray())) throw Rejected("That file isn't a real ${type.substringAfter('/').uppercase()}: save it as PNG, JPEG or WebP (or MP4/WebM for video) and try again")
            val version = sha.digest().joinToString("") { "%02x".format(it) }.take(16)
            val info = StandbyInfo(version, kind, type, size, fileName.take(120).ifBlank { "standby" })
            tmp.renameTo(fileFor(info))
            writeMeta(info)
            cleanOthers(info)
            current = info
            return info
        } finally {
            tmp.delete()
        }
    }

    private fun looksLike(type: String, h: ByteArray): Boolean {
        fun at(i: Int, vararg b: Int) = h.size >= i + b.size && b.indices.all { h[i + it] == b[it].toByte() }
        fun ascii(i: Int, t: String) = at(i, *t.map { it.code }.toIntArray())
        return when (type) {
            "image/png" -> at(0, 0x89, 0x50, 0x4E, 0x47)
            "image/jpeg" -> at(0, 0xFF, 0xD8, 0xFF)
            "image/webp" -> ascii(0, "RIFF") && ascii(8, "WEBP")
            "video/mp4" -> ascii(4, "ftyp")
            "video/webm" -> at(0, 0x1A, 0x45, 0xDF, 0xA3)
            else -> false
        }
    }

    fun clear() {
        current = null
        meta.delete()
        cleanOthers(null)
    }

    private fun writeMeta(info: StandbyInfo) {
        val t = File(dir, "standby.json.tmp")
        t.writeText(EvsJson.encodeToString(StandbyInfo.serializer(), info))
        t.renameTo(meta)
    }

    private fun cleanOthers(keep: StandbyInfo?) {
        dir.listFiles()?.filter { it.name.startsWith("standby-") && (keep == null || it != fileFor(keep)) }?.forEach { it.delete() }
    }
}
