package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.StandbyInfo
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.ZoneInfo
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** What the admin page works with, made in Main (or a test). */
class AdminContext(
    val auth: AdminAuth,
    val apps: Apps,
    val provisioner: Provisioner?,
    /** Hub settings kept between restarts (theme). */
    val settingsFile: File?,
    val hubVersion: String = "dev",
    val certInfo: String? = null,
    val hubUpdate: HubUpdate? = null,
)

const val ADMIN_COOKIE = "evs_admin"
private val ajson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable private data class SetupReq(val code: String = "", val password: String = "", val old: String = "")
@Serializable private data class LoginReq(val password: String = "")
@Serializable private data class Me(val hasPassword: Boolean, val loggedIn: Boolean)
@Serializable private data class TvReq(val id: String, val name: String? = null, val zone: String? = null)
@Serializable private data class ZoneGuestsReq(val id: String, val on: Boolean)
@Serializable private data class ZonesReq(val zones: List<ZoneInfo>)
@Serializable private data class PowerReq(val zone: String? = null, val tv: String? = null, val on: Boolean)
@Serializable private data class ProvisionReq(val ids: List<String>)
@Serializable private data class TokenReq(val token: String = "")
@Serializable private data class HdmiReq(val id: String, val zone: String? = null, val name: String? = null, val on: Boolean? = null)
@Serializable private data class VideoReq(val id: String, val title: String? = null, val on: Boolean? = null, val by: Int? = null,
    val zone: String? = null, val tv: String? = null)
@Serializable data class AdminVideoView(val id: String, val title: String, val size: Long, val addedAt: Long, val guests: Boolean, val showingOn: List<String>)
@Serializable data class AdminLibrary(val videos: List<AdminVideoView>, val freeBytes: Long)
@Serializable data class HdmiList(val available: Boolean, val inputs: List<HdmiInputs.View>)
@Serializable private data class AReply(val ok: Boolean, val message: String? = null)

@Serializable data class AdminTvView(
    val id: String, val name: String, val zone: String?, val online: Boolean, val address: String?,
    val appVersion: String?, val model: String, val showing: String?, val displayOn: Boolean,
    val liveStats: String? = null,
)
@Serializable data class AdminZoneView(val id: String, val name: String, val guests: Boolean, val tvs: Int)
@Serializable data class AdminHubView(
    val version: String, val publicHost: String?, val guestPage: Boolean, val certificate: String?,
    val code: String, val screenShare: Boolean, val airplay: Boolean, val provisioning: Boolean,
)
@Serializable data class AdminState(
    val hub: AdminHubView, val zones: List<AdminZoneView>, val tvs: List<AdminTvView>,
    val theme: Message.Theme, val standby: StandbyInfo?, val apps: Apps.Status,
)

fun loadTheme(file: File?): Message.Theme =
    file?.takeIf { it.exists() }?.let { runCatching { ajson.decodeFromString(Message.Theme.serializer(), it.readText()) }.getOrNull() } ?: Message.Theme()

/**
 * The admin page (/admin) and its API, on the LAN port only (the guest port answers 404).
 * Everything but signing in needs the admin session cookie.
 */
fun Route.adminRoutes(
    ctx: AdminContext,
    fleet: Fleet,
    standby: StandbyStore,
    guests: GuestAccess,
    publicHost: String?,
    guestPageOn: Boolean,
    relay: Relay?,
    airplay: AirPlay?,
    hdmi: HdmiInputs? = null,
    library: VideoLibrary? = null,
) {
    get("/admin") { call.respondText(adminPageHtml(), ContentType.Text.Html) }

    // The tablet app and the player, for downloading on the LAN (e.g. from the tablet's browser).
    // The tablet app asks this to offer its own update (LAN only, like the APKs).
    get("/apps/tablet.json") { call.json(Apps.TabletBuild.serializer(), ctx.apps.tabletBuild()) }
    get("/apps/{file}") {
        val f = when (call.parameters["file"]) {
            "controller-tablet.apk" -> ctx.apps.tablet
            "tv-player.apk" -> ctx.apps.player
            else -> null
        }?.takeIf { it.exists() } ?: return@get call.respondText("Not here yet: update the apps on the admin page", status = HttpStatusCode.NotFound)
        call.response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"${f.name}\"")
        call.respondFile(f)
    }

    get("/admin/api/me") {
        call.json(Me.serializer(), Me(ctx.auth.hasPassword, ctx.auth.isValid(call.request.cookies[ADMIN_COOKIE])))
    }
    post("/admin/api/setup") {
        val r = call.body(SetupReq.serializer()) ?: return@post call.no("Bad request")
        // First time: the setup code. Later: the current password.
        when (val res = ctx.auth.setPassword(r.password, if (ctx.auth.hasPassword) r.old else r.code)) {
            is AdminAuth.Result.Ok -> { call.session(res.session); call.ok() }
            is AdminAuth.Result.Refused -> call.no(res.message, HttpStatusCode.Forbidden)
        }
    }
    post("/admin/api/login") {
        val r = call.body(LoginReq.serializer()) ?: return@post call.no("Bad request")
        when (val res = ctx.auth.login(r.password)) {
            is AdminAuth.Result.Ok -> { call.session(res.session); call.ok() }
            is AdminAuth.Result.Refused -> call.no(res.message, HttpStatusCode.Forbidden)
        }
    }
    post("/admin/api/logout") { ctx.auth.logout(call.request.cookies[ADMIN_COOKIE]); call.ok() }

    fun ApplicationCall.allowed() = ctx.auth.isValid(request.cookies[ADMIN_COOKIE])
    suspend fun ApplicationCall.refuse() = no("Sign in again", HttpStatusCode.Unauthorized)

    get("/admin/api/state") {
        if (!call.allowed()) return@get call.refuse()
        val tvs = fleet.adminTvs()
        val state = AdminState(
            hub = AdminHubView(
                version = ctx.hubVersion, publicHost = publicHost, guestPage = guestPageOn, certificate = ctx.certInfo,
                code = guests.code, screenShare = relay?.available() == true, airplay = airplay?.available == true && relay != null,
                provisioning = ctx.provisioner?.available == true,
            ),
            zones = fleet.zones.map { z -> AdminZoneView(z.id, z.name, z.guestsAllowed, tvs.count { it.status.zone == z.id }) },
            tvs = tvs.map { t ->
                val s = t.status
                AdminTvView(s.tvId, s.name, s.zone, s.online, t.address, t.appVersion, s.model, s.playback.source?.title, s.playback.displayOn, s.playback.liveStats)
            },
            theme = fleet.theme, standby = standby.current, apps = ctx.apps.status(),
        )
        call.json(AdminState.serializer(), state)
    }

    post("/admin/api/tv") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(TvReq.serializer()) ?: return@post call.no("Bad request")
        call.result(fleet.handleControl(Message.AssignTv(r.id, r.name ?: "", r.zone)))
    }
    post("/admin/api/tv/identify") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(TvReq.serializer()) ?: return@post call.no("Bad request")
        call.result(fleet.handleControl(Message.Identify(r.id)))
    }
    post("/admin/api/tv/forget") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(TvReq.serializer()) ?: return@post call.no("Bad request")
        call.result(fleet.handleControl(Message.ForgetTv(r.id)))
    }
    post("/admin/api/power") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(PowerReq.serializer()) ?: return@post call.no("Bad request")
        val target = r.tv?.let { Target.Tv(it) } ?: r.zone?.let { Target.InZone(it) } ?: Target.All
        call.result(if (fleet.setPower(target, r.on) == null) "No online screens there" else null)
    }
    post("/admin/api/zones") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(ZonesReq.serializer()) ?: return@post call.no("Bad request")
        call.result(fleet.handleControl(Message.SaveZones(r.zones)))
    }
    post("/admin/api/zone-guests") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(ZoneGuestsReq.serializer()) ?: return@post call.no("Bad request")
        call.result(if (fleet.setZoneGuests(r.id, r.on)) null else "Unknown zone")
    }
    post("/admin/api/guest/rotate") {
        if (!call.allowed()) return@post call.refuse()
        guests.rotate(); call.ok()
    }

    post("/admin/api/theme") {
        if (!call.allowed()) return@post call.refuse()
        val t = call.body(Message.Theme.serializer()) ?: return@post call.no("Bad request")
        val hex = Regex("^#[0-9a-fA-F]{6}$")
        if (!hex.matches(t.accent) || !hex.matches(t.background)) return@post call.no("Colours are #rrggbb")
        fleet.theme = t.copy(accent = t.accent.lowercase(), background = t.background.lowercase())
        ctx.settingsFile?.let { it.parentFile?.mkdirs(); it.writeText(ajson.encodeToString(Message.Theme.serializer(), fleet.theme)) }
        call.ok()
    }
    put("/admin/api/standby") {
        if (!call.allowed()) return@put call.refuse()
        val type = call.request.headers[HttpHeaders.ContentType] ?: ""
        val name = call.request.headers["X-File-Name"]?.let { java.net.URLDecoder.decode(it, Charsets.UTF_8) } ?: "standby"
        try {
            fleet.standby = standby.save(type, name, call.receiveChannel())
            call.ok()
        } catch (e: StandbyStore.Rejected) {
            call.no(e.message ?: "Not accepted")
        }
    }
    delete("/admin/api/standby") {
        if (!call.allowed()) return@delete call.refuse()
        standby.clear(); fleet.standby = null; call.ok()
    }

    get("/admin/api/apps/check") {
        if (!call.allowed()) return@get call.refuse()
        call.json(Apps.Status.serializer(), ctx.apps.check())
    }
    post("/admin/api/apps/update") {
        if (!call.allowed()) return@post call.refuse()
        call.json(Apps.Status.serializer(), ctx.apps.update())
    }
    put("/admin/api/apps/upload") {
        if (!call.allowed()) return@put call.refuse()
        val which = call.request.queryParameters["which"] ?: "player"
        val stream = call.receiveChannel().toInputStream()
        runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ctx.apps.upload(which, stream) } }
            .fold({ call.ok() }, { call.no(it.message ?: "Upload failed") })
    }
    post("/admin/api/apps/token") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(TokenReq.serializer()) ?: return@post call.no("Bad request")
        ctx.apps.token = r.token
        call.ok()
    }

    get("/admin/api/hub/check") {
        if (!call.allowed()) return@get call.refuse()
        val u = ctx.hubUpdate ?: return@get call.no("Not available on this hub")
        call.json(HubUpdate.Status.serializer(), u.check())
    }
    get("/admin/api/hub/update") {
        if (!call.allowed()) return@get call.refuse()
        val u = ctx.hubUpdate ?: return@get call.no("Not available on this hub")
        call.json(HubUpdate.Status.serializer(), u.status())
    }
    post("/admin/api/hub/update") {
        if (!call.allowed()) return@post call.refuse()
        val u = ctx.hubUpdate ?: return@post call.no("Not available on this hub")
        call.result(u.request())
    }

    get("/admin/api/hdmi") {
        if (!call.allowed()) return@get call.refuse()
        val h = hdmi?.takeIf { it.available } ?: return@get call.json(HdmiList.serializer(), HdmiList(false, emptyList()))
        val cards = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { h.cards() }
        val tvs = fleet.snapshot().filter { it.online }
        call.json(HdmiList.serializer(), HdmiList(true, cards.map { c ->
            HdmiInputs.View(
                id = c.id, name = h.name(c.id), device = c.device, product = c.product, sound = c.alsa != null,
                running = h.isRunning(c.id), live = relay?.isLive(c.id) == true, guests = h.guestsAllowed(c.id),
                showingOn = tvs.filter { (it.playback.source as? com.dakotaridge.evs.protocol.MediaSource.LiveStream)?.path == c.id }.map { it.name },
            )
        }))
    }
    post("/admin/api/hdmi/show") {
        if (!call.allowed()) return@post call.refuse()
        val h = hdmi ?: return@post call.no("HDMI inputs are off on this hub")
        val r = call.body(HdmiReq.serializer()) ?: return@post call.no("Bad request")
        if (!HdmiInputs.isInput(r.id)) return@post call.no("No such input")
        val target = r.zone?.let { Target.InZone(it) } ?: Target.All
        val source = com.dakotaridge.evs.protocol.MediaSource.LiveStream(r.id, relay?.playPort ?: 8889, h.name(r.id))
        call.result(fleet.handleControl(Message.SendContent(target, source, synced = false)))
    }
    post("/admin/api/hdmi/stop") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(HdmiReq.serializer()) ?: return@post call.no("Bad request")
        fleet.stopLive(r.id); call.ok()
    }
    post("/admin/api/hdmi/guests") {
        if (!call.allowed()) return@post call.refuse()
        val h = hdmi ?: return@post call.no("HDMI inputs are off on this hub")
        val r = call.body(HdmiReq.serializer()) ?: return@post call.no("Bad request")
        if (!HdmiInputs.isInput(r.id)) return@post call.no("No such input")
        h.setGuests(r.id, r.on == true); call.ok()
    }
    post("/admin/api/hdmi/name") {
        if (!call.allowed()) return@post call.refuse()
        val h = hdmi ?: return@post call.no("HDMI inputs are off on this hub")
        val r = call.body(HdmiReq.serializer()) ?: return@post call.no("Bad request")
        if (!HdmiInputs.isInput(r.id)) return@post call.no("No such input")
        h.rename(r.id, r.name.orEmpty()); call.ok()
    }

    // ---- video library ----
    get("/admin/api/library") {
        if (!call.allowed()) return@get call.refuse()
        val lib = library ?: return@get call.json(AdminLibrary.serializer(), AdminLibrary(emptyList(), 0))
        val tvs = fleet.snapshot().filter { it.online }
        call.json(AdminLibrary.serializer(), AdminLibrary(lib.list().map { v ->
            AdminVideoView(v.id, v.title, v.size, v.addedAt, v.guests, tvs.filter { v.isShownBy(it.playback.source) }.map { it.name })
        }, lib.freeBytes()))
    }
    put("/admin/api/library") {
        if (!call.allowed()) return@put call.refuse()
        val lib = library ?: return@put call.no("The video library is off on this hub")
        val name = call.request.headers["X-File-Name"]?.let { java.net.URLDecoder.decode(it, Charsets.UTF_8) } ?: "Video"
        try {
            lib.add(call.request.headers[HttpHeaders.ContentType] ?: "", name, call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull(), call.receiveChannel())
            call.ok()
        } catch (e: VideoLibrary.Rejected) {
            call.no(e.message ?: "Not accepted")
        }
    }
    post("/admin/api/library/{action}") {
        if (!call.allowed()) return@post call.refuse()
        val lib = library ?: return@post call.no("The video library is off on this hub")
        val r = call.body(VideoReq.serializer()) ?: return@post call.no("Bad request")
        val v = lib.get(r.id) ?: return@post call.no("That video is gone")
        when (call.parameters["action"]) {
            "rename" -> { lib.rename(v.id, r.title.orEmpty()); call.ok() }
            "guests" -> { lib.setGuests(v.id, r.on == true); call.ok() }
            "move" -> { lib.move(v.id, r.by ?: 0); call.ok() }
            "delete" -> {
                // Screens playing it go back to standby first (the file is about to go).
                val showing = fleet.snapshot().filter { it.online && v.isShownBy(it.playback.source) }.map { it.tvId }
                if (showing.isNotEmpty()) fleet.handleControl(Message.Stop(Target.Tvs(showing)))
                lib.delete(v.id); call.ok()
            }
            "play" -> {
                val target = r.tv?.let { Target.Tv(it) } ?: r.zone?.let { Target.InZone(it) } ?: Target.All
                call.result(fleet.handleControl(Message.SendContent(target, v.source, synced = true, loop = true)))
            }
            else -> call.no("Unknown action")
        }
    }

    post("/admin/api/provision") {
        if (!call.allowed()) return@post call.refuse()
        val p = ctx.provisioner?.takeIf { it.available } ?: return@post call.no("Provisioning isn't set up on this hub (run install-hub.sh again)")
        if (!ctx.apps.player.exists()) return@post call.no("The hub has no player app yet: update the apps first")
        val r = call.body(ProvisionReq.serializer()) ?: return@post call.no("Bad request")
        val tvs = fleet.adminTvs().associateBy { it.status.tvId }
        val boxes = r.ids.mapNotNull { id ->
            val t = tvs[id] ?: return@mapNotNull null
            val address = t.address ?: return@mapNotNull null
            Provisioner.Box(address, t.status.name, t.status.zone)
        }
        if (boxes.isEmpty()) return@post call.no("None of those screens has a known address (they must have connected since the hub started)")
        call.result(if (p.start(boxes, ctx.apps.player)) null else "A run is already going")
    }
    get("/admin/api/provision") {
        if (!call.allowed()) return@get call.refuse()
        call.json(Provisioner.Job.serializer(), ctx.provisioner?.job() ?: Provisioner.Job(running = false))
    }
}

private suspend fun <T> ApplicationCall.body(s: kotlinx.serialization.KSerializer<T>): T? =
    runCatching { ajson.decodeFromString(s, receiveText()) }.getOrNull()

private suspend fun <T> ApplicationCall.json(s: kotlinx.serialization.KSerializer<T>, v: T) =
    respondText(ajson.encodeToString(s, v), ContentType.Application.Json)

private suspend fun ApplicationCall.ok() = json(AReply.serializer(), AReply(true))
private suspend fun ApplicationCall.no(message: String, status: HttpStatusCode = HttpStatusCode.BadRequest) =
    respondText(ajson.encodeToString(AReply.serializer(), AReply(false, message)), ContentType.Application.Json, status)
private suspend fun ApplicationCall.result(error: String?) = if (error == null) ok() else no(error)

private fun ApplicationCall.session(token: String) =
    response.cookies.append(Cookie(ADMIN_COOKIE, token, path = "/admin", httpOnly = true, maxAge = 12 * 3600, extensions = mapOf("SameSite" to "Strict")))

private val adminTemplate: String by lazy { object {}.javaClass.getResource("/admin/index.html")!!.readText() }
internal fun adminPageHtml(): String = adminTemplate
