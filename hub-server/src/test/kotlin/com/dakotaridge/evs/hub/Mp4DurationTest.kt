package com.dakotaridge.evs.hub

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Mp4DurationTest {
    private fun res(name: String) = File(javaClass.getResource("/video/$name")!!.toURI())

    @Test
    fun readsTheLengthWhereverTheHeaderIs() {
        // ffmpeg test clips: header first (faststart), header last, and a .mov.
        assertTrue(Mp4Duration.read(res("faststart-7.5s.mp4")) in 7_450..7_550)
        assertTrue(Mp4Duration.read(res("moov-at-end-4s.mp4")) in 3_950..4_050)
        assertTrue(Mp4Duration.read(res("7.5s.mov")) in 7_450..7_550)
    }

    @Test
    fun anythingElseIsZero() {
        val junk = Files.createTempFile("junk", ".mp4").toFile().apply { writeBytes(ByteArray(5000) { 7 }) }
        assertEquals(0, Mp4Duration.read(junk))
        assertEquals(0, Mp4Duration.read(File("/no/such/file")))
        val empty = Files.createTempFile("empty", ".mp4").toFile()
        assertEquals(0, Mp4Duration.read(empty))
    }
}
