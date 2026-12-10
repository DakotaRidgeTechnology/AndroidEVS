package com.dakotaridge.evs.hub

import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The guest page as browsers reach it: HTTPS, over HTTP/2 (no Host header, :authority instead). */
class Http2GuestTest {
    @Test
    fun guestsCanSignInOverHttp2() {
        val dir = Files.createTempDirectory("h2").toFile()
        val ks = File(dir, "ks.p12")
        ProcessBuilder("keytool", "-genkeypair", "-keystore", ks.path, "-storetype", "PKCS12", "-storepass", "evspass", "-keypass", "evspass",
            "-alias", Tls.ALIAS, "-keyalg", "EC", "-dname", "CN=localhost", "-validity", "2").inheritIO().start().waitFor()
        val store = KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, "evspass".toCharArray()) } }
        val guests = GuestAccess()
        val port = java.net.ServerSocket(0).use { it.localPort }
        val server = embeddedServer(Netty, configure = {
            sslConnector(store, Tls.ALIAS, { "evspass".toCharArray() }, { "evspass".toCharArray() }) { this.port = port; host = "127.0.0.1" }
        }) { hubModule(Fleet(), File(dir, "media"), guestPort = port, guests = guests) }.start(wait = false)
        try {
            val trustAll = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
                    override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
                    override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
                }), null)
            }
            val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).sslContext(trustAll).build()
            val r = http.send(HttpRequest.newBuilder(URI("https://localhost:$port/guest/api/join"))
                .header("Content-Type", "application/json").header("Origin", "https://localhost:$port")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"${guests.code}"}""")).build(), HttpResponse.BodyHandlers.ofString())
            assertEquals(HttpClient.Version.HTTP_2, r.version(), "the test must go over HTTP/2")
            assertEquals(200, r.statusCode(), r.body())
            assertTrue(r.headers().firstValue("set-cookie").isPresent)
            // Another site, over HTTP/2 too: still refused.
            val evil = http.send(HttpRequest.newBuilder(URI("https://localhost:$port/guest/api/join"))
                .header("Content-Type", "application/json").header("Origin", "https://evil.example")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"${guests.code}"}""")).build(), HttpResponse.BodyHandlers.ofString())
            assertEquals(403, evil.statusCode())
        } finally { server.stop(100, 500) }
    }
}
