package com.dextral.fileshare.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.insertSeparators
import androidx.paging.map
import com.dextral.fileshare.transfer.server.ShareSource
import com.dextral.fileshare.transfer.session.UriShareSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** One file in a picker grid. [dateMs] is when it was added to the device. */
data class MediaEntry(
    val id: Long,
    val uri: Uri,
    val kind: MediaKind,
    val name: String,
    val size: Long,
    val mime: String,
    val dateMs: Long,
    val durationMs: Long?,
    /** Folder relative to storage root, e.g. "DCIM/Camera/". */
    val folder: String?,
) {
    /** Stable key for selection across tabs and reloads. */
    val key: String get() = uri.toString()
}

data class MediaQuery(
    val kind: MediaKind,
    val time: TimeFilter = TimeFilter.Recent,
    val source: SourceKey? = null,
    val search: String = "",
    val sort: SortOrder = SortOrder.NEWEST,
)

/** Rows for a grid with date headers (headers only for date sorts). */
sealed interface MediaRow {
    data class Header(val label: String) : MediaRow
    data class Item(val entry: MediaEntry) : MediaRow
}

/**
 * Paged, filterable MediaStore queries. Everything runs on [Dispatchers.IO].
 * Needs READ_MEDIA_IMAGES/VIDEO/AUDIO (13+) or READ_EXTERNAL_STORAGE (12 and below); with
 * Android 14 partial access the queries simply return the photos/videos the user allowed.
 */
class MediaRepository(context: Context) {
    private val resolver: ContentResolver = context.applicationContext.contentResolver

    fun pager(query: MediaQuery, pageSize: Int = 120): Flow<PagingData<MediaRow>> {
        val now = System.currentTimeMillis()
        val dated = query.sort == SortOrder.NEWEST || query.sort == SortOrder.OLDEST
        return Pager(
            config = PagingConfig(pageSize = pageSize, initialLoadSize = pageSize * 2, prefetchDistance = pageSize, enablePlaceholders = false),
            pagingSourceFactory = { MediaPagingSource(this, query) },
        ).flow.map { data ->
            val rows: PagingData<MediaRow> = data.map { MediaRow.Item(it) }
            if (!dated) rows else rows.insertSeparators { before: MediaRow?, after: MediaRow? ->
                val a = (after as? MediaRow.Item)?.entry ?: return@insertSeparators null
                val b = (before as? MediaRow.Item)?.entry
                val label = DateHeaders.label(a.dateMs, now)
                if (b == null || DateHeaders.label(b.dateMs, now) != label) MediaRow.Header(label) else null
            }
        }
    }

    /** Loads one page. Public for tests/one-off use; the UI should use [pager]. */
    suspend fun page(query: MediaQuery, offset: Int, limit: Int): List<MediaEntry> = withContext(Dispatchers.IO) {
        val spec = Spec.of(query.kind)
        val (selection, args) = buildSelection(query, spec)
        val order = when (query.sort) {
            SortOrder.NEWEST -> "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC"
            SortOrder.OLDEST -> "${MediaStore.MediaColumns.DATE_ADDED} ASC, ${MediaStore.MediaColumns._ID} ASC"
            SortOrder.LARGEST -> "${MediaStore.MediaColumns.SIZE} DESC"
            SortOrder.SMALLEST -> "${MediaStore.MediaColumns.SIZE} ASC"
            SortOrder.NAME -> "${MediaStore.MediaColumns.DISPLAY_NAME} COLLATE NOCASE ASC"
        }
        val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            resolver.query(
                spec.collection, spec.projection,
                Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order)
                    putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                    putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
                },
                null,
            )
        } else {
            // Pre-11 MediaProvider ignores the Bundle limit args but accepts LIMIT in the sort order.
            resolver.query(spec.collection, spec.projection, selection, args, "$order LIMIT $limit OFFSET $offset")
        }
        cursor?.use { c -> readAll(c, query.kind, spec) } ?: emptyList()
    }

    /** Counts files per source for the chips. Scans only the folder column, in one pass. */
    suspend fun sourceCounts(kind: MediaKind): Map<SourceKey, Int> = withContext(Dispatchers.IO) {
        val spec = Spec.of(kind)
        val col = spec.folderColumn
        val (sel, args) = buildSelection(MediaQuery(kind), spec)
        val counts = HashMap<SourceKey, Int>()
        resolver.query(spec.collection, arrayOf(col), sel, args, null)?.use { c ->
            val i = c.getColumnIndexOrThrow(col)
            while (c.moveToNext()) {
                val folder = if (spec.folderIsData) MediaSources.relativeFromData(c.getString(i)) else c.getString(i)
                val key = MediaSources.classify(folder) ?: continue
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
        counts
    }

    fun toShareSource(context: Context, e: MediaEntry): ShareSource = UriShareSource(context, e.uri, e.name, e.size, e.mime)

    // ------------------------------------------------------------------ internals

    private class Spec(
        val collection: Uri,
        val projection: Array<String>,
        /** RELATIVE_PATH on 10+, DATA on 9 and below. */
        val folderColumn: String,
        val folderIsData: Boolean,
        val baseSelection: String?,
        val baseArgs: Array<String>,
        val hasDuration: Boolean,
    ) {
        companion object {
            @Suppress("DEPRECATION")
            fun of(kind: MediaKind): Spec {
                val q = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                val folderCol = if (q) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
                val collection = when (kind) {
                    MediaKind.IMAGE -> if (q) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    MediaKind.VIDEO -> if (q) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    MediaKind.AUDIO -> if (q) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    MediaKind.DOCUMENT -> MediaStore.Files.getContentUri(if (q) MediaStore.VOLUME_EXTERNAL else "external")
                }
                val hasDuration = (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO)
                val projection = buildList {
                    add(MediaStore.MediaColumns._ID)
                    add(MediaStore.MediaColumns.DISPLAY_NAME)
                    add(MediaStore.MediaColumns.SIZE)
                    add(MediaStore.MediaColumns.MIME_TYPE)
                    add(MediaStore.MediaColumns.DATE_ADDED)
                    add(folderCol)
                    if (hasDuration) add(if (kind == MediaKind.VIDEO) MediaStore.Video.VideoColumns.DURATION else MediaStore.Audio.AudioColumns.DURATION)
                }.toTypedArray()
                val (sel, args) = when (kind) {
                    MediaKind.DOCUMENT -> {
                        val ph = DOC_MIMES.joinToString(",") { "?" }
                        "(${MediaStore.MediaColumns.MIME_TYPE} IN ($ph) OR ${MediaStore.MediaColumns.MIME_TYPE} LIKE 'text/%')" to DOC_MIMES.toTypedArray()
                    }
                    MediaKind.AUDIO -> "${MediaStore.MediaColumns.SIZE} > 0" to emptyArray()
                    else -> "${MediaStore.MediaColumns.SIZE} > 0" to emptyArray()
                }
                return Spec(collection, projection, folderCol, !q, sel, args, hasDuration)
            }
        }
    }

    private fun buildSelection(q: MediaQuery, spec: Spec): Pair<String?, Array<String>> {
        val parts = ArrayList<String>()
        val args = ArrayList<String>()
        spec.baseSelection?.let { parts += it; args += spec.baseArgs }
        q.time.bounds(System.currentTimeMillis())?.let { r ->
            parts += "${MediaStore.MediaColumns.DATE_ADDED} >= ? AND ${MediaStore.MediaColumns.DATE_ADDED} < ?"
            args += (r.first / 1000).toString()
            args += ((r.last + 1) / 1000).toString()
        }
        q.source?.let { src ->
            // DATA holds the absolute path incl. file name, so match the folder anywhere in it.
            val pats = MediaSources.likePatterns(src).map {
                if (!spec.folderIsData) it else "%/" + it.trimStart('%').let { p -> if (p.endsWith("%")) p else "$p%" }
            }
            parts += pats.joinToString(" OR ", "(", ")") { "${spec.folderColumn} LIKE ?" }
            args += pats
        }
        if (q.search.isNotBlank()) {
            parts += "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\'"
            args += likeEscape(q.search.trim())
        }
        return (if (parts.isEmpty()) null else parts.joinToString(" AND ") { "($it)" }) to args.toTypedArray()
    }

    private fun readAll(c: Cursor, kind: MediaKind, spec: Spec): List<MediaEntry> {
        val id = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val name = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        val size = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
        val mime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
        val date = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
        val folder = c.getColumnIndexOrThrow(spec.folderColumn)
        val dur = if (spec.hasDuration) c.getColumnIndex(spec.projection.last()) else -1
        val out = ArrayList<MediaEntry>(c.count)
        while (c.moveToNext()) {
            val rowId = c.getLong(id)
            val f = if (spec.folderIsData) MediaSources.relativeFromData(c.getString(folder)) else c.getString(folder)
            out += MediaEntry(
                id = rowId,
                uri = ContentUris.withAppendedId(spec.collection, rowId),
                kind = kind,
                name = c.getString(name) ?: "file",
                size = c.getLong(size),
                mime = c.getString(mime) ?: "application/octet-stream",
                dateMs = c.getLong(date) * 1000,
                durationMs = if (dur >= 0 && !c.isNull(dur)) c.getLong(dur) else null,
                folder = f,
            )
        }
        return out
    }

    private class MediaPagingSource(private val repo: MediaRepository, private val query: MediaQuery) : PagingSource<Int, MediaEntry>() {
        override fun getRefreshKey(state: PagingState<Int, MediaEntry>): Int? =
            state.anchorPosition?.let { (it - state.config.initialLoadSize / 2).coerceAtLeast(0) }

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaEntry> = try {
            val offset = params.key ?: 0
            val items = repo.page(query, offset, params.loadSize)
            LoadResult.Page(
                data = items,
                prevKey = if (offset == 0) null else (offset - params.loadSize).coerceAtLeast(0),
                nextKey = if (items.size < params.loadSize) null else offset + items.size,
            )
        } catch (e: SecurityException) {
            LoadResult.Error(e)
        } catch (e: IllegalArgumentException) {
            LoadResult.Error(e)
        }
    }

    companion object {
        val DOC_MIMES = listOf(
            "application/pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.oasis.opendocument.text",
            "application/vnd.oasis.opendocument.spreadsheet",
            "application/rtf",
            "application/epub+zip",
            "application/zip",
            "application/vnd.android.package-archive",
        )
    }
}
