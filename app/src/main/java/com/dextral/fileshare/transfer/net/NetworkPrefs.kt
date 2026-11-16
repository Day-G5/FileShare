package com.dextral.fileshare.transfer.net

import android.content.Context
import com.dextral.fileshare.transfer.protocol.PinGate

/**
 * Remembered network settings:
 * - Share to PC's Wi-Fi Direct name/password (Android 10+), so the PC saves the network once and
 *   reconnects by itself. Android 8/9 can't set these; the system picks new ones each time.
 * - The last network mode the user picked, so we don't start a hotspot every time.
 */
class NetworkPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("network", Context.MODE_PRIVATE)

    val pcNetworkName: String get() = PC_NETWORK_NAME

    /** Created once (8 digits, easy to type on a PC) and kept until the user changes it. */
    val pcPassword: String
        get() = prefs.getString(KEY_PC_PASSWORD, null) ?: PinGate.generatePin(8).also {
            prefs.edit().putString(KEY_PC_PASSWORD, it).apply()
        }

    /** WPA2 rules: 8–63 printable ASCII characters. Returns false (and keeps the old one) if invalid. */
    fun setPcPassword(value: String): Boolean {
        if (!isValidPassword(value)) return false
        prefs.edit().putString(KEY_PC_PASSWORD, value).apply()
        return true
    }

    var lastMode: NetworkMode?
        get() = prefs.getString(KEY_LAST_MODE, null)?.let { v -> NetworkMode.entries.firstOrNull { it.name == v } }
        set(value) = prefs.edit().putString(KEY_LAST_MODE, value?.name).apply()

    companion object {
        const val PC_NETWORK_NAME = "DIRECT-FS-FileShare"
        private const val KEY_PC_PASSWORD = "pc_password"
        private const val KEY_LAST_MODE = "last_mode"

        fun isValidPassword(v: String) = v.length in 8..63 && v.all { it.code in 0x20..0x7e }
    }
}
