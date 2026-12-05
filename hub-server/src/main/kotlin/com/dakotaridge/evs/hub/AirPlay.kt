package com.dakotaridge.evs.hub

import org.slf4j.LoggerFactory
import java.io.File
import java.security.MessageDigest

/**
 * AirPlay screen mirroring for guests (iPhone, iPad, Mac): one AirPlay receiver per zone
 * open to guests, named after the zone ("Perimeter", "Conference room"). Each is a UxPlay
 * process, started and restarted by the hub, that asks the phone for the same 4-digit
 * code the screens show, and sends the mirrored video (as it comes, not re-encoded) to the
 * relay at rtsp://127.0.0.1:8554/airplay-<zone>. The hub notices the stream there and puts
 * it on the zone's screens; when the guest stops mirroring, the screens go back to standby.
 *
 * Video only for now: the phone's sound isn't played on the screens.
 * Ports: zone n (0, 1, ...) uses TCP and UDP [basePort]+10n .. +2 (firewall: NETWORK.md).
 */
class AirPlay(
    private val binary: String = "uxplay",
    private val rtsp: String = "rtsp://127.0.0.1:8554",
    private val basePort: Int = 7000,
) {
    private val log = LoggerFactory.getLogger("evs-airplay")

    data class Spec(val zoneId: String, val name: String, val code: String, val port: Int) {
        val path: String get() = pathFor(zoneId)
    }

    private class Running(val spec: Spec, val process: Process)
    private val running = HashMap<String, Running>()

    /** Is UxPlay installed? */
    val available: Boolean by lazy {
        if ('/' in binary) File(binary).canExecute()
        else System.getenv("PATH").orEmpty().split(':').any { File(it, binary).canExecute() }
    }

    /** What should run: a receiver per zone, in zone order (which fixes their ports). */
    fun specs(zones: List<Pair<String, String>>, code: String): List<Spec> =
        zones.mapIndexed { i, (id, name) -> Spec(id, name, code, basePort + 10 * i) }

    fun command(spec: Spec): List<String> = listOf(
        binary,
        "-n", spec.name, "-nh",                       // shown on the phone as the zone's name
        "-pin", spec.code,                            // the code on the screens
        "-p", spec.port.toString(),
        "-m", macFor(spec.zoneId),                    // stable, so phones remember the receiver
        "-fps", "30",
        "-a",                                         // no sound (yet)
        "-reset", "2",                                // a phone that vanishes frees the screens in ~6 s
        "-nohold",                                    // a new guest takes over from the last one
        // Pass the phone's H.264 through untouched: no decoding, no re-encoding.
        "-vd", "identity",
        "-vc", "h264parse config-interval=-1",
        // UxPlay appends "name=video_sink sync=..." to this, which rtspclientsink can't take:
        // a tee sends the video to the relay, and the appended settings land on a fakesink.
        "-vs", "tee name=t ! queue ! rtspclientsink location=$rtsp/${spec.path} protocols=tcp latency=0 t. ! queue ! fakesink",
    )

    /** Start, restart (name, code or port changed) and stop receivers to match [wanted]. */
    @Synchronized
    fun apply(wanted: List<Spec>) {
        if (!available) return
        val byZone = wanted.associateBy { it.zoneId }
        running.entries.removeIf { (zone, r) ->
            val keep = byZone[zone] == r.spec && r.process.isAlive
            if (!keep) { r.process.destroy(); r.process.waitFor(); log.info("AirPlay receiver for {} stopped", r.spec.name) }
            !keep
        }
        for (spec in wanted) {
            if (spec.zoneId in running) continue
            val p = runCatching {
                ProcessBuilder(command(spec)).redirectErrorStream(true).start()
            }.onFailure { log.warn("Could not start AirPlay receiver for {}: {}", spec.name, it.message) }.getOrNull() ?: continue
            running[spec.zoneId] = Running(spec, p)
            Thread({
                p.inputStream.bufferedReader().forEachLine { line -> log.debug("[{}] {}", spec.name, line) }
            }, "airplay-${spec.zoneId}").apply { isDaemon = true }.start()
            log.info("AirPlay receiver \"{}\" on port {}", spec.name, spec.port)
        }
    }

    @Synchronized
    fun active(): List<Spec> = running.values.map { it.spec }

    @Synchronized
    fun stopAll() = apply(emptyList())

    companion object {
        fun pathFor(zoneId: String) = "airplay-" + zoneId.lowercase().replace(Regex("[^a-z0-9_-]"), "-")

        /** A locally administered MAC address derived from the zone id. */
        fun macFor(zoneId: String): String {
            val h = MessageDigest.getInstance("SHA-256").digest(zoneId.toByteArray())
            return (listOf(0x02) + (0 until 5).map { h[it].toInt() and 0xff }).joinToString(":") { "%02x".format(it) }
        }
    }
}

/**
 * Puts a zone's AirPlay stream on its screens when a phone starts mirroring, and takes it
 * off when the mirroring has stopped for [graceMs].
 */
class AirPlayShows(private val fleet: Fleet, private val isLive: suspend (String) -> Boolean, private val graceMs: Long = 4_000) {
    private val log = LoggerFactory.getLogger("evs-airplay")
    private class State { var shown = false; var notLiveSince = 0L }
    private val states = HashMap<String, State>()

    suspend fun check(active: List<AirPlay.Spec>, now: Long = System.currentTimeMillis()) {
        states.keys.retainAll(active.map { it.zoneId }.toSet())
        for (spec in active) {
            val st = states.getOrPut(spec.zoneId) { State() }
            val source = com.dakotaridge.evs.protocol.MediaSource.LiveStream(spec.path, title = "AirPlay")
            if (isLive(spec.path)) {
                st.notLiveSince = 0
                if (!st.shown) {
                    val err = fleet.handleControl(com.dakotaridge.evs.protocol.Message.SendContent(
                        com.dakotaridge.evs.protocol.Target.InZone(spec.zoneId), source, synced = false))
                    log.info("AirPlay to {}: {}", spec.name, err ?: "on the screens")
                    st.shown = err == null
                }
            } else if (st.shown) {
                if (st.notLiveSince == 0L) st.notLiveSince = now
                if (now - st.notLiveSince >= graceMs) {
                    fleet.stopShowing(source)
                    st.shown = false; st.notLiveSince = 0
                    log.info("AirPlay to {} ended", spec.name)
                }
            }
        }
    }
}
