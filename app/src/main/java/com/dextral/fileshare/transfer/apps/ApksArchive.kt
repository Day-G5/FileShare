package com.dextral.fileshare.transfer.apps

import com.dextral.fileshare.transfer.server.ShareSource
import com.dextral.fileshare.transfer.server.skipFully
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32

/** App details carried with an app item (manifest, PC page, history, installer). */
@Serializable
data class AppMeta(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    /** Number of APK files (1 = plain .apk, more = split app sent as .apks). */
    val apkCount: Int = 1,
    val minSdk: Int = 0,
    val targetSdk: Int = 0,
)

/** One file inside an .apks archive. */
class ApksEntry private constructor(
    val name: String,
    val size: Long,
    private val file: File?,
    private val bytes: ByteArray?,
) {
    fun open(): InputStream = file?.let { FileInputStream(it) } ?: bytes!!.inputStream()

    companion object {
        fun file(name: String, file: File) = ApksEntry(name, file.length(), file, null)
        fun bytes(name: String, data: ByteArray) = ApksEntry(name, data.size.toLong(), null, data)
    }
}

/**
 * A split app packed on the fly into one `.apks` file: an uncompressed (STORED) ZIP of base.apk +
 * split_*.apk + `meta.sai_v2.json` (+ `icon.png`), the layout SAI and similar split installers read.
 *
 * Nothing is copied to disk: the archive is generated from the installed APK files as it's read.
 * Because entries are STORED with CRCs computed up front (in [build]), the total [size] is exact and
 * [open] can start at any byte offset, so HTTP Range resume works like for a plain file.
 * Limits: no ZIP64, so each entry and the whole archive must stay under 4 GiB.
 */
class ApksArchive private constructor(
    override val name: String,
    private val segments: List<Segment>,
    override val app: AppMeta?,
    override val iconPng: ByteArray?,
) : ShareSource {
    override val mime: String get() = MIME
    override val size: Long = segments.sumOf { it.length }

    /** Entry names in archive order (for tests and logging). */
    val entryNames: List<String> get() = segments.filterIsInstance<Segment.Data>().map { it.entry.name }

    override fun open(offset: Long): InputStream = SegmentStream(segments, offset)

    private sealed interface Segment {
        val length: Long

        class Bytes(val data: ByteArray) : Segment {
            override val length get() = data.size.toLong()
        }

        class Data(val entry: ApksEntry) : Segment {
            override val length get() = entry.size
        }
    }

    private class SegmentStream(private val segments: List<Segment>, offset: Long) : InputStream() {
        private var index = 0
        private var current: InputStream? = null

        init {
            var skip = offset
            while (index < segments.size && skip >= segments[index].length) {
                skip -= segments[index].length
                index++
            }
            if (index < segments.size) {
                current = openSegment(segments[index])
                if (skip > 0) current!!.skipFully(skip)
            }
        }

        private fun openSegment(s: Segment): InputStream = when (s) {
            is Segment.Bytes -> s.data.inputStream()
            is Segment.Data -> s.entry.open()
        }

        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (true) {
                val cur = current ?: return -1
                val n = cur.read(b, off, len)
                if (n > 0) return n
                cur.close()
                index++
                current = if (index < segments.size) openSegment(segments[index]) else null
            }
        }

        override fun close() {
            current?.close()
            current = null
        }
    }

    companion object {
        const val MIME = "application/vnd.apks+zip"
        const val EXTENSION = "apks"
        const val META_NAME = "meta.sai_v2.json"
        const val ICON_NAME = "icon.png"
        private const val MAX_32 = 0xFFFFFFFFL

        /**
         * Reads every entry once to compute CRC-32 (do this off the main thread; it's the same cost
         * as hashing the files for the manifest).
         */
        @Throws(IOException::class)
        fun build(
            fileName: String,
            apks: List<ApksEntry>,
            app: AppMeta? = null,
            iconPng: ByteArray? = null,
            timestampMs: Long = System.currentTimeMillis(),
        ): ApksArchive {
            val entries = buildList {
                addAll(apks)
                if (app != null) add(ApksEntry.bytes(META_NAME, saiMeta(app, timestampMs).toByteArray()))
                if (iconPng != null) add(ApksEntry.bytes(ICON_NAME, iconPng))
            }
            require(entries.map { it.name }.toSet().size == entries.size) { "duplicate entry names" }
            val (dosTime, dosDate) = dosDateTime(timestampMs)
            val segments = ArrayList<Segment>()
            val central = ByteArrayOutputStream()
            var offset = 0L
            for (e in entries) {
                if (e.size > MAX_32) throw IOException("${e.name} is too large for .apks")
                val crc = crc32(e)
                val nameBytes = e.name.toByteArray(Charsets.UTF_8)
                val local = LeBuffer().apply {
                    int(0x04034b50); short(20); short(0x0800); short(0)
                    short(dosTime); short(dosDate); int(crc); int(e.size); int(e.size)
                    short(nameBytes.size); short(0); bytes(nameBytes)
                }.toByteArray()
                segments += Segment.Bytes(local)
                segments += Segment.Data(e)
                central.write(
                    LeBuffer().apply {
                        int(0x02014b50); short(20); short(20); short(0x0800); short(0)
                        short(dosTime); short(dosDate); int(crc); int(e.size); int(e.size)
                        short(nameBytes.size); short(0); short(0); short(0); short(0); int(0L)
                        int(offset); bytes(nameBytes)
                    }.toByteArray(),
                )
                offset += local.size + e.size
            }
            if (offset > MAX_32) throw IOException("App is too large for .apks")
            val cd = central.toByteArray()
            segments += Segment.Bytes(cd)
            segments += Segment.Bytes(
                LeBuffer().apply {
                    int(0x06054b50); short(0); short(0); short(entries.size); short(entries.size)
                    int(cd.size.toLong()); int(offset); short(0)
                }.toByteArray(),
            )
            return ApksArchive(fileName, segments, app, iconPng)
        }

        /** SAI "meta v2" — enough for SAI and compatible installers to show name/version/icon. */
        fun saiMeta(app: AppMeta, timestampMs: Long): String {
            fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            return "{" + listOf(
                "\"meta_version\":2",
                "\"package\":${q(app.packageName)}",
                "\"label\":${q(app.label)}",
                "\"version_code\":${app.versionCode}",
                "\"version_name\":${q(app.versionName)}",
                "\"export_timestamp\":$timestampMs",
                "\"split_apk\":${app.apkCount > 1}",
                "\"min_sdk\":${app.minSdk}",
                "\"target_sdk\":${app.targetSdk}",
            ).joinToString(",") + "}"
        }

        private fun crc32(e: ApksEntry): Long {
            val crc = CRC32()
            e.open().use { input ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    crc.update(buf, 0, n)
                    total += n
                }
                if (total != e.size) throw IOException("${e.name} changed while packaging")
            }
            return crc.value
        }

        private fun dosDateTime(ms: Long): Pair<Int, Int> {
            val c = java.util.Calendar.getInstance().apply { timeInMillis = ms }
            val year = (c.get(java.util.Calendar.YEAR) - 1980).coerceIn(0, 127)
            val date = (year shl 9) or ((c.get(java.util.Calendar.MONTH) + 1) shl 5) or c.get(java.util.Calendar.DAY_OF_MONTH)
            val time = (c.get(java.util.Calendar.HOUR_OF_DAY) shl 11) or (c.get(java.util.Calendar.MINUTE) shl 5) or (c.get(java.util.Calendar.SECOND) / 2)
            return time to date
        }
    }

    private class LeBuffer {
        private val out = ByteArrayOutputStream()
        fun short(v: Int) { out.write(v and 0xff); out.write((v ushr 8) and 0xff) }
        fun int(v: Int) = int(v.toLong())
        fun int(v: Long) { for (i in 0 until 4) out.write(((v ushr (8 * i)) and 0xff).toInt()) }
        fun bytes(b: ByteArray) = out.write(b)
        fun toByteArray(): ByteArray = out.toByteArray()
    }
}

/** Reading side (receiver install): which entries of an .apks are APKs to install. */
object ApksReader {
    fun isApkEntry(name: String): Boolean {
        val n = name.substringAfterLast('/')
        return n.endsWith(".apk", ignoreCase = true) && !n.startsWith(".") && !name.contains("..")
    }

    /** Lists installable APK entries with sizes, base first. Works on any zip stream. */
    fun apkEntries(zip: InputStream): List<Pair<String, Long>> {
        val out = ArrayList<Pair<String, Long>>()
        java.util.zip.ZipInputStream(zip).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory && isApkEntry(e.name)) {
                    var size = e.size
                    if (size < 0) { // unknown in local header: count it
                        size = 0
                        val buf = ByteArray(64 * 1024)
                        while (true) { val n = z.read(buf); if (n < 0) break; size += n }
                    }
                    out += e.name to size
                }
            }
        }
        return out.sortedByDescending { it.first.substringAfterLast('/').startsWith("base") }
    }
}
