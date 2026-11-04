package com.dextral.fileshare.transfer.net

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.dextral.fileshare.transfer.protocol.WifiSecurity
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.Inet4Address
import kotlin.coroutines.resume

data class HotspotInfo(val ssid: String, val password: String?, val security: WifiSecurity)

class HotspotException(message: String) : Exception(message)

/**
 * Starts/stops a Wi-Fi local-only hotspot (no internet, no tethering permission needed).
 * Requires CHANGE_WIFI_STATE plus NEARBY_WIFI_DEVICES (13+) or ACCESS_FINE_LOCATION (<13)
 * with location services on.
 */
class HotspotController(context: Context) {
    private val appContext = context.applicationContext
    private val wifi = appContext.getSystemService(WifiManager::class.java)
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    @Volatile
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    @SuppressLint("MissingPermission")
    suspend fun start(): HotspotInfo {
        stop()
        val res = suspendCancellableCoroutine { cont ->
            val callback = object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    // If the caller was cancelled meanwhile, close the reservation instead of leaking it.
                    if (cont.isActive) cont.resume(Result.success(r)) { _, _, _ -> r.close() } else r.close()
                }

                override fun onStopped() {
                    // Don't clear [reservation] here: a late callback from an old reservation must not
                    // orphan a newer one. close() on a stopped reservation is harmless.
                }

                override fun onFailed(reason: Int) {
                    val msg = when (reason) {
                        ERROR_NO_CHANNEL -> "No free Wi-Fi channel for the hotspot"
                        ERROR_INCOMPATIBLE_MODE -> "Turn off your regular hotspot/tethering first"
                        ERROR_TETHERING_DISALLOWED -> "Hotspots are disabled on this device"
                        else -> "Couldn't start the hotspot (code $reason)"
                    }
                    if (cont.isActive) cont.resume(Result.failure(HotspotException(msg)))
                }
            }
            try {
                wifi.startLocalOnlyHotspot(callback, Handler(Looper.getMainLooper()))
            } catch (e: SecurityException) {
                cont.resume(Result.failure(HotspotException("Permission needed to start the hotspot")))
            } catch (e: IllegalStateException) {
                // Thrown if a request is already outstanding for this app.
                cont.resume(Result.failure(HotspotException("Hotspot is busy, try again")))
            }
        }.getOrThrow()
        reservation = res
        return try {
            readInfo(res)
        } catch (e: Exception) {
            stop()
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun readInfo(r: WifiManager.LocalOnlyHotspotReservation): HotspotInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val c = r.softApConfiguration
            val ssid = if (Build.VERSION.SDK_INT >= 33) {
                c.wifiSsid?.toString()?.removeSurrounding("\"")
            } else {
                c.ssid
            } ?: throw HotspotException("Hotspot started without an SSID")
            val sec = when (c.securityType) {
                SoftApConfiguration.SECURITY_TYPE_OPEN -> WifiSecurity.OPEN
                SoftApConfiguration.SECURITY_TYPE_WPA3_SAE -> WifiSecurity.WPA3
                else -> WifiSecurity.WPA2 // WPA2 and WPA3 transition mode both accept WPA2 clients
            }
            return HotspotInfo(ssid, c.passphrase, sec)
        }
        val wc = r.wifiConfiguration ?: throw HotspotException("Hotspot started without a configuration")
        val ssid = wc.SSID?.removeSurrounding("\"") ?: throw HotspotException("Hotspot started without an SSID")
        val pass = wc.preSharedKey?.removeSurrounding("\"")
        return HotspotInfo(ssid, pass, if (pass.isNullOrEmpty()) WifiSecurity.OPEN else WifiSecurity.WPA2)
    }

    /** The hotspot interface can take a moment to get its address after onStarted. */
    suspend fun awaitHotspotAddresses(timeoutMs: Long = 5_000): List<String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val ranked = NetworkAddresses.rankHotspotCandidates(NetworkAddresses.listIpv4(), stationAddress())
            if (ranked.isNotEmpty() || System.currentTimeMillis() > deadline) return ranked
            delay(250)
        }
    }

    /** Our IPv4 address on the regular Wi-Fi network, if connected. */
    fun stationAddress(): String? = wifiLinkProperties()?.linkAddresses
        ?.map { it.address }?.filterIsInstance<Inet4Address>()?.firstOrNull()?.hostAddress

    fun isOnWifi(): Boolean = wifiLinkProperties() != null

    private fun wifiLinkProperties(): LinkProperties? = try {
        connectivity.allNetworks.firstOrNull { n ->
            connectivity.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }?.let { connectivity.getLinkProperties(it) }
    } catch (_: SecurityException) {
        null
    }

    @Synchronized
    fun stop() {
        reservation?.let { runCatching { it.close() } }
        reservation = null
    }
}
