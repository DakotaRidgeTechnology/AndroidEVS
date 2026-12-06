package com.dakotaridge.evs.hub

import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoLibraryTest {
    private fun add(lib: VideoLibrary, name: String, type: String = "video/mp4", bytes: ByteArray = byteArrayOf(1, 2, 3)) =
        runBlocking { lib.add(type, name, bytes.size.toLong(), ByteReadChannel(bytes)) }

    @Test
    fun videosAreKeptWithTheirNamesOrderAndGuestSettingAcrossRestarts() {
        val dir = Files.createTempDirectory("lib").toFile()
        val lib = VideoLibrary(File(dir, "library"))
        val a = add(lib, "lake_house-walkthrough.mp4")
        val b = add(lib, "Farmhouse.mov", "video/quicktime")
        assertEquals("lake house walkthrough", a.title)
        assertTrue(lib.file(b).name.endsWith(".mov"))
        lib.rename(a.id, "  Lake House  ")
        lib.setGuests(b.id, false)
        lib.move(b.id, -1)

        val again = VideoLibrary(File(dir, "library")) // the hub restarted
        assertEquals(listOf("Farmhouse", "Lake House"), again.list().map { it.title })
        assertFalse(again.get(b.id)!!.guests)
        assertTrue(again.get(a.id)!!.isShownBy(com.dakotaridge.evs.protocol.MediaSource.HubFile(a.path, "old title")))
    }

    @Test
    fun deletingRemovesTheFile() {
        val lib = VideoLibrary(Files.createTempDirectory("lib").toFile())
        val a = add(lib, "a.mp4")
        val f = lib.file(a)
        assertTrue(f.exists())
        lib.delete(a.id)
        assertFalse(f.exists())
        assertNull(lib.get(a.id))
        assertEquals(emptyList(), lib.list())
    }

    @Test
    fun onlyVideosAndNoEmptyFiles() {
        val lib = VideoLibrary(Files.createTempDirectory("lib").toFile())
        assertFailsWith<VideoLibrary.Rejected> { add(lib, "a.jpg", "image/jpeg") }
        assertFailsWith<VideoLibrary.Rejected> { add(lib, "a.mp4", bytes = ByteArray(0)) }
        assertEquals(emptyList(), lib.list())
        assertEquals(emptyList(), lib.file(VideoLibrary.Video("x", "", "video/mp4", 0, 0)).parentFile.listFiles().orEmpty().filter { it.name.endsWith(".part") })
    }
}
