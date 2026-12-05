package com.dakotaridge.evs.hub

import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.connector
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GuestTest {
    private fun res(name: String) = File(javaClass.getResource("/tls/$name")!!.toURI())

    @Test
    fun guestPortServesOnlyTheGuestPage() = testApplication {
        engine {
            connector { port = 8080; host = "localhost" }
            connector { port = 8443; host = "localhost" }
        }
        application { hubModule(Fleet(), Files.createTempDirectory("media").toFile(), guestPort = 8443, publicHost = "connect.example.test") }

        val guest = client.get("http://localhost:8443/")
        assertEquals(HttpStatusCode.OK, guest.status)
        assertTrue("connect.example.test" in guest.bodyAsText())
        assertEquals(HttpStatusCode.OK, client.get("http://localhost:8443/health").status)
        for (path in listOf("/api/fleet", "/ws", "/media/reel.mp4")) {
            assertEquals(HttpStatusCode.NotFound, client.get("http://localhost:8443$path").status, path)
        }
        assertEquals(HttpStatusCode.NotFound, client.post("http://localhost:8443/api/power?on=false").status)

        // The LAN port is unchanged.
        assertEquals(HttpStatusCode.OK, client.get("http://localhost:8080/api/fleet").status)
        assertEquals(HttpStatusCode.OK, client.get("http://localhost:8080/").status)
    }

    @Test
    fun loadsPemCertificateAndKey() {
        val store = Tls.keyStore(res("cert.pem"), res("key.pem"))
        assertTrue("connect.example.test" in Tls.describe(store))
    }

    @Test
    fun explainsHowToConvertAnOldStyleKey() {
        val e = assertFailsWith<Tls.Unusable> { Tls.keyStore(res("cert.pem"), res("key-sec1.pem")) }
        assertTrue("openssl pkey" in e.message!!)
    }
}
