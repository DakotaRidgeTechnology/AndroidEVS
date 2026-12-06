package com.dakotaridge.evs.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeBrowserTest {
    @Test
    fun opensOnlyYouTubeAndSignIn() {
        assertTrue(allowedUrl("https", "m.youtube.com"))
        assertTrue(allowedUrl("https", "www.youtube.com"))
        assertTrue(allowedUrl("https", "youtu.be"))
        assertTrue(allowedUrl("https", "accounts.google.com"))
        assertFalse("plain http", allowedUrl("http", "m.youtube.com"))
        assertFalse(allowedUrl("https", "www.google.com"))
        assertFalse(allowedUrl("https", "evilyoutube.com"))
        assertFalse(allowedUrl("https", "youtube.com.example.net"))
        assertFalse("the YouTube app", allowedUrl("intent", "m.youtube.com"))
        assertFalse(allowedUrl("https", null))
    }

    @Test
    fun findsTheVideoAndItsTitle() {
        val v = videoAt("https://m.youtube.com/watch?v=dQw4w9WgXcQ&pp=abc", "Farmhouse tour - YouTube")!!
        assertEquals("dQw4w9WgXcQ", v.videoId)
        assertEquals("Farmhouse tour", v.title)
        assertEquals("dQw4w9WgXcQ", videoAt("https://m.youtube.com/shorts/dQw4w9WgXcQ", "YouTube")!!.videoId)
        // Before the page has its title: the default one.
        assertEquals("YouTube dQw4w9WgXcQ", videoAt("https://m.youtube.com/watch?v=dQw4w9WgXcQ", "m.youtube.com/watch?v=dQw4w9WgXcQ")!!.title)
        assertNull(videoAt("https://m.youtube.com/results?search_query=kitchens", "kitchens - YouTube"))
        assertNull(videoAt("https://m.youtube.com/", "YouTube"))
        assertNull(videoAt(null, null))
    }
}
