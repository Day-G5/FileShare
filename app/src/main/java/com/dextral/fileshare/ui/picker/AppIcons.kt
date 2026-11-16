package com.dextral.fileshare.ui.picker

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * App icons for the Apps tab, decoded only for rows that are actually on screen, a few at a time,
 * into a memory-capped cache. (Decoding every installed app's icon up front is what makes some
 * app lists stall or run out of memory on phones with hundreds of apps.)
 */
object AppIcons {
    private const val PX = 96
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val gate = Semaphore(4)

    fun cached(pkg: String): Bitmap? = cache.get(pkg)

    suspend fun load(context: Context, pkg: String): Bitmap? {
        cache.get(pkg)?.let { return it }
        return gate.withPermit {
            withContext(Dispatchers.IO) {
                cache.get(pkg) ?: runCatching {
                    context.packageManager.getApplicationIcon(pkg).toBitmap(PX, PX, Bitmap.Config.ARGB_8888)
                }.getOrNull()?.also { cache.put(pkg, it) }
            }
        }
    }
}

@Composable
internal fun AppIcon(pkg: String) {
    val context = LocalContext.current
    var bmp by remember(pkg) { mutableStateOf(AppIcons.cached(pkg)) }
    LaunchedEffect(pkg) { if (bmp == null) bmp = AppIcons.load(context.applicationContext, pkg) }
    val b = bmp
    if (b != null) Image(b.asImageBitmap(), null, Modifier.size(40.dp)) else Spacer(Modifier.size(40.dp))
}
