package com.dextral.fileshare.ui.picker

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dextral.fileshare.FileShareApp
import com.dextral.fileshare.R
import com.dextral.fileshare.media.FolderEntry
import com.dextral.fileshare.media.GrantedFolder
import com.dextral.fileshare.ui.common.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Files tab: folders the user granted (SAF), drill-down browsing, "Add folder" and a "Pick files" fallback. */
@Composable
internal fun FilesTab(vm: PickerViewModel) {
    val context = LocalContext.current
    val repo = remember { (context.applicationContext as FileShareApp).container.folderRepository }
    val browse by vm.browse.collectAsState()
    val sel by vm.selection.collectAsState()
    val picked by vm.pickedFiles.collectAsState()
    var folderTick by remember { mutableIntStateOf(0) }
    var folders by remember { mutableStateOf<List<GrantedFolder>>(emptyList()) }
    LaunchedEffect(folderTick) { folders = withContext(Dispatchers.IO) { repo.grantedFolders() } }

    val addFolder = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == Activity.RESULT_OK && uri != null) {
            runCatching { repo.addFolder(uri) }
            folderTick++
        }
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addPicked(it) }

    val b = browse
    if (b != null) {
        BackHandler { vm.browse.value = if (b.path.isEmpty()) null else b.copy(path = b.path.dropLast(1)) }
        BrowseList(vm, repo, b, sel.keys)
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        item(key = "info") {
            Text(
                stringResource(R.string.files_info), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
            )
        }
        item(key = "buttons") {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { addFolder.launch(repo.openTreeIntent()) }) {
                    Icon(Icons.Filled.CreateNewFolder, null, Modifier.size(18.dp))
                    Text(stringResource(R.string.add_folder), Modifier.padding(start = 8.dp))
                }
                OutlinedButton(onClick = { pickFiles.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.pick_files)) }
            }
        }
        item(key = "suggestions") {
            val suggestions = remember { repo.suggestions() }
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(suggestions, key = { it.label }) { s ->
                    AssistChip(onClick = { addFolder.launch(repo.openTreeIntent(s.initialUri)) }, label = { Text(s.label) })
                }
            }
        }
        if (folders.isNotEmpty()) {
            item(key = "folders-h") { SectionTitle(R.string.folders) }
            items(folders, key = { "f:" + it.treeUri }) { f ->
                ListItem(
                    modifier = Modifier.fillMaxWidth().clickableRow { vm.browse.value = BrowseState(f) },
                    leadingContent = { Icon(Icons.Filled.Folder, null) },
                    headlineContent = { Text(f.name, maxLines = 1) },
                    trailingContent = {
                        IconButton(onClick = { repo.removeFolder(f.treeUri); folderTick++ }) { Icon(Icons.Filled.Close, stringResource(R.string.remove)) }
                    },
                )
            }
        }
        if (picked.isNotEmpty()) {
            item(key = "picked-h") { SectionTitle(R.string.picked_files) }
            items(picked, key = { it.key }) { p ->
                SelectableRow(
                    selected = p.key in sel,
                    onClick = { vm.toggle(Sel.Picked(p)) },
                    leading = { Icon(Icons.Filled.InsertDriveFile, null) },
                    title = p.title,
                    subtitle = formatSize(p.size),
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(res: Int) =
    Text(stringResource(res), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))

@Composable
private fun BrowseList(vm: PickerViewModel, repo: com.dextral.fileshare.media.FolderRepository, b: BrowseState, selected: Set<String>) {
    val docId = b.path.lastOrNull()?.documentId
    var entries by remember(b.root.treeUri, docId) { mutableStateOf<List<FolderEntry>?>(null) }
    LaunchedEffect(b.root.treeUri, docId) { entries = repo.list(b.root.treeUri, docId) }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            IconButton(onClick = { vm.browse.value = if (b.path.isEmpty()) null else b.copy(path = b.path.dropLast(1)) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            Text((listOf(b.root.name) + b.path.map { it.name }).joinToString(" / "), maxLines = 1, style = MaterialTheme.typography.titleSmall)
        }
        val list = entries
        when {
            list == null -> Loading()
            list.isEmpty() -> Text(stringResource(R.string.folder_empty), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 96.dp)) {
                items(list, key = { it.key }) { e ->
                    if (e.isDirectory) {
                        ListItem(
                            modifier = Modifier.fillMaxWidth().clickableRow { vm.browse.value = b.copy(path = b.path + e) },
                            leadingContent = { Icon(Icons.Filled.Folder, null) },
                            headlineContent = { Text(e.name, maxLines = 1) },
                        )
                    } else {
                        SelectableRow(
                            selected = e.key in selected,
                            onClick = { vm.toggle(Sel.Folder(e)) },
                            leading = { Icon(Icons.Filled.InsertDriveFile, null) },
                            title = e.name,
                            subtitle = formatSize(e.size),
                        )
                    }
                }
            }
        }
    }
}
