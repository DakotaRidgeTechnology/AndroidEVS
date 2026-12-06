package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * The live-video relay (mediamtx, installed by install-hub.sh as evs-relay.service).
 * Guests' browsers publish their screen to it over WebRTC (WHIP); the hub passes the
 * signalling through from its HTTPS port, so the relay itself only accepts publishing from
 * the hub. The TVs play from it with WebRTC on [playPort]. Media flows guest -> relay on
 * UDP/TCP 8189 (one firewall rule, docs/NETWORK.md).
 */
class Relay(
    private val api: String = "http://127.0.0.1:9997",
    private val whip: String = "http://127.0.0.1:8889",
    val playPort: Int = 8889,
    /** How long one look at the relay's path list is reused. */
    private val liveCacheMs: Long = 1_000,
) {
    private val log = LoggerFactory.getLogger("evs-relay")
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
    @Volatile private var checkedAt = 0L
    @Volatile private var up = false

    data class Answer(val status: Int, val body: String, val location: String?)

    /** A live share: what plays it, and where to end it on the relay. */
    class Share(val path: String, val source: MediaSource.LiveStream, val sessionUrl: String?) {
        @Volatile var seenLive = false
        @Volatile var notLiveSince = 0L
        val startedAt = System.currentTimeMillis()
    }

    private val shares = java.util.concurrent.ConcurrentHashMap<String, Share>()
    fun share(path: String): Share? = shares[path]

    /** Is the relay running? Checked at most every 10 s. */
    suspend fun available(): Boolean {
        val now = System.currentTimeMillis()
        if (now - checkedAt > 10_000) {
            up = runCatching { get("$api/v3/paths/list").statusCode() == 200 }.getOrDefault(false)
            checkedAt = now
        }
        return up
    }

    /** Hand a browser's WHIP offer to the relay for [path]. */
    suspend fun publish(path: String, offerSdp: String): Answer {
        val r = send(HttpRequest.newBuilder(URI("$whip/$path/whip"))
            .header("Content-Type", "application/sdp")
            .POST(HttpRequest.BodyPublishers.ofString(offerSdp)))
        val location = r.headers().firstValue("Location").orElse(null)?.let { URI(whip).resolve(it).toString() }
        if (r.statusCode() == 201) {
            shares[path] = Share(path, MediaSource.LiveStream(path, playPort), location)
        }
        return Answer(r.statusCode(), r.body(), location)
    }

    /** End a share on the relay (the guest stopped). */
    suspend fun end(path: String) {
        val s = shares.remove(path) ?: return
        s.sessionUrl?.let { url -> runCatching { send(HttpRequest.newBuilder(URI(url)).DELETE()) } }
    }

    @Volatile private var liveAt = 0L
    @Volatile private var live: Set<String> = emptySet()

    /** Is anyone publishing on [path] now? One look at the relay's path list per second. */
    suspend fun isLive(path: String): Boolean {
        val now = System.currentTimeMillis()
        if (now - liveAt >= liveCacheMs) {
            live = runCatching {
                val r = get("$api/v3/paths/list")
                if (r.statusCode() != 200) emptySet() else {
                    kotlinx.serialization.json.Json.parseToJsonElement(r.body()).let { j ->
                        (j as kotlinx.serialization.json.JsonObject)["items"]?.let { it as kotlinx.serialization.json.JsonArray }.orEmpty()
                            .mapNotNull { it as? kotlinx.serialization.json.JsonObject }
                            .filter { (it["ready"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true" }
                            .mapNotNull { (it["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content }
                            .toSet()
                    }
                }
            }.getOrDefault(emptySet())
            liveAt = now
        }
        return path in live
    }

    /**
     * Shares that have ended: the guest stopped sharing or closed the tab (the stream went
     * away for [graceMs]), or it never started within a minute. Removes them.
     */
    suspend fun ended(now: Long = System.currentTimeMillis(), graceMs: Long = 4_000): List<Share> {
        val gone = ArrayList<Share>()
        for (s in shares.values) {
            if (isLive(s.path)) { s.seenLive = true; s.notLiveSince = 0; continue }
            if (s.notLiveSince == 0L) s.notLiveSince = now
            val over = if (s.seenLive) now - s.notLiveSince >= graceMs else now - s.startedAt > 60_000
            if (over) { shares.remove(s.path); gone += s }
        }
        if (gone.isNotEmpty()) log.info("Shares ended: {}", gone.joinToString { it.path })
        return gone
    }

    private suspend fun get(url: String) = send(HttpRequest.newBuilder(URI(url)).GET())

    private suspend fun send(b: HttpRequest.Builder): HttpResponse<String> = withContext(Dispatchers.IO) {
        http.send(b.timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString())
    }
}
