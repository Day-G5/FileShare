package com.dextral.fileshare.transfer.client

import com.dextral.fileshare.transfer.protocol.Hashing
import com.dextral.fileshare.transfer.protocol.Hashing.toHex
import com.dextral.fileshare.transfer.protocol.Manifest
import com.dextral.fileshare.transfer.protocol.ManifestItem
import com.dextral.fileshare.transfer.protocol.Protocol
import com.dextral.fileshare.transfer.protocol.RangeSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

class TransferException(message: String, cause: Throwable? = null) : IOException(message, cause)
class IntegrityException(message: String) : IOException(message)

/**
 * HTTP client used by the receiving phone.
 *
 * [opener] lets the Android layer route connections through a specific [android.net.Network]
 * (the sender's hotspot) via `network.openConnection(url)`. Tests use the default.
 */
class TransferClient(
    baseUrl: String,
    private val token: String,
    private val opener: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
    private val retryDelayMs: Long = 1_000,
) {
    private val base = baseUrl.trimEnd('/')

    private fun url(path: String, extra: String = ""): URL =
        URL("$base$path?${Protocol.TOKEN_PARAM}=${URLEncoder.encode(token, "UTF-8")}$extra")

    private fun open(u: URL, method: String = "GET"): HttpURLConnection = opener(u).apply {
        requestMethod = method
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        useCaches = false
        instanceFollowRedirects = false
        setRequestProperty(Protocol.TOKEN_HEADER, token)
        setRequestProperty("Accept-Encoding", "identity")
    }

    suspend fun fetchManifest(): Manifest = withContext(Dispatchers.IO) {
        val conn = open(url(Protocol.PATH_MANIFEST))
        try {
            val code = conn.responseCode
            if (code == 401) throw TransferException("Sender rejected the session token")
            if (code != 200) throw TransferException("Manifest request failed: HTTP $code")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            Protocol.json.decodeFromString(Manifest.serializer(), body)
        } finally {
            conn.disconnect()
        }
    }

    suspend fun ack(id: String) = post(Protocol.PATH_ACK + enc(id))

    /** Tells the sender this receiver has finished with the manifest. */
    suspend fun done() = post(Protocol.PATH_DONE)

    private suspend fun post(path: String) = withContext(Dispatchers.IO) {
        val conn = open(url(path), "POST")
        try {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(0)
            conn.outputStream.close()
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code for $path")
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /**
     * Downloads [item] into [partFile], resuming from whatever is already there, retrying on
     * network errors, and verifying SHA-256 at the end. Returns [partFile] when verified.
     *
     * [onProgress] receives the number of bytes of the item now on disk.
     */
    suspend fun download(
        item: ManifestItem,
        partFile: File,
        maxConsecutiveFailures: Int = 6,
        onProgress: (Long) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        partFile.parentFile?.mkdirs()
        val digest = Hashing.newDigest()
        var hashed = 0L
        var failures = 0
        var integrityRestarts = 0

        while (true) {
            coroutineContext.ensureActive()
            if (partFile.exists() && partFile.length() > item.size) partFile.delete()
            val have = if (partFile.exists()) partFile.length() else 0L
            if (hashed != have) {
                digest.reset()
                hashed = hashPrefix(partFile, have, digest)
            }
            onProgress(have)

            if (have == item.size) {
                val actual = (digest.clone() as MessageDigest).digest().toHex()
                if (actual.equals(item.sha256, ignoreCase = true)) return@withContext partFile
                // Corrupt partial data (e.g. sender file changed). Start over once.
                partFile.delete()
                digest.reset()
                hashed = 0
                if (++integrityRestarts > 1) throw IntegrityException("Checksum mismatch for ${item.name}")
                continue
            }

            var progressed = false
            try {
                val written = fetchRange(item, partFile, have, digest, onProgress)
                // digest now covers exactly the file contents (fetchRange resets it on a 200 restart).
                hashed = partFile.length()
                progressed = written > 0
            } catch (e: IntegrityException) {
                throw e
            } catch (e: TransferException) {
                throw e
            } catch (e: IOException) {
                // Network hiccup. Resynchronise hash state with what's actually on disk next loop.
                hashed = -1
                if (++failures >= maxConsecutiveFailures) {
                    throw TransferException("Connection lost while receiving ${item.name}", e)
                }
                delay(retryDelayMs * failures)
                continue
            }
            if (progressed) failures = 0
        }
        @Suppress("UNREACHABLE_CODE")
        partFile
    }

    /** Tries each candidate base URL and returns a client for the first that serves the manifest. */
    companion object Discovery {
        private const val BUFFER = 64 * 1024

        /**
         * Logs in with the short code shown on the sender (no-QR path). Returns the session token,
         * or throws [TransferException] for a wrong code / lockout, [IOException] if unreachable.
         */
        suspend fun loginWithCode(
            baseUrl: String,
            code: String,
            opener: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
        ): String = withContext(Dispatchers.IO) {
            val conn = opener(URL(baseUrl.trimEnd('/') + Protocol.PATH_LOGIN)).apply {
                requestMethod = "POST"
                connectTimeout = 4_000
                readTimeout = 10_000
                useCaches = false
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                val body = """{"pin":"${code.filter(Char::isDigit)}"}""".toByteArray()
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
                val status = conn.responseCode
                val text = (if (status < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                when {
                    status == 200 -> Regex(""""token"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
                        ?: throw TransferException("This sender needs an update to accept codes")
                    status == 401 -> throw TransferException("Wrong code")
                    status == 429 -> throw TransferException("Too many wrong codes. Wait a minute and try again.")
                    status == 403 -> throw TransferException("Code login is turned off on the sender. Restart sharing there.")
                    else -> throw IOException("HTTP $status")
                }
            } finally {
                conn.disconnect()
            }
        }

        suspend fun connectFirst(
            baseUrls: List<String>,
            token: String,
            opener: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
            attempts: Int = 3,
            retryDelayMs: Long = 1_500,
        ): Pair<TransferClient, Manifest> {
            var last: Exception? = null
            repeat(attempts) { attempt ->
                for (base in baseUrls) {
                    val client = TransferClient(base, token, opener, connectTimeoutMs = 4_000)
                    try {
                        return client to client.fetchManifest()
                    } catch (e: TransferException) {
                        throw e
                    } catch (e: IOException) {
                        last = e
                    }
                }
                if (attempt < attempts - 1) delay(retryDelayMs)
            }
            throw TransferException("Couldn't reach the sender", last)
        }
    }

    /** Returns bytes appended. Updates [digest] with exactly the bytes written. */
    private suspend fun fetchRange(
        item: ManifestItem,
        partFile: File,
        offset: Long,
        digest: MessageDigest,
        onProgress: (Long) -> Unit,
    ): Long {
        val conn = open(url(Protocol.PATH_FILE + enc(item.id)))
        if (offset > 0) conn.setRequestProperty("Range", "bytes=$offset-")
        try {
            val code = conn.responseCode
            val append: Boolean = when (code) {
                206 -> {
                    val start = RangeSpec.parseContentRangeStart(conn.getHeaderField("Content-Range"))
                    if (start != offset) throw IOException("Unexpected Content-Range start $start, wanted $offset")
                    true
                }
                200 -> false
                401 -> throw TransferException("Sender rejected the session token")
                404 -> throw TransferException("Sender no longer offers ${item.name}")
                409 -> throw IntegrityException("${item.name} changed on the sender")
                416 -> {
                    // We think we have more than exists. Throw away and restart.
                    partFile.delete()
                    throw IOException("Range not satisfiable, restarting")
                }
                else -> throw IOException("HTTP $code for ${item.name}")
            }
            if (!append) {
                digest.reset()
            }
            var written = 0L
            var position = if (append) offset else 0L
            conn.inputStream.use { input ->
                FileOutputStream(partFile, append).use { out ->
                    val buf = ByteArray(BUFFER)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (position + n > item.size) throw IntegrityException("${item.name} is larger than announced")
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        written += n
                        position += n
                        onProgress(position)
                    }
                }
            }
            if (position < item.size) throw IOException("Stream ended early at $position/${item.size}")
            return written
        } finally {
            conn.disconnect()
        }
    }

    private fun hashPrefix(file: File, length: Long, digest: MessageDigest): Long {
        if (length == 0L || !file.exists()) return 0
        var total = 0L
        file.inputStream().use { input ->
            val buf = ByteArray(BUFFER)
            while (total < length) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), length - total).toInt())
                if (n < 0) break
                digest.update(buf, 0, n)
                total += n
            }
        }
        return total
    }
}
