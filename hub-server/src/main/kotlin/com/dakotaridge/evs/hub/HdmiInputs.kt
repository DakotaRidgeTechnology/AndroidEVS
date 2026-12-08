package com.dakotaridge.evs.hub

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.File

/**
 * HDMI inputs: USB capture cards plugged into the hub (anything that shows up as a UVC
 * "camera", e.g. Elgato Cam Link, Magewell, the cheap USB 3.0 dongles). The HDMI can come
 * from a cable, an extender or a pair of network AV bridges: the hub only sees the card.
 *
 * Each card is an input, "hdmi-1", "hdmi-2"... numbered by the USB port it's in, with a
 * name that can be changed on the admin page. While any screen shows an input, the hub runs
 * a GStreamer pipeline for it: the card's video (and its sound, from the card's own audio
 * device) is encoded for WebRTC and sent to the relay at rtsp://127.0.0.1:8554/hdmi-N, the
 * same way as AirPlay, so every screen plays the one stream, in step. When no screen has
 * shown it for [idleStopMs], the pipeline stops (the card and the CPU rest).
 */
class HdmiInputs(
    private val sysfs: File = File("/sys"),
    private val namesFile: File? = null,
    /** Which inputs guests may put on their screens (guest page); none until allowed. */
    private val guestsFile: File? = namesFile?.let { File(it.parentFile, "hdmi-guests.json") },
    private val gst: String = "gst-launch-1.0",
    private val rtsp: String = "rtsp://127.0.0.1:8554",
    /** Encoder settings; x264 by default (any CPU). */
    private val width: Int = 1920,
    private val height: Int = 1080,
    private val fps: Int = 30,
    private val encoder: LiveEncoder = LiveEncoder(),
    /** Where each running input leaves a small grey copy of its picture, twice a second. */
    private val thumbDir: File? = namesFile?.let { File(it.parentFile, "hdmi") },
    private val idleStopMs: Long = 10_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val log = LoggerFactory.getLogger("evs-hdmi")

    /** A capture card: its video node and, if it has one, its sound card (ALSA id). */
    data class Card(val id: String, val usbPort: String, val device: String, val product: String, val alsa: String?)

    @Serializable
    data class View(
        val id: String, val name: String, val device: String, val product: String, val sound: Boolean,
        val running: Boolean, val live: Boolean, val showingOn: List<String>, val guests: Boolean = false,
    )

    /** Is GStreamer installed? */
    val available: Boolean by lazy {
        if ('/' in gst) File(gst).canExecute()
        else System.getenv("PATH").orEmpty().split(':').any { File(it, gst).canExecute() }
    }

    // ---- finding the cards ----

    /**
     * The capture cards plugged in now, from sysfs: video4linux nodes that are a USB
     * device's first video node, numbered by USB port (so a card keeps its number as
     * long as it stays in the same port).
     */
    fun cards(): List<Card> {
        val v4l = File(sysfs, "class/video4linux").listFiles().orEmpty()
        val found = v4l.mapNotNull { node ->
            if (readOr(File(node, "index"), "0") != "0") return@mapNotNull null    // metadata node, not the picture
            val iface = runCatching { File(node, "device").canonicalFile }.getOrNull() ?: return@mapNotNull null
            if ("/usb" !in iface.path) return@mapNotNull null                      // not a USB card (e.g. a built-in codec)
            val usb = iface.parentFile ?: return@mapNotNull null
            Triple(usb, node.name, readOr(File(node, "name"), node.name))
        }.groupBy { it.first.path }.map { (_, nodes) -> nodes.minBy { it.second.removePrefix("video").toIntOrNull() ?: 0 } }
            .sortedBy { it.first.name }
        val sound = soundCards()
        return found.mapIndexed { i, (usb, node, product) ->
            Card("hdmi-${i + 1}", usb.name, "/dev/$node", product.trim(), sound[usb.canonicalPath])
        }
    }

    /** ALSA card ids by the USB device they belong to. */
    private fun soundCards(): Map<String, String> =
        File(sysfs, "class/sound").listFiles().orEmpty().filter { it.name.matches(Regex("card\\d+")) }.mapNotNull { c ->
            val usb = runCatching { File(c, "device").canonicalFile.parentFile?.canonicalPath }.getOrNull() ?: return@mapNotNull null
            val id = readOr(File(c, "id"), "").ifEmpty { return@mapNotNull null }
            usb to id
        }.toMap()

    private fun readOr(f: File, default: String) = runCatching { f.readText().trim() }.getOrDefault(default)

    // ---- names ----

    private val names: MutableMap<String, String> = namesFile?.takeIf { it.exists() }?.let {
        runCatching { Json.decodeFromString(NAMES, it.readText()).toMutableMap() }.getOrNull()
    } ?: mutableMapOf()

    @Synchronized
    fun name(id: String): String = names[id] ?: "HDMI " + id.removePrefix("hdmi-")

    @Synchronized
    fun rename(id: String, name: String) {
        val n = name.trim().take(40)
        if (n.isEmpty() || n == "HDMI " + id.removePrefix("hdmi-")) names -= id else names[id] = n
        namesFile?.let { f -> f.parentFile.mkdirs(); f.writeText(Json.encodeToString(NAMES, names)) }
    }

    // ---- guests ----

    private val guestIds: MutableSet<String> = guestsFile?.takeIf { it.exists() }?.let {
        runCatching { Json.decodeFromString(IDS, it.readText()).toMutableSet() }.getOrNull()
    } ?: mutableSetOf()

    @Synchronized
    fun guestsAllowed(id: String): Boolean = id in guestIds

    @Synchronized
    fun setGuests(id: String, on: Boolean) {
        if (on) guestIds += id else guestIds -= id
        guestsFile?.let { f -> f.parentFile.mkdirs(); f.writeText(Json.encodeToString(IDS, guestIds.sorted())) }
    }

    // ---- running ----

    fun command(card: Card, sound: Boolean): List<String> {
        // The card's own formats, best first: uncompressed 1080p at full rate (USB 3 cards),
        // then 1080p MJPEG (USB 2 cards can only send 1080p30 compressed, which blurs text),
        // then whatever it has. decodebin handles either; the rest makes 1080p30.
        val raw = "video/x-raw,width=$width,height=$height"
        val camCaps = "$raw,framerate=$fps/1;$raw,framerate=60/1;image/jpeg,width=$width,height=$height;$raw;image/jpeg;video/x-raw"
        val video = "v4l2src device=${card.device} do-timestamp=true ! $camCaps ! decodebin ! videoconvert ! videoscale ! videorate " +
            "! video/x-raw,format=I420,width=$width,height=$height,framerate=$fps/1,pixel-aspect-ratio=1/1 " +
            (if (thumbDir != null) "! tee name=pic " else "") +
            "! queue ! ${encoder.copy(fps = fps).x264()} ! queue ! relay." +
            // The picture check: 160x90 grey, twice a second, overwriting one file (see signal()).
            (if (thumbDir != null) " pic. ! queue leaky=downstream max-size-buffers=2 ! videorate drop-only=true " +
                "! video/x-raw,framerate=2/1 ! videoscale ! video/x-raw,width=$THUMB_W,height=$THUMB_H ! videoconvert " +
                "! video/x-raw,format=GRAY8 ! multifilesink location=${thumbFile(card.id)} async=false sync=false" +
                // The screens' picture for the tablet and admin page, every 2 s: taken here, so the
                // boxes don't copy their own screen mid-video (that made the live picture hitch).
                " pic. ! queue leaky=downstream max-size-buffers=2 ! videorate drop-only=true ! video/x-raw,framerate=1/2 " +
                "! videoscale ! video/x-raw,width=$PIC_W,height=$PIC_H ! jpegenc quality=70 " +
                "! multifilesink location=${pictureFile(card.id)} async=false sync=false" else "")
        // provide-clock=false: the pipeline runs on the system clock. With the card's sound as
        // the clock (GStreamer's default), it advanced in jumps, every video frame between two
        // jumps got the same time, and videorate kept one of them: about 1 fps reached the TVs.
        val audio = if (sound && card.alsa != null)
            " alsasrc device=plughw:CARD=${card.alsa},DEV=0 provide-clock=false do-timestamp=true ! queue ! audioconvert ! audioresample " +
                "! audio/x-raw,rate=48000,channels=2 ! opusenc bitrate=128000 ! queue ! relay."
        else ""
        val sink = "rtspclientsink name=relay location=$rtsp/${card.id} protocols=tcp latency=0 "
        return listOf(gst, "-e") + (sink + video + audio).split(' ').filter { it.isNotEmpty() }
    }

    private fun thumbFile(id: String) = File(thumbDir, "$id.gray")
    private fun pictureFile(id: String) = File(thumbDir, "$id.jpg")

    /** Input [id]'s latest picture (JPEG, at most 5 s old), or null. */
    fun picture(id: String): ByteArray? {
        val f = thumbDir?.let { pictureFile(id) } ?: return null
        if (!f.exists() || clock() - f.lastModified() > 5_000) return null
        // multifilesink rewrites the file in place: only a whole JPEG (ends with FF D9) counts.
        return runCatching { f.readBytes() }.getOrNull()
            ?.takeIf { it.size > 4 && it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() && it[it.size - 2] == 0xFF.toByte() && it[it.size - 1] == 0xD9.toByte() }
    }

    /**
     * Has input [id] a picture? False when its last frame (at most 3 s old) is flat (the
     * black a capture card sends with no cable in), true when it has any detail, null when
     * not known (not running, no fresh frame).
     */
    fun signal(id: String): Boolean? {
        val f = thumbDir?.let { thumbFile(id) } ?: return null
        if (!f.exists() || clock() - f.lastModified() > 3_000) return null
        val px = runCatching { f.readBytes() }.getOrNull()?.takeIf { it.size == THUMB_W * THUMB_H } ?: return null
        return !isFlat(px)
    }

    private class Running(val card: Card, val sound: Boolean, val process: Process, val startedAt: Long)
    private val running = HashMap<String, Running>()
    private val lastWanted = HashMap<String, Long>()
    private val retryAt = HashMap<String, Long>()
    private val failures = HashMap<String, Int>()
    /** Inputs whose sound failed: run them without it (until the hub restarts). */
    private val noSound = HashSet<String>()

    /**
     * Run a pipeline for each input in [shown] (the inputs some screen shows), stop the
     * ones nobody has shown for a while, restart any that died (with a growing wait).
     */
    @Synchronized
    fun apply(shown: Set<String>, cards: List<Card> = cards()) {
        if (!available) return
        val now = clock()
        shown.forEach { lastWanted[it] = now }
        val byId = cards.associateBy { it.id }
        thumbDir?.mkdirs()
        running.entries.removeIf { (id, r) ->
            val died = !r.process.isAlive
            val idle = now - (lastWanted[id] ?: 0) > idleStopMs
            val moved = byId[id] != r.card
            if (died || idle || moved) {
                r.process.destroy(); runCatching { r.process.waitFor() }
                if (died) {
                    val quick = now - r.startedAt < 15_000
                    if (quick && r.sound) { noSound += id; log.warn("{}: stopped at once with sound; trying without", id) }
                    val n = if (quick) (failures[id] ?: 0) + 1 else 0
                    failures[id] = n
                    val wait = if (quick && r.sound) 0L else minOf(60_000L, 2_000L shl minOf(n, 5))
                    retryAt[id] = now + wait
                    log.warn("{} ({}) stopped (exit {}); next try in {} s", id, r.card.product, r.process.exitValue(), wait / 1000)
                } else log.info("{} ({}) {}", id, r.card.product, if (moved) "unplugged or moved" else "not shown any more: stopped")
                true
            } else false
        }
        for (id in shown) {
            if (id in running) continue
            val card = byId[id] ?: continue
            if ((retryAt[id] ?: 0) > now) continue
            val sound = card.alsa != null && id !in noSound
            val p = runCatching { ProcessBuilder(command(card, sound)).redirectErrorStream(true).start() }
                .onFailure { log.warn("Could not start {}: {}", id, it.message) }.getOrNull() ?: continue
            running[id] = Running(card, sound, p, now)
            Thread({ p.inputStream.bufferedReader().forEachLine { log.info("[{}] {}", id, it) } }, "hdmi-$id")
                .apply { isDaemon = true }.start()
            log.info("{} ({}, {}): on, {}", id, card.product, card.device, if (sound) "with sound" else "no sound")
        }
    }

    @Synchronized
    fun isRunning(id: String) = running[id]?.process?.isAlive == true

    @Synchronized
    fun stopAll() { running.values.forEach { it.process.destroy() }; running.clear() }

    companion object {
        private val NAMES = MapSerializer(String.serializer(), String.serializer())
        private val IDS = kotlinx.serialization.builtins.ListSerializer(String.serializer())
        fun isInput(path: String) = path.matches(Regex("hdmi-\\d+"))
        const val THUMB_W = 160
        const val THUMB_H = 90
        const val PIC_W = 480
        const val PIC_H = 270

        /** No detail at all: every pixel within a few levels of the others (noise allowed). */
        fun isFlat(px: ByteArray): Boolean {
            var lo = 255; var hi = 0
            for (b in px) { val v = b.toInt() and 0xff; if (v < lo) lo = v; if (v > hi) hi = v }
            return hi - lo <= 6
        }
    }
}
