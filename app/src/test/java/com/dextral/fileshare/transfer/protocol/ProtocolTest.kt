package com.dextral.fileshare.transfer.protocol

import com.dextral.fileshare.transfer.net.IfaceAddress
import com.dextral.fileshare.transfer.net.NetworkAddresses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrPayloadTest {
    @Test
    fun roundTripsSpecialCharacters() {
        val p = QrPayload(
            ssid = "AndroidShare_1234 é&=?",
            password = "p@ss word&x=1%",
            security = WifiSecurity.WPA3,
            hosts = listOf("192.168.43.1", "10.0.0.5"),
            port = 8765,
            token = "abc123",
            senderName = "Pixel 9 & co",
        )
        assertEquals(p, QrPayload.decode(p.encode()))
    }

    @Test
    fun lanModeHasNoSsid() {
        val p = QrPayload(null, null, WifiSecurity.NONE, listOf("192.168.1.20"), 8765, "tok")
        val d = QrPayload.decode(p.encode())!!
        assertFalse(d.needsWifiJoin)
        assertEquals(listOf("http://192.168.1.20:8765"), d.baseUrls())
        assertFalse(d.viaP2p)
    }

    @Test
    fun wifiJoinQrEscapes() {
        assertEquals("WIFI:T:WPA;S:DIRECT-FS-FileShare;P:12345678;;", QrPayload.wifiJoinQr("DIRECT-FS-FileShare", "12345678"))
        assertEquals("WIFI:T:WPA;S:a\\;b;P:p\\:w\\\\x;;", QrPayload.wifiJoinQr("a;b", "p:w\\x"))
        assertEquals("WIFI:T:nopass;S:open;;", QrPayload.wifiJoinQr("open", null))
    }

    @Test
    fun wifiDirectFlagRoundTrips() {
        val p = QrPayload("DIRECT-FS-ab12", "secretpass", WifiSecurity.WPA2, listOf("192.168.49.1"), 8765, "tok", viaP2p = true)
        val d = QrPayload.decode(p.encode())!!
        assertEquals(true, d.viaP2p)
        assertFalse(d.band5)
        assertEquals(true, QrPayload.decode(p.copy(band5 = true).encode())!!.band5)
        assertEquals("DIRECT-FS-ab12", d.ssid)
        assertEquals(true, d.needsWifiJoin)
    }

    @Test
    fun rejectsForeignOrBrokenCodes() {
        assertNull(QrPayload.decode("https://example.com"))
        assertNull(QrPayload.decode("WIFI:S:foo;P:bar;;"))
        assertNull(QrPayload.decode("fileshare://v1?h=192.168.0.1&o=80")) // no token
        assertNull(QrPayload.decode("fileshare://v1?h=192.168.0.1&o=99999&t=x")) // bad port
        assertNull(QrPayload.decode("fileshare://v1?h=not-an-ip&o=80&t=x"))
    }

    @Test
    fun dropsInvalidHostsButKeepsValid() {
        val d = QrPayload.decode("fileshare://v1?h=999.1.1.1,192.168.4.1&o=80&t=x")!!
        assertEquals(listOf("192.168.4.1"), d.hosts)
    }
}

class RangeSpecTest {
    @Test
    fun parsesForms() {
        assertEquals(RangeResult.Full, RangeSpec.parse(null, 100))
        assertEquals(RangeResult.Partial(10, 99), RangeSpec.parse("bytes=10-", 100))
        assertEquals(RangeResult.Partial(10, 19), RangeSpec.parse("bytes=10-19", 100))
        assertEquals(RangeResult.Partial(90, 99), RangeSpec.parse("bytes=-10", 100))
        assertEquals(RangeResult.Partial(0, 99), RangeSpec.parse("bytes=-1000", 100))
        assertEquals(RangeResult.Partial(50, 99), RangeSpec.parse("bytes=50-5000", 100))
    }

    @Test
    fun unsatisfiableAndIgnored() {
        assertEquals(RangeResult.Unsatisfiable, RangeSpec.parse("bytes=100-", 100))
        assertEquals(RangeResult.Unsatisfiable, RangeSpec.parse("bytes=-0", 100))
        assertEquals(RangeResult.Full, RangeSpec.parse("bytes=0-1,5-6", 100))
        assertEquals(RangeResult.Full, RangeSpec.parse("items=0-5", 100))
        assertEquals(RangeResult.Full, RangeSpec.parse("bytes=abc-", 100))
        assertEquals(RangeResult.Full, RangeSpec.parse("bytes=20-10", 100))
    }

    @Test
    fun contentRangeRoundTrip() {
        assertEquals("bytes 5-9/10", RangeSpec.contentRange(5, 9, 10))
        assertEquals(5L, RangeSpec.parseContentRangeStart("bytes 5-9/10"))
        assertNull(RangeSpec.parseContentRangeStart("garbage"))
    }
}

class SecurityTest {
    @Test
    fun tokensAreRandomAndComparedExactly() {
        val a = Tokens.generate()
        val b = Tokens.generate()
        assertEquals(24, a.length)
        assertTrue(a != b)
        assertTrue(Tokens.matches(a, a))
        assertFalse(Tokens.matches(a, b))
        assertFalse(Tokens.matches(a, null))
        assertFalse(Tokens.matches(a, a.dropLast(1)))
    }

    @Test
    fun sha256KnownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Hashing.sha256("abc".byteInputStream()),
        )
    }
}

class FileNamesTest {
    @Test
    fun sanitizes() {
        assertEquals("passwd", FileNames.sanitize("../../etc/passwd"))
        assertEquals("evil.txt", FileNames.sanitize("C:\\Windows\\evil.txt"))
        assertEquals("a_b_c.txt", FileNames.sanitize("a:b*c.txt"))
        assertEquals("hidden", FileNames.sanitize(".hidden"))
        assertEquals("file", FileNames.sanitize("   "))
        assertEquals("file", FileNames.sanitize(null))
        val long = FileNames.sanitize("x".repeat(300) + ".jpeg")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".jpeg"))
    }

    @Test
    fun counter() {
        assertEquals("a (2).jpg", FileNames.withCounter("a.jpg", 2))
        assertEquals("README (1)", FileNames.withCounter("README", 1))
    }
}

class NetworkAddressesTest {
    @Test
    fun prefersHotspotInterfaceOverStationAndCellular() {
        val all = listOf(
            IfaceAddress("rmnet_data0", "10.12.0.4"),
            IfaceAddress("wlan0", "192.168.1.23"),
            IfaceAddress("wlan1", "192.168.88.1"),
            IfaceAddress("ap0", "192.168.43.1"),
            IfaceAddress("p2p0", "192.168.49.1"),
        )
        val ranked = NetworkAddresses.rankHotspotCandidates(all, stationAddress = "192.168.1.23")
        assertEquals("192.168.43.1", ranked.first())
        assertEquals("192.168.88.1", ranked[1])
        assertFalse(ranked.contains("192.168.1.23"))
        assertFalse(ranked.contains("10.12.0.4"))
    }

    @Test
    fun tetheringOnlyFromApInterfaces() {
        val all = listOf(
            IfaceAddress("wlan0", "192.168.1.23"),
            IfaceAddress("p2p0", "192.168.49.1"),
            IfaceAddress("swlan0", "192.168.43.1"),
            IfaceAddress("rmnet0", "10.12.0.4"),
        )
        assertEquals(listOf("192.168.43.1"), NetworkAddresses.tetheringCandidates(all))
    }

    @Test
    fun lanPutsStationFirst() {
        val all = listOf(IfaceAddress("eth0", "10.0.0.9"), IfaceAddress("wlan0", "192.168.1.23"))
        assertEquals(listOf("192.168.1.23", "10.0.0.9"), NetworkAddresses.rankLanCandidates(all, "192.168.1.23"))
    }

    @Test
    fun privateRanges() {
        assertTrue(NetworkAddresses.isPrivate("172.20.1.1"))
        assertFalse(NetworkAddresses.isPrivate("172.32.1.1"))
        assertFalse(NetworkAddresses.isPrivate("8.8.8.8"))
    }
}
