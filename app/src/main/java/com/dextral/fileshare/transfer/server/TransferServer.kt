package com.dextral.fileshare.transfer.server

import com.dextral.fileshare.transfer.protocol.FileNames
import com.dextral.fileshare.transfer.protocol.Manifest
import com.dextral.fileshare.transfer.protocol.ManifestItem
import com.dextral.fileshare.transfer.protocol.Protocol
import com.dextral.fileshare.transfer.protocol.RangeResult
import com.dextral.fileshare.transfer.protocol.RangeSpec
import com.dextral.fileshare.transfer.protocol.Tokens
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
) {
    private val itemsById = items.associateBy { it.id }
    private val manifestJson: String = Protocol.json.encodeToString(
        Manifest.serializer(),
        Manifest(
            sender = senderName,
            items = items.map {
                ManifestItem(it.id, it.source.name, it.size, it.source.mime, it.sha256, it.source.group)
            },
            acceptsUploads = uploadHandler != null,
        ),
    )
    private val uploadCounter = AtomicInteger(0)
    private val preferred = preferredPort

    @Volatile
    private var http: Http = Http(preferredPort)

    val port: Int get() = http.listeningPort

    fun start() {
        try {
            http.start(SOCKET_TIMEOUT_MS, true)
        } catch (e: BindException) {
            // Preferred port busy: let the OS pick one.
            http = Http(0)
            http.start(SOCKET_TIMEOUT_MS, true)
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

    private inner class Http(port: Int) : NanoHTTPD(null, port) {
        // Never gzip: it would switch to chunked encoding and break Content-Length/Range resume.
        override fun useGzipWhenAccepted(r: Response): Boolean = false

        override fun serve(session: IHTTPSession): Response {
            val response = try {
                route(session)
            } catch (e: Exception) {
                text(Response.Status.INTERNAL_ERROR, "Server error")
            }
            // Any error on a request that may carry a body: close instead of reusing the
            // connection, so unread body bytes are never parsed as the next request.
            if (session.method != Method.GET && response.status.requestStatus >= 400) response.closeConnection(true)
            return response
        }
    }

    private fun route(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val provided = session.headers[Protocol.TOKEN_HEADER.lowercase()]
            ?: session.parameters[Protocol.TOKEN_PARAM]?.firstOrNull()
        if (!Tokens.matches(token, provided)) {
            // Drain any body so a rejected upload doesn't wedge the connection.
            return text(NanoHTTPD.Response.Status.UNAUTHORIZED, "Missing or invalid token").also { it.closeConnection(true) }
        }
        val uri = session.uri ?: "/"
        val method = session.method
        return when {
            method == NanoHTTPD.Method.GET && (uri == Protocol.PATH_ROOT || uri == "/index.html") -> servePage()
            method == NanoHTTPD.Method.GET && uri == Protocol.PATH_MANIFEST -> {
                listener.onManifestRequested(session.remoteIpAddress.orEmpty())
                NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/json", manifestJson)
                    .noCache()
            }
            (method == NanoHTTPD.Method.GET || method == NanoHTTPD.Method.HEAD) && uri.startsWith(Protocol.PATH_FILE) ->
                serveFile(uri.removePrefix(Protocol.PATH_FILE), session)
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

    private fun servePage(): NanoHTTPD.Response {
        val bytes = webPage?.invoke() ?: return text(NanoHTTPD.Response.Status.NOT_FOUND, "No web page")
        return NanoHTTPD.newFixedLengthResponse(
            NanoHTTPD.Response.Status.OK, "text/html; charset=utf-8", bytes.inputStream(), bytes.size.toLong(),
        ).noCache()
    }

    private fun serveFile(id: String, session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val item = itemsById[id] ?: return text(NanoHTTPD.Response.Status.NOT_FOUND, "Unknown item")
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
        } else {
            ProgressStream(item.source.open(start), item.id, start, start + length, size)
        }
        val response = NanoHTTPD.newFixedLengthResponse(status, item.source.mime, body, length)
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("X-Content-SHA256", item.sha256)
        if (status == NanoHTTPD.Response.Status.PARTIAL_CONTENT) {
            response.addHeader("Content-Range", RangeSpec.contentRange(start, start + length - 1, size))
        }
        if (session.parameters["dl"] != null) {
            val enc = URLEncoder.encode(item.source.name, "UTF-8").replace("+", "%20")
            response.addHeader("Content-Disposition", "attachment; filename*=UTF-8''$enc")
        }
        if (size == 0L && session.method == NanoHTTPD.Method.GET) listener.onItemServedFully(item.id)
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
        } catch (e: IOException) {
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

        private fun text(status: NanoHTTPD.Response.Status, msg: String) =
            NanoHTTPD.newFixedLengthResponse(status, NanoHTTPD.MIME_PLAINTEXT, msg)

        private fun NanoHTTPD.Response.noCache() = apply { addHeader("Cache-Control", "no-store") }
    }
}
