package com.dakotaridge.evs.hub

import kotlinx.serialization.Serializable
import java.io.File

/**
 * Changes the guest page's name (EVS_PUBLIC_HOST) from the admin page. The hub can't edit
 * /etc/evs/hub.env or get a certificate itself (root): it asks, by writing the name to
 * [dataDir]/guest-name-requested, and evs-guest-name.path (systemd, as root) runs
 * hub-rename.sh, which tries the name against Let's Encrypt's test service, saves it, gets
 * the certificate and restarts the hub, logging to guest-name.log.
 */
class GuestName(
    private val home: File,
    private val dataDir: File,
    /** Where hub-rename.sh (root) reports: /var/log/evs on a hub. */
    private val statusDir: File = dataDir,
) {
    @Serializable
    data class Status(
        val available: Boolean,
        val running: Boolean,
        /** "ok" or "failed": how the last change went. */
        val last: String? = null,
        val lastAt: Long? = null,
        val log: String? = null,
    )

    private val flag get() = File(dataDir, "guest-name-requested")
    private val statusFile get() = File(statusDir, "guest-name.status")
    private val logFile get() = File(statusDir, "guest-name.log")

    val available: Boolean get() = File(home, "hub-rename.sh").exists()

    fun status(): Status {
        val st = statusFile.takeIf { it.exists() }?.readText()?.trim()?.split(" ")
        val runningSince = st?.takeIf { it.firstOrNull() == "running" }?.getOrNull(1)?.toLongOrNull()?.times(1000)
        val now = System.currentTimeMillis()
        val running = (flag.exists() && now - flag.lastModified() < 5 * 60_000) || (runningSince != null && now - runningSince < 20 * 60_000)
        val last = st?.firstOrNull()?.takeIf { it != "running" }
        return Status(
            available = available, running = running, last = last,
            lastAt = st?.getOrNull(1)?.toLongOrNull()?.times(1000)?.takeIf { last != null },
            log = logFile.takeIf { it.exists() && (running || last != null) }?.readLines()?.takeLast(60)?.joinToString("\n"),
        )
    }

    /** Ask for [name] (empty: guest page off). An error message, or null when asked. */
    fun request(name: String): String? {
        val n = normalize(name) ?: return "That isn't a host name: something like connect.example.com"
        if (!available) return "This hub can't do this yet: update the hub first (Check for updates, then Update the hub)"
        if (status().running) return "A change is already running"
        dataDir.mkdirs()
        flag.writeText(n + "\n")
        return null
    }

    companion object {
        private val HOST = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

        /** The name as hub-rename.sh takes it, "" for off, or null if it isn't a host name. */
        fun normalize(name: String): String? {
            val n = name.trim().lowercase().removePrefix("https://").removePrefix("http://").trimEnd('/').removeSuffix(".")
            return n.takeIf { it.isEmpty() || (it.length <= 253 && HOST.matches(it)) }
        }
    }
}
