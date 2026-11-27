package top.lizec.phonedock.runtime

import java.net.Inet4Address
import java.net.NetworkInterface

/** 取本机局域网 IPv4 地址（优先 site-local），不触发任何权限。 */
object NetworkAddress {

    fun localIpv4(): String? = try {
        NetworkInterface.getNetworkInterfaces()?.asSequence()
            ?.filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            ?.flatMap { it.inetAddresses.asSequence() }
            ?.filterIsInstance<Inet4Address>()
            ?.firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    } catch (e: Exception) {
        null
    }
}
