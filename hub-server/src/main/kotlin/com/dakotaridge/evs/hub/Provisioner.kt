package com.dakotaridge.evs.hub

import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Runs tools/provision-tv.sh from the admin page, one box after another: to update the
 * player on every box, or to re-apply the kiosk, settings and de-bloat to one.
 * Uses the hub's copy of the player (Apps) and the adb key install-hub.sh gave the hub,
 * so the boxes that trust that key need no confirming on screen.
 */
class Provisioner(
    private val script: File,
    private val reportDir: File,
    private val adbHome: File? = null,
) {
    private val log = LoggerFactory.getLogger("evs-provision")

    data class Box(val address: String, val name: String, val zone: String?)

    @Serializable
    data class Result(val name: String, val ok: Boolean)

    @Serializable
    data class Job(
        val running: Boolean,
        val current: String? = null,
        val waiting: List<String> = emptyList(),
        val results: List<Result> = emptyList(),
        val output: List<String> = emptyList(),
        val startedAt: Long = 0,
    )

    @Volatile private var job = Job(running = false)
    private val lines = ArrayList<String>()

    val available: Boolean get() = script.canRead()

    @Synchronized
    fun job(): Job = job.copy(output = synchronized(lines) { lines.takeLast(400) })

    /** Start provisioning [boxes] in turn. False if a run is already going. */
    @Synchronized
    fun start(boxes: List<Box>, apk: File): Boolean {
        if (job.running || boxes.isEmpty()) return false
        synchronized(lines) { lines.clear() }
        job = Job(running = true, waiting = boxes.map { it.name }, startedAt = System.currentTimeMillis())
        Thread({ runAll(boxes, apk) }, "provision").apply { isDaemon = true }.start()
        return true
    }

    private fun runAll(boxes: List<Box>, apk: File) {
        val results = ArrayList<Result>()
        for (box in boxes) {
            synchronized(this) { job = job.copy(current = box.name, waiting = boxes.drop(results.size + 1).map { it.name }, results = results.toList()) }
            add("")
            add("######## ${box.name} (${box.address})")
            val ok = runCatching { runOne(box, apk) }.getOrElse { add("failed to start: ${it.message}"); false }
            results += Result(box.name, ok)
            log.info("Provisioned {} ({}): {}", box.name, box.address, if (ok) "ok" else "failed")
        }
        synchronized(this) { job = job.copy(running = false, current = null, waiting = emptyList(), results = results) }
    }

    private fun runOne(box: Box, apk: File): Boolean {
        val cmd = mutableListOf("bash", script.path, box.address, "--name", box.name, "--apk", apk.path)
        box.zone?.let { cmd += listOf("--zone", it) }
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment()["EVS_REPORT_DIR"] = reportDir.path
        adbHome?.let { pb.environment()["HOME"] = it.path }
        reportDir.mkdirs()
        val p = pb.start()
        p.inputStream.bufferedReader().forEachLine { add(it) }
        return p.waitFor() == 0
    }

    private fun add(line: String) = synchronized(lines) {
        lines += line
        if (lines.size > 4000) lines.subList(0, lines.size - 4000).clear()
    }
}
