package com.dakotaridge.evs.protocol

import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StandbyCacheTest {
    private val dir = Files.createTempDirectory("standby").toFile()
    private val hubFiles = mutableMapOf<String, ByteArray>()
    private var downloads = 0
    private var failNext = false

    private fun cache() = StandbyCache(dir) { url, into ->
        downloads++
        if (failNext) { into.writeBytes(byteArrayOf(1, 2)); throw IOException("network dropped") }
        into.writeBytes(hubFiles.getValue(url.removePrefix("http://hub")))
    }

    private fun publish(version: String, bytes: ByteArray, kind: StandbyInfo.Kind = StandbyInfo.Kind.IMAGE): StandbyInfo {
        val info = StandbyInfo(version, kind, "image/png", bytes.size.toLong(), "logo.png")
        hubFiles[info.path] = bytes
        return info
    }

    @Test
    fun downloadsOnceAndSurvivesRestart() = runTest {
        val logo = publish("v1", ByteArray(5000) { it.toByte() })
        assertContentEquals(logo.let { hubFiles[it.path] }, cache().sync(logo, "http://hub")!!.file.readBytes())
        cache().sync(logo, "http://hub") // same version: no new download
        assertEquals(1, downloads)
        // After a reboot, before the hub is reachable:
        assertEquals("v1", cache().current()!!.info.version)
    }

    @Test
    fun newUploadReplacesOldAndCleansUp() = runTest {
        cache().sync(publish("v1", ByteArray(10)), "http://hub")
        val video = publish("v2", ByteArray(20), StandbyInfo.Kind.VIDEO)
        val shown = cache().sync(video, "http://hub")!!
        assertEquals(StandbyInfo.Kind.VIDEO, shown.info.kind)
        assertEquals(listOf("standby-v2", "standby.json"), dir.list()!!.sorted())
    }

    @Test
    fun failedDownloadKeepsShowingPreviousLogo() = runTest {
        cache().sync(publish("v1", ByteArray(10)), "http://hub")
        failNext = true
        val shown = cache().sync(publish("v2", ByteArray(20)), "http://hub")
        assertEquals("v1", shown!!.info.version)
        assertEquals(listOf("standby-v1", "standby.json"), dir.list()!!.sorted(), "partial file left behind")
    }

    @Test
    fun resetToDefaultRemovesEverything() = runTest {
        cache().sync(publish("v1", ByteArray(10)), "http://hub")
        assertNull(cache().sync(null, "http://hub"))
        assertNull(cache().current())
        assertEquals(0, dir.list()!!.size)
    }

    @Test
    fun truncatedFileIsNotShown() = runTest {
        cache().sync(publish("v1", ByteArray(10)), "http://hub")
        File(dir, "standby-v1").writeBytes(ByteArray(3)) // e.g. storage corruption
        assertNull(cache().current())
    }
}
