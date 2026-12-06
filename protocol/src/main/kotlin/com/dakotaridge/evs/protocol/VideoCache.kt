package com.dakotaridge.evs.protocol

import java.io.File

/**
 * The TV's own copies of the hub's library videos, so a walkthrough plays from the box's
 * storage: no stutter when the network is busy, and nine screens don't all pull the same
 * file from the hub at once. Videos still in the library are fetched in the background,
 * the ones on screen first; [keepFreeBytes] of the box's storage is always left free, by
 * removing the copies used longest ago. Plain JVM code so it is tested off-device.
 */
class VideoCache(
    private val dir: File,
    private val keepFreeBytes: Long = 1_500L * 1024 * 1024,
    /** Free space where [dir] is. */
    private val freeBytes: () -> Long = { dir.usableSpace },
    /** Download [url] into [into]; throw on failure. */
    private val download: suspend (url: String, into: File) -> Unit,
) {
    init { dir.mkdirs(); dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() } }

    /** The local copy of hub file [path], if complete; marks it used. */
    fun local(path: String, sizeBytes: Long = 0): File? {
        val f = fileFor(path)
        if (!f.exists() || (sizeBytes > 0 && f.length() != sizeBytes)) return null
        f.setLastModified(System.currentTimeMillis())
        return f
    }

    /** Paths with a complete copy here. */
    fun cached(videos: List<LibraryVideo>): Set<String> = videos.filter { v ->
        fileFor(v.path).let { it.exists() && (v.sizeBytes <= 0 || it.length() == v.sizeBytes) }
    }.map { it.path }.toSet()

    /**
     * Bring the copies in line with the library: drop videos no longer in it, fetch the
     * rest, [first] (what's on screen) before the others. A video that doesn't fit, even
     * after removing older copies, is skipped (it streams from the hub). Returns how many
     * were fetched.
     */
    suspend fun sync(videos: List<LibraryVideo>, hubHttpBase: String, first: Collection<String> = emptyList()): Int {
        val wanted = videos.associateBy { name(it.path) }
        dir.listFiles()?.filter { it.isFile && it.name !in wanted && !it.name.endsWith(".part") }?.forEach { it.delete() }
        var fetched = 0
        val order = videos.sortedBy { if (it.path in first) 0 else 1 }
        for (v in order) {
            val target = fileFor(v.path)
            if (target.exists() && (v.sizeBytes <= 0 || target.length() == v.sizeBytes)) continue
            target.delete()
            if (!makeRoom(v.sizeBytes, keep = first.toSet() + v.path)) continue
            val tmp = File(dir, target.name + ".part")
            try {
                download(hubHttpBase + "/media/" + v.path, tmp)
                check(v.sizeBytes <= 0 || tmp.length() == v.sizeBytes) { "size ${tmp.length()} != ${v.sizeBytes}" }
                check(tmp.renameTo(target)) { "rename failed" }
                fetched++
            } catch (e: Exception) {
                tmp.delete()
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
        return fetched
    }

    /** Free enough for [size] plus the reserve, removing the copies used longest ago (not [keep]). */
    private fun makeRoom(size: Long, keep: Set<String>): Boolean {
        val keepNames = keep.map(::name).toSet()
        val old = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") && it.name !in keepNames }
            ?.sortedBy { it.lastModified() }.orEmpty().toMutableList()
        // Won't fit even with every other copy gone: remove nothing.
        if (freeBytes() + old.sumOf { it.length() } - size < keepFreeBytes) return false
        while (freeBytes() - size < keepFreeBytes) {
            val victim = old.removeFirstOrNull() ?: return false
            victim.delete()
        }
        return true
    }

    private fun fileFor(path: String) = File(dir, name(path))
    private fun name(path: String) = path.replace(Regex("[^A-Za-z0-9._-]"), "_")
}
