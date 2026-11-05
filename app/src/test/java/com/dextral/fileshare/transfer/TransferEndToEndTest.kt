package com.dextral.fileshare.transfer

import com.dextral.fileshare.transfer.client.IntegrityException
import com.dextral.fileshare.transfer.client.TransferClient
import com.dextral.fileshare.transfer.client.TransferException
import com.dextral.fileshare.transfer.protocol.Hashing
import com.dextral.fileshare.transfer.protocol.Protocol
import com.dextral.fileshare.transfer.server.ServedItem
import com.dextral.fileshare.transfer.server.ServerListener
import com.dextral.fileshare.transfer.server.ShareSource
import com.dextral.fileshare.transfer.server.TransferServer
import com.dextral.fileshare.transfer.server.UploadHandler
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** In-memory source; can be told to die after N bytes on its first K opens to simulate drops. */
private class BytesSource(
    override val name: String,
    val data: ByteArray,
    override val mime: String = "application/octet-stream",
    private val failAfter: Int = -1,
    private val failingOpens: Int = 0,
) : ShareSource {
    val opens = AtomicInteger(0)
    val offsets: MutableList<Long> = Collections.synchronizedList(ArrayList())
    override val size: Long get() = data.size.toLong()

    override fun open(offset: Long): InputStream {
        offsets += offset
        val n = opens.getAndIncrement()
        val base = data.inputStream(offset.toInt(), data.size - offset.toInt())
        if (failAfter < 0 || n >= failingOpens) return base
        return object : InputStream() {
            var served = 0
            override fun read(): Int {
                if (served >= failAfter) throw IOException("simulated drop")
                served++
                return base.read()
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (served >= failAfter) throw IOException("simulated drop")
                val r = base.read(b, off, minOf(len, failAfter - served))
                if (r > 0) served += r
                return r
            }
        }
    }
}

class TransferEndToEndTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val token = "test-token-123"
    private lateinit var server: TransferServer
    private val acks = CopyOnWriteArrayList<String>()
    private val fullyServed = CopyOnWriteArrayList<String>()
    private val dones = CopyOnWriteArrayList<String>()
    private val uploads = CopyOnWriteArrayList<Pair<String, ByteArray>>()

    private val small = BytesSource("hello.txt", "hello world".toByteArray(), "text/plain")
    private val big = BytesSource("video.mp4", Random(1).nextBytes(3 * 1024 * 1024 + 17))
    private val flaky = BytesSource("flaky.bin", Random(2).nextBytes(1024 * 1024), failAfter = 300_000, failingOpens = 2)
    private val empty = BytesSource("empty.dat", ByteArray(0))

    private fun item(id: String, s: BytesSource, sha: String = Hashing.sha256(s.data.inputStream())) = ServedItem(id, s, sha)

    @Before
    fun setUp() {
        server = TransferServer(
            token = token,
            senderName = "Test Phone",
            items = listOf(
                item("a", small), item("b", big), item("c", flaky), item("e", empty),
                item("bad", BytesSource("corrupt.bin", ByteArray(1000) { 7 }), sha = "00".repeat(32)),
            ),
            listener = object : ServerListener {
                override fun onAck(id: String, remote: String) { acks += id }
                override fun onItemServedFully(id: String) { fullyServed += id }
                override fun onDone(remote: String) { dones += remote }
            },
            uploadHandler = UploadHandler { name, _, _, body, onProgress ->
                val bytes = body.readBytes()
                onProgress(bytes.size.toLong())
                uploads += name to bytes
                "content://test/$name"
            },
            webPage = { "<html>page</html>".toByteArray() },
            preferredPort = 0,
        )
        server.start()
    }

    @After
    fun tearDown() = server.stop()

    private val base get() = "http://127.0.0.1:${server.port}"
    private fun client() = TransferClient(base, token, retryDelayMs = 10)

    private fun raw(path: String, method: String = "GET", headers: Map<String, String> = emptyMap(), body: ByteArray? = null): Pair<Int, ByteArray> {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
        }
        val code = c.responseCode
        val bytes = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        c.disconnect()
        return code to bytes
    }

    @Test
    fun everyEndpointRequiresToken() {
        assertEquals(401, raw(Protocol.PATH_MANIFEST).first)
        assertEquals(401, raw(Protocol.PATH_FILE + "a").first)
        assertEquals(401, raw("/").first)
        assertEquals(401, raw(Protocol.PATH_MANIFEST + "?t=wrong").first)
        assertEquals(401, raw(Protocol.PATH_ACK + "a", "POST").first)
        assertEquals(200, raw(Protocol.PATH_MANIFEST + "?t=$token").first)
        assertEquals(200, raw(Protocol.PATH_MANIFEST, headers = mapOf(Protocol.TOKEN_HEADER to token)).first)
        assertTrue(String(raw("/?t=$token").second).contains("page"))
    }

    @Test
    fun manifestListsItems() = runBlocking {
        val m = client().fetchManifest()
        assertEquals("Test Phone", m.sender)
        assertEquals(listOf("a", "b", "c", "e", "bad"), m.items.map { it.id })
        assertEquals(big.size, m.items[1].size)
        assertEquals(Hashing.sha256(big.data.inputStream()), m.items[1].sha256)
        assertTrue(m.acceptsUploads)
    }

    @Test
    fun downloadsAndVerifies() = runBlocking {
        val c = client()
        val m = c.fetchManifest()
        val progress = ArrayList<Long>()
        val out = c.download(m.items[1], tmp.root.resolve("b.part")) { progress += it }
        assertArrayEquals(big.data, out.readBytes())
        assertEquals(big.size, progress.last())
        assertTrue("progress is monotonic", progress.zipWithNext().all { (x, y) -> y >= x })
        assertTrue(fullyServed.contains("b"))
        c.ack("b")
        assertEquals(listOf("b"), acks.toList())
    }

    @Test
    fun resumesFromExistingPartialFile() = runBlocking {
        val c = client()
        val item = c.fetchManifest().items[1]
        val part = tmp.root.resolve("b.part")
        part.writeBytes(big.data.copyOfRange(0, 1_000_000))
        val out = c.download(item, part)
        assertArrayEquals(big.data, out.readBytes())
        assertEquals("only the missing tail was requested", listOf(1_000_000L), big.offsets.toList())
    }

    @Test
    fun retriesAndResumesAfterConnectionDrops() = runBlocking {
        val c = client()
        val item = c.fetchManifest().items[2]
        val out = c.download(item, tmp.root.resolve("c.part"))
        assertArrayEquals(flaky.data, out.readBytes())
        assertEquals(3, flaky.opens.get())
        // Each retry continued from where the previous attempt stopped (not from zero).
        assertEquals(0L, flaky.offsets[0])
        assertTrue(flaky.offsets[1] > 0)
        assertTrue(flaky.offsets[2] > flaky.offsets[1])
    }

    @Test
    fun corruptPartialIsDiscardedAndRedownloaded() = runBlocking {
        val c = client()
        val item = c.fetchManifest().items[0]
        val part = tmp.root.resolve("a.part")
        part.writeBytes("HELLO".toByteArray()) // wrong prefix; size < total so client resumes, then hash fails
        val out = c.download(item, part)
        assertArrayEquals(small.data, out.readBytes())
    }

    @Test
    fun oversizedPartialIsDiscarded() = runBlocking {
        val c = client()
        val item = c.fetchManifest().items[0]
        val part = tmp.root.resolve("a.part")
        part.writeBytes(ByteArray(500))
        assertArrayEquals(small.data, c.download(item, part).readBytes())
    }

    @Test
    fun checksumMismatchIsReported() = runBlocking {
        val c = client()
        val item = c.fetchManifest().items.first { it.id == "bad" }
        try {
            c.download(item, tmp.root.resolve("bad.part"))
            fail("expected IntegrityException")
        } catch (e: IntegrityException) {
            // expected
        }
    }

    @Test
    fun emptyFileWorks() = runBlocking {
        val c = client()
        val item = c.fetchManifest().items.first { it.id == "e" }
        assertEquals(0L, c.download(item, tmp.root.resolve("e.part")).length())
    }

    @Test
    fun rangeRequestsReturn206() {
        val (code, body) = raw(Protocol.PATH_FILE + "a?t=$token", headers = mapOf("Range" to "bytes=6-"))
        assertEquals(206, code)
        assertEquals("world", String(body))
        assertEquals(416, raw(Protocol.PATH_FILE + "a?t=$token", headers = mapOf("Range" to "bytes=999-")).first)
        assertEquals(404, raw(Protocol.PATH_FILE + "nope?t=$token").first)
    }

    @Test
    fun uploadsRawBody() {
        val payload = Random(3).nextBytes(200_000)
        val (code, _) = raw(
            Protocol.PATH_UPLOAD + "?t=$token&name=" + "..%2F..%2Fsecret%20notes.txt",
            "POST",
            headers = mapOf("Content-Type" to "text/plain"),
            body = payload,
        )
        assertEquals(200, code)
        assertEquals("secret notes.txt", uploads.single().first)
        assertArrayEquals(payload, uploads.single().second)
    }

    @Test
    fun watchdogRestartIsNoOpWhenAliveAndRefusedAfterStop() {
        assertTrue(server.restartIfDead())
        val port = server.port
        assertEquals(200, raw(Protocol.PATH_MANIFEST + "?t=$token").first)
        server.stop()
        assertEquals(false, server.restartIfDead())
        // A fresh server can take the same port right away (no lingering bound socket).
        val again = TransferServer(token, "x", emptyList(), preferredPort = port)
        again.start()
        try {
            assertEquals(port, again.port)
        } finally {
            again.stop()
        }
    }

    @Test
    fun itemsAddedWhileRunningAppearInManifest() = runBlocking {
        val c = client()
        val before = c.fetchManifest()
        val extra = BytesSource("later.txt", "sent later".toByteArray(), "text/plain")
        server.addItems(listOf(item("f99", extra)))
        val after = c.fetchManifest()
        assertTrue(after.revision > before.revision)
        assertEquals("later.txt", after.items.last().name)
        assertArrayEquals(extra.data, c.download(after.items.last(), tmp.root.resolve("l.part")).readBytes())
        try {
            server.addItems(listOf(item("f99", extra)))
            fail("duplicate id accepted")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun doneEndpointNotifiesSender() = runBlocking {
        client().done()
        assertEquals(1, dones.size)
    }

    @Test
    fun rangeTailDoesNotCountAsFullyServed() {
        raw(Protocol.PATH_FILE + "a?t=$token", headers = mapOf("Range" to "bytes=6-"))
        assertTrue(fullyServed.isEmpty())
    }

    @Test
    fun fileThatChangedSizeIsRefused() = runBlocking {
        val grower = object : ShareSource {
            var data = "abc".toByteArray()
            override val name = "grow.txt"
            override val mime = "text/plain"
            override val size get() = data.size.toLong()
            override fun open(offset: Long): InputStream = data.inputStream(offset.toInt(), data.size - offset.toInt())
        }
        val srv = TransferServer(token, "x", listOf(ServedItem("g", grower, Hashing.sha256("abc".byteInputStream()))), preferredPort = 0)
        srv.start()
        try {
            grower.data = "abcdef".toByteArray()
            val c = TransferClient("http://127.0.0.1:${srv.port}", token, retryDelayMs = 10)
            val item = c.fetchManifest().items.single()
            assertEquals(3L, item.size)
            try {
                c.download(item, tmp.root.resolve("g.part"))
                fail("expected IntegrityException")
            } catch (e: IntegrityException) {
                assertTrue(e.message!!.contains("changed"))
            }
        } finally {
            srv.stop()
        }
    }

    @Test
    fun wrongTokenFailsFastWithoutRetry() = runBlocking {
        try {
            TransferClient(base, "nope", retryDelayMs = 10).fetchManifest()
            fail("expected TransferException")
        } catch (e: TransferException) {
            assertTrue(e.message!!.contains("token"))
        }
    }

    @Test
    fun discoveryFallsThroughToReachableHost() = runBlocking {
        val (c, m) = TransferClient.connectFirst(
            listOf("http://127.0.0.1:1", base),
            token,
            attempts = 1,
        )
        assertEquals(5, m.items.size)
        val out = ByteArrayOutputStream()
        out.write(c.download(m.items[0], tmp.root.resolve("x.part")).readBytes())
        assertArrayEquals(small.data, out.toByteArray())
    }
}
