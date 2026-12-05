package com.dakotaridge.evs.hub

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import io.ktor.http.HttpMethod

/**
 * The HTTPS port is the only part of the hub that guests can reach (see docs/NETWORK.md).
 * On it, only the guest page and the company logo are served: no control API, no
 * WebSocket, no media library. Everything else answers 404.
 */
fun Application.guestPortGuard(guestPort: Int) {
    intercept(ApplicationCallPipeline.Plugins) {
        if (call.request.local.localPort != guestPort) return@intercept
        val p = call.request.path()
        val allowed = call.request.httpMethod in setOf(HttpMethod.Get, HttpMethod.Head) &&
            (p == "/" || p == "/health" || p.startsWith("/standby/"))
        if (!allowed) {
            call.respondText("Not found", status = HttpStatusCode.NotFound)
            finish()
        }
    }
}

/** Placeholder until the share portal (phase 6) is built: proves the name and certificate work. */
internal fun guestPageHtml(publicHost: String?, logoPath: String?): String = """
<!doctype html>
<html lang="en"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Share to the screens</title>
<style>
  body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
       background:#0b1120;color:#e2e8f0;font:18px/1.5 system-ui,sans-serif;text-align:center}
  main{max-width:32rem;padding:2rem}
  img{max-width:16rem;max-height:8rem;margin-bottom:1.5rem}
  h1{font-size:1.8rem;margin:.2rem 0}
  p{color:#94a3b8}
</style></head>
<body><main>
${logoPath?.let { "<img src=\"$it\" alt=\"\">" } ?: ""}
<h1>Share to the screens</h1>
<p>Guest sharing is being set up. Soon you'll be able to show your screen, a video or a link
on the displays from this page.</p>
${publicHost?.let { "<p><small>${it.escapeHtml()}</small></p>" } ?: ""}
</main></body></html>
""".trimIndent()

private fun String.escapeHtml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
