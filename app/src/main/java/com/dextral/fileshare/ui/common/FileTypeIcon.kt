package com.dextral.fileshare.ui.common

import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dextral.fileshare.transfer.apps.InstallKind
import com.dextral.fileshare.transfer.apps.InstallKinds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val thumbCache = LruCache<String, Bitmap>(80)

/**
 * Leading icon for a file row: a real thumbnail for received photos/videos/music (Android 10+,
 * via the system thumbnail cache), otherwise an icon for the file type.
 */
@Composable
fun FileTypeIcon(name: String, mime: String?, uri: String?, incoming: Boolean) {
    val context = LocalContext.current
    val m = mime.orEmpty()
    val media = m.startsWith("image/") || m.startsWith("video/") || m.startsWith("audio/")
    var thumb by remember(uri) { mutableStateOf(uri?.let { thumbCache.get(it) }) }
    if (incoming && media && uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        LaunchedEffect(uri) {
            if (thumb == null) {
                thumb = withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.loadThumbnail(Uri.parse(uri), Size(144, 144), null) }.getOrNull()
                }?.also { thumbCache.put(uri, it) }
            }
        }
    }
    val bmp = thumb
    if (bmp != null) {
        Image(
            bmp.asImageBitmap(), null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
        )
        return
    }
    Icon(typeIcon(name, m, incoming), null, Modifier.size(32.dp))
}

private fun typeIcon(name: String, mime: String, incoming: Boolean): ImageVector = when {
    InstallKinds.of(name, mime) != InstallKind.NONE -> Icons.Filled.Android
    mime.startsWith("image/") -> Icons.Filled.Image
    mime.startsWith("video/") -> Icons.Filled.Movie
    mime.startsWith("audio/") -> Icons.Filled.Audiotrack
    mime == "application/pdf" || name.endsWith(".pdf", true) -> Icons.Filled.PictureAsPdf
    mime.startsWith("text/") || mime.contains("document") || mime.contains("msword") -> Icons.Filled.Description
    mime.isEmpty() || mime == "application/octet-stream" -> if (incoming) Icons.Filled.Download else Icons.Filled.Upload
    else -> @Suppress("DEPRECATION") Icons.Filled.InsertDriveFile
}
