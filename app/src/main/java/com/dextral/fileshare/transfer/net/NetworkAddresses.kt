package com.dextral.fileshare.transfer.net

import java.net.Inet4Address
import java.net.NetworkInterface

data class IfaceAddress(val iface: String, val address: String)

object NetworkAddresses {
    private val excludedPrefixes = listOf(
        "lo", "rmnet", "ccmni", "pdp", "v4-", "clat", "tun", "dummy", "ip6", "sit", "bond", "seth", "usb", "ifb",
    )
    private val hotspotPrefixes = listOf("ap", "swlan", "softap", "wlan", "wigig", "eth")

    /** All up, non-loopback IPv4 addresses of this device. */
    fun listIpv4(): List<IfaceAddress> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { ni ->
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>()
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    .map { IfaceAddress(ni.name, it.hostAddress ?: "") }
            }
            .filter { it.address.isNotEmpty() }
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * Orders candidate addresses for the QR code when we are hosting a local-only hotspot.
     * [stationAddress] is our address on the regular Wi-Fi we may still be connected to
     * (it is the wrong one for hotspot clients); cellular-ish interfaces are dropped.
     * Hotspot gateways are typically `x.y.z.1` on an `ap*`/`swlan*`/`wlan1` interface.
     */
    fun rankHotspotCandidates(all: List<IfaceAddress>, stationAddress: String?): List<String> {
        return all
            .filter { a -> excludedPrefixes.none { a.iface.startsWith(it) } }
            .filter { it.address != stationAddress }
            .filter { isPrivate(it.address) }
            .sortedWith(
                compareByDescending<IfaceAddress> { a -> a.iface.startsWith("ap") || a.iface.startsWith("swlan") || a.iface.startsWith("softap") }
                    .thenByDescending { a -> hotspotPrefixes.any { a.iface.startsWith(it) } }
                    .thenByDescending { it.address.endsWith(".1") }
                    .thenBy { it.iface },
            )
            .map { it.address }
            .distinct()
    }

    /**
     * Addresses of the phone's own regular hotspot (tethering) when it is on: `ap*`/`swlan*`/`softap*`
     * interfaces. Call only when we haven't started a local-only hotspot ourselves.
     */
    fun tetheringCandidates(all: List<IfaceAddress>): List<String> = all
        .filter { a -> listOf("ap", "swlan", "softap").any { a.iface.startsWith(it) } }
        .filter { isPrivate(it.address) }
        .map { it.address }
        .distinct()

    /** Orders candidates when sharing over an existing Wi-Fi/LAN. */
    fun rankLanCandidates(all: List<IfaceAddress>, stationAddress: String?): List<String> {
        val rest = all
            .filter { a -> excludedPrefixes.none { a.iface.startsWith(it) } }
            .filter { isPrivate(it.address) }
            .sortedByDescending { it.iface.startsWith("wlan") }
            .map { it.address }
        return (listOfNotNull(stationAddress) + rest).distinct()
    }

    fun isPrivate(ip: String): Boolean {
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 ||
            (p[0] == 172 && p[1] in 16..31) ||
            (p[0] == 192 && p[1] == 168)
    }
}
