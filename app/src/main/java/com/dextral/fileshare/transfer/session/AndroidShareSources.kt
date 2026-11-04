package com.dextral.fileshare.transfer.session

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.dextral.fileshare.transfer.server.FileShareSource
import com.dextral.fileshare.transfer.server.ShareSource
import com.dextral.fileshare.transfer.server.skipFully
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream

/** A content:// Uri from MediaStore, the photo picker or SAF. */
class UriShareSource(
    context: Context,
    val uri: Uri,
    override val name: String,
    override val size: Long,
    override val mime: String,
) : ShareSource {
    private val resolver = context.applicationContext.contentResolver

    override fun open(offset: Long): InputStream {
        // Prefer a seekable descriptor; fall back to stream + skip for providers that only stream.
        try {
            val pfd = resolver.openFileDescriptor(uri, "r")
            if (pfd != null) {
                val fis = ParcelFileDescriptor.AutoCloseInputStream(pfd)
                try {
                    if (offset > 0) fis.channel.position(offset)
                    return fis
                } catch (e: Exception) {
                    fis.close()
                }
            }
        } catch (_: Exception) {
            // fall through
        }
        val input = resolver.openInputStream(uri) ?: throw FileNotFoundException("Can't open $uri")
        if (offset > 0) input.skipFully(offset)
        return input
    }
}

/** Factory helpers used by the picker screens. */
object ShareSources {
    const val APK_MIME = "application/vnd.android.package-archive"

    /**
     * Builds a source from any content Uri (photo picker, SAF document, MediaStore row).
     * Returns null if the Uri can't be read or its size is unknown.
     */
    fun fromUri(context: Context, uri: Uri, fallbackName: String = "file"): ShareSource? {
        val resolver = context.contentResolver
        var name: String? = null
        var size = -1L
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Exception) {
            return null
        }
        if (size < 0) {
            size = try {
                resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1
            } catch (_: Exception) {
                -1
            }
        }
        if (size < 0) return null
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        return UriShareSource(context, uri, name ?: fallbackName, size, mime)
    }

    /**
     * An installed app's APK. [apkPath] is ApplicationInfo.sourceDir or one of splitSourceDirs.
     * For apps with splits pass [group] = app label so the receiver keeps them together.
     */
    fun fromApk(apkPath: String, displayName: String, group: String? = null): ShareSource? {
        val f = File(apkPath)
        if (!f.canRead()) return null
        return FileShareSource(f, name = displayName, mime = APK_MIME, group = group)
    }

    /** Convenience: read whole file to check it's openable (used in tests of providers). */
    internal fun canOpen(file: File) = runCatching { FileInputStream(file).close() }.isSuccess
}
