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

    @Volatile
    private var transferStart = 0L

    /** First manifest served / received: the transfer clock starts here (connect time excluded). */
    fun markTransferStart() {
        transferStart = SystemClock.elapsedRealtime()
    }

    /** Average speed over the transfer, to compare 2.4 GHz and 5 GHz runs. */
    fun logRate(bytes: Long, bandMhz: Int) {
        val start = transferStart.takeIf { it > 0 } ?: return
        val sec = (SystemClock.elapsedRealtime() - start) / 1000.0
        if (sec <= 0 || bytes <= 0) return
        val mbps = bytes / 1_000_000.0 / sec
        mark("transfer done: ${"%.1f".format(bytes / 1_000_000.0)} MB in ${"%.1f".format(sec)} s = ${"%.2f".format(mbps)} MB/s, band=${if (bandMhz > 0) "$bandMhz MHz" else "unknown"}")
        transferStart = 0
    }

    fun mark(what: String) {
        Log.i(TAG, "[+${SystemClock.elapsedRealtime() - t0}ms] $what")
    }
}
