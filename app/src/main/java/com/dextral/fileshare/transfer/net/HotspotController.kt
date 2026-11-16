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
import android.util.Log
import com.dextral.fileshare.transfer.protocol.WifiSecurity
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

data class HotspotInfo(val ssid: String, val password: String?, val security: WifiSecurity)

open class HotspotException(message: String) : Exception(message)

/**
 * Starts/stops a Wi-Fi local-only hotspot (no internet, no tethering permission needed).
 * Requires CHANGE_WIFI_STATE plus NEARBY_WIFI_DEVICES (13+) or ACCESS_FINE_LOCATION (<13)
 * with location services on.
 *
 * Lifecycle notes (learned on a real device):
 * - The system can stop the hotspot on its own (idle timeout, Wi-Fi toggled, another app's hotspot).
 *   We report that through [onLost] so the session can restart it instead of silently dying.
 * - After such a stop, the framework may still consider our request outstanding, and the next
 *   startLocalOnlyHotspot() throws IllegalStateException until the process dies. We close the
 *   reservation, cancel the stale request, wait, and retry.
 */
class HotspotController(context: Context) {
    private val appContext = context.applicationContext
    private val wifi = appContext.getSystemService(WifiManager::class.java)
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    /** Strong reference: the framework must be able to deliver onStopped to the current callback. */
    @Volatile
    private var activeCallback: WifiManager.LocalOnlyHotspotCallback? = null

    /** Bumped on every start/stop so callbacks from older requests are ignored. */
    @Volatile
    private var generation = 0

    /** Invoked (main thread) when a running hotspot is stopped by the system, not by us. */
    @Volatile
    var onLost: ((reason: String) -> Unit)? = null

    val isRunning: Boolean get() = reservation != null

    suspend fun start(): HotspotInfo {
        var lastError: HotspotException? = null
        repeat(3) { attempt ->
            stop()
            if (attempt > 0) {
                cancelStaleRequest()
                delay(1_500L * attempt) // give the Wi-Fi stack time to settle
            }
            try {
                return startOnce()
            } catch (e: HotspotException) {
                lastError = e
                Log.w(TAG, "hotspot start attempt ${attempt + 1} failed: ${e.message}")
                if (e is FatalHotspotException) throw e
            }
        }
        throw lastError ?: HotspotException("Couldn't start the hotspot")
    }

    private class FatalHotspotException(message: String) : HotspotException(message)

    @SuppressLint("MissingPermission")
    private suspend fun startOnce(): HotspotInfo {
        val gen = ++generation
        val res = withTimeoutOrNull(START_TIMEOUT_MS) {
            suspendCancellableCoroutine<Result<WifiManager.LocalOnlyHotspotReservation>> { cont ->
                val callback = object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                        // If the caller was cancelled or timed out meanwhile, close instead of leaking it.
                        if (cont.isActive && gen == generation) cont.resume(Result.success(r)) { _, _, _ -> r.close() } else r.close()
                    }

                    override fun onStopped() {
                        if (gen != generation) return
                        lost("The hotspot was turned off by the system")
                    }

                    override fun onFailed(reason: Int) {
                        val msg = when (reason) {
                            ERROR_NO_CHANNEL -> "No free Wi-Fi channel for the hotspot"
                            ERROR_INCOMPATIBLE_MODE -> "Wi-Fi is busy (turn off your regular hotspot or Wi-Fi Direct and try again)"
                            ERROR_TETHERING_DISALLOWED -> "Hotspots are disabled on this device"
                            else -> "Couldn't start the hotspot (code $reason)"
                        }
                        if (cont.isActive) {
                            val ex = if (reason == ERROR_TETHERING_DISALLOWED) FatalHotspotException(msg) else HotspotException(msg)
                            cont.resume(Result.failure(ex))
                        } else if (gen == generation) {
                            // Some devices report a later failure here instead of onStopped.
                            lost(msg)
                        }
                    }
                }
                activeCallback = callback
                try {
                    wifi.startLocalOnlyHotspot(callback, mainHandler)
                } catch (e: SecurityException) {
                    cont.resume(Result.failure(FatalHotspotException("Permission needed to start the hotspot")))
                } catch (e: IllegalStateException) {
                    // A previous request is still registered with the framework: retry after cancelling it.
                    cont.resume(Result.failure(HotspotException("Hotspot is still shutting down")))
                }
            }
        } ?: throw HotspotException("The hotspot didn't start in time")
        val r = res.getOrThrow()
        if (gen != generation) {
            r.close()
            throw HotspotException("Hotspot start was superseded")
        }
        reservation = r
        ConnectLog.mark("LOHS started")
        return try {
            readInfo(r)
        } catch (e: Exception) {
            stop()
            throw if (e is HotspotException) e else HotspotException(e.message ?: "Bad hotspot configuration")
        }
    }

    private fun lost(reason: String) {
        val r = reservation ?: return
        reservation = null
        activeCallback = null
        runCatching { r.close() }
        onLost?.invoke(reason)
    }

    /** Best effort: WifiManager.cancelLocalOnlyHotspotRequest() is hidden but present on all versions we support. */
    private fun cancelStaleRequest() {
        runCatching {
            WifiManager::class.java.getMethod("cancelLocalOnlyHotspotRequest").invoke(wifi)
        }.onFailure { Log.d(TAG, "cancelLocalOnlyHotspotRequest unavailable: $it") }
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
            // The band isn't public API; `adb shell dumpsys wifi` shows the SoftAp channel.
            ConnectLog.mark("LOHS config security=${c.securityType} (0=open 1=WPA2 2=WPA3-transition 3=WPA3-only)")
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

    fun isOnWifi(): Boolean = stationAddress() != null

    @Suppress("DEPRECATION")
    private fun wifiLinkProperties(): LinkProperties? = try {
        connectivity.allNetworks.firstOrNull { n ->
            connectivity.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }?.let { connectivity.getLinkProperties(it) }
    } catch (_: SecurityException) {
        null
    }

    /** Stops our hotspot (if any). Never triggers [onLost]. Safe to call repeatedly. */
    @Synchronized
    fun stop() {
        generation++
        val r = reservation
        reservation = null
        activeCallback = null
        r?.let { runCatching { it.close() } }
    }

    private companion object {
        const val TAG = "Hotspot"
        const val START_TIMEOUT_MS = 20_000L
    }
}
