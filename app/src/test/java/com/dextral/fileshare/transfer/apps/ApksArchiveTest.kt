package com.dextral.fileshare.transfer.apps

import com.dextral.fileshare.transfer.protocol.Protocol
import com.dextral.fileshare.transfer.server.FileShareSource
import com.dextral.fileshare.transfer.server.ServedItem
import com.dextral.fileshare.transfer.server.TransferServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlin.random.Random

class ApksArchiveTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val meta = AppMeta("com.example.bible", "Bible \"KJV\"", "5.2.1", 521, apkCount = 3, minSdk = 24, targetSdk = 35)
    private val icon = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)

    private fun file(name: String, size: Int, seed: Int): File =
        tmp.newFile(name).apply { writeBytes(Random(seed).nextBytes(size)) }

    private fun archive(): Pair<ApksArchive, List<File>> {
        val files = listOf(file("base.apk", 300_000, 1), file("split_config.arm64_v8a.apk", 120_000, 2), file("split_config.en.apk", 7, 3))
        val a = ApksArchive.build(
            "Bible_5.2.1.apks",
            files.map { ApksEntry.file(it.name, it) },
            meta,
            icon,
            timestampMs = 1_700_000_000_000,
        )
        return a to files
    }

    private fun materialize(a: ApksArchive, offset: Long = 0): ByteArray = a.open(offset).use { it.readBytes() }

    @Test
    fun announcedSizeMatchesStreamedBytes() {
        val (a, _) = archive()
        assertEquals(a.size, materialize(a).size.toLong())
        assertEquals(ApksArchive.MIME, a.mime)
        assertEquals(meta, a.app)
    }

    @Test
    fun isAValidZipWithApksMetaAndIcon() {
        val (a, files) = archive()
        val out = tmp.newFile("out.apks").apply { writeBytes(materialize(a)) }
        ZipFile(out).use { z ->
            val names = z.entries().toList().map { it.name }
            assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk", "split_config.en.apk", ApksArchive.META_NAME, ApksArchive.ICON_NAME), names)
            for (f in files) {
                val e = z.getEntry(f.name)
                assertEquals(0, e.method) // STORED
                val bytes = z.getInputStream(e).readBytes()
                assertArrayEquals(f.readBytes(), bytes)
                assertEquals(CRC32().apply { update(bytes) }.value, e.crc)
            }
            val json = z.getInputStream(z.getEntry(ApksArchive.META_NAME)).readBytes().toString(Charsets.UTF_8)
            assertTrue(json.contains("\"package\":\"com.example.bible\""))
            assertTrue(json.contains("\"label\":\"Bible \\\"KJV\\\"\""))
            assertTrue(json.contains("\"version_code\":521"))
            assertTrue(json.contains("\"split_apk\":true"))
            assertArrayEquals(icon, z.getInputStream(z.getEntry(ApksArchive.ICON_NAME)).readBytes())
        }
    }

    @Test
    fun openAtAnyOffsetResumesExactly() {
        val (a, _) = archive()
        val full = materialize(a)
        for (off in listOf(0L, 1L, 29L, 30L, 300_045L, a.size - 23, a.size - 1, a.size)) {
            assertArrayEquals("offset $off", full.copyOfRange(off.toInt(), full.size), materialize(a, off))
        }
    }

    @Test
    fun readerListsApksBaseFirstAndSkipsMeta() {
        val (a, _) = archive()
        val entries = ApksReader.apkEntries(materialize(a).inputStream())
        assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk", "split_config.en.apk"), entries.map { it.first })
        assertEquals(listOf(300_000L, 120_000L, 7L), entries.map { it.second })
        assertTrue(!ApksReader.isApkEntry("../evil.apk"))
        assertTrue(!ApksReader.isApkEntry("icon.png"))
    }

    @Test
    fun detectsChangedFiles() {
        val f = file("base2.apk", 10, 9)
        val e = ApksEntry.file("base.apk", f)
        f.appendBytes(byteArrayOf(1)) // file grew after the entry recorded its size
        try {
            ApksArchive.build("x.apks", listOf(e))
            throw AssertionError("expected IOException")
        } catch (_: java.io.IOException) {
        }
    }

    @Test
    fun installKinds() {
        assertEquals(InstallKind.APKS, InstallKinds.of("Bible_5.2.1.apks", "application/octet-stream"))
        assertEquals(InstallKind.APK, InstallKinds.of("Notes_1.0.APK", null))
        assertEquals(InstallKind.APK, InstallKinds.of("download", "application/vnd.android.package-archive"))
        assertEquals(InstallKind.NONE, InstallKinds.of("photo.jpg", "image/jpeg"))
    }

    @Test
    fun serverListsAppAsOneItemWithIconAndServesSelfDownload() {
        val (a, _) = archive()
        val selfApk = file("self.apk", 5_000, 7)
        val srv = TransferServer(
            "tok", "Phone", listOf(ServedItem("f0", a, "x")), preferredPort = 0,
            selfApp = { FileShareSource(selfApk, "FileShare_1.0.apk", "application/vnd.android.package-archive") },
        )
        srv.start()
        try {
            fun get(path: String): Pair<Int, ByteArray> {
                val c = URL("http://127.0.0.1:${srv.port}$path").openConnection() as HttpURLConnection
                val code = c.responseCode
                val body = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
                val cd = c.getHeaderField("Content-Disposition")
                c.disconnect()
                if (path.startsWith(Protocol.PATH_SELF_APP) && code == 200) assertTrue(cd!!.contains("FileShare_1.0.apk"))
                return code to body
            }
            val manifest = String(get(Protocol.PATH_MANIFEST + "?t=tok").second)
            assertTrue(manifest.contains("\"hasIcon\":true"))
            assertTrue(manifest.contains("\"apkCount\":3"))
            assertTrue(manifest.contains("Bible_5.2.1.apks"))
            assertArrayEquals(icon, get(Protocol.PATH_ICON + "f0?t=tok").second)
            assertEquals(401, get(Protocol.PATH_SELF_APP).first)
            assertArrayEquals(selfApk.readBytes(), get(Protocol.PATH_SELF_APP + "?t=tok").second)
        } finally {
            srv.stop()
        }
    }
}
