package com.dextral.fileshare.transfer.protocol

/** Result of parsing an HTTP `Range` header against a resource of known size. */
sealed interface RangeResult {
    /** No (usable) Range header: serve the whole entity with 200. */
    data object Full : RangeResult

    /** Serve bytes [start, endInclusive] with 206. */
    data class Partial(val start: Long, val endInclusive: Long) : RangeResult {
        val length: Long get() = endInclusive - start + 1
    }

    /** Syntactically valid but unsatisfiable: 416. */
    data object Unsatisfiable : RangeResult
}

object RangeSpec {
    /**
     * Supports a single byte range: `bytes=a-`, `bytes=a-b`, `bytes=-n`.
     * Multi-range requests and garbage are treated as [RangeResult.Full] (allowed by RFC 9110).
     */
    fun parse(header: String?, size: Long): RangeResult {
        if (header.isNullOrBlank()) return RangeResult.Full
        val h = header.trim()
        if (!h.startsWith("bytes=", ignoreCase = true)) return RangeResult.Full
        val spec = h.substring(6).trim()
        if (spec.contains(',')) return RangeResult.Full
        val dash = spec.indexOf('-')
        if (dash < 0) return RangeResult.Full
        val a = spec.substring(0, dash).trim()
        val b = spec.substring(dash + 1).trim()
        if (a.isEmpty()) {
            val suffix = b.toLongOrNull() ?: return RangeResult.Full
            if (suffix <= 0 || size == 0L) return RangeResult.Unsatisfiable
            val start = (size - suffix).coerceAtLeast(0)
            return RangeResult.Partial(start, size - 1)
        }
        val start = a.toLongOrNull() ?: return RangeResult.Full
        if (start < 0) return RangeResult.Full
        if (start >= size) return RangeResult.Unsatisfiable
        val end = if (b.isEmpty()) size - 1 else (b.toLongOrNull() ?: return RangeResult.Full)
        if (end < start) return RangeResult.Full
        return RangeResult.Partial(start, minOf(end, size - 1))
    }

    fun contentRange(start: Long, endInclusive: Long, size: Long) = "bytes $start-$endInclusive/$size"

    /** Parses the start offset out of a `Content-Range: bytes a-b/size` response header. */
    fun parseContentRangeStart(header: String?): Long? {
        if (header == null) return null
        val m = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""").find(header) ?: return null
        return m.groupValues[1].toLongOrNull()
    }
}
