package com.dakotaridge.evs.controller

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import com.dakotaridge.evs.protocol.LibraryVideo
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.StandbyInfo
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.Zones
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the real tablet screen at 10" tablet size (1920x1200, 240 dpi) with a realistic
 * office, and saves the images to docs/screenshots. Run: ./gradlew :controller-tablet:testDebugUnitTest
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
@OptIn(ExperimentalRoborazziApi::class)
class TabletScreenshots {
    @get:Rule val compose = createComposeRule()

    private val noActions = object : ControlActions {
        override fun send(target: Target, source: MediaSource, loop: Boolean) {}
        override fun move(fromTvId: String, to: Target, stopSource: Boolean) {}
        override fun stop(target: Target) {}
        override fun assign(tvId: String, name: String, zone: String?) {}
        override fun saveZones(zones: List<com.dakotaridge.evs.protocol.ZoneInfo>) {}
        override fun arrange(zone: String?, tvIds: List<String>) {}
        override fun forget(tvId: String) {}
        override fun identify(tvId: String) {}
        override fun setHubAddress(url: String?) {}
        override fun setPower(target: Target, on: Boolean) {}
        override fun setSchedules(schedules: List<com.dakotaridge.evs.protocol.PowerSchedule>) {}
    }

    private val reel = MediaSource.HubFile("reel.mp4", title = "Spring product reel.mp4")
    private val office = (1..7).map {
        TvStatus("perim-$it", "Perimeter $it", Zones.PERIMETER, online = true, model = "onn 4K Pro",
            playback = PlaybackState(reel, playing = true, positionMs = 12_000))
    } + listOf(
        TvStatus("front", "Front desk", Zones.FRONT_DESK, online = true, model = "onn 4K Pro"),
        // Display put to sleep over HDMI-CEC (e.g. by the evening schedule).
        TvStatus("front-2", "Lobby", Zones.FRONT_DESK, online = true, model = "onn 4K Pro",
            playback = PlaybackState(displayOn = false)),
        TvStatus("conf", "Conference room", Zones.CONFERENCE_ROOM, online = true, model = "onn 4K Pro",
            playback = PlaybackState(externalActivity = "Guest casting (Chromecast)")),
        TvStatus("new", "New TV 7f3a", null, online = true, model = "onn 4K Pro"),
    )
    private val logo = StandbyInfo("0323bff2749f62a1", StandbyInfo.Kind.IMAGE, "image/png", 31_062, "acme-logo.png")
    /** The logo as the tablet would have it from the hub. */
    private val logoImage = javaClass.getResourceAsStream("/acme-logo.png")!!.readBytes()
        .let { decodeSmall(it, 640)!!.asImageBitmap() }
    private val connected = ControlUiState(true, null, "ws://192.168.1.10:8080/ws", office, logo, standbyImage = logoImage)

    private fun shot(name: String, state: ControlUiState, input: String = "", selected: Set<String> = emptySet(), menuFor: String? = null, schedules: Boolean = false, editing: Boolean = false, editTv: String? = null, standby: Boolean = false, compact: Boolean = false, videos: Boolean = false, video: LibraryVideo? = null, scenes: Boolean = false, sound: Boolean = false) {
        compose.setContent {
            EvsTheme {
                ControlScreen(state, noActions, mutableStateOf(input), initialSelected = selected, openMenuFor = menuFor, schedulesOpen = mutableStateOf(schedules),
                    editing = mutableStateOf(editing), editTvInitially = editTv, compact = mutableStateOf(compact),
                    videosOpen = mutableStateOf(videos), initialVideo = video, scenesOpen = mutableStateOf(scenes), soundOpen = mutableStateOf(sound))
            }
        }
        compose.waitForIdle()
        captureScreenRoboImage("${System.getProperty("evs.screenshotDir")}/$name.png")
    }

    @Test fun dashboard() = shot("tablet-1-dashboard", connected)
    @Test fun headerWithUpdate() = shot("tablet-update-offer", connected.copy(update = AppUpdateOffer(42)))

    @Test fun sendYouTubeToSelected() = shot(
        "tablet-2-send-youtube", connected,
        input = "https://youtu.be/dQw4w9WgXcQ", selected = setOf("front", "perim-1"),
    )

    @Test fun tvMenu() = shot("tablet-3-tv-menu", connected, menuFor = "perim-3")

    @Test fun hubOffline() = shot(
        "tablet-4-hub-offline",
        connected.copy(connected = false, connectionError = "Connection refused", fleet = office.map { it.copy(online = false) }),
    )

    @Test fun displaySchedule() = shot(
        "tablet-5-display-schedule",
        connected.copy(schedules = listOf(
            defaultSchedule(Zones.PERIMETER).copy(enabled = true, onAt = "07:30", offAt = "18:30"),
            defaultSchedule(Zones.FRONT_DESK).copy(enabled = true, onAt = "07:00", offAt = "19:00", days = setOf(1, 2, 3, 4, 5, 6)),
        )),
        schedules = true,
    )

    /** Edit layout with a zone added by the client ("Break room", still empty). */
    private val edited = connected.copy(zones = com.dakotaridge.evs.protocol.Zones.defaults +
        com.dakotaridge.evs.protocol.ZoneInfo("break_room", "Break room"))

    @Test fun editLayout() = shot("tablet-6-edit-layout", edited, editing = true)

    @Test fun editTv() = shot("tablet-7-edit-tv", edited, editing = true, editTv = "new")


    @Test fun compactView() = shot("tablet-9-compact", connected, compact = true)

    /** A home design studio's walkthroughs, uploaded on the hub's admin page. */
    private val walkthroughs = listOf("The Aspen ridge home", "Lakeview modern farmhouse", "Prairie ranch, 3 bed", "Downtown loft remodel")
        .mapIndexed { i, t -> LibraryVideo("v$i", t, "library/v$i.mp4") }
    private val studio = connected.copy(videos = walkthroughs, fleet = office.mapIndexed { i, tv ->
        if (i < 3) tv.copy(playback = PlaybackState(walkthroughs[i].source, playing = true, positionMs = 30_000)) else tv
    })

    @Test fun videos() = shot("tablet-10-videos", studio, videos = true)

    @Test fun videoPicked() = shot("tablet-11-video-picked", studio, video = walkthroughs[3], selected = setOf("perim-4", "perim-5"))

    /** A playlist of the walkthroughs and two saved scenes. */
    private val programmed = studio.copy(
        playlists = listOf(com.dakotaridge.evs.protocol.PlaylistInfo("pl1", "Featured homes", walkthroughs.take(3).map { it.id })),
        scenes = listOf(
            com.dakotaridge.evs.protocol.Scene("s1", "Client walkthroughs", office.filter { it.zone == Zones.PERIMETER }.map {
                com.dakotaridge.evs.protocol.SceneScreen(it.tvId, walkthroughs[0].source) }),
            com.dakotaridge.evs.protocol.Scene("s2", "After hours", office.map { com.dakotaridge.evs.protocol.SceneScreen(it.tvId, null) }),
        ),
        fleet = studio.fleet.map { if (it.zone == Zones.FRONT_DESK) it.copy(playback = it.playback.copy(muted = true)) else it },
    )

    @Test fun videosWithPlaylist() = shot("tablet-12-videos-playlist", programmed, videos = true)

    @Test fun scenes() = shot("tablet-13-scenes", programmed, scenes = true)

    @Test fun sound() = shot("tablet-14-sound", programmed, sound = true)

    /** A stand-in for a TV's picture of its screen: the logo on its background, or a "video" frame. */
    private fun frame(logo: Boolean, hue: Int): androidx.compose.ui.graphics.ImageBitmap {
        val b = android.graphics.Bitmap.createBitmap(480, 270, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        if (logo) {
            c.drawColor(0xFF0B1120.toInt())
            val src = javaClass.getResourceAsStream("/acme-logo.png")!!.readBytes().let { decodeSmall(it, 640)!! }
            val w = 480 * 0.6f; val h = w * src.height / src.width
            c.drawBitmap(src, null, android.graphics.RectF((480 - w) / 2, (270 - h) / 2, (480 + w) / 2, (270 + h) / 2), null)
        } else {
            val p = android.graphics.Paint().apply {
                shader = android.graphics.LinearGradient(0f, 0f, 480f, 270f, android.graphics.Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.45f, 0.75f)),
                    android.graphics.Color.HSVToColor(floatArrayOf((hue + 40f) % 360, 0.6f, 0.25f)), android.graphics.Shader.TileMode.CLAMP)
            }
            c.drawRect(0f, 0f, 480f, 270f, p)
            // A house's roof line, so it reads as a walkthrough frame.
            val roof = android.graphics.Paint().apply { color = 0xCCFFFFFF.toInt(); strokeWidth = 6f; style = android.graphics.Paint.Style.STROKE }
            c.drawLine(140f, 170f, 240f, 90f, roof); c.drawLine(240f, 90f, 340f, 170f, roof); c.drawRect(165f, 170f, 315f, 230f, roof)
        }
        return b.asImageBitmap()
    }

    @Test fun liveTiles() = shot("tablet-15-screen-pictures", studio.copy(thumbnails = studio.fleet.mapIndexed { i, tv ->
        tv.tvId to frame(logo = tv.playback.source == null, hue = 30 + i * 45)
    }.toMap()))

    @Test fun quickControls() = shot("tablet-16-quick-controls", studio.copy(
        inputs = listOf(com.dakotaridge.evs.protocol.InputInfo("hdmi-1", "Conference PC"), com.dakotaridge.evs.protocol.InputInfo("hdmi-2", "HDMI 2")),
        thumbnails = studio.fleet.mapIndexed { i, tv -> tv.tvId to frame(logo = tv.playback.source == null, hue = 30 + i * 45) }.toMap(),
    ), selected = setOf("perim-1", "perim-2"))

    /** Netflix open on the conference room's screen; the front desk can open the apps too. */
    private val streaming = com.dakotaridge.evs.protocol.StreamingApps.all.map { it.id }.filter { it != "com.google.android.youtube.tv" }
    @Test fun openApp() = shot("tablet-17-open-app", studio.copy(
        fleet = studio.fleet.map { tv ->
            when (tv.tvId) {
                "conf" -> tv.copy(apps = streaming, playback = PlaybackState(externalActivity = "Netflix"))
                "front" -> tv.copy(apps = streaming)
                else -> tv
            }
        },
        thumbnails = studio.fleet.mapIndexed { i, tv -> tv.tvId to frame(logo = tv.playback.source == null, hue = 30 + i * 45) }.toMap(),
    ), selected = setOf("conf", "front"))

    // ---- presentations and welcomes ----
    private val decks = listOf(
        com.dakotaridge.evs.protocol.Presentation("d1", "Lakeview residence: design development", 24),
        com.dakotaridge.evs.protocol.Presentation("d2", "Kitchen renderings", 6),
    )
    private val meeting = studio.copy(
        presentations = decks,
        fleet = studio.fleet.map { tv ->
            if (tv.tvId == "conf") tv.copy(playback = PlaybackState(MediaSource.Slide("d1", 7, 24, "decks/d1/page-7.jpg", decks[0].name)))
            else tv
        },
        welcomes = listOf(com.dakotaridge.evs.protocol.Welcome("w1", "Welcome, the Johnson family", "Design review", Target.InZone(Zones.FRONT_DESK),
            startAtMs = 0, endAtMs = Long.MAX_VALUE / 2)),
    )

    private fun screen(name: String, state: ControlUiState, selected: Set<String> = emptySet(), videos: Boolean = false, welcome: Boolean = false) {
        compose.setContent {
            EvsTheme {
                ControlScreen(state, noActions, mutableStateOf(""), initialSelected = selected, videosOpen = mutableStateOf(videos),
                    welcomeOpen = mutableStateOf(welcome))
            }
        }
        compose.waitForIdle()
        captureScreenRoboImage("${System.getProperty("evs.screenshotDir")}/$name.png")
    }

    @Test fun libraryWithPresentations() = screen("tablet-18-presentations", meeting, videos = true)
    @Test fun pagingAPresentation() = screen("tablet-19-paging", meeting, selected = setOf("conf"))
    @Test fun welcomeDialog() = screen("tablet-20-welcome", meeting, welcome = true)

    // ---- YouTube in the app (the web page itself is drawn by a WebView, so a stand-in here) ----
    @Test fun youTubeBrowser() {
        compose.setContent {
            EvsTheme {
                YouTubeBrowser(meeting, noActions, selected = setOf("conf"), loop = false, onClose = {},
                    initialVideo = MediaSource.YouTube("dQw4w9WgXcQ", "Modern farmhouse tour: open plan living and timber details"),
                    page = { m ->
                        androidx.compose.foundation.layout.Box(m.background(androidx.compose.ui.graphics.Color(0xFF181818)), contentAlignment = androidx.compose.ui.Alignment.Center) {
                            androidx.compose.material3.Text("YouTube's mobile site shows here", color = EvsColors.muted)
                        }
                    })
            }
        }
        compose.waitForIdle()
        captureScreenRoboImage("${System.getProperty("evs.screenshotDir")}/tablet-21-youtube.png")
    }
}
