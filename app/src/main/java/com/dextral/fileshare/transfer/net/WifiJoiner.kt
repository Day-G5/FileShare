package com.dextral.fileshare.transfer.net

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import com.dextral.fileshare.transfer.protocol.QrPayload
import com.dextral.fileshare.transfer.protocol.WifiSecurity
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume

class WifiJoinException(message: String) : Exception(message)

/**
 * Joins the sender's hotspot and binds this process to it so all sockets go there
 * (the hotspot has no internet, so Android would otherwise keep routing via mobile data).
 */
class WifiJoiner(context: Context) {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private val wifi = appContext.getSystemService(WifiManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var legacyNetworkId: Int = -1

    var network: Network? = null
        private set

    suspend fun join(qr: QrPayload, timeoutMs: Long = 60_000): Network {
        require(qr.needsWifiJoin)
        leave()
        ConnectLog.mark("wifi join requested ssid=${ConnectLog.ssid(qr.ssid)} sec=${qr.security} api=${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "specifier" else "legacy"}")
        val net = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) joinWithSpecifier(qr, timeoutMs) else joinLegacy(qr, timeoutMs)
        ConnectLog.mark("wifi network available")
        val bound = connectivity.bindProcessToNetwork(net)
        ConnectLog.mark("bindProcessToNetwork=$bound")
        network = net
        return net
    }

    @SuppressLint("MissingPermission")
    private suspend fun joinWithSpecifier(qr: QrPayload, timeoutMs: Long): Network {
        val spec = WifiNetworkSpecifier.Builder().setSsid(qr.ssid!!).apply {
            when (qr.security) {
                WifiSecurity.WPA3 -> setWpa3Passphrase(qr.password.orEmpty())
                WifiSecurity.WPA2 -> setWpa2Passphrase(qr.password.orEmpty())
                WifiSecurity.OPEN, WifiSecurity.NONE -> Unit
            }
        }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        return awaitNetwork(timeoutMs) { cb -> connectivity.requestNetwork(request, cb) }
    }

    /** Android 8/9: WifiNetworkSpecifier doesn't exist; the old WifiConfiguration API still works there. */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private suspend fun joinLegacy(qr: QrPayload, timeoutMs: Long): Network {
        val config = WifiConfiguration().apply {
            SSID = "\"${qr.ssid}\""
            if (qr.security == WifiSecurity.OPEN) {
                allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
            } else {
                preSharedKey = "\"${qr.password}\""
            }
        }
        if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true
        val id = wifi.addNetwork(config)
        if (id == -1) throw WifiJoinException("Couldn't add the sender's Wi-Fi network")
        legacyNetworkId = id
        wifi.disconnect()
        wifi.enableNetwork(id, true)
        wifi.reconnect()
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        val wanted = "\"${qr.ssid}\""
        return awaitNetwork(timeoutMs, accept = { wifi.connectionInfo?.ssid == wanted }) { cb ->
            connectivity.registerNetworkCallback(request, cb)
        }
    }

    private suspend fun awaitNetwork(
        timeoutMs: Long,
        accept: (Network) -> Boolean = { true },
        register: (ConnectivityManager.NetworkCallback) -> Unit,
    ): Network = try {
        withTimeout(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: Network) {
                        if (cont.isActive && accept(n)) cont.resume(n)
                    }

                    override fun onUnavailable() {
                        ConnectLog.mark("wifi request onUnavailable (declined, not found, or timed out by system)")
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(WifiJoinException("Connection to the sender's Wi-Fi was declined or failed")))
                        }
                    }

                    override fun onLost(n: Network) {
                        if (network == n) connectivity.bindProcessToNetwork(null)
                    }
                }
                callback = cb
                register(cb)
            }
        }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        ConnectLog.mark("wifi join timed out after ${timeoutMs}ms")
        leave()
        throw WifiJoinException("Timed out joining the sender's Wi-Fi")
    } catch (e: WifiJoinException) {
        leave()
        throw e
    } catch (e: kotlinx.coroutines.CancellationException) {
        leave()
        throw e
    }

    /** Unbinds, releases the network request, and forgets the legacy network. Safe to call repeatedly. */
    @Suppress("DEPRECATION")
    fun leave() {
        connectivity.bindProcessToNetwork(null)
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
        network = null
        if (legacyNetworkId != -1) {
            runCatching {
                wifi.removeNetwork(legacyNetworkId)
                wifi.reconnect()
            }
            legacyNetworkId = -1
        }
    }
}
