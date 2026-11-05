package com.dextral.fileshare.media

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Small, memory-bounded thumbnail cache for picker grids (photos, video frames, album art).
 * Uses the system thumbnail cache, so it's cheap even for 10k+ item galleries.
 * Call [load] from a composable's LaunchedEffect keyed on the entry; cancelled loads are fine.
 */
class ThumbnailLoader(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val cache = object : LruCache<String, Bitmap>(cacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Limits parallel decodes so fast flings don't swamp the IO pool. */
    private val gate = Semaphore(4)

    fun cached(entry: MediaEntry, px: Int): Bitmap? = cache.get(key(entry, px))

    suspend fun load(entry: MediaEntry, px: Int): Bitmap? {
        val k = key(entry, px)
        cache.get(k)?.let { return it }
        return gate.withPermit {
            withContext(Dispatchers.IO) {
                cache.get(k) ?: decode(entry, px)?.also { cache.put(k, it) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun decode(e: MediaEntry, px: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.loadThumbnail(e.uri, Size(px, px), null)
        } else when (e.kind) {
            MediaKind.IMAGE -> MediaStore.Images.Thumbnails.getThumbnail(resolver, e.id, MediaStore.Images.Thumbnails.MINI_KIND, null)
            MediaKind.VIDEO -> MediaStore.Video.Thumbnails.getThumbnail(resolver, e.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
            else -> null // album art / documents: show an icon on Android 9 and below
        }
    } catch (_: Exception) {
        null // no thumbnail (e.g. audio without art, unsupported doc): caller shows an icon
    }

    private fun key(e: MediaEntry, px: Int) = "${e.uri}#$px"

    private companion object {
        fun cacheBytes(): Int = (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(64L * 1024 * 1024).toInt()
    }
}
