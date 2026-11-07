package com.dextral.fileshare.ui.history

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dextral.fileshare.AppContainer
import com.dextral.fileshare.R
import com.dextral.fileshare.ads.BannerAd
import com.dextral.fileshare.data.HistoryEntity
import com.dextral.fileshare.ui.common.formatSize
import com.dextral.fileshare.ui.common.openSaved
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = container.historyRepository
    val items by repo.history.collectAsStateWithLifecycle(initialValue = emptyList())
    val adsRemoved by container.billingManager.adsRemoved.collectAsStateWithLifecycle()
    val adsReady by container.adsManager.ready.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val grouped = remember(items) { items.groupBy { Instant.ofEpochMilli(it.timestampMs).atZone(zone).toLocalDate() } }
    val dayFmt = remember { DateFormat.getMediumDateFormat(context) }
    val timeFmt = remember { DateFormat.getTimeFormat(context) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.history)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (items.isNotEmpty()) {
                        IconButton(onClick = { confirmClear = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.clear_history)) }
                    }
                },
            )
        },
        bottomBar = { if (!adsRemoved && adsReady) BannerAd() },
    ) { padding ->
        if (items.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.history_empty)) }
        } else {
            LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                grouped.forEach { (day, rows) ->
                    item(key = "h$day") {
                        Text(
                            dayFmt.format(Date(rows.first().timestampMs)),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                        )
                    }
                    items(rows.size, key = { rows[it].id }) { i ->
                        HistoryRow(rows[i], timeFmt.format(Date(rows[i].timestampMs))) {
                            val r = rows[i]
                            if (r.isReceived && r.success && r.uri != null) openSaved(context, r.uri, r.mimeType, r.fileName)
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.clear_history)) },
            text = { Text(stringResource(R.string.clear_history_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch { repo.clear() }
                }) { Text(stringResource(R.string.clear)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun HistoryRow(r: HistoryEntity, time: String, @Suppress("UNUSED_PARAMETER") onClick: () -> Unit) {
    val file = if (r.isReceived && r.success && r.uri != null) com.dextral.fileshare.ui.common.ReceivedFileHandle(r.uri, r.mimeType, r.fileName) else null
    com.dextral.fileshare.ui.common.ReceivedFileActions(file) { rowModifier, trailing ->
    ListItem(
        modifier = Modifier.fillMaxWidth().then(rowModifier),
        trailingContent = { trailing() },
        leadingContent = { com.dextral.fileshare.ui.common.FileTypeIcon(r.fileName, r.mimeType, if (r.success) r.uri else null, incoming = r.isReceived) },
        headlineContent = { Text(r.fileName, maxLines = 1) },
        supportingContent = {
            Column {
                val peer = r.peer?.let { " · $it" }.orEmpty()
                Text("${formatSize(r.sizeBytes)} · $time$peer")
                if (!r.success) Text(stringResource(R.string.status_failed), color = MaterialTheme.colorScheme.error)
            }
        },
    )
    }
}
