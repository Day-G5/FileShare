package com.dextral.fileshare.transfer.protocol

import java.net.URLDecoder
import java.net.URLEncoder

/** How the receiver reaches the sender. */
enum class WifiSecurity(val code: String) {
    /** Sender and receiver are already on the same Wi-Fi/LAN; no join needed. */
    NONE("none"),
    OPEN("open"),
    WPA2("wpa2"),
    WPA3("wpa3");

    companion object {
        fun fromCode(code: String?): WifiSecurity = entries.firstOrNull { it.code == code } ?: WPA2
    }
}

/**
 * Everything encoded in the sender's QR code.
 * Format: `fileshare://v1?s=<ssid>&p=<pass>&sec=<wpa2|wpa3|open|none>&h=<ip1,ip2>&o=<port>&t=<token>&n=<name>[&m=p2p]`
 */
data class QrPayload(
    val ssid: String?,
    val password: String?,
    val security: WifiSecurity,
    /** Candidate IPv4 addresses of the sender, best first. */
    val hosts: List<String>,
    val port: Int,
    val token: String,
    val senderName: String = "",
    /** The SSID is the sender's Wi-Fi Direct group: Android 10+ receivers join via WifiP2pManager. */
    val viaP2p: Boolean = false,
    /** The group runs on 5 GHz (both phones said they can); the sender drops to 2.4 GHz if the join stalls. */
    val band5: Boolean = false,
    /** The group's channel in MHz (0 = unknown): the receiver scans only that channel, so it joins much faster. */
    val freqMhz: Int = 0,
) {
    val needsWifiJoin: Boolean get() = security != WifiSecurity.NONE && !ssid.isNullOrEmpty()

    fun baseUrls(): List<String> = hosts.map { "http://$it:$port" }

    fun encode(): String {
        val params = buildList {
            ssid?.let { add("s" to it) }
            password?.let { add("p" to it) }
            add("sec" to security.code)
            add("h" to hosts.joinToString(","))
            add("o" to port.toString())
            add("t" to token)
            if (senderName.isNotEmpty()) add("n" to senderName)
            if (viaP2p) add("m" to "p2p")
            if (band5) add("b" to "5")
            if (freqMhz > 0) add("f" to freqMhz.toString())
        }
        return SCHEME_PREFIX + params.joinToString("&") { (k, v) -> "$k=${enc(v)}" }
    }

    companion object {
        const val SCHEME_PREFIX = "fileshare://v1?"

        /** Returns null for anything that is not a valid FileShare QR. */
        fun decode(raw: String): QrPayload? {
            val text = raw.trim()
            if (!text.startsWith(SCHEME_PREFIX)) return null
            val params = text.removePrefix(SCHEME_PREFIX).split('&')
                .filter { it.isNotEmpty() }
                .associate {
                    val i = it.indexOf('=')
                    if (i < 0) it to "" else it.substring(0, i) to dec(it.substring(i + 1))
                }
            val token = params["t"]?.takeIf { it.isNotEmpty() } ?: return null
            val port = params["o"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val hosts = params["h"].orEmpty().split(',').map { it.trim() }.filter { isIpv4(it) }
            if (hosts.isEmpty()) return null
            return QrPayload(
                ssid = params["s"]?.takeIf { it.isNotEmpty() },
                password = params["p"]?.takeIf { it.isNotEmpty() },
                security = WifiSecurity.fromCode(params["sec"]),
                hosts = hosts,
                port = port,
                token = token,
                senderName = params["n"].orEmpty(),
                viaP2p = params["m"] == "p2p",
                band5 = params["b"] == "5",
                freqMhz = params["f"]?.toIntOrNull()?.takeIf { it in 2400..7200 } ?: 0,
            )
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        private fun dec(s: String) = try {
            URLDecoder.decode(s, "UTF-8")
        } catch (_: IllegalArgumentException) {
            s
        }

        /** Standard "Join Wi-Fi" QR that phone cameras understand: `WIFI:T:WPA;S:<ssid>;P:<pass>;;`. */
        fun wifiJoinQr(ssid: String, password: String?): String {
            fun esc(v: String) = buildString { v.forEach { c -> if (c in "\\;,:\"") append('\\'); append(c) } }
            return if (password.isNullOrEmpty()) "WIFI:T:nopass;S:${esc(ssid)};;" else "WIFI:T:WPA;S:${esc(ssid)};P:${esc(password)};;"
        }

        fun isIpv4(s: String): Boolean {
            val parts = s.split('.')
            return parts.size == 4 && parts.all { p ->
                p.isNotEmpty() && p.length <= 3 && p.all(Char::isDigit) && p.toInt() in 0..255
            }
        }
    }
}
