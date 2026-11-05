package com.dextral.fileshare.transfer

import com.dextral.fileshare.transfer.protocol.PinGate
import com.dextral.fileshare.transfer.protocol.Protocol
import com.dextral.fileshare.transfer.server.TransferServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

class PinGateTest {
    private var now = 0L
    private fun gate(maxGlobal: Int = 30) = PinGate("123456", clock = { now }, maxGlobalFailures = maxGlobal)

    @Test
    fun correctPinPasses() {
        assertEquals(PinGate.Result.Ok, gate().attempt("a", "123456"))
        assertEquals(PinGate.Result.Ok, gate().attempt("a", " 123456 "))
    }

    @Test
    fun locksAfterFiveFailuresAndDoubles() {
        val g = gate()
        repeat(4) { assertEquals(PinGate.Result.Wrong(4 - it), g.attempt("a", "000000")) }
        assertEquals(PinGate.Result.Locked(30_000), g.attempt("a", "000000"))
        // Even the right PIN is refused while locked; another IP is unaffected.
        assertTrue(g.attempt("a", "123456") is PinGate.Result.Locked)
        assertEquals(PinGate.Result.Ok, g.attempt("b", "123456"))
        now += 30_000
        repeat(4) { g.attempt("a", "1") }
        assertEquals(PinGate.Result.Locked(60_000), g.attempt("a", "1"))
        now += 60_000
        assertEquals(PinGate.Result.Ok, g.attempt("a", "123456"))
    }

    @Test
    fun globalLimitDisablesPinLogin() {
        val g = gate(maxGlobal = 6)
        repeat(5) { g.attempt("ip$it", "0") }
        assertEquals(PinGate.Result.Disabled, g.attempt("ip9", "0"))
        assertEquals(PinGate.Result.Disabled, g.attempt("ip10", "123456"))
    }

    @Test
    fun generatedPinsAreSixDigits() {
        repeat(50) { assertTrue(PinGate.generatePin().matches(Regex("\\d{6}"))) }
    }
}

class PinAuthServerTest {
    private val token = "full-token-abc"
    private lateinit var server: TransferServer

    @Before
    fun setUp() {
        server = TransferServer(token, "Phone", emptyList(), webPage = { "<html>page</html>".toByteArray() }, preferredPort = 0, pin = "424242")
        server.start()
    }

    @After
    fun tearDown() = server.stop()

    private class Resp(val code: Int, val body: String, val setCookie: String?)

    private fun call(path: String, method: String = "GET", body: String? = null, cookie: String? = null): Resp {
        val c = URL("http://127.0.0.1:${server.port}$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        cookie?.let { c.setRequestProperty("Cookie", it) }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.use { String(it.readBytes()) }.orEmpty()
        val sc = c.getHeaderField("Set-Cookie")
        c.disconnect()
        return Resp(code, text, sc)
    }

    private fun cookieOf(r: Resp) = r.setCookie!!.substringBefore(';')

    @Test
    fun pageIsPublicButDataIsNot() {
        assertEquals(200, call("/").code)
        assertNull(call("/").setCookie)
        assertEquals(401, call(Protocol.PATH_MANIFEST).code)
    }

    @Test
    fun pinLoginSetsWorkingCookie() {
        assertEquals(401, call(Protocol.PATH_LOGIN, "POST", """{"pin":"111111"}""").code)
        val ok = call(Protocol.PATH_LOGIN, "POST", """{"pin":"424242"}""")
        assertEquals(200, ok.code)
        assertTrue(ok.setCookie!!.contains("HttpOnly"))
        assertTrue(ok.setCookie.contains("SameSite=Strict"))
        assertEquals(200, call(Protocol.PATH_MANIFEST, cookie = cookieOf(ok)).code)
        assertEquals(401, call(Protocol.PATH_MANIFEST, cookie = "${Protocol.SESSION_COOKIE}=forged").code)
    }

    @Test
    fun qrLinkLogsInWithoutPin() {
        val r = call("/?t=$token")
        assertEquals(200, r.code)
        assertNotNull(r.setCookie)
        assertEquals(200, call(Protocol.PATH_MANIFEST, cookie = cookieOf(r)).code)
    }

    @Test
    fun bruteForceIsRateLimited() {
        repeat(4) { assertEquals(401, call(Protocol.PATH_LOGIN, "POST", """{"pin":"000000"}""").code) }
        val locked = call(Protocol.PATH_LOGIN, "POST", """{"pin":"000000"}""")
        assertEquals(429, locked.code)
        assertTrue(locked.body.contains("retryAfterSec"))
        assertEquals(429, call(Protocol.PATH_LOGIN, "POST", """{"pin":"424242"}""").code)
    }
}

class PortFallbackTest {
    @Test
    fun usesDefaultPortOrNextFreeOne() {
        val blocker = runCatching { ServerSocket(Protocol.DEFAULT_PORT) }.getOrNull()
        val s = TransferServer("t", "x", emptyList())
        s.start()
        try {
            if (blocker != null) {
                assertNotEquals(Protocol.DEFAULT_PORT, s.port)
                assertTrue(s.port in (Protocol.DEFAULT_PORT + 1)..(Protocol.DEFAULT_PORT + 9))
            } else {
                assertTrue(s.port > 0) // 8080 was already taken by something else on this machine
            }
        } finally {
            s.stop()
            blocker?.close()
        }
    }

    @Test
    fun shortUrlHasNoTokenOrPath() {
        assertEquals("http://192.168.1.5:8080", com.dextral.fileshare.transfer.session.TransferSessionManager.shortUrl("192.168.1.5", 8080))
        assertEquals("http://10.0.0.2", com.dextral.fileshare.transfer.session.TransferSessionManager.shortUrl("10.0.0.2", 80))
    }
}
