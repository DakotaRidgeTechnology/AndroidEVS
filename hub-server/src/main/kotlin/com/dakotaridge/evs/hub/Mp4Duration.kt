package com.dakotaridge.evs.hub

import java.io.File
import java.io.RandomAccessFile

/**
 * A video's length from its MP4/MOV header (moov/mvhd), without decoding anything.
 * Playlists need every item's length to keep screens in step. 0 when it can't be read
 * (WebM, or a damaged file): such a playlist still plays, just not in step.
 */
object Mp4Duration {
    fun read(file: File): Long = runCatching { RandomAccessFile(file, "r").use { find(it, 0, it.length(), "moov") } }.getOrDefault(0L)

    private fun find(f: RandomAccessFile, from: Long, to: Long, want: String): Long {
        var at = from
        while (at + 8 <= to) {
            f.seek(at)
            var size = f.readInt().toLong() and 0xffffffffL
            val type = ByteArray(4).also { f.readFully(it) }.toString(Charsets.ISO_8859_1)
            var header = 8L
            if (size == 1L) { size = f.readLong(); header = 16 }
            if (size == 0L) size = to - at
            if (size < header) return 0
            when {
                type == want && want == "moov" -> return find(f, at + header, at + size, "mvhd")
                type == want && want == "mvhd" -> {
                    f.seek(at + header)
                    val version = f.readUnsignedByte()
                    f.skipBytes(3)
                    return if (version == 1) {
                        f.skipBytes(16); val scale = f.readInt(); val d = f.readLong()
                        if (scale > 0 && d > 0) d * 1000 / scale else 0
                    } else {
                        f.skipBytes(8); val scale = f.readInt(); val d = f.readInt().toLong() and 0xffffffffL
                        if (scale > 0 && d > 0 && d != 0xffffffffL) d * 1000 / scale else 0
                    }
                }
            }
            at += size
        }
        return 0
    }
}
