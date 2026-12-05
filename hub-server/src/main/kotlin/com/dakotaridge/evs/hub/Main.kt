package com.dakotaridge.evs.hub

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory
import java.io.File
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/** mDNS service type the TVs and the tablet browse for. */
const val SERVICE_TYPE = "_evshub._tcp.local."

fun main() {
    val log = LoggerFactory.getLogger("evs-hub")
    val port = System.getenv("EVS_PORT")?.toIntOrNull() ?: 8080
    val dataDir = File(System.getenv("EVS_DATA_DIR") ?: "data")
    val mediaDir = File(System.getenv("EVS_MEDIA_DIR") ?: "media").apply { mkdirs() }

    val fleet = Fleet(assignmentsFile = File(dataDir, "tv-assignments.json"))

    // Advertise on the LAN so the apps find the hub without typing an address.
    // Set EVS_MDNS=off where multicast is unavailable (e.g. CI).
    if (System.getenv("EVS_MDNS") != "off") {
        runCatching {
            val jmdns = JmDNS.create(InetAddress.getLocalHost())
            jmdns.registerService(ServiceInfo.create(SERVICE_TYPE, "EVS Hub", port, "path=/ws"))
            Runtime.getRuntime().addShutdownHook(Thread { jmdns.close() })
            log.info("Advertising {} on port {}", SERVICE_TYPE, port)
        }.onFailure { log.warn("mDNS advertising failed; apps will need the hub address set by hand", it) }
    }

    log.info("EVS hub on port {}, media from {}", port, mediaDir.absolutePath)
    val standby = StandbyStore(File(dataDir, "standby"))
    embeddedServer(Netty, port = port, host = "0.0.0.0") { hubModule(fleet, mediaDir, standby) }.start(wait = true)
}
