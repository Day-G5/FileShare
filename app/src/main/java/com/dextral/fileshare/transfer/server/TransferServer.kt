package com.dextral.fileshare.transfer.server

import com.dextral.fileshare.transfer.protocol.FileNames
import com.dextral.fileshare.transfer.protocol.Manifest
import com.dextral.fileshare.transfer.protocol.ManifestItem
import com.dextral.fileshare.transfer.protocol.Protocol
import com.dextral.fileshare.transfer.protocol.RangeResult
import com.dextral.fileshare.transfer.protocol.RangeSpec
import com.dextral.fileshare.transfer.protocol.PinGate
import com.dextral.fileshare.transfer.protocol.Tokens
import java.util.concurrent.ConcurrentHashMap
import fi.iki.elonen.NanoHTTPD
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.BindException
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

/** Receives files pushed from a browser (PC share). Returns a display location of the saved file. */
fun interface UploadHandler {
    @Throws(IOException::class)
    fun receive(name: String, size: Long, mime: String, body: InputStream, onProgress: (Long) -> Unit): String
}

/** Callbacks are invoked on NanoHTTPD worker threads. Keep them cheap and thread-safe. */
interface ServerListener {
    fun onManifestRequested(remote: String) {}

    /** "Share this app": someone started downloading FileShare's APK from the public page. */
    fun onSelfAppDownload(remote: String) {}

    /** [position] is the absolute offset in the file that has been handed to the socket. */
    fun onBytesServed(id: String, position: Long, size: Long) {}

    /** The last byte of item [id] has been sent (receiver should follow with an ack). */
    fun onItemServedFully(id: String) {}

    /** The receiver saved and verified item [id]. */
    fun onAck(id: String, remote: String) {}

    /** The receiver finished processing the manifest. */
    fun onDone(remote: String) {}

    fun onUploadProgress(uploadId: Int, name: String, bytes: Long, total: Long) {}
    fun onUploadFinished(uploadId: Int, name: String, total: Long, savedAs: String?, error: Throwable?) {}
}

/**
 * Embedded HTTP server run by the sending device. See [Protocol] for the endpoints.
 */
class TransferServer(
    private val token: String,
    private val senderName: String,
    items: List<ServedItem>,
    private val listener: ServerListener = object : ServerListener {},
    private val uploadHandler: UploadHandler? = null,
    private val webPage: (() -> ByteArray)? = null,
    preferredPort: Int = Protocol.DEFAULT_PORT,
    /** Short numeric PIN for browsers (PC share). Null disables PIN login. */
    pin: String? = null,
    /** This app's own package, served at [Protocol.PATH_SELF_APP] to bootstrap another phone. */
    private val selfApp: (() -> ShareSource?)? = null,
    /**
     * "Share this app" mode: serve ONLY a public page at `/` and `/app` plus the single APK at
     * [Protocol.PATH_SELF_APP], with no token or PIN, so any phone camera's plain http:// link works.
     */
    private val publicAppOnly: Boolean = false,
) {
    private val itemsById = ConcurrentHashMap<String, ServedItem>().apply { items.forEach { put(it.id, it) } }
    private val ordered = java.util.concurrent.CopyOnWriteArrayList(items)

    @Volatile
    private var revision = 0

    @Volatile
    private var manifestJson: String = buildManifest()

    private fun buildManifest(): String = Protocol.json.encodeToString(
        Manifest.serializer(),
        Manifest(
            sender = senderName,
            items = ordered.map {
                ManifestItem(
                    it.id, it.source.name, it.size, it.source.mime, it.sha256, it.source.group,
                    app = it.source.app, hasIcon = it.source.iconPng != null,
                )
            },
            acceptsUploads = uploadHandler != null,
            revision = revision,
        ),
    )

    /**
     * Offers more files while running (PC share: pick, send, pick more). Browsers polling the
     * manifest see them on their next poll. Ids must be unique for the server's lifetime.
     */
    @Synchronized
    fun addItems(newItems: List<ServedItem>) {
        if (newItems.isEmpty()) return
        for (it in newItems) {
            require(!itemsById.containsKey(it.id)) { "duplicate item id ${it.id}" }
        }
        newItems.forEach { itemsById[it.id] = it }
        ordered.addAll(newItems)
        revision++
        manifestJson = buildManifest()
    }
    private val uploadCounter = AtomicInteger(0)
    private val preferred = preferredPort

    @Volatile
    private var http: Http = Http(preferredPort)

    val port: Int get() = http.listeningPort

    /** Binds the preferred port (8080 by default), then the next few, then any free port. */
    fun start() {
        val first = http.configuredPort
        val candidates = if (first == 0) listOf(0) else (0 until PORT_FALLBACKS).map { first + it } + 0
        var last: java.io.IOException? = null
        for (p in candidates) {
            if (p != http.configuredPort) http = Http(p)
            try {
                http.start(SOCKET_TIMEOUT_MS, true)
                return
            } catch (e: BindException) {
                last = e
            }
        }
        throw last ?: BindException("No free port")
    }

    // ---- browser auth: short PIN -> session cookie (QR / phone clients use the full token) ----

    private val pinGate: PinGate? = pin?.let { PinGate(it) }
    private val cookieSessions: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun isAuthorized(session: NanoHTTPD.IHTTPSession): Boolean {
        val provided = session.headers[Protocol.TOKEN_HEADER.lowercase()]
            ?: session.parameters[Protocol.TOKEN_PARAM]?.firstOrNull()
        if (Tokens.matches(token, provided)) return true
        val cookie = cookieValue(session.headers["cookie"], Protocol.SESSION_COOKIE) ?: return false
        return cookieSessions.contains(cookie)
    }

    private fun newCookieSession(): String {
        val id = Tokens.generate(32)
        cookieSessions += id
        return "${Protocol.SESSION_COOKIE}=$id; Path=/; HttpOnly; SameSite=Strict"
    }

    private fun serveLogin(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val gate = pinGate ?: return json(NanoHTTPD.Response.Status.FORBIDDEN, """{"error":"disabled"}""")
        val len = session.headers["content-length"]?.toIntOrNull()?.coerceIn(0, 512) ?: 0
        val body = ByteArray(len).also { b ->
            var off = 0
            while (off < len) {
                val n = session.inputStream.read(b, off, len - off)
                if (n < 0) break
                off += n
            }
        }.toString(Charsets.UTF_8)
        val pin = Regex(""""pin"\s*:\s*"?(\d{1,12})"?""").find(body)?.groupValues?.get(1)
            ?: Regex("""(?:^|&)pin=(\d{1,12})""").find(body)?.groupValues?.get(1)
        return when (val r = gate.attempt(session.remoteIpAddress.orEmpty(), pin)) {
            // The token lets a phone that typed the code (no camera for the QR) continue like a QR client.
            PinGate.Result.Ok -> json(NanoHTTPD.Response.Status.OK, """{"ok":true,"token":"$token"}""").also { it.addHeader("Set-Cookie", newCookieSession()) }
            is PinGate.Result.Wrong -> json(NanoHTTPD.Response.Status.UNAUTHORIZED, """{"error":"wrong_pin","attemptsLeft":${r.attemptsLeft}}""")
            is PinGate.Result.Locked -> {
                val sec = (r.retryAfterMs + 999) / 1000
                json(TOO_MANY_REQUESTS, """{"error":"locked","retryAfterSec":$sec}""").also { it.addHeader("Retry-After", sec.toString()) }
            }
            PinGate.Result.Disabled -> json(NanoHTTPD.Response.Status.FORBIDDEN, """{"error":"disabled"}""")
        }
    }

    @Volatile
    private var stopped = false

    fun stop() {
        stopped = true
        http.stop()
    }

    val isAlive: Boolean get() = http.isAlive

    /**
     * Re-binds after the listening socket died (e.g. the interface went away), keeping the same
     * port when possible so URLs and QR codes already shown stay valid. No-op after [stop].
     */
    @Synchronized
    fun restartIfDead(): Boolean {
        if (stopped) return false
        if (http.isAlive) return true
        val oldPort = http.listeningPort.takeIf { it > 0 } ?: preferred
        runCatching { http.stop() }
        http = Http(oldPort)
        return try {
            start()
            true
        } catch (e: java.io.IOException) {
            false
        }
    }

    private inner class Http(val configuredPort: Int) : NanoHTTPD(null, configuredPort) {
        // Never gzip: it would switch to chunked encoding and break Content-Length/Range resume.
        override fun useGzipWhenAccepted(r: Response): Boolean = false

        override fun serve(session: IHTTPSession): Response {
            val response = try {
                route(session)
            } catch (e: Throwable) {
                // Throwable, not Exception: an OutOfMemoryError or similar in one request must
                // fail only that request instead of killing NanoHTTPD's thread and the process.
                text(Response.Status.INTERNAL_ERROR, "Server error")
            }
            // Any error on a request that may carry a body: close instead of reusing the
            // connection, so unread body bytes are never parsed as the next request.
            if (session.method != Method.GET && response.status.requestStatus >= 400) response.closeConnection(true)
            return response
        }
    }

    private fun route(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val uri = session.uri ?: "/"
        val method = session.method
        if (publicAppOnly) return servePublicApp(session, uri)
        val isPage = method == NanoHTTPD.Method.GET && (uri == Protocol.PATH_ROOT || uri == "/index.html")
        // The page itself holds no data, so it's public when PIN login is on; it asks for the PIN.
        if (isPage && pinGate != null) {
            return servePage().also { resp ->
                // Opened via the QR (?t=token): log the browser in straight away, no PIN needed.
                val t = session.parameters[Protocol.TOKEN_PARAM]?.firstOrNull()
                if (Tokens.matches(token, t)) resp.addHeader("Set-Cookie", newCookieSession())
            }
        }
        if (method == NanoHTTPD.Method.POST && uri == Protocol.PATH_LOGIN) return serveLogin(session)
        if (!isAuthorized(session)) {
            return text(NanoHTTPD.Response.Status.UNAUTHORIZED, "Missing or invalid token").also { it.closeConnection(true) }
        }
        return when {
            isPage -> servePage()
            method == NanoHTTPD.Method.GET && uri == Protocol.PATH_MANIFEST -> {
                listener.onManifestRequested(session.remoteIpAddress.orEmpty())
                NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/json", manifestJson)
                    .noCache()
            }
            (method == NanoHTTPD.Method.GET || method == NanoHTTPD.Method.HEAD) && uri.startsWith(Protocol.PATH_FILE) ->
                serveFile(uri.removePrefix(Protocol.PATH_FILE), session)
            method == NanoHTTPD.Method.GET && uri.startsWith(Protocol.PATH_ICON) -> serveIcon(uri.removePrefix(Protocol.PATH_ICON))
            (method == NanoHTTPD.Method.GET || method == NanoHTTPD.Method.HEAD) && uri == Protocol.PATH_SELF_APP -> {
                val self = selfItem() ?: return text(NanoHTTPD.Response.Status.NOT_FOUND, "Not available")
                serveItem(self, session, track = false)
            }
            method == NanoHTTPD.Method.POST && uri.startsWith(Protocol.PATH_ACK) -> {
                val id = uri.removePrefix(Protocol.PATH_ACK)
                if (itemsById.containsKey(id)) {
                    listener.onAck(id, session.remoteIpAddress.orEmpty())
                    text(NanoHTTPD.Response.Status.OK, "ok")
                } else {
                    text(NanoHTTPD.Response.Status.NOT_FOUND, "Unknown item")
                }
            }
            method == NanoHTTPD.Method.POST && uri == Protocol.PATH_DONE -> {
                listener.onDone(session.remoteIpAddress.orEmpty())
                text(NanoHTTPD.Response.Status.OK, "ok")
            }
            method == NanoHTTPD.Method.POST && uri == Protocol.PATH_UPLOAD -> serveUpload(session)
            else -> text(NanoHTTPD.Response.Status.NOT_FOUND, "Not found")
        }
    }

    private fun servePublicApp(session: NanoHTTPD.IHTTPSession, uri: String): NanoHTTPD.Response {
        val get = session.method == NanoHTTPD.Method.GET || session.method == NanoHTTPD.Method.HEAD
        val self = selfItem()?.takeIf { it.source.name.endsWith(".apk", ignoreCase = true) }
        return when {
            get && (uri == Protocol.PATH_ROOT || uri == Protocol.PATH_APP_PAGE || uri == Protocol.PATH_APP_PAGE + "/") ->
                NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "text/html; charset=utf-8", AppPage.html(self?.source?.size ?: -1))
                    .noCache()
            get && uri == Protocol.PATH_SELF_APP -> {
                if (self == null) return text(NanoHTTPD.Response.Status.NOT_FOUND, "Not available")
                if (session.method == NanoHTTPD.Method.GET && session.headers["range"] == null) {
                    listener.onSelfAppDownload(session.remoteIpAddress.orEmpty())
                }
                serveItem(self, session, track = false).also {
                    it.addHeader("Content-Disposition", "attachment; filename=\"FileShare.apk\"")
                }
            }
            else -> text(NanoHTTPD.Response.Status.NOT_FOUND, "Not found")
        }
    }

    private fun servePage(): NanoHTTPD.Response {
        val bytes = webPage?.invoke() ?: return text(NanoHTTPD.Response.Status.NOT_FOUND, "No web page")
        return NanoHTTPD.newFixedLengthResponse(
            NanoHTTPD.Response.Status.OK, "text/html; charset=utf-8", bytes.inputStream(), bytes.size.toLong(),
        ).noCache()
    }

    private fun serveIcon(id: String): NanoHTTPD.Response {
        val png = (if (id == SELF_ID) selfItem()?.source else itemsById[id]?.source)?.iconPng
            ?: return text(NanoHTTPD.Response.Status.NOT_FOUND, "No icon")
        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "image/png", png.inputStream(), png.size.toLong())
            .also { it.addHeader("Cache-Control", "max-age=3600") }
    }

    @Volatile
    private var selfCache: ServedItem? = null

    /** This app's own APK/APKS for the "Get FileShare for Android" link (built once, on demand). */
    @Synchronized
    /** Built once: a burst of icon/download requests must not each run a PackageManager lookup. */
    private fun selfItem(): ServedItem? {
        selfCache?.let { return it }
        synchronized(selfLock) {
            selfCache?.let { return it }
            if (selfMissed) return null
            val src = runCatching { selfApp?.invoke() }.getOrNull()
            if (src == null) {
                selfMissed = true
                return null
            }
            return ServedItem(SELF_ID, src, sha256 = "").also { selfCache = it }
        }
    }

    private val selfLock = Any()

    @Volatile
    private var selfMissed = false

    private fun serveFile(id: String, session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val item = itemsById[id] ?: return text(NanoHTTPD.Response.Status.NOT_FOUND, "Unknown item")
        return serveItem(item, session, track = true)
    }

    private fun serveItem(item: ServedItem, session: NanoHTTPD.IHTTPSession, track: Boolean): NanoHTTPD.Response {
        val size = item.size
        if (item.source.size != size) return text(NanoHTTPD.Response.Status.CONFLICT, "File changed since it was shared")
        val range = RangeSpec.parse(session.headers["range"], size)
        val (status, start, length) = when (range) {
            RangeResult.Full -> Triple(NanoHTTPD.Response.Status.OK, 0L, size)
            is RangeResult.Partial -> Triple(NanoHTTPD.Response.Status.PARTIAL_CONTENT, range.start, range.length)
            RangeResult.Unsatisfiable -> {
                return text(NanoHTTPD.Response.Status.RANGE_NOT_SATISFIABLE, "Range not satisfiable").also {
                    it.addHeader("Content-Range", "bytes */$size")
                }
            }
        }
        val body: InputStream = if (session.method == NanoHTTPD.Method.HEAD || length == 0L) {
            ByteArray(0).inputStream()
        } else if (track) {
            ProgressStream(item.source.open(start), item.id, start, start + length, size)
        } else {
            item.source.open(start)
        }
        val response = NanoHTTPD.newFixedLengthResponse(status, item.source.mime, body, length)
        response.addHeader("Accept-Ranges", "bytes")
        if (item.sha256.isNotEmpty()) response.addHeader("X-Content-SHA256", item.sha256)
        if (status == NanoHTTPD.Response.Status.PARTIAL_CONTENT) {
            response.addHeader("Content-Range", RangeSpec.contentRange(start, start + length - 1, size))
        }
        if ((session.parameters["dl"] != null || !track) && !publicAppOnly) {
            val enc = URLEncoder.encode(item.source.name, "UTF-8").replace("+", "%20")
            response.addHeader("Content-Disposition", "attachment; filename*=UTF-8''$enc")
        }
        if (track && size == 0L && session.method == NanoHTTPD.Method.GET) listener.onItemServedFully(item.id)
        return response
    }

    private fun serveUpload(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val handler = uploadHandler ?: return text(NanoHTTPD.Response.Status.FORBIDDEN, "Uploads disabled")
        val length = session.headers["content-length"]?.toLongOrNull()
            ?: return text(NanoHTTPD.Response.Status.BAD_REQUEST, "Content-Length required").also { it.closeConnection(true) }
        val name = FileNames.sanitize(session.parameters["name"]?.firstOrNull(), "upload")
        val mime = session.headers["content-type"]?.substringBefore(';')?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "application/octet-stream"
        val uploadId = uploadCounter.incrementAndGet()
        val body = BoundedStream(session.inputStream, length)
        return try {
            val saved = handler.receive(name, length, mime, body) { listener.onUploadProgress(uploadId, name, it, length) }
            if (body.remaining > 0) throw IOException("Upload ended early")
            listener.onUploadFinished(uploadId, name, length, saved, null)
            text(NanoHTTPD.Response.Status.OK, "saved")
        } catch (e: Exception) {
            listener.onUploadFinished(uploadId, name, length, null, e)
            text(NanoHTTPD.Response.Status.INTERNAL_ERROR, "Upload failed").also { it.closeConnection(true) }
        }
    }

    /** Reports progress as NanoHTTPD pulls bytes for the socket. */
    private inner class ProgressStream(
        input: InputStream,
        private val id: String,
        private var position: Long,
        private val end: Long,
        private val size: Long,
    ) : FilterInputStream(input) {
        private var finished = false
        private val startedAtZero = position == 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) advance(1)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) advance(n.toLong())
            return n
        }

        private fun advance(n: Long) {
            position += n
            listener.onBytesServed(id, position, size)
            // Only a whole-file download counts as "served" (not a resume tail or a range probe).
            if (!finished && startedAtZero && position >= end && end == size) {
                finished = true
                listener.onItemServedFully(id)
            }
        }
    }

    private class BoundedStream(input: InputStream, limit: Long) : FilterInputStream(input) {
        var remaining = limit
            private set

        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = super.read()
            if (b >= 0) remaining-- else throw IOException("Connection closed during upload")
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val n = super.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n < 0) throw IOException("Connection closed during upload")
            remaining -= n
            return n
        }

        override fun close() { /* never close the socket stream */ }
    }

    companion object {
        const val SOCKET_TIMEOUT_MS = 30_000
        private const val PORT_FALLBACKS = 10
        private const val SELF_ID = "self"

        private val TOO_MANY_REQUESTS = object : NanoHTTPD.Response.IStatus {
            override fun getDescription() = "429 Too Many Requests"
            override fun getRequestStatus() = 429
        }

        private fun json(status: NanoHTTPD.Response.IStatus, body: String) =
            NanoHTTPD.newFixedLengthResponse(status, "application/json", body).noCache()

        fun cookieValue(header: String?, name: String): String? =
            header?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

        private fun text(status: NanoHTTPD.Response.Status, msg: String) =
            NanoHTTPD.newFixedLengthResponse(status, NanoHTTPD.MIME_PLAINTEXT, msg)

        private fun NanoHTTPD.Response.noCache() = apply { addHeader("Cache-Control", "no-store") }
    }
}
