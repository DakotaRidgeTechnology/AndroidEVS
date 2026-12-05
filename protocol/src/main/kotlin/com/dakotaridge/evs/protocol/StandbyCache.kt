package com.dakotaridge.evs.protocol

import java.io.File

/**
 * Keeps the TV's local copy of the standby screen, so it shows at boot even before the
 * hub is reachable. Downloads go to a temp file and are only used once complete; a
 * half-downloaded logo is never shown. Plain JVM code so it is tested off-device.
 */
class StandbyCache(
    private val dir: File,
    /** Download [url] into [into]; throw on failure. */
    private val download: suspend (url: String, into: File) -> Unit,
) {
    private val metaFile = File(dir, "standby.json")

    data class Cached(val info: StandbyInfo, val file: File)

    init { dir.mkdirs() }

    /** What to show right now, from disk. */
    fun current(): Cached? = runCatching {
        val info = EvsJson.decodeFromString(StandbyInfo.serializer(), metaFile.readText())
        Cached(info, fileFor(info)).takeIf { it.file.length() == info.sizeBytes }
    }.getOrNull()

    /**
     * Bring the cache in line with the hub. Returns what to show afterwards; on a failed
     * download the previous standby stays in place.
     */
    suspend fun sync(info: StandbyInfo?, hubHttpBase: String): Cached? {
        if (info == null) { clear(); return null }
        current()?.takeIf { it.info.version == info.version }?.let { return it }
        val target = fileFor(info)
        val tmp = File(dir, "${target.name}.part")
        try {
            download(hubHttpBase + info.path, tmp)
            check(tmp.length() == info.sizeBytes) { "size ${tmp.length()} != ${info.sizeBytes}" }
            check(tmp.renameTo(target)) { "rename failed" }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            tmp.delete()
            return current()
        }
        val metaTmp = File(dir, "standby.json.tmp")
        metaTmp.writeText(EvsJson.encodeToString(StandbyInfo.serializer(), info))
        metaTmp.renameTo(metaFile)
        dir.listFiles()?.filter { it.name.startsWith("standby-") && it != target }?.forEach { it.delete() }
        return current()
    }

    private fun clear() {
        dir.listFiles()?.filter { it.name.startsWith("standby") }?.forEach { it.delete() }
    }

    private fun fileFor(info: StandbyInfo) = File(dir, "standby-${info.version}")
}
