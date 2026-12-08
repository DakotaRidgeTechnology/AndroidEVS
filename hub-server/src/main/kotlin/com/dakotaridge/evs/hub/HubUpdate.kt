package com.dakotaridge.evs.hub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Updating the hub itself from the admin page. The hub runs as an ordinary user, so it
 * can't update itself: it asks, by creating [dataDir]/hub-update-requested, and
 * evs-hub-update.path (systemd, as root) runs hub-update.sh, which pulls the hub's
 * checkout and runs install-hub.sh. That restarts the hub; the page waits and reconnects.
 *
 * install-hub.sh writes COMMIT and BRANCH beside the hub, so the hub can ask GitHub what's
 * new on its branch.
 */
class HubUpdate(
    private val home: File,
    private val dataDir: File,
    private val token: () -> String?,
    private val repo: String = "DakotaRidgeTechnology/AndroidEVS",
    private val api: String = "https://api.github.com",
    /** Where hub-update.sh (root) reports: /var/log/evs on a hub. */
    private val statusDir: File = dataDir,
) {
    @Serializable
    data class Status(
        /** Whether this hub has the updater (installed by install-hub.sh). */
        val available: Boolean,
        val commit: String?,
        val branch: String?,
        /** Commits on GitHub that this hub doesn't have, when last checked. */
        val behind: Int? = null,
        /** Their first lines, newest first (at most 20). */
        val changes: List<String> = emptyList(),
        val running: Boolean = false,
        /** "ok" or "failed", of the last update, and when (ms). */
        val last: String? = null,
        val lastAt: Long? = null,
        val log: String? = null,
        val error: String? = null,
    )

    private val flag get() = File(dataDir, "hub-update-requested")
    // From root's folder; an updater from before it (the update that brings this) wrote here.
    private fun reported(name: String) = File(statusDir, name).takeIf { it.exists() } ?: File(dataDir, name)
    private val statusFile get() = reported("hub-update.status")
    private val logFile get() = reported("hub-update.log")
    private fun read(name: String) = File(home, name).takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null }

    val available: Boolean get() = File(home, "hub-update.sh").exists() && read("COMMIT") != null && read("BRANCH") != null

    fun status(): Status {
        val st = statusFile.takeIf { it.exists() }?.readText()?.trim()?.split(" ")
        // A "running" left by an update that was killed doesn't count after an hour.
        val runningSince = st?.takeIf { it.firstOrNull() == "running" }?.getOrNull(1)?.toLongOrNull()?.times(1000)
        val running = (flag.exists() && System.currentTimeMillis() - flag.lastModified() < 10 * 60_000) ||
            (runningSince != null && System.currentTimeMillis() - runningSince < 60 * 60_000)
        var last = st?.firstOrNull()?.takeIf { it != "running" }
        val lastAt = st?.getOrNull(1)?.toLongOrNull()?.times(1000)
        // A failed update from before this hub was installed (e.g. then fixed by running
        // install-hub.sh by hand) is history: don't show it.
        val installedAt = File(home, "COMMIT").takeIf { it.exists() }?.lastModified()
        if (last == "failed" && lastAt != null && installedAt != null && lastAt < installedAt) last = null
        return Status(
            available = available, commit = read("COMMIT"), branch = read("BRANCH"),
            running = running,
            last = last,
            lastAt = lastAt.takeIf { last != null },
            log = logFile.takeIf { it.exists() && (running || last != null) }?.readLines()?.takeLast(40)?.joinToString("\n"),
        )
    }

    /** What's new on GitHub for this hub's branch. */
    suspend fun check(): Status {
        val base = status()
        val commit = base.commit ?: return base.copy(error = "This hub doesn't know its version: run install-hub.sh once by hand")
        val branch = base.branch ?: return base.copy(error = "This hub doesn't know its branch")
        return runCatching {
            val r = get("$api/repos/$repo/compare/$commit...${URLEncoder.encode(branch, "UTF-8")}")
            when (r.statusCode()) {
                200 -> {}
                403, 429 -> error("GitHub's hourly limit for checks is used up, so the list of changes can't be shown for now")
                404 -> error("GitHub doesn't have this hub's branch ($branch) or version")
                else -> error("GitHub answered ${r.statusCode()}")
            }
            val o = Json.parseToJsonElement(r.body()).jsonObject
            val ahead = o["ahead_by"]?.jsonPrimitive?.int ?: 0
            val changes = o["commits"]?.jsonArray.orEmpty().map {
                it.jsonObject["commit"]!!.jsonObject["message"]!!.jsonPrimitive.content.lineSequence().first()
            }.reversed().take(20)
            base.copy(behind = ahead, changes = changes)
        }.getOrElse { base.copy(error = it.message ?: "Couldn't reach GitHub") }
    }

    /** Ask for the update. False if one is already going or the updater isn't installed. */
    fun request(): String? {
        if (!available) return "This hub doesn't have the updater yet: run install-hub.sh once by hand"
        if (status().running) return "An update is already running"
        dataDir.mkdirs()
        flag.writeText("${System.currentTimeMillis()}\n")
        return null
    }

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    private suspend fun get(url: String): HttpResponse<String> = withContext(Dispatchers.IO) {
        val b = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(30))
            .header("Accept", "application/vnd.github+json").header("User-Agent", "evs-hub")
        token()?.let { b.header("Authorization", "Bearer $it") }
        http.send(b.GET().build(), HttpResponse.BodyHandlers.ofString())
    }
}
