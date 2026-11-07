package com.dextral.fileshare.ui.common

import kotlinx.coroutines.launch
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.app.Activity
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dextral.fileshare.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.Locale

fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = -1
    while (v >= 1024 && i < units.lastIndex) {
        v /= 1024
        i++
    }
    return String.format(Locale.getDefault(), if (v >= 100) "%.0f %s" else "%.1f %s", v, units[i])
}

fun formatSpeed(bps: Long): String = formatSize(bps) + "/s"

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * Opens a saved file with ACTION_VIEW. APKs can't be opened from here (we don't hold REQUEST_INSTALL_PACKAGES),
 * so the user is pointed to the Files app instead.
 */
fun openSaved(context: Context, uri: String, mime: String, name: String) {
    if (com.dextral.fileshare.transfer.apps.InstallKinds.of(name, mime) != com.dextral.fileshare.transfer.apps.InstallKind.NONE) {
        installReceivedApp(context, uri, mime, name)
        return
    }
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(Uri.parse(uri), mime.ifBlank { "*/*" })
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.file_unavailable, Toast.LENGTH_SHORT).show()
    }
}

/**
 * Installs a received .apk/.apks in-app. First time: sends the user to "Install unknown apps" for
 * FileShare; they come back and tap again. Results/confirmations are handled in MainActivity.
 */
fun installReceivedApp(context: Context, uri: String, mime: String, name: String) {
    val installer = com.dextral.fileshare.transfer.apps.AppInstaller(context)
    if (installer.needsUnknownSourcesApproval()) {
        Toast.makeText(context, R.string.install_allow_unknown, Toast.LENGTH_LONG).show()
        runCatching { context.startActivity(installer.unknownSourcesSettingsIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return
    }
    Toast.makeText(context, R.string.install_preparing, Toast.LENGTH_SHORT).show()
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    kotlinx.coroutines.GlobalScope.launch { installer.install(Uri.parse(uri), name, mime) }
}

/** QR code for [content], drawn black on white so scanners read it in dark theme too. */
@Composable
fun QrImage(content: String, size: Dp = 260.dp, modifier: Modifier = Modifier) {
    val bitmap = remember(content) { qrBitmap(content, 640) }
    Box(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(androidx.compose.ui.graphics.Color.White)
            .padding(12.dp)
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            filterQuality = FilterQuality.None,
            modifier = Modifier.size(size),
        )
    }
}

private fun qrBitmap(content: String, px: Int): Bitmap {
    val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0)
    val m = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, px, px, hints)
    val pixels = IntArray(m.width * m.height)
    for (y in 0 until m.height) for (x in 0 until m.width) pixels[y * m.width + x] = if (m[x, y]) Color.BLACK else Color.WHITE
    return Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888)
}

@Composable
fun rememberContext(): Context = LocalContext.current
