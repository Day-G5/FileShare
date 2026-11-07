package com.dextral.fileshare.ui.picker

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.dextral.fileshare.FileShareApp
import com.dextral.fileshare.media.FolderEntry
import com.dextral.fileshare.media.GrantedFolder
import com.dextral.fileshare.media.MediaEntry
import com.dextral.fileshare.media.MediaKind
import com.dextral.fileshare.media.MediaQuery
import com.dextral.fileshare.media.MediaRow
import com.dextral.fileshare.media.MediaSources
import com.dextral.fileshare.media.SourceKey
import com.dextral.fileshare.transfer.server.ShareSource
import com.dextral.fileshare.transfer.session.ShareSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PickItem(val key: String, val title: String, val size: Long, val uri: Uri)

class AppItem(
    val pkg: String,
    val label: String,
    val size: Long,
    val icon: ImageBitmap?,
    val sourceDir: String,
    val splits: List<String>,
) {
    val key get() = "app:$pkg"
}

/** Something the user ticked. The object is kept so no re-query is needed to build the ShareSource. */
sealed interface Sel {
    val key: String
    val size: Long

    class Media(val entry: MediaEntry) : Sel { override val key get() = entry.key; override val size get() = entry.size }
    class Folder(val entry: FolderEntry) : Sel { override val key get() = entry.key; override val size get() = entry.size }
    class App(val item: AppItem) : Sel { override val key get() = item.key; override val size get() = item.size }
    class Picked(val item: PickItem) : Sel { override val key get() = item.key; override val size get() = item.size }
}

data class SelectionSummary(val count: Int = 0, val bytes: Long = 0)

/** Drill-down state of the Files tab. [path] holds the directories entered below [root]. */
data class BrowseState(val root: GrantedFolder, val path: List<FolderEntry> = emptyList())

/** Activity-scoped: holds the selection across tabs and hands the built sources to the send screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class PickerViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as FileShareApp).container
    private val mediaRepo get() = container.mediaRepository
    private val folderRepo get() = container.folderRepository

    val apps = MutableStateFlow<List<AppItem>?>(null)
    val pickedFiles = MutableStateFlow<List<PickItem>>(emptyList())
    val selection = MutableStateFlow<Map<String, Sel>>(emptyMap())
    val browse = MutableStateFlow<BrowseState?>(null)

    /** What the next Send will offer; set by [buildSources] or directly ("Share this app"). */
    var pendingSources: List<ShareSource> = emptyList()

    val summary: StateFlow<SelectionSummary> = selection
        .map { SelectionSummary(it.size, it.values.sumOf { s -> s.size }) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SelectionSummary())

    // ------------------------------------------------------------------ media queries

    private val queries = MediaKind.entries.associateWith { MutableStateFlow(MediaQuery(it)) }
    private val refreshTicks = MediaKind.entries.associateWith { MutableStateFlow(0) }
    private val pagers = HashMap<MediaKind, Flow<PagingData<MediaRow>>>()
    val sourceChips = MutableStateFlow<Map<MediaKind, List<Pair<SourceKey, Int>>>>(emptyMap())

    fun query(kind: MediaKind): StateFlow<MediaQuery> = queries.getValue(kind)

    fun updateQuery(kind: MediaKind, change: (MediaQuery) -> MediaQuery) = queries.getValue(kind).update(change)

    /** One cached pager per tab; it restarts whenever the query or the refresh tick changes. */
    fun pager(kind: MediaKind): Flow<PagingData<MediaRow>> = pagers.getOrPut(kind) {
        combine(queries.getValue(kind), refreshTicks.getValue(kind)) { q, _ -> q }
            .flatMapLatest { mediaRepo.pager(it) }
            .cachedIn(viewModelScope)
    }

    /** Re-run the query and the source counts (after a permission change). */
    fun refresh(kind: MediaKind) {
        refreshTicks.getValue(kind).update { it + 1 }
        loadSources(kind, force = true)
    }

    fun loadSources(kind: MediaKind, force: Boolean = false) {
        if (!force && sourceChips.value.containsKey(kind)) return
        viewModelScope.launch {
            val counts = runCatching { mediaRepo.sourceCounts(kind) }.getOrDefault(emptyMap())
            sourceChips.update { it + (kind to MediaSources.chips(counts)) }
        }
    }

    // ------------------------------------------------------------------ selection

    fun toggle(sel: Sel) {
        selection.update { if (sel.key in it) it - sel.key else it + (sel.key to sel) }
    }

    fun clearSelection() {
        selection.value = emptyMap()
    }

    fun clear() {
        clearSelection()
        pickedFiles.value = emptyList()
        browse.value = null
        pendingSources = emptyList()
    }

    // ------------------------------------------------------------------ apps / picked files

    fun loadApps() {
        if (apps.value != null) return
        viewModelScope.launch(Dispatchers.IO) { apps.value = queryApps() }
    }

    fun addPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val items = uris.mapNotNull { describe(it) }
            val existing = pickedFiles.value
            val fresh = items.filter { n -> existing.none { it.key == n.key } }
            pickedFiles.value = existing + fresh
            selection.update { cur -> cur + fresh.associate { it.key to Sel.Picked(it) } }
        }
    }

    // ------------------------------------------------------------------ building sources

    /** Builds the sources for the current selection (off the main thread). */
    suspend fun buildSources(): List<ShareSource> {
        val chosen = selection.value.values.toList()
        val ctx = getApplication<Application>()
        val out = withContext(Dispatchers.IO) {
            val list = ArrayList<ShareSource>()
            for (s in chosen) when (s) {
                is Sel.Media -> list += mediaRepo.toShareSource(ctx, s.entry)
                is Sel.Folder -> list += folderRepo.toShareSource(s.entry)
                is Sel.Picked -> ShareSources.fromUri(ctx, s.item.uri, s.item.title)?.let(list::add)
                // One app = one item: <Label>_<version>.apk, or a streamed .apks for split apps.
                is Sel.App -> runCatching { com.dextral.fileshare.transfer.apps.AppPackager.sourceFor(ctx, s.item.pkg) }
                    .getOrNull()?.let(list::add)
            }
            list
        }
        pendingSources = out
        return out
    }

    private fun describe(uri: Uri): PickItem? {
        val ctx = getApplication<Application>()
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        var name = "file"
        var size = -1L
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    if (!c.isNull(0)) name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        if (size < 0) size = runCatching { ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: return null
        return PickItem("uri:$uri", name, size, uri)
    }

    @Suppress("DEPRECATION")
    private fun queryApps(): List<AppItem> {
        val ctx = getApplication<Application>()
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (android.os.Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            pm.queryIntentActivities(intent, 0)
        }
        val seen = HashSet<String>()
        val out = ArrayList<AppItem>()
        for (r in resolved) {
            val info = r.activityInfo.applicationInfo
            if (info.packageName == ctx.packageName || !seen.add(info.packageName)) continue // self is pinned below
            val system = info.flags and ApplicationInfo.FLAG_SYSTEM != 0
            if (system && info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0) continue
            val splits = info.splitSourceDirs?.toList().orEmpty()
            val size = File(info.sourceDir).length() + splits.sumOf { File(it).length() }
            val icon = runCatching { pm.getApplicationIcon(info).toBitmap(96, 96).asImageBitmap() }.getOrNull()
            out += AppItem(info.packageName, r.loadLabel(pm).toString(), size, icon, info.sourceDir, splits)
        }
        // "Share this app": FileShare itself, pinned first.
        val self = runCatching {
            val info = ctx.applicationInfo
            val splits = info.splitSourceDirs?.toList().orEmpty()
            AppItem(
                ctx.packageName,
                ctx.getString(com.dextral.fileshare.R.string.share_this_app) + " (" + ctx.getString(com.dextral.fileshare.R.string.app_name) + ")",
                File(info.sourceDir).length() + splits.sumOf { File(it).length() },
                runCatching { pm.getApplicationIcon(info).toBitmap(96, 96).asImageBitmap() }.getOrNull(),
                info.sourceDir,
                splits,
            )
        }.getOrNull()
        return listOfNotNull(self) + out.sortedBy { it.label.lowercase() }
    }
}
