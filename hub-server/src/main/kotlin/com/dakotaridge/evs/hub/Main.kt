package com.dakotaridge.evs.hub

import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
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
    // What the root helpers report (hub-update.sh, hub-rename.sh): root's folder on a hub.
    val statusDir = File(System.getenv("EVS_STATUS_DIR") ?: "/var/log/evs").takeIf { it.isDirectory } ?: dataDir
    val mediaDir = File(System.getenv("EVS_MEDIA_DIR") ?: "media").apply { mkdirs() }

    val fleet = Fleet(assignmentsFile = File(dataDir, "tv-assignments.json"))
    // Live video in step across screens: every screen shows a frame this long after it
    // arrives (ms; 0 = off, each as soon as it can).
    fleet.liveSyncMs = System.getenv("EVS_LIVE_SYNC_MS")?.toIntOrNull()?.coerceIn(0, 2_000) ?: com.dakotaridge.evs.protocol.Message.LiveSync.DEFAULT_MS

    // Advertise on the LAN so the apps find the hub without typing an address.
    // Set EVS_MDNS=off where multicast is unavailable (e.g. CI).
    if (System.getenv("EVS_MDNS") != "off") {
        runCatching {
            // Not InetAddress.getLocalHost(): on Ubuntu that is 127.0.1.1 (from /etc/hosts),
            // and an advertisement on loopback reaches no TV.
            val address = lanAddress(System.getenv("EVS_LAN_IP"))
                ?: error("no LAN address found; set EVS_LAN_IP in /etc/evs/hub.env")
            val jmdns = JmDNS.create(address, "evs-hub")
            jmdns.registerService(ServiceInfo.create(SERVICE_TYPE, "EVS Hub", port, "path=/ws"))
            Runtime.getRuntime().addShutdownHook(Thread { jmdns.close() })
            log.info("Advertising {} at {} port {}", SERVICE_TYPE, address.hostAddress, port)
        }.onFailure { log.warn("mDNS advertising failed; apps will need the hub address set by hand", it) }
    }

    log.info("EVS hub on port {}, media from {}", port, mediaDir.absolutePath)
    val standby = StandbyStore(File(dataDir, "standby"))

    // Guest page over HTTPS, using the certificate tools/hub-cert.sh keeps up to date.
    // Until a certificate exists the hub runs without it (LAN port only).
    val publicHost = System.getenv("EVS_PUBLIC_HOST")?.trim()?.ifEmpty { null }
    val httpsPort = System.getenv("EVS_HTTPS_PORT")?.toIntOrNull() ?: 443
    val certFile = File(System.getenv("EVS_TLS_CERT") ?: "/etc/evs/tls/cert.pem")
    val keyFile = File(System.getenv("EVS_TLS_KEY") ?: "/etc/evs/tls/key.pem")
    val keyStore = when {
        !certFile.exists() || !keyFile.exists() -> {
            if (publicHost != null) log.warn("No certificate yet ({}): guest page for {} is off. Run hub-cert.sh.", certFile, publicHost)
            null
        }
        else -> runCatching { Tls.keyStore(certFile, keyFile) }
            .onSuccess { log.info("Guest page on https port {}: {}", httpsPort, Tls.describe(it)) }
            .onFailure { log.error("Certificate unusable, guest page is off: {}", it.message) }
            .getOrNull()
    }

    embeddedServer(Netty, configure = {
        connector { this.port = port; host = "0.0.0.0" }
        if (keyStore != null) {
            sslConnector(keyStore, Tls.ALIAS, { Tls.PASSWORD }, { Tls.PASSWORD }) { this.port = httpsPort; host = "0.0.0.0" }
        }
    }) {
        // Live relay for guests' screens (evs-relay.service); EVS_RELAY=off to leave it out.
        val relay = if (System.getenv("EVS_RELAY") == "off") null else Relay(
            api = System.getenv("EVS_RELAY_API") ?: "http://127.0.0.1:9997",
            whip = System.getenv("EVS_RELAY_WHIP") ?: "http://127.0.0.1:8889",
            playPort = System.getenv("EVS_RELAY_PORT")?.toIntOrNull() ?: 8889,
        )
        // AirPlay receivers (UxPlay) per zone open to guests; EVS_AIRPLAY=off to leave them out,
        // EVS_AIRPLAY_SOUND=off to show the picture without the phone's sound.
        val airplay = if (System.getenv("EVS_AIRPLAY") == "off" || relay == null) null
            else AirPlay(binary = System.getenv("EVS_UXPLAY") ?: "uxplay", basePort = System.getenv("EVS_AIRPLAY_PORT")?.toIntOrNull() ?: 7000,
                encoder = LiveEncoder.fromEnv(), sound = System.getenv("EVS_AIRPLAY_SOUND") != "off",
                keyDir = File(dataDir, "airplay"),
                extraArgs = System.getenv("EVS_UXPLAY_ARGS").orEmpty().split(' ').filter { it.isNotBlank() })
        // HDMI inputs: USB capture cards on the hub, through the relay; EVS_HDMI=off to leave them out.
        val hdmi = if (System.getenv("EVS_HDMI") == "off" || relay == null) null
            else HdmiInputs(namesFile = File(dataDir, "hdmi-names.json"),
                encoder = LiveEncoder.fromEnv().let { e -> System.getenv("EVS_HDMI_BITRATE")?.toIntOrNull()?.let { e.copy(bitrateKbps = it) } ?: e })
        // Admin page: password, app updates (into the data folder's apps/), provisioning with
        // the copy of provision-tv.sh that install-hub.sh puts beside the hub.
        val home = hubHome()
        val stateDir = dataDir.absoluteFile.parentFile ?: dataDir
        val repo = System.getenv("EVS_GITHUB_REPO") ?: "DakotaRidgeTechnology/AndroidEVS"
        val apps = Apps(File(System.getenv("EVS_APPS_DIR") ?: File(stateDir, "apps").path), File(dataDir, "github-token"), repo = repo)
        val admin = AdminContext(
            auth = AdminAuth(dataDir),
            apps = apps,
            provisioner = Provisioner(
                script = File(System.getenv("EVS_PROVISION_SCRIPT") ?: File(home, "tools/provision-tv.sh").path),
                reportDir = File(stateDir, "provision-reports"),
                adbHome = File(System.getenv("EVS_ADB_HOME") ?: stateDir.path),
            ),
            settingsFile = File(dataDir, "settings.json"),
            hubVersion = File(home, "VERSION").takeIf { it.exists() }?.readText()?.trim() ?: "dev",
            certInfo = keyStore?.let { Tls.describe(it) },
            hubUpdate = HubUpdate(home, dataDir, token = { apps.token }, repo = repo, statusDir = statusDir),
            guestName = GuestName(home, dataDir, statusDir),
            alerts = Alerts(File(dataDir, "alerts.json"), certFile = certFile.takeIf { publicHost != null }, diskDir = mediaDir),
            rebooter = Rebooter(File(System.getenv("EVS_ADB_HOME") ?: stateDir.path)),
        )
        if (!admin.auth.hasPassword) log.info("Admin page: http://<this hub>:{}/admin, setup code {}", port, admin.auth.setupCode())
        val library = VideoLibrary(File(mediaDir, "library"))
        hubModule(fleet, mediaDir, standby, guestPort = if (keyStore != null) httpsPort else null, publicHost = publicHost,
            relay = relay, airplay = airplay, admin = admin, hdmi = hdmi,
            library = library, programs = Programs(File(dataDir, "programs.json"), fleet, library),
            decks = Presentations(File(mediaDir, "decks")), welcomes = Welcomes(File(dataDir, "welcomes.json"), fleet))
    }.start(wait = true)
}

/** Where the hub is installed (/opt/evs-hub): the folder above its lib/ folder. */
private fun hubHome(): File = runCatching {
    File(object {}.javaClass.protectionDomain.codeSource.location.toURI()).parentFile.parentFile
}.getOrDefault(File("."))

/**
 * The address the TVs reach this hub on: [override] if given, else the address of the
 * route to the internet (no packet is sent), else the first site-local IPv4 address.
 */
internal fun lanAddress(override: String?): InetAddress? {
    override?.trim()?.ifEmpty { null }?.let { return InetAddress.getByName(it) }
    runCatching {
        java.net.DatagramSocket().use { s ->
            s.connect(InetAddress.getByName("1.1.1.1"), 53)
            s.localAddress.takeIf { !it.isAnyLocalAddress && !it.isLoopbackAddress }?.let { return it }
        }
    }
    return java.net.NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        .flatMap { it.inetAddresses.asSequence() }
        .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }
}
