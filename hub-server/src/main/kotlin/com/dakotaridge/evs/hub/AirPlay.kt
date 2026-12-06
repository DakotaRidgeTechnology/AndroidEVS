package com.dakotaridge.evs.hub

import org.slf4j.LoggerFactory
import java.io.File
import java.security.MessageDigest

/**
 * AirPlay screen mirroring for guests (iPhone, iPad, Mac): one AirPlay receiver per zone
 * open to guests, named after the zone ("Perimeter", "Conference room"). Each is a UxPlay
 * process, started and restarted by the hub, that asks the phone for the same 4-digit
 * code the screens show, and sends the mirrored video (decoded, re-encoded for WebRTC) to the
 * relay at rtsp://127.0.0.1:8554/airplay-<zone>. The hub notices the stream there and puts
 * it on the zone's screens; when the guest stops mirroring, the screens go back to standby.
 *
 * The phone's sound goes to the relay on its own path, airplay-<zone>-sound (UxPlay plays
 * sound in a pipeline of its own), and the screens play it alongside the picture.
 * Ports: zone n (0, 1, ...) uses TCP and UDP [basePort]+10n .. +2 (firewall: NETWORK.md).
 */
class AirPlay(
    private val binary: String = "uxplay",
    private val rtsp: String = "rtsp://127.0.0.1:8554",
    private val basePort: Int = 7000,
    private val encoder: LiveEncoder = LiveEncoder(),
    /** Send the phone's sound to the screens too. */
    private val sound: Boolean = true,
    /**
     * Where each receiver keeps its private key and the phones that entered its code. Kept,
     * a phone's pairing survives restarts; with a new key at every start (UxPlay's default),
     * an iPhone that paired before tries its old pairing, fails quietly and gives up.
     */
    private val keyDir: File? = null,
    /** More UxPlay options, at the end (EVS_UXPLAY_ARGS; e.g. "-d 1" for its detailed log). */
    private val extraArgs: List<String> = emptyList(),
) {
    private val log = LoggerFactory.getLogger("evs-airplay")

    data class Spec(val zoneId: String, val name: String, val code: String, val port: Int, val sound: Boolean = true) {
        val path: String get() = pathFor(zoneId)
        /** The relay path of the phone's sound, if it is sent. */
        val soundPath: String? get() = if (sound) "$path-sound" else null
    }

    private class Running(val spec: Spec, val process: Process, val startedAt: Long = System.currentTimeMillis())
    private val running = HashMap<String, Running>()
    /** Receivers that keep dying wait before the next try, instead of a restart every 2 s. */
    private val retryAt = HashMap<String, Long>()
    private val quickFailures = HashMap<String, Int>()

    /** Is UxPlay installed? */
    val available: Boolean by lazy {
        if ('/' in binary) File(binary).canExecute()
        else System.getenv("PATH").orEmpty().split(':').any { File(it, binary).canExecute() }
    }

    /** What should run: a receiver per zone, in zone order (which fixes their ports). */
    fun specs(zones: List<Pair<String, String>>, code: String): List<Spec> =
        zones.mapIndexed { i, (id, name) -> Spec(id, name, code, basePort + 10 * i, sound) }

    fun command(spec: Spec): List<String> = listOf(
        binary,
        "-n", spec.name, "-nh",                       // shown on the phone as the zone's name
        "-pin", spec.code,                            // the code on the screens
        "-p", spec.port.toString(),
        // The receiver's identity: stable through restarts, so phones keep their pairing, and
        // new with each code, so a new code is asked for again (as a new receiver, same name).
        "-m", macFor(spec.zoneId, spec.code),
    ) + pairingArgs(spec) + listOf(
        "-fps", "30",
        "-reset", "2",                                // a phone that vanishes frees the screens in ~6 s
        "-nohold",                                    // a new guest takes over from the last one
        // Don't time frames against the phone's sound: with sound on, that holds frames back
        // or drops them (black screens). Frames then come with no timestamps, so they are
        // re-timed below.
        "-vsync", "no",
        // UxPlay decodes and scales the phone's video, then hands it to this "video sink".
        // It puts "name=video_sink" after the first word and "sync=..." after the last, so:
        // identity first. Then intervideosink/intervideosrc: frames in as they come, out on a
        // steady frame rate with fresh timestamps from the clock (without them the screens show
        // only the first frame). Re-encoded for the relay, then a tee to the relay, ending in
        // a fakesink, which takes "sync". A phone sends frames only when its screen changes:
        // intervideosrc keeps repeating the last one (by default it turns black after 1 s).
        "-vs", "identity ! videoconvert ! intervideosink channel=${spec.path} sync=false " +
            "intervideosrc channel=${spec.path} timeout=$STILL_NS ! video/x-raw,framerate=${encoder.fps}/1 ! videoconvert ! ${encoder.x264()} ! tee name=relay " +
            "! queue ! rtspclientsink location=$rtsp/${spec.path} protocols=tcp latency=0 relay. ! queue ! fakesink",
    ) + soundArgs(spec) + extraArgs

    /**
     * The sound: UxPlay decodes it, then hands it to this "audio sink", adding "sync=..."
     * after the last word. Opus for WebRTC, to its own relay path, with the same tee and
     * fakesink as the video. The screens play it as it arrives. Or no sound at all ("-a").
     */
    private fun pairingArgs(spec: Spec): List<String> {
        val dir = keyDir ?: return emptyList()
        dir.mkdirs()
        val name = pathFor(spec.zoneId)
        return listOf("-key", File(dir, "$name.pem").path, "-reg", File(dir, "$name.register").path)
    }

    private fun soundArgs(spec: Spec): List<String> =
        if (spec.soundPath == null) listOf("-a")
        else listOf("-as", "audioconvert ! audioresample ! audio/x-raw,rate=48000,channels=2 ! opusenc bitrate=128000 " +
            "! tee name=sound ! queue ! rtspclientsink location=$rtsp/${spec.soundPath} protocols=tcp latency=0 sound. ! queue ! fakesink")

    /** Start, restart (name, code or port changed) and stop receivers to match [wanted]. */
    @Synchronized
    fun apply(wanted: List<Spec>) {
        if (!available) return
        val byZone = wanted.associateBy { it.zoneId }
        val now = System.currentTimeMillis()
        running.entries.removeIf { (zone, r) ->
            val died = !r.process.isAlive
            val keep = byZone[zone] == r.spec && !died
            if (!keep) {
                r.process.destroy(); r.process.waitFor()
                if (died) {
                    val n = if (now - r.startedAt < 30_000) (quickFailures[zone] ?: 0) + 1 else 0
                    quickFailures[zone] = n
                    val wait = minOf(300_000L, 5_000L shl minOf(n, 6))
                    retryAt[zone] = now + wait
                    log.warn("AirPlay receiver for {} exited ({}); next try in {} s", r.spec.name, r.process.exitValue(), wait / 1000)
                } else log.info("AirPlay receiver for {} stopped", r.spec.name)
            }
            !keep
        }
        for (spec in wanted) {
            if (spec.zoneId in running) continue
            if ((retryAt[spec.zoneId] ?: 0) > now && byZone[spec.zoneId] == spec) continue
            val p = runCatching {
                // stdbuf: UxPlay's messages line by line (into a pipe it would hold them until it exits).
                ProcessBuilder((if (File(STDBUF).canExecute()) listOf(STDBUF, "-oL", "-eL") else emptyList<String>()) + command(spec))
                    .redirectErrorStream(true).start()
            }.onFailure { log.warn("Could not start AirPlay receiver for {}: {}", spec.name, it.message) }.getOrNull() ?: continue
            running[spec.zoneId] = Running(spec, p)
            Thread({
                p.inputStream.bufferedReader().forEachLine { line -> log.info("[{}] {}", spec.name, line) }
            }, "airplay-${spec.zoneId}").apply { isDaemon = true }.start()
            log.info("AirPlay receiver \"{}\" on port {}", spec.name, spec.port)
        }
    }

    @Synchronized
    fun active(): List<Spec> = running.values.map { it.spec }

    /**
     * Is a phone connected to [spec]'s receiver (an established TCP connection to one of its
     * ports, from another machine)? The relay alone can't tell: when a phone stops mirroring,
     * UxPlay can keep its stream to the relay open, frozen on the last picture.
     */
    fun hasClient(spec: Spec, procNet: File = File("/proc/net")): Boolean {
        val ports = (spec.port..spec.port + 2).toSet()
        val loopback = setOf("0100007F", "00000000000000000000000001000000", "0000000000000000FFFF00000100007F")
        return listOf("tcp", "tcp6").any { name ->
            val f = File(procNet, name)
            if (!f.canRead()) return@any false
            f.readLines().drop(1).any { line ->
                val c = line.trim().split(Regex("\\s+"))
                if (c.size < 4 || c[3] != "01") return@any false               // 01 = ESTABLISHED
                val local = c[1].substringAfterLast(':').toIntOrNull(16)
                val remote = c[2].substringBeforeLast(':').uppercase()
                local in ports && remote !in loopback
            }
        }
    }

    @Synchronized
    fun stopAll() = apply(emptyList())

    companion object {
        /** How long intervideosrc keeps showing a phone's last frame: a day, i.e. always. */
        const val STILL_NS = 86_400_000_000_000L
        private const val STDBUF = "/usr/bin/stdbuf"

        fun pathFor(zoneId: String) = "airplay-" + zoneId.lowercase().replace(Regex("[^a-z0-9_-]"), "-")

        /** A locally administered MAC address derived from the zone id. */
        fun macFor(zoneId: String, code: String): String {
            val h = MessageDigest.getInstance("SHA-256").digest("$zoneId:$code".toByteArray())
            return (listOf(0x02) + (0 until 5).map { h[it].toInt() and 0xff }).joinToString(":") { "%02x".format(it) }
        }
    }
}

/**
 * Puts a zone's AirPlay stream on its screens when a phone starts mirroring, and takes it
 * off when the mirroring has stopped for [graceMs].
 */
class AirPlayShows(private val fleet: Fleet, private val isLive: suspend (AirPlay.Spec) -> Boolean, private val graceMs: Long = 4_000) {
    private val log = LoggerFactory.getLogger("evs-airplay")
    private class State { var shown = false; var notLiveSince = 0L }
    private val states = HashMap<String, State>()

    suspend fun check(active: List<AirPlay.Spec>, now: Long = System.currentTimeMillis()) {
        states.keys.retainAll(active.map { it.zoneId }.toSet())
        for (spec in active) {
            val st = states.getOrPut(spec.zoneId) { State() }
            val source = sourceFor(spec)
            if (isLive(spec)) {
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

    companion object {
        /** What the screens are sent: the picture's relay path, and the sound's. */
        fun sourceFor(spec: AirPlay.Spec) =
            com.dakotaridge.evs.protocol.MediaSource.LiveStream(spec.path, title = "AirPlay", soundPath = spec.soundPath)
    }
}
