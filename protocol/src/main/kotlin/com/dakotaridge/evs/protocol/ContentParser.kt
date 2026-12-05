package com.dakotaridge.evs.protocol

/**
 * Turns whatever someone pastes or shares into a [MediaSource]:
 * YouTube links, direct video URLs, other web pages, or `hub:<file>` for the hub library.
 */
object ContentParser {
    private val videoExtensions = setOf("mp4", "m4v", "mov", "webm", "mkv", "m3u8", "mpd")
    private val youTubePatterns = listOf(
        Regex("""(?:www\.|m\.)?youtube\.com/watch\?(?:.*&)?v=([A-Za-z0-9_-]{11})"""),
        Regex("""(?:www\.|m\.)?youtube\.com/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})"""),
        Regex("""youtu\.be/([A-Za-z0-9_-]{11})"""),
    )

    fun parse(input: String): MediaSource? {
        val text = input.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("hub:")) return text.removePrefix("hub:").trim().takeIf { it.isNotEmpty() }?.let { MediaSource.HubFile(it) }

        youTubePatterns.firstNotNullOfOrNull { it.find(text) }?.let { return MediaSource.YouTube(it.groupValues[1]) }

        if (!text.startsWith("http://") && !text.startsWith("https://")) {
            // A bare file name like "promo.mp4" means a file in the hub library.
            return if (extensionOf(text) in videoExtensions && "/" !in text.substringBefore('.')) MediaSource.HubFile(text) else null
        }
        return if (extensionOf(text.substringBefore('?').substringBefore('#')) in videoExtensions) {
            MediaSource.StreamUrl(text, title = text.substringBefore('?').substringAfterLast('/'))
        } else {
            MediaSource.WebPage(text, title = text.removePrefix("https://").removePrefix("http://").substringBefore('/'))
        }
    }

    private fun extensionOf(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
}
