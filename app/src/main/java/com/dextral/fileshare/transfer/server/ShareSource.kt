package com.dextral.fileshare.transfer.server

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Something the sender can serve. Implementations must be re-openable: the receiver may
 * request the same item several times (resume after a dropped connection).
 */
interface ShareSource {
    val name: String
    val size: Long
    val mime: String

    /** Optional grouping, e.g. the app name for a set of split APKs. */
    val group: String? get() = null

    /** Set when this item is an installed app (.apk or packed .apks). */
    val app: com.dextral.fileshare.transfer.apps.AppMeta? get() = null

    /** Small PNG shown next to the item (app icon). */
    val iconPng: ByteArray? get() = null

    /** Opens a fresh stream positioned at [offset]. */
    @Throws(IOException::class)
    fun open(offset: Long = 0): InputStream
}

/** A plain file on disk (e.g. an installed app's base.apk, which is world-readable). */
class FileShareSource(
    private val file: File,
    override val name: String = file.name,
    override val mime: String = "application/octet-stream",
    override val group: String? = null,
    override val app: com.dextral.fileshare.transfer.apps.AppMeta? = null,
    override val iconPng: ByteArray? = null,
) : ShareSource {
    override val size: Long get() = file.length()

    override fun open(offset: Long): InputStream {
        val fis = FileInputStream(file)
        if (offset > 0) fis.channel.position(offset)
        return fis
    }
}

/** Skips exactly [n] bytes or throws. Used by sources whose streams can't seek. */
@Throws(IOException::class)
fun InputStream.skipFully(n: Long) {
    var remaining = n
    val scratch = ByteArray(64 * 1024)
    while (remaining > 0) {
        val skipped = skip(remaining)
        if (skipped > 0) {
            remaining -= skipped
            continue
        }
        // skip() may return 0 without being at EOF; fall back to reading.
        val r = read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
        if (r < 0) throw IOException("EOF while skipping to offset $n")
        remaining -= r
    }
}

/** A source plus its precomputed id and hash, as listed in the manifest. */
class ServedItem(
    val id: String,
    val source: ShareSource,
    val sha256: String,
    /** Size when the hash was computed; if the file changes afterwards the server refuses it (409). */
    val size: Long = source.size,
)
