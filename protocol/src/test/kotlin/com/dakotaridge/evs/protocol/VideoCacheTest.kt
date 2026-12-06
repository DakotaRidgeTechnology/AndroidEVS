package com.dakotaridge.evs.protocol

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoCacheTest {
    private val dir = Files.createTempDirectory("videos").toFile()
    private val fetched = mutableListOf<String>()
    /** A box with [capacity] bytes of storage for videos. */
    private fun cache(capacity: Long, reserve: Long = 100, fail: Set<String> = emptySet()) =
        VideoCache(dir, reserve, { capacity - (dir.listFiles()?.sumOf { it.length() } ?: 0) }) { url, into ->
            fetched += url
            if (fail.any { url.endsWith(it) }) { into.writeText("half"); error("network") }
            into.writeBytes(ByteArray(url.substringAfterLast('-').substringBefore('.').toInt()))
        }
    private fun v(n: String, size: Long) = LibraryVideo(n, n, "library/$n-$size.mp4", size)

    @Test
    fun fetchesOnScreenFirstAndDropsDeletedVideos() = runBlocking {
        val c = cache(10_000)
        val a = v("a", 300); val b = v("b", 200)
        assertEquals(2, c.sync(listOf(a, b), "http://hub", first = listOf(b.path)))
        assertEquals("http://hub/media/${b.path}", fetched.first())
        assertNotNull(c.local(a.path, 300))
        assertEquals(0, c.sync(listOf(a, b), "http://hub"), "already here")
        c.sync(listOf(b), "http://hub")
        assertNull(c.local(a.path), "gone from the library: gone from the box")
        assertEquals(setOf(b.path), c.cached(listOf(a, b)))
    }

    @Test
    fun keepsTheReserveFreeByRemovingTheLeastRecentlyUsed() = runBlocking {
        val c = cache(1_000, reserve = 300)
        val a = v("a", 300); val b = v("b", 300); val big = v("c", 900)
        c.sync(listOf(a, b), "http://h")
        c.local(a.path)?.setLastModified(System.currentTimeMillis() + 5_000) // a watched recently
        val d = v("d", 300)
        c.sync(listOf(a, b, d), "http://h")
        assertEquals(setOf(a.path, d.path), c.cached(listOf(a, b, d)), "b, used longest ago, made room")
        // Too big to ever fit beside what's on screen: skipped, and nothing removed for it.
        assertEquals(0, c.sync(listOf(a, d, big), "http://h", first = listOf(a.path)))
        assertEquals(setOf(a.path, d.path), c.cached(listOf(a, d, big)))
    }

    @Test
    fun aFailedDownloadLeavesNothingHalfDone() = runBlocking {
        val c = cache(10_000, fail = setOf("a-300.mp4"))
        c.sync(listOf(v("a", 300)), "http://h")
        assertNull(c.local("library/a-300.mp4"))
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") })
    }
}
