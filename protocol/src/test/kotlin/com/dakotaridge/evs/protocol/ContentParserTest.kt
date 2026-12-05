package com.dakotaridge.evs.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class ContentParserTest {
    @Test
    fun youTubeLinksInEveryCommonShape() {
        listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtube.com/watch?feature=share&v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ?si=abc",
            "https://m.youtube.com/shorts/dQw4w9WgXcQ",
            "Check this out https://youtu.be/dQw4w9WgXcQ",
        ).forEach { assertEquals("dQw4w9WgXcQ", assertIs<MediaSource.YouTube>(ContentParser.parse(it), it).videoId) }
    }

    @Test
    fun directVideoVersusWebPage() {
        assertIs<MediaSource.StreamUrl>(ContentParser.parse("https://cdn.example.com/promo.MP4?token=1"))
        assertIs<MediaSource.StreamUrl>(ContentParser.parse("https://cdn.example.com/live/index.m3u8"))
        assertIs<MediaSource.WebPage>(ContentParser.parse("https://example.com/about"))
    }

    @Test
    fun hubFiles() {
        assertEquals(MediaSource.HubFile("reel.mp4"), ContentParser.parse("reel.mp4"))
        assertEquals(MediaSource.HubFile("2027/launch.mov"), ContentParser.parse("hub: 2027/launch.mov"))
        assertNull(ContentParser.parse("just some words"))
        assertNull(ContentParser.parse("   "))
    }
}
