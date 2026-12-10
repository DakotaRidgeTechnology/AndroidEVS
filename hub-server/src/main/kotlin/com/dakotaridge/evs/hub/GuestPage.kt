package com.dakotaridge.evs.hub

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.plugins.origin
import io.ktor.server.response.respondText
import io.ktor.http.HttpMethod

/**
 * The HTTPS port is the only part of the hub that guests can reach (see docs/NETWORK.md).
 * On it, only the guest page, its API (/guest/api, which checks the screen code) and the
 * company logo are served: no control API, no WebSocket, no media library. Everything
 * else answers 404.
 */
fun Application.guestPortGuard(guestPort: Int) {
    intercept(ApplicationCallPipeline.Plugins) {
        if (call.request.local.localPort != guestPort) return@intercept
        val p = call.request.path()
        val allowed = p.startsWith("/guest/api/") ||
            call.request.httpMethod in setOf(HttpMethod.Get, HttpMethod.Head) &&
            (p == "/" || p == "/health" || p.startsWith("/standby/"))
        if (!allowed) {
            call.respondText("Not found", status = HttpStatusCode.NotFound)
            finish()
        }
    }
}

/**
 * Browsers say which page a request comes from (Origin). The hub's own pages (admin, guest)
 * are same-origin; the TV and tablet apps send no Origin. Anything else is a web page
 * somewhere trying to drive the hub: a guest's link playing on a TV, or a site open in an
 * office browser. Refused for the control WebSocket and every API call that changes something.
 */
fun Application.sameOriginGuard() {
    intercept(ApplicationCallPipeline.Plugins) {
        val p = call.request.path()
        val changes = p == "/ws" || (call.request.httpMethod != HttpMethod.Get && call.request.httpMethod != HttpMethod.Head &&
            (p.startsWith("/api/") || p.startsWith("/admin/api/") || p.startsWith("/guest/api/")))
        if (!changes) return@intercept
        val origin = call.request.headers[io.ktor.http.HttpHeaders.Origin] ?: return@intercept
        // HTTP/1.1 says where it's going in Host; HTTP/2 (browsers on the HTTPS guest page) in
        // :authority, which Ktor keeps as the request's server host and port.
        val here = call.request.headers[io.ktor.http.HttpHeaders.Host]
            ?: call.request.headers[":authority"]
            ?: call.request.origin.let { "${it.serverHost}:${it.serverPort}" }
        if (!sameOrigin(origin, here)) {
            call.respondText("""{"ok":false,"message":"Not allowed from another site: open the address shown on the screens"}""",
                ContentType.Application.Json, HttpStatusCode.Forbidden)
            finish()
        }
    }
}

/** Is [origin] (scheme://host[:port], or "null") the site at [host] (the Host header)? */
internal fun sameOrigin(origin: String, host: String?): Boolean {
    if (host.isNullOrBlank()) return false
    val authority = runCatching { java.net.URI(origin) }.getOrNull()?.takeIf { it.scheme == "http" || it.scheme == "https" }?.rawAuthority
        ?: return false
    fun norm(a: String, scheme: String?) = a.lowercase().removeSuffix(if (scheme == "https") ":443" else ":80")
    val scheme = runCatching { java.net.URI(origin).scheme }.getOrNull()
    return norm(authority, scheme) == norm(host, scheme)
}

private val guestTemplate: String by lazy {
    object {}.javaClass.getResource("/guest/index.html")!!.readText()
}

/** The guest page: enter the screen code, pick screens, share a file or a link. */
internal fun guestPageHtml(publicHost: String?, logoPath: String?, theme: com.dakotaridge.evs.protocol.Message.Theme = com.dakotaridge.evs.protocol.Message.Theme()): String = guestTemplate
    // The page is written in the default colours; the admin page's choice replaces them.
    .replace("#2563eb", theme.accent).replace("#0b1120", theme.background)
    .replace("{{LOGO}}", logoPath?.let { "<img src=\"${it.escapeHtml()}\" alt=\"\">" } ?: "")
    .replace("{{HOST}}", publicHost?.escapeHtml() ?: "")

private fun String.escapeHtml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
