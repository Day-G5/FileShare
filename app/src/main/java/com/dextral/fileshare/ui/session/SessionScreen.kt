package com.dextral.fileshare.ui.session

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dextral.fileshare.AppContainer
import com.dextral.fileshare.R
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dextral.fileshare.transfer.net.NetworkMode
import com.dextral.fileshare.transfer.session.ItemStatus
import com.dextral.fileshare.transfer.session.SessionPhase
import com.dextral.fileshare.transfer.session.SessionRole
import com.dextral.fileshare.transfer.session.SessionState
import com.dextral.fileshare.transfer.session.TransferItemState
import com.dextral.fileshare.ui.common.QrImage
import com.dextral.fileshare.ui.common.copyToClipboard
import com.dextral.fileshare.ui.common.formatSize
import com.dextral.fileshare.ui.common.formatSpeed
import com.dextral.fileshare.ui.common.openSaved
import com.dextral.fileshare.ui.perm.PermissionGate
import com.dextral.fileshare.ui.perm.optionalNotificationPermissions
import com.dextral.fileshare.ui.perm.transferNetworkPermissions
import com.dextral.fileshare.ui.picker.PickerViewModel
import android.Manifest

enum class SessionKind { SEND, PC_SHARE, RECEIVE, RESUME }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(kind: SessionKind, container: AppContainer, picker: PickerViewModel, onExit: () -> Unit) {
    val sm = container.sessionManager
    val state by sm.state.collectAsStateWithLifecycle()
    var confirmStop by remember { mutableStateOf(false) }

    fun finish() {
        sm.reset()
        picker.clear()
        onExit()
    }

    val atScanner = kind == SessionKind.RECEIVE && state.phase == SessionPhase.IDLE
    BackHandler {
        when {
            state.phase.isActive -> confirmStop = true
            atScanner -> onExit()
            else -> finish()
        }
    }
    if (kind == SessionKind.RESUME && state.phase == SessionPhase.IDLE) LaunchedEffect(Unit) { onExit() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            when (kind) {
                                SessionKind.SEND -> R.string.send
                                SessionKind.PC_SHARE -> R.string.share_to_pc
                                SessionKind.RECEIVE -> R.string.receive
                                SessionKind.RESUME -> R.string.transfer
                            }
                        )
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        when {
                            state.phase.isActive -> confirmStop = true
                            atScanner -> onExit()
                            else -> finish()
                        }
                    }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (kind) {
                SessionKind.SEND, SessionKind.PC_SHARE -> PermissionGate(
                    required = transferNetworkPermissions() +
                        // PC uploads are written straight to Downloads on Android 8/9.
                        if (kind == SessionKind.PC_SHARE && Build.VERSION.SDK_INT <= 28) listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE) else emptyList(),
                    optional = optionalNotificationPermissions(),
                    needLocationServices = true,
                    rationale = stringResource(if (Build.VERSION.SDK_INT >= 33) R.string.perm_send_rationale else R.string.perm_send_rationale_legacy),
                ) {
                    val wifi = remember { sm.currentWifi() }
                    var started by remember { mutableStateOf(false) }
                    var useWifi by remember { mutableStateOf(sm.networkPrefs.lastMode != NetworkMode.HOTSPOT) }
                    fun begin(mode: NetworkMode?) {
                        started = true
                        if (mode != null) sm.networkPrefs.lastMode = mode
                        if (kind == SessionKind.SEND) sm.startSend(picker.pendingSources, mode) else sm.startPcShare(picker.pendingSources, mode)
                    }
                    if (!wifi.connected) {
                        LaunchedEffect(Unit) {
                            if (sm.state.value.phase == SessionPhase.IDLE) begin(null)
                        }
                    }
                    if (wifi.connected && !started && state.phase == SessionPhase.IDLE) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(8.dp)) {
                                    Row(Modifier.fillMaxWidth().clickable { useWifi = true }, verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(selected = useWifi, onClick = { useWifi = true })
                                        Text(
                                            if (wifi.name.isNullOrBlank()) stringResource(R.string.net_use_wifi_unnamed)
                                            else stringResource(R.string.net_use_wifi, wifi.name!!)
                                        )
                                    }
                                    Row(Modifier.fillMaxWidth().clickable { useWifi = false }, verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(selected = !useWifi, onClick = { useWifi = false })
                                        Text(stringResource(R.string.net_create_hotspot))
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(
                                stringResource(R.string.net_isolation_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(20.dp))
                            Button(
                                onClick = { begin(if (useWifi) NetworkMode.WIFI else NetworkMode.HOTSPOT) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.start)) }
                        }
                    } else {
                        SessionBody(state, onStop = { confirmStop = true }, onDone = ::finish, onRestart = { sm.restart() })
                    }
                }
                SessionKind.RECEIVE -> {
                    val perms = buildList {
                        add(Manifest.permission.CAMERA)
                        addAll(transferNetworkPermissions())
                        if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    }
                    val rationale = stringResource(
                        if (Build.VERSION.SDK_INT >= 33) R.string.perm_receive_rationale else R.string.perm_receive_rationale_legacy
                    ) + if (Build.VERSION.SDK_INT <= 28) "\n\n" + stringResource(R.string.perm_storage_rationale) else ""
                    // Android 8/9 join the hotspot via the legacy API, which can only see the SSID with Location on.
                    PermissionGate(
                        required = perms,
                        optional = optionalNotificationPermissions(),
                        needLocationServices = Build.VERSION.SDK_INT <= 28,
                        rationale = rationale,
                    ) {
                        var manual by remember { mutableStateOf(false) }
                        // Lets the sender see this phone and whether it can do 5 GHz (band choice).
                        androidx.compose.runtime.DisposableEffect(Unit) {
                            sm.startNearbyAdvert()
                            onDispose { sm.stopNearbyAdvert() }
                        }
                        if (state.phase == SessionPhase.IDLE) {
                            if (manual) ManualConnect(sm) { manual = false } else ScanContent(sm::startReceive) { manual = true }
                        }
                        else SessionBody(state, onStop = { confirmStop = true }, onDone = ::finish)
                    }
                }
                SessionKind.RESUME -> SessionBody(state, onStop = { confirmStop = true }, onDone = ::finish)
            }
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(R.string.stop_title)) },
            text = { Text(stringResource(R.string.stop_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    sm.stop()
                }) { Text(stringResource(R.string.action_stop)) }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.keep_going)) } },
        )
    }
}

@Composable
private fun ScanContent(startReceive: (String) -> Boolean, onManual: () -> Unit) {
    var invalid by remember { mutableStateOf(false) }
    var lastBad by remember { mutableStateOf(0L) }
    Box(Modifier.fillMaxSize()) {
        QrScanner(
            onCode = { text ->
                val now = System.currentTimeMillis()
                if (now - lastBad > 1500) {
                    if (!startReceive(text)) {
                        invalid = true
                        lastBad = now
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (invalid) {
                Text(
                    stringResource(R.string.not_fileshare_code),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            Card { Text(stringResource(R.string.scan_hint), Modifier.padding(16.dp), textAlign = TextAlign.Center) }
            Spacer(Modifier.height(8.dp))
            Button(onClick = onManual) { Text(stringResource(R.string.manual_open)) }
        }
    }
}

@Composable
private fun SessionBody(state: SessionState, onStop: () -> Unit, onDone: () -> Unit, onRestart: (() -> Unit)? = null) {
    when (state.phase) {
        SessionPhase.IDLE, SessionPhase.PREPARING, SessionPhase.CONNECTING -> Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text(state.statusMessage ?: stringResource(R.string.preparing), textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            if (state.phase.isActive) OutlinedButton(onClick = onStop) { Text(stringResource(R.string.action_stop)) }
            ShareLogButton()
        }
        SessionPhase.WAITING_FOR_PEER -> WaitingContent(state, onStop)
        else -> Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { ProgressContent(state, onStop, onDone, onRestart) }
            if (state.phase.isTerminal) ShareLogButton(Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

@Composable
private fun WaitingContent(state: SessionState, onStop: () -> Unit) {
    val context = LocalContext.current
    val pc = state.role == SessionRole.PC_SHARE
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (pc && state.pcUrl != null) {
            Text(stringResource(R.string.pc_open_url), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            SelectionContainer {
                Text(
                    state.pcUrl, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center,
                )
            }
            TextButton(onClick = { copyToClipboard(context, "URL", state.pcUrl) }) {
                Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.copy))
            }
            state.pin?.let { pin ->
                Text(stringResource(R.string.pin_label), style = MaterialTheme.typography.labelLarge)
                Text(
                    pin, fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    letterSpacing = 12.sp, textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.pc_pin_hint), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            QrImage(state.qrContent ?: state.pcUrl)
        } else {
            Text(stringResource(R.string.send_scan_hint), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            state.qrContent?.let { QrImage(it) }
        }
        if (!state.networkName.isNullOrBlank() && (!pc || state.usingHotspot)) {
            Spacer(Modifier.height(20.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(if (state.usingHotspot) R.string.hotspot_label else R.string.wifi_label), style = MaterialTheme.typography.labelLarge)
                    Text(state.networkName, style = MaterialTheme.typography.titleMedium)
                    if (!state.networkPassword.isNullOrBlank()) {
                        Text(stringResource(R.string.password_label, state.networkPassword), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        if (!pc) state.pin?.let { code ->
            // For a receiver whose camera can't scan: it types network, password and this code.
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.send_code_label), style = MaterialTheme.typography.labelLarge)
            Text(code, fontSize = 36.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, letterSpacing = 10.sp)
            val host = state.pcUrl?.substringAfter("://")?.substringBefore(':')
            Text(
                if (state.usingHotspot) stringResource(R.string.send_no_camera_hint)
                else stringResource(R.string.send_no_camera_hint_wifi, host.orEmpty()),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
        }
        state.statusMessage?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(24.dp))
        OutlinedButton(onClick = onStop) { Text(stringResource(R.string.action_stop)) }
        ShareLogButton()
    }
}

/** For testers: sends the FSConnect timing log through the share sheet. */
@Composable
private fun ShareLogButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    TextButton(onClick = { com.dextral.fileshare.ui.common.shareConnectLog(context) }, modifier = modifier) {
        Text(stringResource(R.string.share_connect_log))
    }
}

@Composable
private fun ProgressContent(state: SessionState, onStop: () -> Unit, onDone: () -> Unit, onRestart: (() -> Unit)? = null) {
    val context = LocalContext.current
    val terminal = state.phase.isTerminal
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            state.peerName?.let { Text(stringResource(R.string.peer_label, it), style = MaterialTheme.typography.bodyMedium) }
            if (state.bandMhz > 0) {
                Text(
                    stringResource(if (state.bandMhz >= 4900) R.string.band_5ghz else R.string.band_24ghz),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                )
            }
            if (terminal) {
                Text(
                    when (state.phase) {
                        SessionPhase.COMPLETED -> stringResource(R.string.summary_done, state.completedCount, state.failedCount)
                        SessionPhase.CANCELLED -> stringResource(R.string.summary_cancelled)
                        else -> state.error ?: stringResource(R.string.summary_failed)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = if (state.phase == SessionPhase.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${formatSize(state.doneBytes)} / ${formatSize(state.totalBytes)}", style = MaterialTheme.typography.bodySmall)
                if (!terminal) Text(formatSpeed(state.speedBps), style = MaterialTheme.typography.bodySmall)
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(state.items, key = { it.id }) { ItemRow(it) { openSaved(context, it.savedUri!!, it.mime, it.name) } }
        }
        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            if (terminal && state.phase == SessionPhase.FAILED && state.restartable && onRestart != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onRestart) { Text(stringResource(R.string.restart)) }
                    OutlinedButton(onClick = onDone) { Text(stringResource(R.string.done)) }
                }
            } else if (terminal) Button(onClick = onDone) { Text(stringResource(R.string.done)) }
            else OutlinedButton(onClick = onStop) { Text(stringResource(R.string.action_stop)) }
        }
    }
}

@Composable
internal fun ItemRow(item: TransferItemState, @Suppress("UNUSED_PARAMETER") onOpen: () -> Unit = {}) {
    val openable = item.incoming && item.status == ItemStatus.DONE && item.savedUri != null
    // Tap opens with the phone's own apps; long-press / ⋮ for Open with, Share, Show in folder, Delete.
    com.dextral.fileshare.ui.common.ReceivedFileActions(
        if (openable) com.dextral.fileshare.ui.common.ReceivedFileHandle(item.savedUri!!, item.mime, item.name) else null,
    ) { rowModifier, trailing ->
    ListItem(
        modifier = rowModifier,
        trailingContent = { trailing() },
        leadingContent = { com.dextral.fileshare.ui.common.FileTypeIcon(item.name, item.mime, item.savedUri, incoming = item.incoming) },
        headlineContent = { Text(item.name, maxLines = 1) },
        supportingContent = {
            Column {
                val status = when (item.status) {
                    ItemStatus.QUEUED -> stringResource(R.string.status_queued)
                    ItemStatus.ACTIVE -> stringResource(R.string.status_active)
                    ItemStatus.DONE -> stringResource(R.string.status_done)
                    ItemStatus.FAILED -> stringResource(R.string.status_failed)
                }
                Text("${formatSize(item.size)} · $status")
                if (item.status == ItemStatus.ACTIVE) LinearProgressIndicator(progress = { item.fraction }, modifier = Modifier.fillMaxWidth())
                if (item.status == ItemStatus.FAILED && item.error != null) Text(item.error, color = MaterialTheme.colorScheme.error)
            }
        },
    )
    }
}
