package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.SceneSchedule
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.VolumeChange
import com.dakotaridge.evs.protocol.Zones
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProgramsTest {
    /** A TV that reports whatever it is told to play, like the real player. */
    private inner class Tv(val id: String) : Peer {
        val got = mutableListOf<Message>()
        override fun send(message: Message) {
            got += message
            when (message) {
                is Message.Play -> fleet.statusReport(id, PlaybackState(message.source, playing = true))
                Message.StopPlayback -> fleet.statusReport(id, PlaybackState())
                else -> Unit
            }
        }
        inline fun <reified T : Message> last(): T? = got.filterIsInstance<T>().lastOrNull()
        val showing get() = fleet.snapshot().first { it.tvId == id }.playback.source
    }

    private val data = Files.createTempDirectory("data").toFile()
    private val fleet = Fleet()
    private val library = VideoLibrary(Files.createTempDirectory("media").toFile().resolve("library"))
    private val programs = Programs(File(data, "programs.json"), fleet, library)
    private val tvs = listOf("p1", "p2", "fd").associateWith { Tv(it) }

    init {
        library.onChange = { programs.announce(); programs.refreshPlaying() }
        tvs.forEach { (id, tv) -> fleet.tvConnected(TvHello(id, "onn", "1"), tv) }
        fleet.handleControl(Message.AssignTv("p1", "Perimeter 1", Zones.PERIMETER))
        fleet.handleControl(Message.AssignTv("p2", "Perimeter 2", Zones.PERIMETER))
        fleet.handleControl(Message.AssignTv("fd", "Front desk", Zones.FRONT_DESK))
    }

    private fun clip(name: String, resource: String = "faststart-7.5s.mp4") = runBlocking {
        val bytes = javaClass.getResource("/video/$resource")!!.readBytes()
        library.add("video/mp4", name, bytes.size.toLong(), ByteReadChannel(bytes))
    }

    @Test
    fun aPlaylistCarriesEachVideosLengthAndFollowsTheLibrary() {
        val lake = clip("Lake house.mp4")
        val farm = clip("Farmhouse.mp4", "moov-at-end-4s.mp4")
        val p = programs.savePlaylist(null, "Homes", listOf(lake.id, farm.id, "nope"))
        assertEquals(listOf(lake.id, farm.id), p.videoIds, "unknown videos are dropped")
        val resolved = programs.resolve(p.id)!!
        assertEquals(listOf("Lake house", "Farmhouse"), resolved.items.map { it.title })
        assertTrue(resolved.items.all { it.durationMs > 3_000 }, "lengths known: ${resolved.items}")

        // Played on the perimeter: both screens get it, in step (same start).
        fleet.handleControl(Message.SendContent(Target.InZone(Zones.PERIMETER), resolved, synced = true, loop = true))
        val a = tvs.getValue("p1").last<Message.Play>()!!; val b = tvs.getValue("p2").last<Message.Play>()!!
        assertEquals(a.startAtHubMs, b.startAtHubMs)

        // A video deleted: the screens get the playlist without it.
        library.delete(farm.id)
        val now = assertIs<MediaSource.Playlist>(tvs.getValue("p1").showing)
        assertEquals(listOf("Lake house"), now.items.map { it.title })
        // Renaming alone doesn't restart anything.
        val plays = tvs.getValue("p1").got.count { it is Message.Play }
        library.rename(lake.id, "Lake house, phase 2")
        assertEquals(plays, tvs.getValue("p1").got.count { it is Message.Play })
        // Its last video gone: back to standby.
        library.delete(lake.id)
        assertNull(tvs.getValue("p1").showing)

        assertFailsWith<IllegalArgumentException> { programs.savePlaylist(null, "homes", emptyList()) }
    }

    @Test
    fun tabletsAndTvsGetTheLibraryWithPlaylistsAndTabletsTheScenes() {
        val tablet = Tv("tablet").also { fleet.controllerConnected(it) }
        val lake = clip("Lake house.mp4")
        programs.savePlaylist(null, "Homes", listOf(lake.id))
        val lib = tablet.last<Message.Library>()!!
        assertEquals(listOf("Lake house"), lib.videos.map { it.title })
        assertEquals(listOf("Homes"), lib.playlists.map { it.name })
        assertEquals(lib, tvs.getValue("p1").last<Message.Library>(), "TVs keep copies of the videos")
        programs.saveCurrent("All standby")
        assertEquals(listOf("All standby"), tablet.last<Message.Scenes>()!!.scenes.map { it.name })
    }

    @Test
    fun aSceneSavesWhatEachScreenShowsAndRecallsItInStep() {
        val lake = clip("Lake house.mp4")
        val farm = clip("Farmhouse.mp4")
        val homes = programs.savePlaylist(null, "Homes", listOf(lake.id, farm.id))
        fleet.handleControl(Message.SendContent(Target.Tv("p1"), lake.source, loop = true))
        fleet.handleControl(Message.SendContent(Target.Tv("p2"), programs.resolve(homes.id)!!, loop = true))
        // A guest's photo on the front desk: not kept in a scene.
        fleet.handleControl(Message.SendContent(Target.Tv("fd"), MediaSource.HubImage("guest/x.jpg"), loop = false))
        val scene = programs.saveCurrent("Client hours")
        assertEquals(setOf("p1", "p2"), scene.screens.map { it.tvId }.toSet())

        // Later everything is on standby; recalling brings it back.
        fleet.handleControl(Message.Stop(Target.All))
        assertNull(programs.recall(scene.id))
        assertEquals(lake.source, tvs.getValue("p1").showing)
        assertEquals(homes.id, (tvs.getValue("p2").showing as MediaSource.Playlist).id)
        assertNull(tvs.getValue("fd").showing, "screens not in the scene are left alone")

        // Same content on two screens starts in step.
        programs.setSceneScreen(scene.id, com.dakotaridge.evs.protocol.SceneScreen("p2", lake.source))
        programs.recall(scene.id)
        assertEquals(tvs.getValue("p1").last<Message.Play>()!!.startAtHubMs, tvs.getValue("p2").last<Message.Play>()!!.startAtHubMs)

        // A screen set to standby in the scene is stopped.
        programs.setSceneScreen(scene.id, com.dakotaridge.evs.protocol.SceneScreen("p2", null))
        programs.recall(scene.id)
        assertNull(tvs.getValue("p2").showing)

        // Kept across a hub restart.
        val again = Programs(File(data, "programs.json"), fleet, library)
        assertEquals(listOf("Client hours"), again.state.scenes.map { it.name })
        assertEquals(listOf("Homes"), again.state.playlists.map { it.name })
    }

    @Test
    fun scenesRunAtTheirTimes() {
        val scene = programs.saveCurrent("Morning")
        programs.setSchedules(listOf(SceneSchedule("", scene.id, "08:00", setOf(1, 2, 3, 4, 5))))
        val s = programs.state.schedules.single()
        assertTrue(s.id.isNotBlank())
        val sched = SceneScheduler()
        val monday = LocalDateTime.of(2026, 12, 7, 7, 59)
        assertTrue(sched.due(programs.state.schedules, monday).isEmpty())
        assertEquals(listOf(s), sched.due(programs.state.schedules, monday.plusMinutes(1)))
        assertTrue(sched.due(programs.state.schedules, monday.plusMinutes(2)).isEmpty(), "once a day")
        assertTrue(SceneScheduler().due(programs.state.schedules, LocalDateTime.of(2026, 12, 12, 8, 0)).isEmpty(), "not on Saturday")
        assertFailsWith<IllegalArgumentException> { programs.setSchedules(listOf(SceneSchedule("x", scene.id, "8am"))) }
        // Deleting the scene drops its schedule.
        programs.deleteScene(scene.id)
        assertTrue(programs.state.schedules.isEmpty())
    }

    @Test
    fun volumeGoesToTheScreensAsked() {
        assertNull(fleet.handleControl(Message.SetVolume(Target.InZone(Zones.PERIMETER), VolumeChange.UP, 3)))
        assertEquals(Message.Volume(VolumeChange.UP, 3), tvs.getValue("p1").last<Message.Volume>())
        assertNull(tvs.getValue("fd").last<Message.Volume>())
        fleet.handleControl(Message.SetVolume(Target.Tv("fd"), VolumeChange.MUTE))
        assertEquals(VolumeChange.MUTE, tvs.getValue("fd").last<Message.Volume>()!!.change)
    }

    @Test
    fun appsOpenOnlyWhereInstalled() {
        val netflix = "com.netflix.ninja"
        // The front desk box says it has Netflix (set up with --streaming); the perimeter boxes don't.
        fleet.tvConnected(TvHello("fd", "onn", "1", apps = listOf(netflix, "com.example.other")), tvs.getValue("fd"))
        assertEquals(listOf(netflix), fleet.snapshot().first { it.tvId == "fd" }.apps, "only known apps are kept")
        assertNull(fleet.handleControl(Message.OpenApp(Target.All, netflix)))
        assertEquals(Message.LaunchApp(netflix), tvs.getValue("fd").last<Message.LaunchApp>())
        assertNull(tvs.getValue("p1").last<Message.LaunchApp>())
        // Nowhere to open it: said so, nothing sent.
        assertTrue(fleet.handleControl(Message.OpenApp(Target.InZone(Zones.PERIMETER), netflix))!!.contains("isn't on"))
        assertNull(tvs.getValue("p2").last<Message.LaunchApp>())
        // Only the known apps can be opened at all.
        assertTrue(fleet.handleControl(Message.OpenApp(Target.All, "com.android.settings"))!!.startsWith("Unknown app"))
        // Back to EVS goes to every screen asked.
        assertNull(fleet.handleControl(Message.OpenApp(Target.InZone(Zones.PERIMETER), null)))
        assertEquals(Message.LaunchApp(null), tvs.getValue("p1").last<Message.LaunchApp>())
    }
}
