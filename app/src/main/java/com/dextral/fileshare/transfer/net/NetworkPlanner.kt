package com.dextral.fileshare.transfer.net

/** How a sending session is reachable. */
enum class NetworkMode {
    /** Serve on the Wi-Fi network the phone is already on; the other device joins the same Wi-Fi. */
    WIFI,
    /** Start a local-only hotspot that the other device joins. */
    HOTSPOT,
}

/** Snapshot of the phone's own Wi-Fi connection, for the mode picker. */
data class CurrentWifi(val connected: Boolean, val name: String?)

object NetworkPlanner {
    /** Default when the user hasn't chosen: current Wi-Fi if connected, else a hotspot. */
    fun defaultMode(onWifi: Boolean): NetworkMode = if (onWifi) NetworkMode.WIFI else NetworkMode.HOTSPOT

    /**
     * Modes to try, in order. The requested (or default) mode first, the other as fallback;
     * WIFI is never attempted when the phone isn't on Wi-Fi.
     */
    fun attemptOrder(requested: NetworkMode?, onWifi: Boolean): List<NetworkMode> {
        val first = requested ?: defaultMode(onWifi)
        return listOf(first, if (first == NetworkMode.WIFI) NetworkMode.HOTSPOT else NetworkMode.WIFI)
            .filter { it != NetworkMode.WIFI || onWifi }
    }
}
