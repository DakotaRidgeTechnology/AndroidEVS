package com.dakotaridge.evs.hub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * The TV player and tablet app as the hub keeps them, in [dir], for installing on boxes
 * (provisioning) and for the tablet to download (/apps/controller-tablet.apk).
 * Updates come from the "apps-latest" GitHub release that Actions publishes. The repository
 * is public, so no token is needed; one (read-only) can be set on the admin page in case it
 * goes private again, or to lift GitHub's limit of 60 checks an hour. An APK can also be
 * uploaded by hand.
 */
class Apps(
    val dir: File,
    private val tokenFile: File?,
    private val repo: String = "DakotaRidgeTechnology/AndroidEVS",
    private val api: String = "https://api.github.com",
) {
    @Serializable
    data class Status(
        /** Build the hub has (commit, or "uploaded ..."), null if none. */
        val installed: String?,
        val installedAt: Long?,
        /** Build on GitHub, when last checked. */
        val latest: String? = null,
        val latestDate: String? = null,
        val updateAvailable: Boolean = false,
        val hasToken: Boolean,
        val error: String? = null,
    )

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(10)).build()
    private val json = Json { ignoreUnknownKeys = true }

    val player: File get() = File(dir, "tv-player.apk")
    val tablet: File get() = File(dir, "controller-tablet.apk")
    private val buildFile get() = File(dir, "BUILD.txt")
    private val versionCodeFile get() = File(dir, "VERSION_CODE.txt")

    /** What the tablet app asks, to offer its own update (null: not known, e.g. uploaded by hand). */
    @Serializable data class TabletBuild(val available: Boolean, val versionCode: Int?, val build: String?)

    fun tabletBuild() = TabletBuild(
        available = tablet.exists(),
        versionCode = versionCodeFile.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull(),
        build = buildFile.takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null },
    )

    var token: String?
        get() = tokenFile?.takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null }
        set(value) {
            val f = tokenFile ?: return
            if (value.isNullOrBlank()) { f.delete(); return }
            f.parentFile.mkdirs(); f.writeText(value.trim()); f.setReadable(false, false); f.setReadable(true, true)
        }

    fun status(): Status = Status(
        installed = buildFile.takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null },
        installedAt = player.takeIf { it.exists() }?.lastModified(),
        hasToken = token != null,
    )

    private class Asset(val name: String, val url: String)
    private class Release(val assets: List<Asset>, val date: String?)

    /** Ask GitHub what the latest build is. */
    suspend fun check(): Status {
        val base = status()
        val t = token
        return runCatching {
            val rel = release(t)
            val latest = rel.assets.firstOrNull { it.name == "BUILD.txt" }?.let { String(download(it, t)).trim() }
            base.copy(latest = latest, latestDate = rel.date, updateAvailable = latest != null && latest != base.installed)
        }.getOrElse { base.copy(error = it.message ?: "Couldn't reach GitHub") }
    }

    /** Download the latest player and tablet app. */
    suspend fun update(): Status {
        val t = token
        return runCatching {
            val rel = release(t)
            dir.mkdirs()
            for (name in listOf("tv-player.apk", "controller-tablet.apk", "BUILD.txt", "VERSION_CODE.txt")) {
                val a = rel.assets.firstOrNull { it.name == name } ?: if (name.endsWith(".txt")) continue
                    // While GitHub's build replaces the files (and for up to a minute after, in
                    // GitHub's cached answer) the release can be missing one.
                    else error("GitHub is publishing a new build right now: try again in a minute or two")
                val tmp = File(dir, "$name.part")
                tmp.writeBytes(download(a, t))
                check(tmp.renameTo(File(dir, name))) { "couldn't save $name" }
            }
            status()
        }.getOrElse { status().copy(error = it.message ?: "Download failed") }
    }

    /** An APK uploaded by hand on the admin page. */
    fun upload(which: String, body: InputStream) {
        val target = when (which) { "player" -> player; "tablet" -> tablet; else -> error("player or tablet") }
        dir.mkdirs()
        val tmp = File(dir, "${target.name}.part")
        tmp.outputStream().use { body.copyTo(it) }
        // An APK is a zip file.
        check(tmp.length() > 4 && tmp.inputStream().use { it.readNBytes(2) }.contentEquals(byteArrayOf(0x50, 0x4b))) {
            tmp.delete(); "That's not an APK file"
        }
        check(tmp.renameTo(target)) { "couldn't save it" }
        if (which == "player") buildFile.writeText("uploaded ${java.time.LocalDate.now()}\n")
        versionCodeFile.delete() // unknown now: the tablet won't offer an update it can't compare
    }

    private suspend fun release(token: String?): Release {
        val r = get("$api/repos/$repo/releases/tags/apps-latest", token, "application/vnd.github+json")
        when (r.statusCode()) {
            200 -> {}
            401 -> error("GitHub didn't accept the token (remove it on this page if the repository is public)")
            403, 429 -> error("GitHub's limit for checks without a token: try again in an hour, or add a token")
            404 -> error(if (token == null) "No apps-latest release found (if the repository is private, add a token)" else "No apps-latest release, or the token can't see $repo")
            else -> error("GitHub answered ${r.statusCode()}")
        }
        val o = json.parseToJsonElement(String(r.body())).jsonObject
        val assets = o["assets"]!!.jsonArray.map { a ->
            Asset(a.jsonObject["name"]!!.jsonPrimitive.content, a.jsonObject["url"]!!.jsonPrimitive.content)
        }
        return Release(assets, o["published_at"]?.jsonPrimitive?.content)
    }

    /** An asset's bytes: GitHub redirects to a storage URL that must not get the token. */
    private suspend fun download(a: Asset, token: String?): ByteArray {
        var r = get(a.url, token, "application/octet-stream")
        var hops = 0
        while (r.statusCode() in 300..399 && hops++ < 5) {
            val next = r.headers().firstValue("Location").orElseThrow()
            r = get(URI(a.url).resolve(next).toString(), null, "application/octet-stream")
        }
        check(r.statusCode() == 200) { "Download of ${a.name} failed (${r.statusCode()})" }
        return r.body()
    }

    private suspend fun get(url: String, token: String?, accept: String): HttpResponse<ByteArray> = withContext(Dispatchers.IO) {
        val b = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofMinutes(5)).header("Accept", accept)
            .header("User-Agent", "evs-hub")
        token?.let { b.header("Authorization", "Bearer $it") }
        http.send(b.GET().build(), HttpResponse.BodyHandlers.ofByteArray())
    }
}
