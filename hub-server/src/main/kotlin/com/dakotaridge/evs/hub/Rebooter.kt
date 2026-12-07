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
        val target = if (':' in address) address else "$address:5555"
        val connect = run(listOf(adb, "connect", target), 15)
        if (connect.first != 0 || connect.second.contains("failed", ignoreCase = true) || connect.second.contains("unable", ignoreCase = true)) {
            return "Couldn't reach it over adb (${connect.second.trim().lineSequence().lastOrNull()?.take(120) ?: "no answer"}). " +
                "Re-run provision-tv.sh on it, or unplug it."
        }
        val r = run(listOf(adb, "-s", target, "reboot"), 20)
        if (r.first != 0) return "adb couldn't restart it: " + r.second.trim().take(160).ifEmpty { "exit ${r.first}" }
        log.info("Rebooted {} over adb", target)
        return null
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
}
