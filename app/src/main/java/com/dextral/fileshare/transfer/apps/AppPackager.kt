package com.dextral.fileshare.transfer.apps

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import com.dextral.fileshare.transfer.protocol.FileNames
import com.dextral.fileshare.transfer.server.FileShareSource
import com.dextral.fileshare.transfer.server.ShareSource
import com.dextral.fileshare.transfer.session.ShareSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Turns an installed app into exactly ONE shareable item:
 * - no splits: `<Label>_<version>.apk` (the base APK as-is)
 * - with splits: `<Label>_<version>.apks`, streamed on the fly by [ApksArchive] (base + splits +
 *   meta.sai_v2.json + icon.png), installable by FileShare or SAI-style split installers.
 */
object AppPackager {
    private const val ICON_PX = 96

    suspend fun sourceFor(context: Context, packageName: String): ShareSource = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val ai = pm.getApplicationInfo(packageName, 0)
        val pi = pm.getPackageInfo(packageName, 0)
        val label = pm.getApplicationLabel(ai).toString().ifBlank { packageName }
        val version = pi.versionName?.takeIf { it.isNotBlank() } ?: PackageInfoCompat.getLongVersionCode(pi).toString()
        val splits = ai.splitSourceDirs.orEmpty().filter { File(it).canRead() }
        val meta = AppMeta(
            packageName = packageName,
            label = label,
            versionName = version,
            versionCode = PackageInfoCompat.getLongVersionCode(pi),
            apkCount = 1 + splits.size,
            minSdk = if (Build.VERSION.SDK_INT >= 24) ai.minSdkVersion else 0,
            targetSdk = ai.targetSdkVersion,
        )
        val icon = iconPng(pm, ai)
        val baseName = FileNames.sanitize("${label}_$version", packageName)
        if (splits.isEmpty()) {
            FileShareSource(File(ai.sourceDir), "$baseName.apk", ShareSources.APK_MIME, app = meta, iconPng = icon)
        } else {
            val entries = buildList {
                add(ApksEntry.file("base.apk", File(ai.sourceDir)))
                splits.forEach { add(ApksEntry.file(File(it).name, File(it))) }
            }
            ApksArchive.build("$baseName.${ApksArchive.EXTENSION}", entries, meta, icon)
        }
    }

    /** FileShare's own install (for "Share this app" and the browser download link). */
    suspend fun self(context: Context): ShareSource = sourceFor(context, context.packageName)

    /** True if this app was installed as split APKs (e.g. from Play), so it can only be sent as .apks. */
    fun selfIsSplit(context: Context): Boolean = !context.applicationInfo.splitSourceDirs.isNullOrEmpty()

    fun iconPng(pm: PackageManager, ai: ApplicationInfo): ByteArray? = runCatching {
        val d = pm.getApplicationIcon(ai)
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, ICON_PX, ICON_PX)
        d.draw(c)
        try {
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }.getOrNull() // runCatching also covers OutOfMemoryError: the item is then sent without an icon
}
