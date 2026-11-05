package com.dextral.fileshare.ui.picker

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.DateRangePicker
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.dextral.fileshare.AppContainer
import com.dextral.fileshare.FileShareApp
import com.dextral.fileshare.R
import com.dextral.fileshare.media.MediaEntry
import com.dextral.fileshare.media.MediaKind
import com.dextral.fileshare.media.MediaQuery
import com.dextral.fileshare.media.MediaRow
import com.dextral.fileshare.media.SortOrder
import com.dextral.fileshare.media.TimeFilter
import com.dextral.fileshare.ui.common.formatSize
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

private const val THUMB_PX = 256

private fun containerOf(ctx: android.content.Context): AppContainer = (ctx.applicationContext as FileShareApp).container

/** A Photos/Videos/Music/Docs tab: permission gate, filter row, then a paged grid or list. */
@Composable
internal fun MediaTab(vm: PickerViewModel, kind: MediaKind, grid: Boolean, onOpenFolders: (() -> Unit)? = null) {
    MediaAccessGate(kind, onChanged = { vm.refresh(kind) }) { _ ->
        LaunchedEffect(kind) { vm.loadSources(kind) }
        Column(Modifier.fillMaxSize()) {
            FilterBar(vm, kind)
            Box(Modifier.weight(1f)) { MediaPaged(vm, kind, grid, onOpenFolders) }
        }
    }
}

@Composable
private fun MediaPaged(vm: PickerViewModel, kind: MediaKind, grid: Boolean, onOpenFolders: (() -> Unit)?) {
    val context = LocalContext.current
    val thumbs = remember { containerOf(context).thumbnails }
    val pager = remember(kind) { vm.pager(kind) }
    val items = pager.collectAsLazyPagingItems()
    val sel by vm.selection.collectAsState()
    val refresh = items.loadState.refresh

    if (refresh is LoadState.Loading && items.itemCount == 0) return Loading()
    if (refresh is LoadState.Error && items.itemCount == 0) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.load_failed))
            TextButton(onClick = { items.retry() }) { Text(stringResource(R.string.retry)) }
        }
        return
    }
    if (items.itemCount == 0 && refresh is LoadState.NotLoading) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.no_files), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (onOpenFolders != null) FoldersHint(onOpenFolders)
        }
        return
    }

    val key = items.itemKey<MediaRow> { if (it is MediaRow.Header) "h:${it.label}" else (it as MediaRow.Item).entry.key }
    val type = items.itemContentType { if (it is MediaRow.Header) 0 else 1 }

    if (grid) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(96.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 2.dp, end = 2.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(
                count = items.itemCount,
                key = key,
                span = { i -> if (items.peek(i) is MediaRow.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = type,
            ) { i ->
                when (val row = items[i]) {
                    is MediaRow.Header -> Text(
                        row.label, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().padding(start = 10.dp, top = 12.dp, bottom = 4.dp),
                    )
                    is MediaRow.Item -> {
                        val e = row.entry
                        MediaCell(e, e.key in sel, thumbs) { vm.toggle(Sel.Media(e)) }
                    }
                    null -> Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant))
                }
            }
        }
    } else {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (onOpenFolders != null) item(key = "folders-hint", contentType = 2) { FoldersHint(onOpenFolders) }
            items(count = items.itemCount, key = key, contentType = type) { i ->
                when (val row = items[i]) {
                    is MediaRow.Header -> Text(
                        row.label, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                    )
                    is MediaRow.Item -> {
                        val e = row.entry
                        SelectableRow(
                            selected = e.key in sel,
                            onClick = { vm.toggle(Sel.Media(e)) },
                            leading = { RowThumb(e, thumbs) },
                            title = e.name,
                            subtitle = listOfNotNull(formatSize(e.size), e.durationMs?.let(::formatDuration)).joinToString(" · "),
                        )
                    }
                    null -> Unit
                }
            }
        }
    }
}

@Composable
private fun FoldersHint(onOpen: () -> Unit) {
    AssistChip(
        onClick = onOpen,
        label = { Text(stringResource(R.string.docs_folders_hint)) },
        leadingIcon = { Icon(Icons.Filled.FolderOpen, null, Modifier.size(18.dp)) },
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

@Composable
private fun MediaCell(e: MediaEntry, selected: Boolean, thumbs: com.dextral.fileshare.media.ThumbnailLoader, onClick: () -> Unit) {
    var bmp by remember(e.key) { mutableStateOf(thumbs.cached(e, THUMB_PX)) }
    LaunchedEffect(e.key) { if (bmp == null) bmp = thumbs.load(e, THUMB_PX) }
    val scale by animateFloatAsState(if (selected) 0.86f else 1f, label = "sel")
    Box(
        Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxSize().scale(scale).clip(RoundedCornerShape(if (selected) 8.dp else 0.dp))) {
            val img = remember(bmp) { bmp?.asImageBitmap() }
            if (img != null) {
                Image(
                    img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                    colorFilter = if (selected) ColorFilter.tint(Color.Black.copy(alpha = 0.25f), androidx.compose.ui.graphics.BlendMode.Darken) else null,
                )
            }
            if (e.kind == MediaKind.VIDEO && e.durationMs != null) {
                Text(
                    formatDuration(e.durationMs), color = Color.White, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        if (selected) {
            Box(
                Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimary) }
        }
    }
}

@Composable
private fun RowThumb(e: MediaEntry, thumbs: com.dextral.fileshare.media.ThumbnailLoader) {
    var bmp by remember(e.key) { mutableStateOf(thumbs.cached(e, 96)) }
    if (e.kind == MediaKind.AUDIO) LaunchedEffect(e.key) { if (bmp == null) bmp = thumbs.load(e, 96) }
    val img = remember(bmp) { bmp?.asImageBitmap() }
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (img != null) Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(if (e.kind == MediaKind.AUDIO) Icons.Filled.MusicNote else Icons.Filled.InsertDriveFile, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun formatDuration(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

// ---------------------------------------------------------------------- filters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterBar(vm: PickerViewModel, kind: MediaKind) {
    val query by vm.query(kind).collectAsState()
    val chips by vm.sourceChips.collectAsState()
    var searching by remember(kind) { mutableStateOf(query.search.isNotEmpty()) }
    var text by remember(kind) { mutableStateOf(query.search) }
    var sortMenu by remember { mutableStateOf(false) }
    var datePicker by remember { mutableStateOf(false) }

    LaunchedEffect(kind, text) {
        if (text != query.search) delay(300)
        vm.updateQuery(kind) { it.copy(search = text.trim()) }
    }

    Column {
        if (searching) {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                placeholder = { Text(stringResource(R.string.search_hint)) },
                trailingIcon = {
                    IconButton(onClick = { text = ""; searching = false }) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item(key = "search") {
                IconButton(onClick = { searching = !searching; if (!searching) text = "" }) { Icon(Icons.Filled.Search, stringResource(R.string.search)) }
            }
            item(key = "sort") {
                Box {
                    IconButton(onClick = { sortMenu = true }) { Icon(Icons.Filled.SwapVert, stringResource(R.string.sort)) }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        SortOrder.entries.forEach { o ->
                            DropdownMenuItem(
                                text = { Text(stringResource(sortLabel(o))) },
                                leadingIcon = { if (o == query.sort) Icon(Icons.Filled.Check, null) },
                                onClick = { sortMenu = false; vm.updateQuery(kind) { it.copy(sort = o) } },
                            )
                        }
                    }
                }
            }
            val times = listOf(
                TimeFilter.Recent to R.string.time_recent, TimeFilter.Today to R.string.time_today,
                TimeFilter.ThisWeek to R.string.time_week, TimeFilter.ThisMonth to R.string.time_month,
                TimeFilter.ThisYear to R.string.time_year,
            )
            items(times.size, key = { "t$it" }) { i ->
                val (f, label) = times[i]
                FilterChip(selected = query.time == f, onClick = { vm.updateQuery(kind) { it.copy(time = f) } }, label = { Text(stringResource(label)) })
            }
            item(key = "custom") {
                FilterChip(
                    selected = query.time is TimeFilter.Range,
                    onClick = { datePicker = true },
                    label = { Text(stringResource(R.string.time_custom)) },
                )
            }
            val sources = chips[kind].orEmpty()
            items(sources.size, key = { "s:" + sources[it].first.id }) { i ->
                val (src, count) = sources[i]
                FilterChip(
                    selected = query.source == src,
                    onClick = { vm.updateQuery(kind) { it.copy(source = if (it.source == src) null else src) } },
                    label = { Text("${src.label} ($count)") },
                )
            }
        }
    }

    if (datePicker) {
        val state = rememberDateRangePickerState()
        DatePickerDialog(
            onDismissRequest = { datePicker = false },
            confirmButton = {
                TextButton(
                    enabled = state.selectedStartDateMillis != null,
                    onClick = {
                        val start = state.selectedStartDateMillis!!
                        val end = state.selectedEndDateMillis ?: start
                        val zone = ZoneId.systemDefault()
                        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                        val from = day(start).atStartOfDay(zone).toInstant().toEpochMilli()
                        val to = day(end).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                        vm.updateQuery(kind) { it.copy(time = TimeFilter.Range(from, to)) }
                        datePicker = false
                    },
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { datePicker = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DateRangePicker(state, modifier = Modifier.weight(1f, fill = false)) }
    }
}

private fun sortLabel(o: SortOrder): Int = when (o) {
    SortOrder.NEWEST -> R.string.sort_newest
    SortOrder.OLDEST -> R.string.sort_oldest
    SortOrder.LARGEST -> R.string.sort_largest
    SortOrder.SMALLEST -> R.string.sort_smallest
    SortOrder.NAME -> R.string.sort_name
}
