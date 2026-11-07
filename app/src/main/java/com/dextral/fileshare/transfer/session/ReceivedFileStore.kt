package com.dextral.fileshare.transfer.session

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.dextral.fileshare.transfer.protocol.FileNames
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Saves received files to the public Downloads/FileShare folder.
 * Android 10+: MediaStore.Downloads (no storage permission needed).
 * Android 8/9: direct file write (WRITE_EXTERNAL_STORAGE, maxSdkVersion 28) + media scan,
 * exposed to other apps through our FileProvider.
 */
class ReceivedFileStore(context: Context) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    /** Scratch area for resumable partial downloads; not backed up. */
    fun partDir(sessionKey: String): File = File(appContext.noBackupFilesDir, "incoming/$sessionKey").apply { mkdirs() }

    /** Deletes partial downloads older than [maxAgeMs]. */
    fun cleanStaleParts(maxAgeMs: Long = 24L * 3600 * 1000) {
        val root = File(appContext.noBackupFilesDir, "incoming")
        val cutoff = System.currentTimeMillis() - maxAgeMs
        root.listFiles()?.forEach { dir ->
            if (dir.lastModified() < cutoff) dir.deleteRecursively()
        }
    }

    /** Copies a verified part file into Downloads/FileShare and returns its content Uri. */
    @Throws(IOException::class)
    fun saveVerified(part: File, name: String, mime: String, group: String? = null): Uri =
        part.inputStream().use { save(name, mime, group, it) {} }

    /** Streams [input] straight into Downloads/FileShare (used for PC uploads). */
    @Throws(IOException::class)
    fun save(name: String, mime: String, group: String?, input: InputStream, onProgress: (Long) -> Unit): Uri {
        val safeName = FileNames.sanitize(name)
        val sub = group?.let { FileNames.sanitize(it, "group") }
        // MediaStore may rename files whose extension doesn't match a MIME type it knows (".apks").
        val storeMime = if (safeName.endsWith(".apks", ignoreCase = true)) "application/octet-stream" else mime
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveMediaStore(safeName, storeMime, sub, input, onProgress)
        } else {
            saveLegacy(safeName, sub, input, onProgress)
        }
    }

    private fun saveMediaStore(name: String, mime: String, sub: String?, input: InputStream, onProgress: (Long) -> Unit): Uri {
        val relative = Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + (sub?.let { "/$it" } ?: "")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("Couldn't create $name in Downloads")
        try {
            val out = resolver.openOutputStream(uri, "w") ?: throw IOException("Couldn't open $name for writing")
            out.use { copy(input, it, onProgress) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw if (e is IOException) e else IOException("Saving $name failed", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(name: String, sub: String?, input: InputStream, onProgress: (Long) -> Unit): Uri {
        var dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
        if (sub != null) dir = File(dir, sub)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Can't create ${dir.path}")
        var target = File(dir, name)
        var n = 1
        while (target.exists()) target = File(dir, FileNames.withCounter(name, n++))
        try {
            target.outputStream().use { copy(input, it, onProgress) }
        } catch (e: IOException) {
            target.delete()
            throw e
        }
        MediaScannerConnection.scanFile(appContext, arrayOf(target.absolutePath), null, null)
        return FileProvider.getUriForFile(appContext, appContext.packageName + ".files", target)
    }

    private fun copy(input: InputStream, out: OutputStream, onProgress: (Long) -> Unit) {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        var lastReport = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
            if (total - lastReport >= 256 * 1024) {
                onProgress(total)
                lastReport = total
            }
        }
        onProgress(total)
    }

    companion object {
        const val FOLDER = "FileShare"
    }
}
