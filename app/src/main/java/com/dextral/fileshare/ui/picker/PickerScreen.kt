package com.dextral.fileshare.ui.picker

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dextral.fileshare.R
import com.dextral.fileshare.ui.common.formatSize
import com.dextral.fileshare.ui.perm.PermissionGate
import com.dextral.fileshare.ui.perm.audioPermission
import kotlinx.coroutines.launch

private val DOC_MIMES = arrayOf(
    "application/pdf", "text/*", "application/rtf", "text/csv",
    "application/msword", "application/vnd.ms-excel", "application/vnd.ms-powerpoint",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.spreadsheet",
    "application/vnd.oasis.opendocument.presentation",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickerScreen(vm: PickerViewModel, pcShare: Boolean, onBack: () -> Unit, onSend: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val summary by vm.summary.collectAsState()
    val picked by vm.picked.collectAsState()
    val scope = rememberCoroutineScope()

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { vm.addPicked(PickKind.PHOTO, it) }
    val videos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { vm.addPicked(PickKind.VIDEO, it) }
    val docs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addPicked(PickKind.DOC, it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addPicked(PickKind.FILE, it) }

    val titles = listOf(R.string.tab_apps, R.string.tab_photos, R.string.tab_videos, R.string.tab_music, R.string.tab_docs, R.string.tab_files)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (pcShare) R.string.share_to_pc else R.string.send)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.selected_count, summary.count), style = MaterialTheme.typography.titleMedium)
                        Text(formatSize(summary.bytes), style = MaterialTheme.typography.bodyMedium)
                    }
                    Button(
                        enabled = summary.count > 0 || pcShare,
                        onClick = { scope.launch { vm.buildSources(); onSend() } },
                    ) { Text(stringResource(if (pcShare && summary.count == 0) R.string.continue_without_files else R.string.send)) }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                titles.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(stringResource(t)) }) }
            }
            when (tab) {
                0 -> AppsTab(vm)
                1 -> PickedTab(picked[PickKind.PHOTO].orEmpty(), R.string.add_photos, vm, PickKind.PHOTO) {
                    photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                2 -> PickedTab(picked[PickKind.VIDEO].orEmpty(), R.string.add_videos, vm, PickKind.VIDEO) {
                    videos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                }
                3 -> MusicTab(vm)
                4 -> PickedTab(picked[PickKind.DOC].orEmpty(), R.string.add_docs, vm, PickKind.DOC) { docs.launch(DOC_MIMES) }
                else -> PickedTab(picked[PickKind.FILE].orEmpty(), R.string.add_files, vm, PickKind.FILE) { files.launch(arrayOf("*/*")) }
            }
        }
    }
}

@Composable
private fun Loading() = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

@Composable
private fun AppsTab(vm: PickerViewModel) {
    LaunchedEffect(Unit) { vm.loadApps() }
    val apps by vm.apps.collectAsState()
    val sel by vm.selected.collectAsState()
    val list = apps ?: return Loading()
    LazyColumn(Modifier.fillMaxSize()) {
        items(list, key = { it.pkg }) { a ->
            ListItem(
                modifier = Modifier.fillMaxWidth().clickableRow { vm.toggle(a.key) },
                leadingContent = {
                    if (a.icon != null) Image(a.icon, null, Modifier.size(40.dp)) else Spacer(Modifier.size(40.dp))
                },
                headlineContent = { Text(a.label, maxLines = 1) },
                supportingContent = { Text(formatSize(a.size)) },
                trailingContent = { Checkbox(checked = a.key in sel, onCheckedChange = { vm.toggle(a.key) }) },
            )
        }
    }
}

@Composable
private fun MusicTab(vm: PickerViewModel) {
    PermissionGate(
        required = listOf(audioPermission()),
        rationale = stringResource(R.string.perm_audio_rationale),
    ) {
        LaunchedEffect(Unit) { vm.loadMusic() }
        val music by vm.music.collectAsState()
        val sel by vm.selected.collectAsState()
        val list = music ?: return@PermissionGate Loading()
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.no_music)) }
            return@PermissionGate
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(list, key = { it.key }) { m ->
                ListItem(
                    modifier = Modifier.fillMaxWidth().clickableRow { vm.toggle(m.key) },
                    headlineContent = { Text(m.title, maxLines = 1) },
                    supportingContent = { Text(listOfNotNull(m.subtitle, formatSize(m.size)).joinToString(" · "), maxLines = 1) },
                    trailingContent = { Checkbox(checked = m.key in sel, onCheckedChange = { vm.toggle(m.key) }) },
                )
            }
        }
    }
}

@Composable
private fun PickedTab(items: List<PickItem>, addLabel: Int, vm: PickerViewModel, kind: PickKind, onAdd: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        OutlinedButton(onClick = onAdd, Modifier.padding(16.dp)) { Text(stringResource(addLabel)) }
        if (items.isEmpty()) {
            Text(stringResource(R.string.nothing_picked), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.weight(1f)) {
            items(items, key = { it.key }) { i ->
                ListItem(
                    headlineContent = { Text(i.title, maxLines = 1) },
                    supportingContent = { Text(formatSize(i.size)) },
                    trailingContent = {
                        IconButton(onClick = { vm.removePicked(kind, i.key) }) { Icon(Icons.Filled.Close, stringResource(R.string.remove)) }
                    },
                )
            }
        }
    }
}

private fun Modifier.clickableRow(onClick: () -> Unit): Modifier = this.then(Modifier.clickable(onClick = onClick))
