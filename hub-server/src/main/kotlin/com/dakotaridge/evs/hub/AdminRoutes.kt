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
import io.ktor.server.plugins.origin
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
    /** Changes the guest page's name (as root, through hub-rename.sh). */
    val guestName: GuestName? = null,
    val alerts: Alerts? = null,
    /** Restarts boxes over adb when their player can't (limited kiosk, older player). */
    val rebooter: Rebooter? = null,
)

const val ADMIN_COOKIE = "evs_admin"
private val ajson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable private data class SetupReq(val code: String = "", val password: String = "", val old: String = "")
@Serializable private data class AdminAlerts(val settings: AlertSettings, val hasPassword: Boolean, val recent: List<Alerts.Sent>)
@Serializable private data class LoginReq(val password: String = "")
@Serializable private data class Me(val hasPassword: Boolean, val loggedIn: Boolean)
@Serializable private data class TvReq(val id: String, val name: String? = null, val zone: String? = null)
@Serializable private data class ZoneGuestsReq(val id: String, val on: Boolean)
@Serializable private data class ZonesReq(val zones: List<ZoneInfo>)
@Serializable private data class PowerReq(val zone: String? = null, val tv: String? = null, val on: Boolean)
@Serializable private data class ProvisionReq(val ids: List<String>)
@Serializable private data class DolbyReq(val ids: List<String>, val on: Boolean)
@Serializable data class GuestNameReq(val name: String)
@Serializable private data class TabletUpdatesReq(val from: String = "", val to: String = "")
@Serializable data class TabletUpdatesView(val from: String, val to: String)
@Serializable private data class UpdateTabletsReply(val ok: Boolean, val tablets: Int)
@Serializable private data class StopReq(val zone: String? = null, val tv: String? = null)
@Serializable private data class RebootResult(val name: String, val ok: Boolean, val how: String)
@Serializable private data class RebootReply(val results: List<RebootResult>)
@Serializable private data class TokenReq(val token: String = "")
@Serializable private data class HdmiReq(val id: String, val zone: String? = null, val name: String? = null, val on: Boolean? = null)
@Serializable private data class VideoReq(val id: String, val title: String? = null, val on: Boolean? = null, val by: Int? = null,
    val zone: String? = null, val tv: String? = null, val link: String? = null)
@Serializable data class AdminVideoView(val id: String, val title: String, val size: Long, val addedAt: Long, val guests: Boolean, val showingOn: List<String>,
    val durationMs: Long = 0, val overlay: Boolean = false, val link: String? = null)
@Serializable private data class PlaylistReq(val id: String? = null, val name: String = "", val videoIds: List<String> = emptyList(),
    val zone: String? = null, val tv: String? = null)
/** [choice]: "leave", "standby", "video:<id>", "playlist:<id>", "keep" (what it has). */
@Serializable private data class SceneReq(val id: String? = null, val name: String = "", val by: Int? = null,
    val tvId: String? = null, val choice: String? = null)
@Serializable private data class VolumeReq(val zone: String? = null, val tv: String? = null, val change: com.dakotaridge.evs.protocol.VolumeChange, val steps: Int = 1)
@Serializable data class AdminSceneScreen(val tvId: String, val choice: String, val label: String)
@Serializable data class AdminScene(val id: String, val name: String, val screens: List<AdminSceneScreen>)
@Serializable data class AdminPrograms(
    val playlists: List<com.dakotaridge.evs.protocol.PlaylistInfo>,
    val scenes: List<AdminScene>,
    val schedules: List<com.dakotaridge.evs.protocol.SceneSchedule>,
)
@Serializable data class AdminLibrary(val videos: List<AdminVideoView>, val freeBytes: Long)
@Serializable data class AdminDeck(val id: String, val name: String, val pages: Int, val kind: String, val bytes: Long, val addedAt: Long, val showingOn: List<String>)
@Serializable private data class DeckReq(val id: String, val name: String? = null, val by: Int? = null,
    val tv: String? = null, val zone: String? = null, val page: Int = 1)
@Serializable data class HdmiList(val available: Boolean, val inputs: List<HdmiInputs.View>)
@Serializable private data class AReply(val ok: Boolean, val message: String? = null)

@Serializable data class AdminTvView(
    val id: String, val name: String, val zone: String?, val online: Boolean, val address: String?,
    val appVersion: String?, val model: String, val showing: String?, val displayOn: Boolean,
    val liveStats: String? = null,
    val muted: Boolean = false,
    val thumbVersion: Long = 0,
    /** Seconds since the screen last sent a picture; null if it never has since the hub started. */
    val pictureAgeSec: Long? = null,
)
@Serializable data class AdminZoneView(val id: String, val name: String, val guests: Boolean, val tvs: Int)
@Serializable data class AdminHubView(
    val version: String, val publicHost: String?, val guestPage: Boolean, val certificate: String?,
    val code: String, val screenShare: Boolean, val airplay: Boolean, val provisioning: Boolean,
    /** The hub's clock, which every schedule goes by: "Thu 17:05", and its time zone. */
    val clock: String = "", val timeZone: String = "",
)
@Serializable data class AdminState(
    val hub: AdminHubView, val zones: List<AdminZoneView>, val tvs: List<AdminTvView>,
    val theme: Message.Theme, val standby: StandbyInfo?, val apps: Apps.Status,
    val tabletUpdates: TabletUpdatesView = TabletUpdatesView("22:00", "05:00"),
    /** Display on/off times; the tablet and the admin page both keep one per zone ("zone-<id>"). */
    val powerSchedules: List<com.dakotaridge.evs.protocol.PowerSchedule> = emptyList(),
)

private fun hhmm(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)
/** "22:00" to 1320; null when it isn't a time. */
internal fun minuteOf(text: String): Int? {
    val m = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(text.trim()) ?: return null
    val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
    return if (h in 0..23 && min in 0..59) h * 60 + min else null
}

/** The tablets' update window, kept beside the other settings. */
fun loadTabletUpdates(settingsFile: File?): Message.TabletUpdates =
    settingsFile?.let { File(it.parentFile, "tablet-updates.json") }?.takeIf { it.exists() }
        ?.let { runCatching { ajson.decodeFromString(Message.TabletUpdates.serializer(), it.readText()) }.getOrNull() }
        ?: Message.TabletUpdates()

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
    programs: Programs? = null,
    decks: Presentations? = null,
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
        when (val res = ctx.auth.setPassword(r.password, if (ctx.auth.hasPassword) r.old else r.code, call.request.origin.remoteHost)) {
            is AdminAuth.Result.Ok -> { call.session(res.session); call.ok() }
            is AdminAuth.Result.Refused -> call.no(res.message, HttpStatusCode.Forbidden)
        }
    }
    post("/admin/api/login") {
        val r = call.body(LoginReq.serializer()) ?: return@post call.no("Bad request")
        when (val res = ctx.auth.login(r.password, call.request.origin.remoteHost)) {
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
                clock = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm", java.util.Locale.US)),
                timeZone = java.time.ZoneId.systemDefault().id,
            ),
            zones = fleet.zones.map { z -> AdminZoneView(z.id, z.name, z.guestsAllowed, tvs.count { it.status.zone == z.id }) },
            tvs = tvs.map { t ->
                val s = t.status
                AdminTvView(s.tvId, s.name, s.zone, s.online, t.address, t.appVersion, s.model, s.playback.source?.title, s.playback.displayOn, s.playback.liveStats, s.playback.muted, s.thumbVersion,
                    t.pictureAt?.let { (System.currentTimeMillis() - it).coerceAtLeast(0) / 1000 })
            },
            theme = fleet.theme, standby = standby.current, apps = ctx.apps.status(),
            tabletUpdates = fleet.tabletUpdates.let { TabletUpdatesView(hhmm(it.fromMinute), hhmm(it.toMinute)) },
            powerSchedules = fleet.schedules,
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
    // Tablets update themselves from the hub in this window only; "now" updates them at once.
    // Display power schedules: the whole list, as the tablet's Display schedule saves it.
    put("/admin/api/power-schedules") {
        if (!call.allowed()) return@put call.refuse()
        val list = runCatching { ajson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(com.dakotaridge.evs.protocol.PowerSchedule.serializer()), call.receiveText()) }.getOrNull()
            ?: return@put call.no("Bad request")
        list.firstOrNull { it.enabled && it.days.isEmpty() }?.let { return@put call.no("Pick at least one day for each schedule that's on") }
        list.firstOrNull { it.enabled && it.onAt == it.offAt }?.let { return@put call.no("On and off can't be the same time (${it.onAt})") }
        call.result(fleet.handleControl(Message.SetSchedules(list.map { it.copy(days = it.days.filter { d -> d in 1..7 }.toSet()) })))
    }
    put("/admin/api/tablet-updates") {
        if (!call.allowed()) return@put call.refuse()
        val r = call.body(TabletUpdatesReq.serializer()) ?: return@put call.no("Bad request")
        val from = minuteOf(r.from) ?: return@put call.no("Start time: like 22:00")
        val to = minuteOf(r.to) ?: return@put call.no("End time: like 05:00")
        if (from == to) return@put call.no("The start and end can't be the same time")
        val w = Message.TabletUpdates(from, to)
        ctx.settingsFile?.let { File(it.parentFile, "tablet-updates.json").apply { parentFile?.mkdirs() }.writeText(ajson.encodeToString(Message.TabletUpdates.serializer(), w)) }
        fleet.tabletUpdates = w
        call.ok()
    }
    post("/admin/api/tablets/update") {
        if (!call.allowed()) return@post call.refuse()
        if (!ctx.apps.tablet.exists()) return@post call.no("The hub has no tablet app yet: download the apps first")
        val n = fleet.updateTablets()
        if (n == 0) return@post call.no("No tablet is connected to the hub")
        call.json(UpdateTabletsReply.serializer(), UpdateTabletsReply(true, n))
    }
    // Back to the standby screen: one screen, a zone, or all of them.
    post("/admin/api/stop") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(StopReq.serializer()) ?: return@post call.no("Bad request")
        val target = r.tv?.let { Target.Tv(it) } ?: r.zone?.let { Target.InZone(it) } ?: Target.All
        val ids = fleet.resolve(target).toSet()
        if (fleet.snapshot().none { it.online && it.tvId in ids }) return@post call.no("No online screens there")
        call.result(fleet.handleControl(Message.Stop(target)))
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
        val name = call.fileName() ?: "standby"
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
    get("/admin/api/hub/guest-name") {
        if (!call.allowed()) return@get call.refuse()
        val g = ctx.guestName ?: return@get call.no("Not available on this hub")
        call.json(GuestName.Status.serializer(), g.status())
    }
    post("/admin/api/hub/guest-name") {
        if (!call.allowed()) return@post call.refuse()
        val g = ctx.guestName ?: return@post call.no("Not available on this hub")
        val r = call.body(GuestNameReq.serializer()) ?: return@post call.no("Bad request")
        call.result(g.request(r.name))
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
            AdminVideoView(v.id, v.title, v.size, v.addedAt, v.guests, tvs.filter { v.isShownBy(it.playback.source) }.map { it.name },
                v.durationMs, v.overlay, v.link)
        }, lib.freeBytes()))
    }
    put("/admin/api/library") {
        if (!call.allowed()) return@put call.refuse()
        val lib = library ?: return@put call.no("The video library is off on this hub")
        val name = call.fileName() ?: "Video"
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
            "overlay" -> { lib.setOverlay(v.id, r.on == true, r.link ?: v.link); call.ok() }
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

    // ---- presentations ----
    get("/admin/api/decks") {
        if (!call.allowed()) return@get call.refuse()
        val tvs = fleet.snapshot().filter { it.online }
        call.json(kotlinx.serialization.builtins.ListSerializer(AdminDeck.serializer()), (decks?.list() ?: emptyList()).map { d ->
            AdminDeck(d.id, d.name, d.files.size, d.kind, decks!!.bytes(d), d.addedAt,
                tvs.filter { (it.playback.source as? com.dakotaridge.evs.protocol.MediaSource.Slide)?.deckId == d.id }.map { it.name })
        })
    }
    // A PDF (a new presentation), or an image: a new one, or the next page of ?to=<id>.
    put("/admin/api/decks") {
        if (!call.allowed()) return@put call.refuse()
        val store = decks ?: return@put call.no("Presentations are off on this hub")
        val name = call.fileName() ?: "Presentation"
        val type = (call.request.headers[HttpHeaders.ContentType] ?: "").substringBefore(';').trim().lowercase()
        val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        try {
            val deck = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (type == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)) store.addPdf(name, length, call.receiveChannel())
                else store.addImage(call.request.queryParameters["to"], type, name, length, call.receiveChannel())
            }
            call.json(AdminDeck.serializer(), AdminDeck(deck.id, deck.name, deck.files.size, deck.kind, store.bytes(deck), deck.addedAt, emptyList()))
        } catch (e: Presentations.Rejected) {
            call.no(e.message ?: "Not accepted")
        }
    }
    post("/admin/api/decks/{action}") {
        if (!call.allowed()) return@post call.refuse()
        val store = decks ?: return@post call.no("Presentations are off on this hub")
        val r = call.body(DeckReq.serializer()) ?: return@post call.no("Bad request")
        val d = store.get(r.id) ?: return@post call.no("That presentation is gone")
        when (call.parameters["action"]) {
            "rename" -> { store.rename(d.id, r.name.orEmpty()); call.ok() }
            "move" -> { store.move(d.id, r.by ?: 0); call.ok() }
            "delete" -> {
                val showing = fleet.snapshot().filter { it.online && (it.playback.source as? com.dakotaridge.evs.protocol.MediaSource.Slide)?.deckId == d.id }.map { it.tvId }
                if (showing.isNotEmpty()) fleet.handleControl(Message.Stop(Target.Tvs(showing)))
                store.delete(d.id); call.ok()
            }
            "show" -> {
                val target = r.tv?.let { Target.Tv(it) } ?: r.zone?.let { Target.InZone(it) } ?: Target.All
                call.result(fleet.handleControl(Message.SendContent(target, com.dakotaridge.evs.protocol.MediaSource.Slide(d.id, r.page), synced = false)))
            }
            else -> call.no("Unknown action")
        }
    }

    // ---- playlists, scenes, scene schedules, sound ----
    if (programs != null && library != null) programRoutes(fleet, library, programs, { allowed() }, { refuse() })
    post("/admin/api/volume") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(VolumeReq.serializer()) ?: return@post call.no("Bad request")
        val target = r.tv?.let { Target.Tv(it) } ?: r.zone?.let { Target.InZone(it) } ?: Target.All
        call.result(fleet.handleControl(Message.SetVolume(target, r.change, r.steps)))
    }

    // ---- alerts ----
    get("/admin/api/alerts") {
        if (!call.allowed()) return@get call.refuse()
        val a = ctx.alerts ?: return@get call.no("Alerts are off on this hub")
        // The mail password never leaves the hub; the page only learns whether one is saved.
        call.json(AdminAlerts.serializer(), AdminAlerts(a.settings.copy(smtpPassword = ""), a.settings.smtpPassword.isNotEmpty(), a.recent()))
    }
    put("/admin/api/alerts") {
        if (!call.allowed()) return@put call.refuse()
        val a = ctx.alerts ?: return@put call.no("Alerts are off on this hub")
        val r = call.body(AlertSettings.serializer()) ?: return@put call.no("Bad request")
        if (r.webhookUrl.isNotBlank() && !(r.webhookUrl.startsWith("https://") || r.webhookUrl.startsWith("http://")))
            return@put call.no("The web hook must be a web address (https://…)")
        a.save(r); call.ok()
    }
    post("/admin/api/alerts/test") {
        if (!call.allowed()) return@post call.refuse()
        val a = ctx.alerts ?: return@post call.no("Alerts are off on this hub")
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            a.send(listOf("This is a test alert from the EVS hub. Alerts are working."), test = true)
        }
        call.result(result.takeIf { "failed" in it || "no email" in it })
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
    // Restart boxes: the player restarts its own box when it can (full kiosk); otherwise adb.
    post("/admin/api/reboot") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(ProvisionReq.serializer()) ?: return@post call.no("Bad request")
        val tvs = fleet.adminTvs().associateBy { it.status.tvId }
        val results = r.ids.distinct().mapNotNull { id ->
            val t = tvs[id] ?: return@mapNotNull null
            val name = t.status.name
            when {
                fleet.rebootByPlayer(id) -> RebootResult(name, true, "Restarting")
                t.address == null -> RebootResult(name, false, "Its address isn't known: it hasn't connected since the hub started")
                ctx.rebooter == null -> RebootResult(name, false, "Only boxes in full kiosk can be restarted from here")
                else -> {
                    val error = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ctx.rebooter.reboot(t.address) }
                    if (error == null) RebootResult(name, true, "Restarting (over adb)") else RebootResult(name, false, error)
                }
            }
        }
        if (results.isEmpty()) return@post call.no("No such screens")
        call.json(RebootReply.serializer(), RebootReply(results))
    }
    // Dolby Vision off (brighter picture) or back on, over adb; each box restarts.
    post("/admin/api/dolby-vision") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(DolbyReq.serializer()) ?: return@post call.no("Bad request")
        val rebooter = ctx.rebooter ?: return@post call.no("adb isn't set up on this hub (run install-hub.sh again)")
        val tvs = fleet.adminTvs().associateBy { it.status.tvId }
        val results = r.ids.distinct().mapNotNull { id ->
            val t = tvs[id] ?: return@mapNotNull null
            val address = t.address ?: return@mapNotNull RebootResult(t.status.name, false, "Its address isn't known: it hasn't connected since the hub started")
            val error = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { rebooter.dolbyVision(address, r.on) }
            if (error == null) RebootResult(t.status.name, true, "Restarting") else RebootResult(t.status.name, false, error)
        }
        if (results.isEmpty()) return@post call.no("No such screens")
        call.json(RebootReply.serializer(), RebootReply(results))
    }
    get("/admin/api/provision") {
        if (!call.allowed()) return@get call.refuse()
        call.json(Provisioner.Job.serializer(), ctx.provisioner?.job() ?: Provisioner.Job(running = false))
    }
}

private fun Route.programRoutes(
    fleet: Fleet, library: VideoLibrary, programs: Programs,
    allowed: ApplicationCall.() -> Boolean, refuse: suspend ApplicationCall.() -> Unit,
) {
    fun label(src: com.dakotaridge.evs.protocol.MediaSource?): Pair<String, String> {
        if (src == null) return "standby" to "Standby screen"
        val lib = library.list()
        return when {
            src is com.dakotaridge.evs.protocol.MediaSource.Playlist -> {
                val p = programs.state.playlists.firstOrNull { it.id == src.id }
                (if (p != null) "playlist:${p.id}" else "keep") to "Playlist: ${p?.name ?: src.title + " (deleted)"}"
            }
            src is com.dakotaridge.evs.protocol.MediaSource.HubFile && src.path.startsWith("library/") -> {
                val v = lib.firstOrNull { it.path == src.path }
                (if (v != null) "video:${v.id}" else "keep") to (v?.title ?: "${src.title} (deleted)")
            }
            else -> "keep" to src.title
        }
    }
    fun view() = AdminPrograms(
        programs.state.playlists,
        programs.state.scenes.map { sc ->
            AdminScene(sc.id, sc.name, sc.screens.map { s -> label(s.source).let { (c, l) -> AdminSceneScreen(s.tvId, c, l) } })
        },
        programs.state.schedules,
    )
    get("/admin/api/programs") {
        if (!call.allowed()) return@get call.refuse()
        call.json(AdminPrograms.serializer(), view())
    }
    post("/admin/api/playlists/{action}") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(PlaylistReq.serializer()) ?: return@post call.no("Bad request")
        try {
            when (call.parameters["action"]) {
                "save" -> { programs.savePlaylist(r.id, r.name, r.videoIds); call.ok() }
                "delete" -> { programs.deletePlaylist(r.id ?: return@post call.no("Which playlist?")); call.ok() }
                "play" -> {
                    val p = programs.resolve(r.id ?: "") ?: return@post call.no("That playlist has no videos")
                    val target = r.tv?.let { Target.Tv(it) } ?: r.zone?.let { Target.InZone(it) } ?: Target.All
                    call.result(fleet.handleControl(Message.SendContent(target, p, synced = true, loop = true)))
                }
                else -> call.no("Unknown action")
            }
        } catch (e: IllegalArgumentException) { call.no(e.message ?: "Not accepted") }
    }
    post("/admin/api/scenes/{action}") {
        if (!call.allowed()) return@post call.refuse()
        val r = call.body(SceneReq.serializer()) ?: return@post call.no("Bad request")
        try {
            when (call.parameters["action"]) {
                "save-current" -> { programs.saveCurrent(r.name, r.id); call.ok() }
                "rename" -> { programs.renameScene(r.id ?: "", r.name); call.ok() }
                "delete" -> { programs.deleteScene(r.id ?: ""); call.ok() }
                "move" -> { programs.moveScene(r.id ?: "", r.by ?: 0); call.ok() }
                "recall" -> call.result(programs.recall(r.id ?: ""))
                "screen" -> {
                    val id = r.id ?: return@post call.no("Which scene?")
                    val tv = r.tvId ?: return@post call.no("Which screen?")
                    val choice = r.choice ?: "leave"
                    val src: com.dakotaridge.evs.protocol.MediaSource? = when {
                        choice == "leave" -> { programs.setSceneScreen(id, com.dakotaridge.evs.protocol.SceneScreen(tv), remove = true); return@post call.ok() }
                        choice == "keep" -> return@post call.ok()
                        choice == "standby" -> null
                        choice.startsWith("video:") -> library.get(choice.removePrefix("video:"))?.source ?: return@post call.no("That video is gone")
                        choice.startsWith("playlist:") -> programs.resolve(choice.removePrefix("playlist:")) ?: return@post call.no("That playlist has no videos")
                        else -> return@post call.no("Unknown choice")
                    }
                    programs.setSceneScreen(id, com.dakotaridge.evs.protocol.SceneScreen(tv, src, loop = true)); call.ok()
                }
                else -> call.no("Unknown action")
            }
        } catch (e: IllegalArgumentException) { call.no(e.message ?: "Not accepted") }
    }
    put("/admin/api/scene-schedules") {
        if (!call.allowed()) return@put call.refuse()
        val list = runCatching { ajson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(com.dakotaridge.evs.protocol.SceneSchedule.serializer()), call.receiveText()) }.getOrNull()
            ?: return@put call.no("Bad request")
        try { programs.setSchedules(list); call.ok() } catch (e: IllegalArgumentException) { call.no(e.message ?: "Not accepted") }
    }
}

/** The file name the page sent (URL-encoded in X-File-Name); as sent if it doesn't decode. */
private fun ApplicationCall.fileName(): String? =
    request.headers["X-File-Name"]?.let { runCatching { java.net.URLDecoder.decode(it, Charsets.UTF_8) }.getOrDefault(it) }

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
