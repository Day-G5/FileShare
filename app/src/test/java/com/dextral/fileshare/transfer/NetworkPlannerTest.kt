package com.dextral.fileshare.transfer

import com.dextral.fileshare.transfer.net.NetworkMode.HOTSPOT
import com.dextral.fileshare.transfer.net.NetworkMode.WIFI
import com.dextral.fileshare.transfer.net.NetworkPlanner
import com.dextral.fileshare.transfer.protocol.QrPayload
import com.dextral.fileshare.transfer.protocol.WifiSecurity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NetworkPlannerTest {
    @Test
    fun defaultsToWifiWhenConnected() {
        assertEquals(WIFI, NetworkPlanner.defaultMode(onWifi = true))
        assertEquals(listOf(WIFI, HOTSPOT), NetworkPlanner.attemptOrder(null, onWifi = true))
    }

    @Test
    fun hotspotOnlyWhenNotOnWifi() {
        assertEquals(HOTSPOT, NetworkPlanner.defaultMode(onWifi = false))
        assertEquals(listOf(HOTSPOT), NetworkPlanner.attemptOrder(null, onWifi = false))
        assertEquals(listOf(HOTSPOT), NetworkPlanner.attemptOrder(WIFI, onWifi = false))
    }

    @Test
    fun explicitHotspotFallsBackToWifi() {
        assertEquals(listOf(HOTSPOT, WIFI), NetworkPlanner.attemptOrder(HOTSPOT, onWifi = true))
    }

    @Test
    fun wifiModeQrCarriesNameButNeedsNoJoin() {
        val qr = QrPayload("HomeNet", null, WifiSecurity.NONE, listOf("192.168.1.7"), 8080, "tok")
        val d = QrPayload.decode(qr.encode())!!
        assertEquals("HomeNet", d.ssid)
        assertFalse(d.needsWifiJoin)
    }
}
