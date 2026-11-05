package com.dextral.fileshare.ui.picker

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.dextral.fileshare.R
import com.dextral.fileshare.media.MediaAccess
import com.dextral.fileshare.media.MediaKind
import com.dextral.fileshare.media.MediaPermissions
import com.dextral.fileshare.ui.common.findActivity
import com.dextral.fileshare.ui.common.formatSize
import com.dextral.fileshare.ui.perm.openAppSettings

private val LIST_PADDING = PaddingValues(bottom = 96.dp)

/**
 * Tabbed picker used by phone-to-phone Send and Share to PC. The caller supplies the bars; the
 * extended FAB "Send (N) · size" is always shown and calls [onSend] (the selection is still intact).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickerScreen(
    vm: PickerViewModel,
    topBar: @Composable () -> Unit,
    onSend: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: SnackbarHostState? = null,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val summary by vm.summary.collectAsState()
    val titles = listOf(R.string.tab_apps, R.string.tab_photos, R.string.tab_videos, R.string.tab_music, R.string.tab_docs, R.string.tab_files)

    Scaffold(
        topBar = topBar,
        bottomBar = bottomBar,
        snackbarHost = { snackbarHost?.let { SnackbarHost(it) } },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { if (summary.count > 0) onSend() },
                icon = { Icon(Icons.Filled.Send, null) },
                text = { Text(stringResource(R.string.send_fab, summary.count, formatSize(summary.bytes))) },
                containerColor = if (summary.count > 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (summary.count > 0) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                titles.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(stringResource(t)) }) }
            }
            when (tab) {
                0 -> AppsTab(vm)
                1 -> MediaTab(vm, MediaKind.IMAGE, grid = true)
                2 -> MediaTab(vm, MediaKind.VIDEO, grid = true)
                3 -> MediaTab(vm, MediaKind.AUDIO, grid = false)
                4 -> MediaTab(vm, MediaKind.DOCUMENT, grid = false, onOpenFolders = { tab = 5 })
                else -> FilesTab(vm)
            }
        }
    }
}

@Composable
internal fun Loading() = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

@Composable
private fun AppsTab(vm: PickerViewModel) {
    LaunchedEffect(Unit) { vm.loadApps() }
    val apps by vm.apps.collectAsState()
    val sel by vm.selection.collectAsState()
    val list = apps ?: return Loading()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = LIST_PADDING) {
        items(list, key = { it.pkg }) { a ->
            SelectableRow(
                selected = "app:${a.pkg}" in sel,
                onClick = { vm.toggle(Sel.App(a)) },
                leading = { if (a.icon != null) Image(a.icon, null, Modifier.size(40.dp)) else Spacer(Modifier.size(40.dp)) },
                title = a.label,
                subtitle = formatSize(a.size),
            )
        }
    }
}

/**
 * Wraps a media tab with its permission UI: a rationale card when [MediaAccess.DENIED], a banner for
 * [MediaAccess.PARTIAL] (Android 14+). Access is re-read on every ON_RESUME.
 */
@Composable
internal fun MediaAccessGate(kind: MediaKind, onChanged: () -> Unit, content: @Composable (MediaAccess) -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    @Suppress("UNUSED_EXPRESSION") tick
    val access = MediaPermissions.access(context, kind)
    val perms = remember(kind) { MediaPermissions.requestFor(kind) }
    var permanentlyDenied by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val activity = context.findActivity()
        permanentlyDenied = result.any { (p, ok) -> !ok && activity?.shouldShowRequestPermissionRationale(p) == false }
        tick++
        onChanged()
    }
    val selectMore = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onChanged() }

    // Refresh the pager when access changes (granted in settings, partial -> full, ...). Skip the first value.
    var seen by remember { mutableStateOf(access) }
    LaunchedEffect(access) {
        if (access != seen) {
            seen = access
            onChanged()
        }
    }

    if (access == MediaAccess.DENIED) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Card { Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(kindRationale(kind)), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.size(12.dp))
                Button(onClick = { if (permanentlyDenied) openAppSettings(context) else launcher.launch(perms) }) {
                    Text(stringResource(if (permanentlyDenied) R.string.perm_open_settings else R.string.grant_access))
                }
            } }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        if (access == MediaAccess.PARTIAL) {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp)) {
                    Text(stringResource(R.string.partial_access), style = MaterialTheme.typography.bodyMedium)
                    Row {
                        if (Build.VERSION.SDK_INT >= 34) {
                            TextButton(onClick = { selectMore.launch(arrayOf(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)) }) { Text(stringResource(R.string.select_more)) }
                        }
                        TextButton(onClick = { openAppSettings(context) }) { Text(stringResource(R.string.allow_all)) }
                    }
                }
            }
        }
        Box(Modifier.weight(1f)) { content(access) }
    }
}

private fun kindRationale(kind: MediaKind): Int = when (kind) {
    MediaKind.IMAGE -> R.string.perm_photos_rationale
    MediaKind.VIDEO -> R.string.perm_videos_rationale
    MediaKind.AUDIO -> R.string.perm_audio_rationale
    MediaKind.DOCUMENT -> R.string.perm_docs_rationale
}

@Composable
internal fun SelectableRow(
    selected: Boolean,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
    title: String,
    subtitle: String?,
    trailing: @Composable (() -> Unit)? = null,
) {
    ListItem(
        modifier = Modifier.fillMaxWidth().clickableRow(onClick),
        colors = androidx.compose.material3.ListItemDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        ),
        leadingContent = leading,
        headlineContent = { Text(title, maxLines = 1) },
        supportingContent = subtitle?.let { { Text(it, maxLines = 1) } },
        trailingContent = trailing ?: {
            androidx.compose.material3.Checkbox(checked = selected, onCheckedChange = null)
        },
    )
}

internal fun Modifier.clickableRow(onClick: () -> Unit): Modifier = this.then(Modifier.clickable(onClick = onClick))
