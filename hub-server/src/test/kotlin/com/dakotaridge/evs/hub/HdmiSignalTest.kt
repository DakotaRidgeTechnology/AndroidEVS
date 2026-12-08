package com.dakotaridge.evs.hub

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HdmiSignalTest {
    private val n = HdmiInputs.THUMB_W * HdmiInputs.THUMB_H

    @Test
    fun aFlatPictureIsNoSignalAnyDetailIsAPicture() {
        assertTrue(HdmiInputs.isFlat(ByteArray(n) { 16 }), "capture card black")
        assertTrue(HdmiInputs.isFlat(ByteArray(n) { (16 + it % 4).toByte() }), "black with a little noise")
        val slide = ByteArray(n) { 16 }.also { for (i in 0 until 40) it[20 * HdmiInputs.THUMB_W + 30 + i] = 120 }
        assertFalse(HdmiInputs.isFlat(slide), "a black slide with one line of text is a picture")
    }

    @Test
    fun signalReadsTheInputsFreshPictureCopy() {
        val dir = Files.createTempDirectory("hdmi").toFile()
        var now = 100_000L
        val h = HdmiInputs(namesFile = File(dir, "hdmi-names.json"), clock = { now })
        val f = File(dir, "hdmi/hdmi-1.gray").apply { parentFile.mkdirs() }
        assertNull(h.signal("hdmi-1"), "not running")
        f.writeBytes(ByteArray(n) { 16 }); f.setLastModified(now)
        assertEquals(false, h.signal("hdmi-1"))
        f.writeBytes(ByteArray(n) { (it % 200).toByte() }); f.setLastModified(now)
        assertEquals(true, h.signal("hdmi-1"))
        now += 5_000
        assertNull(h.signal("hdmi-1"), "stale: the pipeline stopped")
        f.writeBytes(ByteArray(10)); f.setLastModified(now)
        assertNull(h.signal("hdmi-1"), "half written")
    }

    @Test
    fun theScreensPictureComesFromTheHubsOwnCopy() {
        val dir = Files.createTempDirectory("hdmipic").toFile()
        var now = 100_000L
        val h = HdmiInputs(namesFile = File(dir, "hdmi-names.json"), clock = { now })
        val f = File(dir, "hdmi/hdmi-1.jpg").apply { parentFile.mkdirs() }
        assertNull(h.picture("hdmi-1"), "not running")
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
        f.writeBytes(jpeg); f.setLastModified(now)
        assertTrue(jpeg.contentEquals(h.picture("hdmi-1")))
        f.writeBytes(jpeg.copyOf(5)); f.setLastModified(now)
        assertNull(h.picture("hdmi-1"), "half written")
        f.writeBytes(jpeg); f.setLastModified(now); now += 6_000
        assertNull(h.picture("hdmi-1"), "stale")
        // The pipeline makes it: tee'd off the input, next to the signal check.
        val cmd = h.command(HdmiInputs.Card("hdmi-1", "1-2", "/dev/video0", "Card", null), sound = false).joinToString(" ")
        assertTrue(cmd.contains("jpegenc") && cmd.contains("location=${f.path}"), cmd)
    }
}
