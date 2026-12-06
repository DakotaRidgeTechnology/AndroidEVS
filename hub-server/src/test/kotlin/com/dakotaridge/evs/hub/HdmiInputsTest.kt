package com.dakotaridge.evs.hub

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HdmiInputsTest {
    /** A /sys with two USB capture cards (one with sound) and a built-in codec that isn't one. */
    private fun fakeSysfs(): File {
        val sys = Files.createTempDirectory("sys").toFile()
        fun dev(path: String) = File(sys, "devices/$path").apply { mkdirs() }
        fun node(cls: String, name: String, target: File, files: Map<String, String>) {
            val n = File(sys, "class/$cls/$name").apply { mkdirs() }
            files.forEach { (k, v) -> File(n, k).writeText(v + "\n") }
            Files.createSymbolicLink(File(n, "device").toPath(), target.toPath())
        }
        val camLink = dev("pci0000:00/0000:00:14.0/usb2/2-1/2-1:1.0")
        val camLinkSound = dev("pci0000:00/0000:00:14.0/usb2/2-1/2-1:1.2")
        val dongle = dev("pci0000:00/0000:00:14.0/usb1/1-3/1-3:1.0")
        node("video4linux", "video0", camLink, mapOf("index" to "0", "name" to "Cam Link 4K"))
        node("video4linux", "video1", camLink, mapOf("index" to "1", "name" to "Cam Link 4K"))  // metadata node
        node("video4linux", "video2", dongle, mapOf("index" to "0", "name" to "USB Video"))
        node("video4linux", "video9", dev("platform/codec"), mapOf("index" to "0", "name" to "codec"))
        node("sound", "card1", camLinkSound, mapOf("id" to "Link4K"))
        node("sound", "card0", dev("pci0000:00/0000:00:1f.3"), mapOf("id" to "PCH"))
        return sys
    }

    @Test
    fun findsCaptureCardsAndTheirSound() {
        val cards = HdmiInputs(sysfs = fakeSysfs()).cards()
        assertEquals(listOf("hdmi-1", "hdmi-2"), cards.map { it.id })
        assertEquals("/dev/video2", cards[0].device); assertNull(cards[0].alsa)              // port 1-3
        assertEquals("/dev/video0", cards[1].device); assertEquals("Link4K", cards[1].alsa)  // port 2-1
        assertEquals("Cam Link 4K", cards[1].product)
    }

    @Test
    fun pipelineSendsVideoAndSoundToTheRelay() {
        val card = HdmiInputs.Card("hdmi-2", "2-1", "/dev/video0", "Cam Link 4K", "Link4K")
        val cmd = HdmiInputs(gst = "gst-launch-1.0").command(card, sound = true).joinToString(" ")
        assertTrue("rtspclientsink name=relay location=rtsp://127.0.0.1:8554/hdmi-2" in cmd)
        assertTrue("v4l2src device=/dev/video0" in cmd)
        assertTrue("profile=constrained-baseline" in cmd)
        assertTrue("alsasrc device=plughw:CARD=Link4K,DEV=0" in cmd && "opusenc" in cmd)
        assertFalse("alsasrc" in HdmiInputs().command(card, sound = false).joinToString(" "))
    }

    @Test
    fun runsWhileShownStopsWhenNotAndRetriesWithoutSound() {
        val dir = Files.createTempDirectory("gst").toFile()
        val calls = File(dir, "calls")
        // A stand-in for gst-launch: fails at once when asked for sound, otherwise keeps running.
        val gst = File(dir, "gst").apply {
            writeText("#!/bin/sh\necho \"\$*\" >> ${calls.path}\ncase \"\$*\" in *alsasrc*) exit 1;; esac\nexec sleep 30\n")
            setExecutable(true)
        }
        var now = 1_000_000L
        val h = HdmiInputs(gst = gst.path, idleStopMs = 10_000, clock = { now })
        val card = HdmiInputs.Card("hdmi-1", "2-1", "/dev/video0", "Cam Link 4K", "Link4K")

        h.apply(setOf("hdmi-1"), listOf(card))                  // starts with sound...
        Thread.sleep(500); now += 1_000
        h.apply(setOf("hdmi-1"), listOf(card))                  // ...which failed: straight away without
        Thread.sleep(300)
        assertTrue(h.isRunning("hdmi-1"))
        val lines = calls.readLines()
        assertEquals(2, lines.size); assertTrue("alsasrc" in lines[0]); assertFalse("alsasrc" in lines[1])

        now += 5_000; h.apply(emptySet(), listOf(card))
        assertTrue(h.isRunning("hdmi-1"))                       // not shown for 5 s: keeps going
        now += 6_000; h.apply(emptySet(), listOf(card))
        assertFalse(h.isRunning("hdmi-1"))                      // 11 s: stopped
    }

    @Test
    fun namesAreKept() {
        val f = File(Files.createTempDirectory("names").toFile(), "hdmi-names.json")
        HdmiInputs(namesFile = f).rename("hdmi-1", "Conference PC")
        assertEquals("Conference PC", HdmiInputs(namesFile = f).name("hdmi-1"))
        assertEquals("HDMI 2", HdmiInputs(namesFile = f).name("hdmi-2"))
    }
}
