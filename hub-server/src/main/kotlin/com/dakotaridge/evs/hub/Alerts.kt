package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.PowerSchedule
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Where alerts go (set on the admin page): email through the office's mail server, and/or
 * a web hook (Slack, Discord, ntfy). Kept in data/alerts.json, readable by the hub only:
 * it holds the mail password.
 */
@Serializable
data class AlertSettings(
    /** Comma-separated addresses. */
    val emailTo: String = "",
    val emailFrom: String = "",
    val smtpHost: String = "",
    val smtpPort: Int = 587,
    /** "starttls" (port 587), "ssl" (465) or "none". */
    val smtpSecurity: String = "starttls",
    val smtpUser: String = "",
    val smtpPassword: String = "",
    val webhookUrl: String = "",
    /** A screen is reported after this long offline. */
    val offlineMinutes: Int = 3,
    val screens: Boolean = true,
    val disk: Boolean = true,
    val certificate: Boolean = true,
) {
    val emailOn: Boolean get() = emailTo.isNotBlank() && smtpHost.isNotBlank()
    val webhookOn: Boolean get() = webhookUrl.startsWith("https://") || webhookUrl.startsWith("http://")
}

/**
 * Watches for trouble and says so once: a screen offline (and back), the hub's disk
 * filling up, the guest page's certificate about to expire. Pure: [check] is given
 * everything, so tests control time.
 */
class HealthWatch {
    private val reported = HashSet<String>()      // screens reported offline
    private var diskLow = false
    private var certWarnedOn: java.time.LocalDate? = null

    data class Screen(val status: TvStatus, val lastSeenMs: Long, val quiet: Boolean)

    /** What to say now (nothing new: empty). */
    fun check(
        settings: AlertSettings, nowMs: Long, now: LocalDateTime, screens: List<Screen>,
        freeBytes: Long?, certExpiresMs: Long?,
    ): List<String> {
        val out = ArrayList<String>()
        if (settings.screens) {
            val down = screens.filter { s ->
                !s.status.online && !s.quiet && nowMs - s.lastSeenMs >= settings.offlineMinutes.coerceAtLeast(1) * 60_000L
            }
            for (s in down) if (reported.add(s.status.tvId))
                out += "${s.status.name} is offline (since ${clock(s.lastSeenMs)}). Check its power and network."
            for (s in screens) if (s.status.online && reported.remove(s.status.tvId))
                out += "${s.status.name} is back online."
            // Screens forgotten on the admin page: nothing more to say about them.
            reported.retainAll(screens.map { it.status.tvId }.toSet())
        }
        if (settings.disk && freeBytes != null) {
            if (!diskLow && freeBytes < LOW_BYTES) {
                diskLow = true
                out += "The hub has ${freeBytes / GB} GB of space left. Delete videos you no longer need on the admin page (Videos)."
            } else if (diskLow && freeBytes > LOW_BYTES + GB) diskLow = false
        }
        if (settings.certificate && certExpiresMs != null) {
            val days = (certExpiresMs - nowMs) / 86_400_000L
            if (days < 14 && certWarnedOn != now.toLocalDate()) {
                certWarnedOn = now.toLocalDate()
                out += if (days < 0) "The guest page's certificate has expired: guests can't open the page. On the hub: sudo /opt/evs-hub/hub-cert.sh"
                else "The guest page's certificate expires in $days days and hasn't renewed. On the hub: sudo /opt/evs-hub/hub-cert.sh"
            }
        }
        return out
    }

    private fun clock(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm"))

    companion object {
        private const val GB = 1024L * 1024 * 1024
        const val LOW_BYTES = 5 * GB

        /**
         * Is [zone]'s display schedule in its off hours now? Screens there may be asleep
         * (and some boxes drop off the network asleep): no alert for them.
         */
        fun scheduledOff(schedules: List<PowerSchedule>, zone: String?, now: LocalDateTime): Boolean {
            val s = schedules.firstOrNull { it.enabled && ((it.target as? Target.InZone)?.zone == zone || it.target == Target.All) } ?: return false
            val on = PowerScheduler.parse(s.onAt) ?: return false
            val off = PowerScheduler.parse(s.offAt) ?: return false
            val t = now.toLocalTime()
            val inHours = now.dayOfWeek.value in s.days && !t.isBefore(on) && t.isBefore(off)
            return !inHours
        }
    }
}

/** Sends alerts by email and/or web hook, and keeps the last few for the admin page. */
class Alerts(
    private val file: File?,
    /** The guest page's certificate, watched for expiry. */
    private val certFile: File? = null,
    /** Where videos are kept, watched for space. */
    private val diskDir: File? = null,
) {
    private val log = LoggerFactory.getLogger("evs-alerts")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    @Volatile var settings: AlertSettings = file?.takeIf { it.exists() }?.let {
        runCatching { json.decodeFromString(AlertSettings.serializer(), it.readText()) }.getOrNull()
    } ?: AlertSettings()
        private set

    @Serializable data class Sent(val atMs: Long, val text: String, val result: String)
    private val recent = ArrayDeque<Sent>()
    @Synchronized fun recent(): List<Sent> = recent.toList().asReversed()

    private val watch = HealthWatch()

    /** Look for trouble (every half minute); anything new is sent as one alert. */
    fun tick(fleet: Fleet, now: LocalDateTime = LocalDateTime.now()) {
        val wall = System.currentTimeMillis()
        val schedules = fleet.schedules
        val screens = fleet.healthScreens(wall).map { (st, seen) ->
            // Asleep on purpose (turned off, or its zone's off hours): not news.
            HealthWatch.Screen(st, seen, quiet = !st.playback.displayOn || HealthWatch.scheduledOff(schedules, st.zone, now))
        }
        val lines = watch.check(settings, wall, now, screens, diskDir?.usableSpace?.takeIf { it > 0 }, certExpiry(certFile))
        if (lines.isNotEmpty()) send(lines)
    }

    /** Save new settings. An empty password keeps the one saved. */
    fun save(s: AlertSettings) {
        val keep = if (s.smtpPassword.isEmpty()) s.copy(smtpPassword = settings.smtpPassword) else s
        settings = keep.copy(offlineMinutes = keep.offlineMinutes.coerceIn(1, 120), smtpPort = keep.smtpPort.coerceIn(1, 65535))
        file?.let { f ->
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(json.encodeToString(AlertSettings.serializer(), settings))
            tmp.setReadable(false, false); tmp.setReadable(true, true)
            tmp.renameTo(f)
        }
    }

    /** Send [lines] as one alert (blocking; call off the main thread). Returns what happened. */
    fun send(lines: List<String>, test: Boolean = false): String {
        if (lines.isEmpty()) return "nothing to send"
        val s = settings
        val subject = "EVS: " + if (test) "test alert" else if (lines.size == 1) lines[0].substringBefore(". ").removeSuffix(".") else "${lines.size} things need a look"
        val body = lines.joinToString("\n") + "\n\n(EVS hub" + (if (test) ", test alert" else "") + ")"
        val results = buildList {
            if (s.emailOn) add("email: " + runCatching { email(s, subject, body); "sent" }.getOrElse { "failed (${it.message})" })
            if (s.webhookOn) add("web hook: " + runCatching { webhook(s.webhookUrl, subject, body); "sent" }.getOrElse { "failed (${it.message})" })
        }.ifEmpty { listOf("no email or web hook set") }.joinToString("; ")
        log.info("Alert: {} -> {}", lines, results)
        synchronized(this) {
            lines.forEach { recent.addLast(Sent(System.currentTimeMillis(), it, results)) }
            while (recent.size > 30) recent.removeFirst()
        }
        return results
    }

    private fun email(s: AlertSettings, subject: String, body: String) {
        val props = java.util.Properties().apply {
            put("mail.smtp.host", s.smtpHost); put("mail.smtp.port", s.smtpPort.toString())
            put("mail.smtp.connectiontimeout", "15000"); put("mail.smtp.timeout", "15000"); put("mail.smtp.writetimeout", "15000")
            put("mail.smtp.auth", (s.smtpUser.isNotBlank()).toString())
            when (s.smtpSecurity) {
                "ssl" -> { put("mail.smtp.ssl.enable", "true"); put("mail.smtp.ssl.checkserveridentity", "true") }
                "none" -> Unit
                else -> { put("mail.smtp.starttls.enable", "true"); put("mail.smtp.starttls.required", "true"); put("mail.smtp.ssl.checkserveridentity", "true") }
            }
        }
        val session = jakarta.mail.Session.getInstance(props)
        val msg = jakarta.mail.internet.MimeMessage(session).apply {
            setFrom(jakarta.mail.internet.InternetAddress(s.emailFrom.ifBlank { s.smtpUser.ifBlank { "evs-hub@localhost" } }))
            setRecipients(jakarta.mail.Message.RecipientType.TO, jakarta.mail.internet.InternetAddress.parse(s.emailTo))
            setSubject(subject, "UTF-8")
            setText(body, "UTF-8")
        }
        if (s.smtpUser.isNotBlank()) jakarta.mail.Transport.send(msg, s.smtpUser, s.smtpPassword) else jakarta.mail.Transport.send(msg)
    }

    private fun webhook(url: String, subject: String, body: String) {
        val uri = URI(url)
        // ntfy takes the message as plain text; Slack ("text") and Discord ("content") JSON.
        val req = if ((uri.host ?: "").contains("ntfy")) {
            HttpRequest.newBuilder(uri).header("Title", subject).header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body))
        } else {
            val text = "*$subject*\n$body"
            HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(buildJsonObject { put("text", text); put("content", text) }.toString()))
        }
        val res = http.send(req.timeout(Duration.ofSeconds(15)).build(), HttpResponse.BodyHandlers.discarding())
        check(res.statusCode() in 200..299) { "HTTP ${res.statusCode()}" }
    }

    companion object {
        /** When the certificate in [pem] stops being valid, or null. */
        fun certExpiry(pem: File?): Long? = runCatching {
            pem?.takeIf { it.exists() }?.inputStream()?.use {
                (CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate).notAfter.time
            }
        }.getOrNull()
    }
}
