package com.dextral.fileshare.transfer.net

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.dextral.fileshare.transfer.protocol.PinGate
import com.dextral.fileshare.transfer.protocol.Tokens
import com.dextral.fileshare.transfer.protocol.WifiSecurity
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * A Wi-Fi Direct group this phone owns: SSID/passphrase for the QR, plus our address in it.
 * [fixedCredentials] is false on Android 8/9, where the system picks a random name and password.
 */
data class P2pGroupInfo(val info: HotspotInfo, val hosts: List<String>, val fixedCredentials: Boolean, val freqMhz: Int = 0)

/**
 * Xender-style fast path (Android 10+). The sender creates a Wi-Fi Direct group with a fixed
 * name and passphrase, forced to 2.4 GHz so low-end receivers can always see it. The receiver
 * joins with the same config through [WifiP2pManager.connect], which needs no system approval
 * dialog and no Wi-Fi scan throttling, unlike WifiNetworkSpecifier. The group is also a normal
 * WPA2 access point, so older phones (or old app versions) can still join it as plain Wi-Fi.
 */
class WifiDirect(context: Context) {
    private val appContext = context.applicationContext
    private val manager: WifiP2pManager? = appContext.getSystemService(WifiP2pManager::class.java)
    private val wifi = appContext.getSystemService(WifiManager::class.java)
    private var channel: WifiP2pManager.Channel? = null

    @Volatile
    var isActive = false
        private set

    /** Can own a group right now: the hardware has Wi-Fi Direct and Wi-Fi is switched on (any API level). */
    val canHost: Boolean
        get() = manager != null && appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT) &&
            wifi?.isWifiEnabled == true

    /** Can join a group by name/passphrase (WifiP2pConfig.Builder): Android 10+. Older phones join it as plain Wi-Fi. */
    val canJoin: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && canHost

    private fun ch(): WifiP2pManager.Channel =
        channel ?: manager!!.initialize(appContext, Looper.getMainLooper()) { channel = null }.also { channel = it }

    /**
     * Sender: creates the group and waits until it is up with an address.
     * Android 10+: our [networkName]/[passphrase] (random if null), forced to 2.4 GHz.
     * Android 8/9: the system picks name, passphrase and band (usually 2.4 GHz); both args are ignored.
     */
    @SuppressLint("MissingPermission")
    suspend fun createGroup(networkName: String? = null, passphrase: String? = null, band5: Boolean = false, timeoutMs: Long = 20_000): P2pGroupInfo {
        val m = manager ?: throw HotspotException("Wi-Fi Direct unavailable")
        removeQuietly()
        val fixed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        var name: String? = null
        val err = if (fixed) {
            name = networkName ?: ("DIRECT-FS-" + Tokens.generate(4))
            val config = WifiP2pConfig.Builder()
                .setNetworkName(name)
                .setPassphrase(passphrase ?: PinGate.generatePin(8))
                .setGroupOperatingBand(if (band5) WifiP2pConfig.GROUP_OWNER_BAND_5GHZ else WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)
                .enablePersistentMode(false)
                .build()
            ConnectLog.mark("p2p createGroup requested (${if (band5) "5" else "2.4"} GHz) name=$name")
            action { m.createGroup(ch(), config, it) }
        } else {
            ConnectLog.mark("p2p createGroup requested (legacy, system picks name/band)")
            action { m.createGroup(ch(), it) }
        }
        if (err != null) throw HotspotException("Wi-Fi Direct group failed (${reason(err)})")
        isActive = true
        val group = withTimeoutOrNull(timeoutMs) {
            while (true) {
                val g = requestGroup()
                if (g != null && g.isGroupOwner && (name == null || g.networkName == name) && !g.passphrase.isNullOrEmpty()) {
                    return@withTimeoutOrNull g
                }
                delay(250)
            }
            @Suppress("UNREACHABLE_CODE") null
        } ?: run {
            stop()
            throw HotspotException("Wi-Fi Direct group didn't come up in time")
        }
        val freq = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) group.frequency else -1
        ConnectLog.mark("p2p group formed iface=${group.`interface`} freqMHz=$freq")
        val hosts = awaitOwnAddress(group.`interface`)
        ConnectLog.mark("p2p group address ${hosts.joinToString()}")
        return P2pGroupInfo(HotspotInfo(group.networkName, group.passphrase, WifiSecurity.WPA2), hosts, fixed, freq.coerceAtLeast(0))
    }

    /** Our IPv4 on the group interface (normally 192.168.49.1); takes a moment after formation. */
    private suspend fun awaitOwnAddress(iface: String?): List<String> {
        repeat(20) {
            val own = NetworkAddresses.listIpv4().filter { iface != null && it.iface == iface }.map { it.address }
            if (own.isNotEmpty()) return own
            requestConnection()?.groupOwnerAddress?.hostAddress?.let { if (it != "0.0.0.0") return listOf(it) }
            delay(250)
        }
        return listOf(DEFAULT_OWNER_ADDRESS)
    }

    /**
     * Receiver: joins the sender's group. Returns the group owner's address. Throws on failure or
     * timeout so the caller can fall back to a plain Wi-Fi join.
     */
    @SuppressLint("MissingPermission")
    suspend fun join(ssid: String, passphrase: String, timeoutMs: Long = 30_000, anyBand: Boolean = false, freqMhz: Int = 0): String {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val m = manager ?: throw WifiJoinException("Wi-Fi Direct unavailable")
        removeQuietly()
        val config = WifiP2pConfig.Builder()
            .setNetworkName(ssid)
            .setPassphrase(passphrase)
            .apply {
                // A known channel means a one-channel scan instead of a full band scan: the biggest join speedup.
                if (freqMhz > 0) setGroupOperatingFrequency(freqMhz)
                else setGroupOperatingBand(if (anyBand) WifiP2pConfig.GROUP_OWNER_BAND_AUTO else WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)
            }
            .build()
        ConnectLog.mark("p2p connect requested (${if (freqMhz > 0) "$freqMhz MHz" else if (anyBand) "any band" else "2.4 GHz"}, ${timeoutMs}ms)")
        val err = action { m.connect(ch(), config, it) }
        if (err != null) throw WifiJoinException("Wi-Fi Direct connect failed (${reason(err)})")
        isActive = true
        val owner = withTimeoutOrNull(timeoutMs) {
            while (true) {
                val info = requestConnection()
                val addr = info?.groupOwnerAddress?.hostAddress
                if (info != null && info.groupFormed && !info.isGroupOwner && addr != null) return@withTimeoutOrNull addr
                delay(300)
            }
            @Suppress("UNREACHABLE_CODE") null
        } ?: run {
            stop()
            throw WifiJoinException("Wi-Fi Direct join timed out")
        }
        ConnectLog.mark("p2p connected, group owner=$owner")
        // Our own DHCP address on the p2p interface may lag the group formation slightly.
        repeat(20) {
            if (NetworkAddresses.listIpv4().any { it.iface.startsWith("p2p") }) return owner
            delay(250)
        }
        ConnectLog.mark("p2p: no own address seen yet, trying anyway")
        return owner
    }

    // ---- Band negotiation over Wi-Fi Direct service discovery (DNS-SD), no group needed ----

    /** This phone can run a 5 GHz Wi-Fi Direct group or link. */
    val supports5Ghz: Boolean get() = runCatching { wifi?.is5GHzBandSupported == true }.getOrDefault(false)

    /**
     * Receiver (Receive screen open): advertises `_fileshare._tcp` with TXT `5g` (can do 5 GHz) and
     * `fb` (asks the sender to drop to 2.4 GHz), and stays discoverable. Calling again replaces the TXT.
     */
    @SuppressLint("MissingPermission")
    suspend fun advertiseReceiver(fallback: Boolean = false) {
        val m = manager ?: return
        if (!canHost) return
        // Android 8/9 join as plain Wi-Fi, which is too slow for a 3 s 5 GHz try: they always ask for 2.4 GHz.
        val five = supports5Ghz && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val txt = mapOf("v" to "1", "5g" to if (five) "1" else "0", "fb" to if (fallback) "1" else "0")
        val info = android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo.newInstance("FileShare", SERVICE_TYPE, txt)
        action { m.clearLocalServices(ch(), it) }
        val err = action { m.addLocalService(ch(), info, it) }
        action { m.discoverPeers(ch(), it) } // keeps us in listen mode so senders can find the service
        advertising = err == null
        ConnectLog.mark("receiver advert ${if (err == null) "on" else "failed (${reason(err)})"} 5g=${txt["5g"]} fb=${txt["fb"]}")
    }

    @Volatile
    private var advertising = false

    fun stopAdvertising() {
        if (!advertising) return
        advertising = false
        val c = channel ?: return
        runCatching { manager?.clearLocalServices(c, null) }
        runCatching { manager?.stopPeerDiscovery(c, null) }
    }

    /**
     * Sender: one service-discovery round. Returns the TXT records of FileShare receivers that
     * answered within [timeoutMs] (stops early, [settleMs] after the first answer).
     */
    @SuppressLint("MissingPermission")
    suspend fun findReceivers(timeoutMs: Long = 3_000, settleMs: Long = 500): List<Map<String, String>> {
        val m = manager ?: return emptyList()
        val found = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
        var firstAt = 0L
        m.setDnsSdResponseListeners(ch(), { _, _, _ -> }) { domain, txt, device ->
            if (domain.contains(SERVICE_TYPE)) {
                found[device.deviceAddress] = txt.orEmpty()
                if (firstAt == 0L) firstAt = System.currentTimeMillis()
            }
        }
        action { m.clearServiceRequests(ch(), it) }
        action { m.addServiceRequest(ch(), android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest.newInstance(), it) }
        val err = action { m.discoverServices(ch(), it) }
        if (err != null) {
            ConnectLog.mark("service discovery failed (${reason(err)})")
            return emptyList()
        }
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (firstAt != 0L && System.currentTimeMillis() - firstAt >= settleMs) break
            delay(100)
        }
        return found.values.toList()
    }

    /** Frequency of the group we're in (Android 10+), 0 if unknown. */
    @SuppressLint("MissingPermission")
    suspend fun currentFrequencyMhz(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) requestGroup()?.frequency ?: 0 else 0

    /** Leaves or removes our group. Safe to call repeatedly. */
    fun stop() {
        if (!isActive) return
        isActive = false
        val m = manager ?: return
        val c = channel ?: return
        runCatching { m.cancelConnect(c, null) }
        runCatching { m.removeGroup(c, null) }
        ConnectLog.mark("p2p group removed")
    }

    private suspend fun removeQuietly() {
        val m = manager ?: return
        if (requestGroup() != null) {
            action { m.removeGroup(ch(), it) }
            delay(300)
        }
        isActive = false
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestGroup(): WifiP2pGroup? = runCatching {
        suspendCancellableCoroutine<WifiP2pGroup?> { cont -> manager!!.requestGroupInfo(ch()) { cont.resume(it) } }
    }.getOrNull()

    private suspend fun requestConnection(): WifiP2pInfo? = runCatching {
        suspendCancellableCoroutine<WifiP2pInfo?> { cont -> manager!!.requestConnectionInfo(ch()) { cont.resume(it) } }
    }.getOrNull()

    /** Runs a WifiP2pManager call; null on success, else the failure reason. */
    private suspend fun action(block: (WifiP2pManager.ActionListener) -> Unit): Int? = try {
        withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine<Int?> { cont ->
                block(object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onFailure(reason: Int) {
                        if (cont.isActive) cont.resume(reason)
                    }
                })
            }
        } ?: -1
    } catch (e: SecurityException) {
        -2
    }

    private fun reason(code: Int) = when (code) {
        WifiP2pManager.P2P_UNSUPPORTED -> "unsupported"
        WifiP2pManager.BUSY -> "busy"
        WifiP2pManager.ERROR -> "error"
        -1 -> "no answer"
        -2 -> "permission"
        else -> "code $code"
    }

    companion object {
        const val DEFAULT_OWNER_ADDRESS = "192.168.49.1"
        const val NAME_PREFIX = "DIRECT-"
        const val SERVICE_TYPE = "_fileshare._tcp"
    }
}
