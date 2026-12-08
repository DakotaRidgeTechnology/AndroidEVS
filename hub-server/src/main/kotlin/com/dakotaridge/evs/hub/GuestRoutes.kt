package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.ContentParser
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.Target
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.delete
import io.ktor.server.response.header
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.File
import java.security.SecureRandom

private val log = LoggerFactory.getLogger("evs-guest")
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
const val GUEST_COOKIE = "evs_guest"

@Serializable private data class JoinRequest(val code: String)
@Serializable private data class ShareRequest(val zone: String? = null, val tv: String? = null, val link: String? = null, val input: String? = null, val video: String? = null)
@Serializable data class GuestInput(val id: String, val name: String)
@Serializable data class GuestTv(val id: String, val name: String, val online: Boolean, val showing: String?)
@Serializable data class GuestZone(val id: String, val name: String, val tvs: List<GuestTv>)
@Serializable data class GuestVideo(val id: String, val title: String)
@Serializable data class GuestScreens(
    val zones: List<GuestZone>, val screenShare: Boolean, val inputs: List<GuestInput> = emptyList(),
    /** The hub's video library (those the admin page offers to guests). */
    val videos: List<GuestVideo> = emptyList(),
)
@Serializable private data class Reply(val ok: Boolean, val message: String? = null)

/** Which links guests may put on a screen. */
internal object GuestLinks {
    /** https, and a host that is (and resolves to) a public address, as best the hub can tell. */
    fun fromInternet(url: String, resolve: (String) -> List<java.net.InetAddress> = { java.net.InetAddress.getAllByName(it).toList() }): Boolean {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase() != "https" || uri.userInfo != null) return false
        val host = uri.host?.lowercase()?.removeSurrounding("[", "]")?.trimEnd('.') ?: return false
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".lan") || '.' !in host && ':' !in host) return false
        // An address typed in (no name to look up) is judged as it is.
        val literal = ':' in host || Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(host)
        if (literal) return runCatching { !private(java.net.InetAddress.getByName(host)) }.getOrDefault(false)
        val addresses = runCatching { resolve(host) }.getOrNull() ?: return true // unknown here: the TV may still find it
        return addresses.none { private(it) }
    }

    fun private(a: java.net.InetAddress): Boolean =
        a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress ||
            (a is java.net.Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC) || // fc00::/7
            (a is java.net.Inet4Address && (a.address[0].toInt() and 0xFF) == 100 && (a.address[1].toInt() and 0xC0) == 64) // 100.64/10
}

/** What guests may upload, by Content-Type: file extension and largest size. */
internal object GuestUploads {
    private const val MB = 1024L * 1024
    val types = mapOf(
        "video/mp4" to ("mp4" to 3_000 * MB), "video/quicktime" to ("mov" to 3_000 * MB),
        "video/webm" to ("webm" to 3_000 * MB),
        "image/jpeg" to ("jpg" to 50 * MB), "image/png" to ("png" to 50 * MB),
        "image/webp" to ("webp" to 50 * MB), "image/heic" to ("heic" to 50 * MB),
    )
    const val KEEP_MS = 24 * 3600_000L
    /** Space left free on the hub whatever guests upload. */
    const val RESERVE = 2048 * MB
    /** Bytes promised by the uploads in progress. */
    val inFlight = java.util.concurrent.atomic.AtomicLong()

    /** Uploads older than a day go; guests' files aren't kept. */
    fun cleanUp(dir: File, now: Long = System.currentTimeMillis()) {
        dir.listFiles()?.filter { now - it.lastModified() > KEEP_MS }?.forEach { it.delete() }
    }
}

/**
 * The guest page's API, under /guest/api: the only API reachable from the guest network.
 * Everything except /join needs the cookie that /join gives for the right code.
 */
fun Route.guestRoutes(fleet: Fleet, access: GuestAccess, mediaDir: File, relay: Relay? = null, hdmi: HdmiInputs? = null, library: VideoLibrary? = null) {
    // HDMI inputs the admin page lets guests use, and that are plugged in now.
    suspend fun guestInputs(): List<GuestInput> {
        val h = hdmi?.takeIf { it.available && relay != null } ?: return emptyList()
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { h.cards() }
            .filter { h.guestsAllowed(it.id) }.map { GuestInput(it.id, h.name(it.id)) }
    }

    val uploads = File(mediaDir, "guest")
    val random = SecureRandom()

    post("/guest/api/join") {
        val req = runCatching { json.decodeFromString(JoinRequest.serializer(), call.receiveText()) }.getOrNull()
            ?: return@post call.reply(HttpStatusCode.BadRequest, "Type the code shown on the screen")
        when (val r = access.join(req.code, call.request.origin.remoteHost)) {
            is GuestAccess.Join.Ok -> {
                call.response.cookies.append(Cookie(GUEST_COOKIE, r.token, path = "/guest", secure = true, httpOnly = true,
                    extensions = mapOf("SameSite" to "Strict")))
                call.reply(HttpStatusCode.OK, null)
            }
            GuestAccess.Join.WrongCode -> call.reply(HttpStatusCode.Forbidden, "That's not the code on the screen")
            is GuestAccess.Join.Wait -> call.reply(HttpStatusCode.TooManyRequests, "Too many tries: wait ${r.seconds} s")
        }
    }

    get("/guest/api/screens") {
        if (!call.isGuest(access)) return@get call.reply(HttpStatusCode.Unauthorized, "Type the code shown on the screen")
        val zones = fleet.guestZones().map { (z, tvs) ->
            GuestZone(z.id, z.name, tvs.map { GuestTv(it.tvId, it.name, it.online, it.playback.source?.title) })
        }
        val screens = GuestScreens(zones, screenShare = relay?.available() == true, inputs = guestInputs(),
            videos = library?.list().orEmpty().filter { it.guests }.map { GuestVideo(it.id, it.title) })
        call.respondText(json.encodeToString(GuestScreens.serializer(), screens), ContentType.Application.Json)
    }

    // Screen sharing (WHIP): the browser POSTs its WebRTC offer here, ?zone= or ?tv=; the
    // hub passes it to the relay and puts the stream on the chosen screens.
    post("/guest/api/screen") {
        if (!call.isGuest(access)) return@post call.reply(HttpStatusCode.Unauthorized, "Type the code shown on the screen")
        val r = relay?.takeIf { it.available() } ?: return@post call.reply(HttpStatusCode.ServiceUnavailable, "Screen sharing isn't set up on this hub")
        val q = call.request.queryParameters
        val target = fleet.guestTarget(q["zone"], q["tv"]) ?: return@post call.reply(HttpStatusCode.Forbidden, "Guests can't share to that screen")
        val offer = call.receiveText()
        if (!offer.startsWith("v=0")) return@post call.reply(HttpStatusCode.BadRequest, "Not a WebRTC offer")
        val path = "guest-" + ByteArray(6).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val answer = r.publish(path, offer)
        if (answer.status != 201) {
            log.warn("Relay refused a screen share: {} {}", answer.status, answer.body.take(200))
            return@post call.reply(HttpStatusCode.BadGateway, "The hub couldn't start screen sharing")
        }
        val source = r.share(path)!!.source
        val error = fleet.handleControl(Message.SendContent(target, source, synced = false))
        if (error != null) {
            r.end(path)
            return@post call.reply(HttpStatusCode.Conflict, if ("online" in error) "That screen is off or offline right now" else error)
        }
        log.info("Guest {} is sharing their screen to {} ({})", call.request.origin.remoteHost, target, path)
        call.response.header(HttpHeaders.Location, "/guest/api/screen/$path")
        call.respondText(answer.body, ContentType("application", "sdp"), HttpStatusCode.Created)
    }

    delete("/guest/api/screen/{path}") {
        if (!call.isGuest(access)) return@delete call.reply(HttpStatusCode.Unauthorized, "Type the code shown on the screen")
        val path = call.parameters["path"]!!
        val share = relay?.share(path) ?: return@delete call.reply(HttpStatusCode.OK, null)
        relay.end(path)
        fleet.stopShowing(share.source)
        call.reply(HttpStatusCode.OK, null)
    }

    post("/guest/api/link") {
        if (!call.isGuest(access)) return@post call.reply(HttpStatusCode.Unauthorized, "Type the code shown on the screen")
        val req = runCatching { json.decodeFromString(ShareRequest.serializer(), call.receiveText()) }.getOrNull()
            ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        val target = fleet.guestTarget(req.zone, req.tv) ?: return@post call.reply(HttpStatusCode.Forbidden, "Guests can't share to that screen")
        // Guests share links from the internet: never the hub's files, or an HDMI input or
        // live stream by name (inputs go through /input, which checks the admin's choice).
        val source = ContentParser.parse(req.link ?: "")
            ?.takeIf { it is MediaSource.YouTube || it is MediaSource.StreamUrl || it is MediaSource.WebPage }
            ?: return@post call.reply(HttpStatusCode.BadRequest, "Paste a YouTube, video or web link (starting with https://)")
        // The screens are on the office's side of the firewall: a guest's page must come from
        // the internet over https, never a device on the office network.
        val url = (source as? MediaSource.WebPage)?.url ?: (source as? MediaSource.StreamUrl)?.url
        if (url != null && !kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { GuestLinks.fromInternet(url) })
            return@post call.reply(HttpStatusCode.BadRequest, "Only https:// links to sites on the internet")
        call.send(fleet, target, source, loop = false)
    }

    // An HDMI input on the hub (a capture card), if the admin page allows guests to use it.
    post("/guest/api/input") {
        if (!call.isGuest(access)) return@post call.reply(HttpStatusCode.Unauthorized, "Type the code shown on the screen")
        val req = runCatching { json.decodeFromString(ShareRequest.serializer(), call.receiveText()) }.getOrNull()
            ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        val target = fleet.guestTarget(req.zone, req.tv) ?: return@post call.reply(HttpStatusCode.Forbidden, "Guests can't share to that screen")
        val input = guestInputs().firstOrNull { it.id == req.input }
            ?: return@post call.reply(HttpStatusCode.Forbidden, "That input isn't available")
        val source = MediaSource.LiveStream(input.id, relay!!.playPort, input.name)
        val error = fleet.handleControl(Message.SendContent(target, source, synced = false))
        if (error != null) return@post call.reply(HttpStatusCode.Conflict, if ("online" in error) "That screen is off or offline right now" else error)
        log.info("Guest {} put {} on {}", call.request.origin.remoteHost, input.name, target)
        call.reply(HttpStatusCode.OK, null)
    }

    // A video from the hub's library, on a loop.
    post("/guest/api/video") {
        if (!call.isGuest(access)) return@post call.reply(HttpStatusCode.Unauthorized, "Type the code shown on the screen")
        val req = runCatching { json.decodeFromString(ShareRequest.serializer(), call.receiveText()) }.getOrNull()
            ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        val target = fleet.guestTarget(req.zone, req.tv) ?: return@post call.reply(HttpStatusCode.Forbidden, "Guests can't share to that screen")
        val video = req.video?.let { library?.get(it) }?.takeIf { it.guests }
            ?: return@post call.reply(HttpStatusCode.NotFound, "That video isn't available any more")
        call.send(fleet, target, video.source, loop = true)
    }

    // Upload: PUT the raw file with its Content-Type; ?zone= or ?tv=, &name= the file name.
    put("/guest/api/upload") {
        if (!call.isGuest(access)) return@put call.reply(HttpStatusCode.Unauthorized, "Type the code shown on the screen")
        val q = call.request.queryParameters
        val target = fleet.guestTarget(q["zone"], q["tv"]) ?: return@put call.reply(HttpStatusCode.Forbidden, "Guests can't share to that screen")
        val type = call.request.headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim()?.lowercase() ?: ""
        val (ext, max) = GuestUploads.types[type]
            ?: return@put call.reply(HttpStatusCode.UnsupportedMediaType, "Videos (MP4, MOV, WebM) and photos (JPEG, PNG, WebP, HEIC) only")
        call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let {
            if (it > max) return@put call.reply(HttpStatusCode.PayloadTooLarge, "That file is too big (limit ${max / (1024 * 1024)} MB)")
        }
        uploads.mkdirs()
        GuestUploads.cleanUp(uploads)
        // Guests' files are kept a day: never let them fill the hub (2 GB stays free), counting
        // the uploads still coming in (each holds what it said it would send).
        val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        val room = uploads.usableSpace - GuestUploads.RESERVE - GuestUploads.inFlight.get()
        if (room < (declared ?: 1))
            return@put call.reply(HttpStatusCode.InsufficientStorage, "The hub is out of space for uploads right now")
        val limit = minOf(max, room)
        val held = declared ?: limit
        GuestUploads.inFlight.addAndGet(held)
        val id = ByteArray(9).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val file = File(uploads, "$id.$ext")
        val part = File(uploads, "$id.part")
        try {
            part.outputStream().use { out -> LimitedOutput(out, limit).use { call.receiveChannel().copyTo(it) } }
        } catch (e: LimitedOutput.TooBig) {
            part.delete()
            return@put if (limit < max) call.reply(HttpStatusCode.InsufficientStorage, "The hub is out of space for uploads right now")
            else call.reply(HttpStatusCode.PayloadTooLarge, "That file is too big (limit ${max / (1024 * 1024)} MB)")
        } catch (e: Exception) {
            part.delete(); throw e
        } finally {
            GuestUploads.inFlight.addAndGet(-held)
        }
        if (part.length() == 0L) { part.delete(); return@put call.reply(HttpStatusCode.BadRequest, "The file is empty") }
        part.renameTo(file)
        val title = (q["name"] ?: file.name).take(80)
        val source = if (type.startsWith("image/")) MediaSource.HubImage("guest/${file.name}", title)
        else MediaSource.HubFile("guest/${file.name}", title)
        call.send(fleet, target, source, loop = source is MediaSource.HubFile)
    }

    post("/guest/api/stop") {
        if (!call.isGuest(access)) return@post call.reply(HttpStatusCode.Unauthorized, "Type the code shown on the screen")
        val req = runCatching { json.decodeFromString(ShareRequest.serializer(), call.receiveText()) }.getOrNull()
            ?: return@post call.reply(HttpStatusCode.BadRequest, "Bad request")
        val target = fleet.guestTarget(req.zone, req.tv) ?: return@post call.reply(HttpStatusCode.Forbidden, "Guests can't share to that screen")
        fleet.handleControl(Message.Stop(target))
        log.info("Guest {} stopped {}", call.request.origin.remoteHost, target)
        call.reply(HttpStatusCode.OK, null)
    }
}

private suspend fun ApplicationCall.send(fleet: Fleet, target: Target, source: MediaSource, loop: Boolean) {
    val error = fleet.handleControl(Message.SendContent(target, source, synced = true, loop = loop))
    if (error != null) return reply(HttpStatusCode.Conflict, if ("online" in error) "That screen is off or offline right now" else error)
    log.info("Guest {} shared {} to {}", request.origin.remoteHost, source.title, target)
    reply(HttpStatusCode.OK, null)
}

private fun ApplicationCall.isGuest(access: GuestAccess) = access.isValid(request.cookies[GUEST_COOKIE])

private suspend fun ApplicationCall.reply(status: HttpStatusCode, message: String?) =
    respondText(json.encodeToString(Reply.serializer(), Reply(status.value < 300, message)), ContentType.Application.Json, status)

/** Stops a write past [max] bytes, so a missing or false Content-Length can't fill the disk. */
internal class LimitedOutput(private val out: java.io.OutputStream, private val max: Long) : java.io.OutputStream() {
    class TooBig : java.io.IOException("too big")
    private var n = 0L
    override fun write(b: Int) { if (++n > max) throw TooBig(); out.write(b) }
    override fun write(b: ByteArray, off: Int, len: Int) { n += len; if (n > max) throw TooBig(); out.write(b, off, len) }
    override fun flush() = out.flush()
    override fun close() = out.flush()
}
