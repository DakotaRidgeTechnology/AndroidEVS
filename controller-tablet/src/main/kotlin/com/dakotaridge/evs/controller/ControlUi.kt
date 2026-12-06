package com.dakotaridge.evs.controller

import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import com.dakotaridge.evs.protocol.LibraryVideo
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.PlaylistInfo
import com.dakotaridge.evs.protocol.Scene
import com.dakotaridge.evs.protocol.VolumeChange
import com.dakotaridge.evs.protocol.PowerSchedule
import com.dakotaridge.evs.protocol.StandbyInfo
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.ZoneInfo
import com.dakotaridge.evs.protocol.Zones

/** Everything the control screen shows. Plain data, so screens render in tests and previews. */
data class ControlUiState(
    val connected: Boolean = false,
    val connectionError: String? = null,
    val hubUrl: String = "",
    val fleet: List<TvStatus> = emptyList(),
    val standby: StandbyInfo? = null,
    val uploading: Boolean = false,
    val schedules: List<PowerSchedule> = emptyList(),
    /** The zones, in display order, as the hub last announced them. */
    val zones: List<ZoneInfo> = Zones.defaults,
    /** The standby logo, decoded small, when the standby screen is an image. */
    val standbyImage: ImageBitmap? = null,
    /** A newer build of this app on the hub, if there is one. */
    val update: AppUpdateOffer? = null,
    /** The hub's video library (uploaded on its admin page), in its order. */
    val videos: List<LibraryVideo> = emptyList(),
    /** The hub's playlists (made on its admin page). */
    val playlists: List<PlaylistInfo> = emptyList(),
    /** Saved scenes, in order. */
    val scenes: List<Scene> = emptyList(),
    /** This app's build number (shown under Hub…). */
    val appBuild: Long = 0,
    /** The latest picture of each TV's screen, by TV id. */
    val thumbnails: Map<String, ImageBitmap> = emptyMap(),
    /** The hub's HDMI inputs (capture cards), for the input picker. */
    val inputs: List<com.dakotaridge.evs.protocol.InputInfo> = emptyList(),
    /** Presentations uploaded on the hub's admin page, in order. */
    val presentations: List<com.dakotaridge.evs.protocol.Presentation> = emptyList(),
    /** Welcomes on now or coming up. */
    val welcomes: List<com.dakotaridge.evs.protocol.Welcome> = emptyList(),
) {
    fun zoneName(id: String?): String = zones.firstOrNull { it.id == id }?.name ?: "Unassigned"

    /** The TVs in [zone] (null: unassigned), left to right. */
    fun tvsIn(zone: String?): List<TvStatus> = fleet.filter { it.zone == zone }.sortedBy { it.position }
}

/** A newer build of this app is on the hub; [busy] while it downloads. */
data class AppUpdateOffer(val versionCode: Int, val busy: Boolean = false)

/** Everything the control screen can ask for. */
interface ControlActions {
    fun send(target: Target, source: MediaSource, loop: Boolean)
    fun move(fromTvId: String, to: Target, stopSource: Boolean)
    fun stop(target: Target)
    fun uploadStandby(uri: Uri)
    fun resetStandby()
    fun setHubAddress(url: String?)
    /** Turn displays on/off now (HDMI-CEC through the boxes). */
    fun setPower(target: Target, on: Boolean)
    fun setSchedules(schedules: List<PowerSchedule>)

    // ---- editing the setup ----
    /** Rename a TV and/or move it to another zone (null: unassigned). */
    fun assign(tvId: String, name: String, zone: String?)
    /** Add, rename, reorder or delete zones: the whole list, in order. */
    fun saveZones(zones: List<ZoneInfo>)
    /** The TVs of one zone, in their new left-to-right order. */
    fun arrange(zone: String?, tvIds: List<String>)
    /** Remove a TV from the setup. */
    fun forget(tvId: String)
    /** Flash the TV's name on its screen. */
    fun identify(tvId: String)

    /** Install the newer build of this app from the hub. */
    fun updateApp() {}
    /** Ask the hub now whether it has a newer build of this app. */
    fun checkForAppUpdate() {}

    /** Put every screen in a scene back the way it was saved. */
    fun recallScene(id: String) {}
    /** Save what every screen shows now as a scene ([id]: replace that one). */
    fun saveScene(name: String, id: String?) {}
    /** TVs' volume up/down (HDMI-CEC), or mute. */
    fun setVolume(target: Target, change: VolumeChange) {}
    /** Open a streaming app ([com.dakotaridge.evs.protocol.StreamingApps]) on TVs; null: back to EVS. */
    fun openApp(target: Target, app: String?) {}
    /** Put up a welcome (now or later), or change one. */
    fun saveWelcome(welcome: com.dakotaridge.evs.protocol.Welcome) {}
    /** Take a welcome down, or cancel one before it starts. */
    fun deleteWelcome(id: String) {}
    /** Show page [page] of a presentation on TVs (straight away, no sync wait). */
    fun showSlide(target: Target, deckId: String, page: Int) {}
}
