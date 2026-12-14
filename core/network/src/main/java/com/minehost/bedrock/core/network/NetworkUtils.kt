package com.minehost.bedrock.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket

data class LocalAddresses(
    val wifiIp: String?,
    val hotspotIp: String?,
    val allLanIps: List<String>
) {
    val preferredIp: String
        get() = wifiIp ?: hotspotIp ?: allLanIps.firstOrNull() ?: "127.0.0.1"
}

object NetworkUtils {

    fun detectLocalAddresses(context: Context? = null): LocalAddresses {
        var wifiIp: String? = null
        var hotspotIp: String? = null
        val all = mutableListOf<String>()

        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        all += ip
                        when {
                            name.startsWith("ap") || name.contains("swlan") || name == "wlan1" || name.startsWith("rndis") -> {
                                if (hotspotIp == null) hotspotIp = ip
                            }
                            name.startsWith("wlan") || name.startsWith("eth") -> {
                                if (wifiIp == null) wifiIp = ip
                            }
                        }
                    }
                }
            }
        }
        if (context != null) {
            runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    @Suppress("DEPRECATION")
                    val nets = (listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()).distinct()
                    for (net in nets) {
                        val caps = cm.getNetworkCapabilities(net)
                        val props = cm.getLinkProperties(net) ?: continue
                        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                        for (la in props.linkAddresses) {
                            val addr = la.address
                            if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                                val ip = addr.hostAddress ?: continue
                                all += ip
                                if (isWifi && wifiIp == null) {
                                    wifiIp = ip
                                }
                            }
                        }
                    }
                }
            }
        }
        return LocalAddresses(wifiIp = wifiIp, hotspotIp = hotspotIp, allLanIps = all.distinct())
    }

    fun isUdpPortAvailable(port: Int): Boolean {
        if (port !in 1024..65535) return false
        return runCatching {
            DatagramSocket(port).use { true }
        }.getOrDefault(false)
    }

    fun isTcpPortAvailable(port: Int): Boolean {
        if (port !in 1024..65535) return false
        return runCatching {
            ServerSocket(port).use { true }
        }.getOrDefault(false)
    }

    fun findNextFreePort(preferred: Int): Int {
        for (p in preferred..(preferred + 40).coerceAtMost(65535)) {
            if (isUdpPortAvailable(p) && isTcpPortAvailable(p)) return p
        }
        return preferred
    }

    fun buildBedrockDeepLink(serverName: String, host: String, port: Int): String {
        val safeName = Uri.encode(serverName.ifBlank { "MineHost" })
        return "minecraft://?addExternalServer=$safeName|$host:$port"
    }

    fun isPrivateOrCgnatIp(ip: String): Boolean {
        val parts = ip.trim().split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        val a = parts[0]
        val b = parts[1]
        return when {
            a == 10 -> true
            a == 172 && b in 16..31 -> true
            a == 192 && b == 168 -> true
            a == 100 && b in 64..127 -> true // RFC 6598 CGNAT
            else -> false
        }
    }
}
