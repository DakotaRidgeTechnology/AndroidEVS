package com.dakotaridge.evs.controller

import android.net.Uri
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.PowerSchedule
import com.dakotaridge.evs.protocol.StandbyInfo
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.Zone

/** Everything the control screen shows. Plain data, so screens render in tests and previews. */
data class ControlUiState(
    val connected: Boolean = false,
    val connectionError: String? = null,
    val hubUrl: String = "",
    val fleet: List<TvStatus> = emptyList(),
    val standby: StandbyInfo? = null,
    val uploading: Boolean = false,
    val schedules: List<PowerSchedule> = emptyList(),
)

/** Everything the control screen can ask for. */
interface ControlActions {
    fun send(target: Target, source: MediaSource, loop: Boolean)
    fun move(fromTvId: String, to: Target, stopSource: Boolean)
    fun stop(target: Target)
    fun assign(tvId: String, name: String, zone: Zone?)
    fun uploadStandby(uri: Uri)
    fun resetStandby()
    fun setHubAddress(url: String?)
    /** Turn displays on/off now (HDMI-CEC through the boxes). */
    fun setPower(target: Target, on: Boolean)
    fun setSchedules(schedules: List<PowerSchedule>)
}
