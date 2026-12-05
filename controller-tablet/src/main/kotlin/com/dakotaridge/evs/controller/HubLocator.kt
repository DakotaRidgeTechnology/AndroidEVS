package com.dakotaridge.evs.controller

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

/**
 * Where the hub is. An address set by hand (adb intent extra `hub`) wins; otherwise
 * the hub is found by its mDNS advertisement on the LAN.
 */
class HubLocator(private val context: Context) {
    private val prefs = context.getSharedPreferences("hub", Context.MODE_PRIVATE)
    @Volatile private var discovered: String? = null

    fun url(): String = prefs.getString(KEY, null) ?: discovered ?: DEFAULT_URL

    fun setManual(url: String?) {
        prefs.edit().apply { if (url.isNullOrBlank()) remove(KEY) else putString(KEY, url) }.apply()
    }

    @Suppress("DEPRECATION") // resolveService is the only option below API 34
    fun startDiscovery() {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val host = resolved.host?.hostAddress ?: return
                        val h = if (':' in host) "[$host]" else host
                        discovered = "ws://$h:${resolved.port}/ws"
                    }
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                })
            }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        })
    }

    companion object {
        const val SERVICE_TYPE = "_evshub._tcp"
        const val DEFAULT_URL = "ws://evs-hub.local:8080/ws"
        private const val KEY = "manual_url"

        /** ws://host:port/ws -> http://host:port, for fetching media from the hub. */
        fun httpBase(wsUrl: String): String =
            wsUrl.replaceFirst("ws://", "http://").replaceFirst("wss://", "https://").substringBeforeLast("/ws")
    }
}
