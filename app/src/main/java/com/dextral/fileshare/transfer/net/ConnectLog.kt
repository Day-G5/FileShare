package com.dextral.fileshare.transfer.net

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log

/**
 * Timing log for each connect phase, all under one tag so a failing run can be captured with
 * `adb logcat -s FSConnect`. Times are milliseconds since the current session started.
 * Never logs passwords or tokens, and only FileShare's own network names ([ssid]).
 *
 * Also kept in memory and in a small file (last [MAX_LINES] lines, survives the app being closed),
 * so testers without a cable can send it from the app ("Share connection log").
 */
object ConnectLog {
    const val TAG = "FSConnect"
    private const val MAX_LINES = 400

    private val lines = ArrayDeque<String>()
    private var file: java.io.File? = null

    /** Call once from Application.onCreate. */
    fun init(context: Context) {
        val f = java.io.File(context.filesDir, "connect-log.txt")
        file = f
        synchronized(lines) {
            runCatching { f.readLines().takeLast(MAX_LINES) }.getOrNull()?.let { lines.addAll(it) }
        }
    }

    /** The log as plain text, oldest first. */
    fun text(): String = synchronized(lines) { lines.joinToString("\n") }

    /** Network names that aren't FileShare's (a tester's home Wi-Fi, say) are hidden. */
    fun ssid(name: String?): String = when {
        name.isNullOrEmpty() -> "-"
        name.startsWith("DIRECT-") -> name
        else -> "<other network>"
    }

    private fun record(line: String) {
        val stamped = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + " " + line
        synchronized(lines) {
            lines.addLast(stamped)
            val trimmed = lines.size > MAX_LINES
            while (lines.size > MAX_LINES) lines.removeFirst()
            val f = file ?: return
            runCatching { if (trimmed && lines.size % 50 == 0) f.writeText(lines.joinToString("\n", postfix = "\n")) else f.appendText(stamped + "\n") }
        }
    }

    @Volatile
    private var t0 = SystemClock.elapsedRealtime()

    fun start(what: String, context: Context) {
        t0 = SystemClock.elapsedRealtime()
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val fiveGhz = runCatching { wifi?.is5GHzBandSupported }.getOrNull()
        val p2p = runCatching { wifi?.isP2pSupported }.getOrNull()
        val line = "[+0ms] $what | device=${Build.MANUFACTURER} ${Build.MODEL} sdk=${Build.VERSION.SDK_INT} " +
            "wifiOn=${wifi?.isWifiEnabled} 5GHz=$fiveGhz p2p=$p2p"
        Log.i(TAG, line)
        record("---- session ----")
        record(line)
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
        val line = "[+${SystemClock.elapsedRealtime() - t0}ms] $what"
        Log.i(TAG, line)
        record(line)
    }
}
