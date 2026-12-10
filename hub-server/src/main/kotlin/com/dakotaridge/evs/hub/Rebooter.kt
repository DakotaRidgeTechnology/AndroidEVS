package com.dakotaridge.evs.hub

import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Restarts a box over adb, for boxes whose player can't restart them itself (limited kiosk,
 * or an older player). Uses the adb key install-hub.sh gave the hub, like [Provisioner].
 */
open class Rebooter(private val adbHome: File? = null, private val adb: String = System.getenv("ADB") ?: "adb") {
    private val log = LoggerFactory.getLogger("evs-reboot")

    /** Null when the box took the command; otherwise why not. Blocking: call off the main thread. */
    open fun reboot(address: String): String? {
        val target = connect(address).getOrElse { return it.message }
        val r = run(listOf(adb, "-s", target, "reboot"), 20)
        if (r.first != 0) return "adb couldn't restart it: " + r.second.trim().take(160).ifEmpty { "exit ${r.first}" }
        log.info("Rebooted {} over adb", target)
        return null
    }

    /**
     * Dolby Vision off: the box sends plain SDR, so the TV stays in a bright picture mode
     * instead of its dim Dolby Vision one (onn boxes otherwise output everything, even the
     * standby screen, as Dolby Vision). On: back to the box's own choice. Android reads
     * these at boot, so the box restarts. Null when done; otherwise why not.
     */
    open fun dolbyVision(address: String, on: Boolean): String? {
        val target = connect(address).getOrElse { return it.message }
        val cmds = if (on) DV_ON else DV_OFF
        val r = run(listOf(adb, "-s", target, "shell", cmds.joinToString(" && ")), 20)
        if (r.first != 0 || r.second.contains("exception", ignoreCase = true)) {
            return "adb couldn't change it: " + r.second.trim().take(160).ifEmpty { "exit ${r.first}" }
        }
        log.info("Dolby Vision {} on {} over adb; restarting it", if (on) "on" else "off", target)
        return reboot(address)
    }

    private fun connect(address: String): Result<String> {
        val target = if (':' in address) address else "$address:5555"
        val connect = run(listOf(adb, "connect", target), 15)
        if (connect.first != 0 || connect.second.contains("failed", ignoreCase = true) || connect.second.contains("unable", ignoreCase = true)) {
            return Result.failure(IllegalStateException(
                "Couldn't reach it over adb (${connect.second.trim().lineSequence().lastOrNull()?.take(120) ?: "no answer"}). " +
                    "Re-run provision-tv.sh on it, or unplug it."))
        }
        return Result.success(target)
    }

    private fun run(cmd: List<String>, seconds: Long): Pair<Int, String> = try {
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        adbHome?.let { pb.environment()["HOME"] = it.path }
        val p = pb.start()
        val out = StringBuilder()
        val reader = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } } }.apply { isDaemon = true; start() }
        if (!p.waitFor(seconds, TimeUnit.SECONDS)) { p.destroyForcibly(); -1 to "timed out" }
        else { reader.join(1000); p.exitValue() to out.toString() }
    } catch (e: Exception) {
        -1 to (e.message ?: "adb isn't installed on the hub")
    }

    companion object {
        /** HDR_CONVERSION_FORCE with no type = SDR out; Dolby Vision ruled out too. Same as provision-tv.sh. */
        val DV_OFF = listOf(
            "settings put global hdr_conversion_mode 3",
            "settings put global hdr_force_conversion_type -1",
            "settings put global user_disabled_hdr_formats 1",
            "settings put global are_user_disabled_hdr_formats_allowed 0",
        )
        /** HDR_CONVERSION_SYSTEM: the box decides again (Dolby Vision on these boxes). */
        val DV_ON = listOf(
            "settings put global hdr_conversion_mode 2",
            "settings put global hdr_force_conversion_type -1",
            "settings delete global user_disabled_hdr_formats",
            "settings delete global are_user_disabled_hdr_formats_allowed",
        )
    }
}
