package com.dextral.fileshare.transfer.net

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log

/**
 * Timing log for each connect phase, all under one tag so a failing run can be captured with
 * `adb logcat -s FSConnect`. Times are milliseconds since the current session started.
 * Never logs passwords or tokens.
 */
object ConnectLog {
    const val TAG = "FSConnect"

    @Volatile
    private var t0 = SystemClock.elapsedRealtime()

    fun start(what: String, context: Context) {
        t0 = SystemClock.elapsedRealtime()
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val fiveGhz = runCatching { wifi?.is5GHzBandSupported }.getOrNull()
        val p2p = runCatching { wifi?.isP2pSupported }.getOrNull()
        Log.i(
            TAG,
            "[+0ms] $what | device=${Build.MANUFACTURER} ${Build.MODEL} sdk=${Build.VERSION.SDK_INT} " +
                "wifiOn=${wifi?.isWifiEnabled} 5GHz=$fiveGhz p2p=$p2p",
        )
    }

    fun mark(what: String) {
        Log.i(TAG, "[+${SystemClock.elapsedRealtime() - t0}ms] $what")
    }
}
