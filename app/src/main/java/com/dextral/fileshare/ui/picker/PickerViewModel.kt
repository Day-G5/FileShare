package com.dextral.fileshare.ui.picker

import android.app.Application
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dextral.fileshare.transfer.server.ShareSource
import com.dextral.fileshare.transfer.session.ShareSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class PickKind { PHOTO, VIDEO, DOC, FILE }

data class PickItem(val key: String, val title: String, val subtitle: String?, val size: Long, val uri: Uri)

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

data class SelectionSummary(val count: Int = 0, val bytes: Long = 0)

/** Activity-scoped: holds the selection across tabs and hands the built sources to the send screen. */
class PickerViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app

    val apps = MutableStateFlow<List<AppItem>?>(null)
    val music = MutableStateFlow<List<PickItem>?>(null)
    val picked = MutableStateFlow<Map<PickKind, List<PickItem>>>(emptyMap())
    val selected = MutableStateFlow<Set<String>>(emptySet())

    var pendingSources: List<ShareSource> = emptyList()
        private set

    val summary: StateFlow<SelectionSummary> = combine(apps, music, picked, selected) { a, m, p, sel ->
        val sizes = HashMap<String, Long>()
        a?.forEach { sizes[it.key] = it.size }
        m?.forEach { sizes[it.key] = it.size }
        p.values.flatten().forEach { sizes[it.key] = it.size }
        SelectionSummary(sel.size, sel.sumOf { sizes[it] ?: 0L })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SelectionSummary())

    fun toggle(key: String) {
        selected.value = selected.value.let { if (key in it) it - key else it + key }
    }

    fun loadApps() {
        if (apps.value != null) return
        viewModelScope.launch(Dispatchers.IO) { apps.value = queryApps() }
    }

    fun loadMusic() {
        if (music.value != null) return
        viewModelScope.launch(Dispatchers.IO) { music.value = queryMusic() }
    }

    fun addPicked(kind: PickKind, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val items = uris.mapNotNull { describe(kind, it) }
            val existing = picked.value[kind].orEmpty()
            val fresh = items.filter { n -> existing.none { it.key == n.key } }
            picked.value = picked.value + (kind to existing + fresh)
            selected.value = selected.value + fresh.map { it.key }
        }
    }

    fun removePicked(kind: PickKind, key: String) {
        picked.value = picked.value + (kind to picked.value[kind].orEmpty().filter { it.key != key })
        selected.value = selected.value - key
    }

    fun clear() {
        picked.value = emptyMap()
        selected.value = emptySet()
        pendingSources = emptyList()
    }

    /** Builds the sources for the current selection (off the main thread). */
    suspend fun buildSources() {
        val sel = selected.value
        val appList = apps.value.orEmpty()
        val uriItems = (music.value.orEmpty() + picked.value.values.flatten())
        pendingSources = withContext(Dispatchers.IO) {
            val out = ArrayList<ShareSource>()
            appList.filter { it.key in sel }.forEach { a ->
                val safe = a.label.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                if (a.splits.isEmpty()) {
                    ShareSources.fromApk(a.sourceDir, "$safe.apk")?.let(out::add)
                } else {
                    ShareSources.fromApk(a.sourceDir, "$safe-base.apk", a.label)?.let(out::add)
                    a.splits.forEach { s -> ShareSources.fromApk(s, "$safe-${File(s).name}", a.label)?.let(out::add) }
                }
            }
            uriItems.filter { it.key in sel }.forEach { i ->
                ShareSources.fromUri(ctx, i.uri, i.title)?.let(out::add)
            }
            out
        }
    }

    private fun describe(kind: PickKind, uri: Uri): PickItem? {
        if (kind == PickKind.DOC || kind == PickKind.FILE) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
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
        return PickItem("uri:$uri", name, ctx.contentResolver.getType(uri), size, uri)
    }

    @Suppress("DEPRECATION")
    private fun queryApps(): List<AppItem> {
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
            if (info.packageName == ctx.packageName || !seen.add(info.packageName)) continue
            val system = info.flags and ApplicationInfo.FLAG_SYSTEM != 0
            if (system && info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0) continue
            val splits = info.splitSourceDirs?.toList().orEmpty()
            val size = File(info.sourceDir).length() + splits.sumOf { File(it).length() }
            val icon = runCatching { pm.getApplicationIcon(info).toBitmap(96, 96).asImageBitmap() }.getOrNull()
            out += AppItem(info.packageName, r.loadLabel(pm).toString(), size, icon, info.sourceDir, splits)
        }
        return out.sortedBy { it.label.lowercase() }
    }

    private fun queryMusic(): List<PickItem> {
        val out = ArrayList<PickItem>()
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        runCatching {
            ctx.contentResolver.query(
                base,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.SIZE),
                "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE",
            )?.use { c ->
                while (c.moveToNext()) {
                    val uri = ContentUris.withAppendedId(base, c.getLong(0))
                    out += PickItem("audio:${c.getLong(0)}", c.getString(1) ?: "audio", c.getString(2), c.getLong(3), uri)
                }
            }
        }
        return out
    }
}
