package com.dextral.fileshare.ui.pc

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dextral.fileshare.AppContainer
import com.dextral.fileshare.R
import com.dextral.fileshare.transfer.net.NetworkMode
import com.dextral.fileshare.transfer.session.ItemStatus
import com.dextral.fileshare.transfer.session.SessionPhase
import com.dextral.fileshare.transfer.session.SessionState
import com.dextral.fileshare.ui.common.QrImage
import com.dextral.fileshare.ui.common.copyToClipboard
import com.dextral.fileshare.ui.common.formatSize
import com.dextral.fileshare.ui.common.openSaved
import com.dextral.fileshare.ui.perm.PermissionGate
import com.dextral.fileshare.ui.perm.optionalNotificationPermissions
import com.dextral.fileshare.ui.perm.transferNetworkPermissions
import com.dextral.fileshare.ui.picker.PickerScreen
import com.dextral.fileshare.ui.picker.PickerViewModel
import com.dextral.fileshare.ui.session.ItemRow
import kotlinx.coroutines.launch

/** Linear Share to PC flow: permissions, network choice, connect (URL/PIN/QR), then the picker. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PcShareScreen(container: AppContainer, picker: PickerViewModel, onExit: () -> Unit) {
    val sm = container.sessionManager
    val state by sm.state.collectAsStateWithLifecycle()
    var confirmStop by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showItems by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val connected = state.peerConnected && state.phase != SessionPhase.IDLE

    fun finish() {
        sm.reset()
        picker.clear()
        onExit()
    }

    LaunchedEffect(state.phase) {
        if (state.phase == SessionPhase.COMPLETED || state.phase == SessionPhase.CANCELLED) finish()
    }
    val pcConnectedMsg = stringResource(R.string.pc_connected)
    LaunchedEffect(state.peerConnected) { if (state.peerConnected) snackbar.showSnackbar(pcConnectedMsg) }

    BackHandler {
        if (state.phase.isActive) confirmStop = true else finish()
    }

    PermissionGate(
        required = transferNetworkPermissions() +
            if (Build.VERSION.SDK_INT <= 28) listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE) else emptyList(),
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
            sm.startPcShare(emptyList(), mode)
        }
        if (!wifi.connected) LaunchedEffect(Unit) { if (sm.state.value.phase == SessionPhase.IDLE) begin(null) }

        if (connected && (state.phase.isActive || state.phase == SessionPhase.FAILED)) {
            PickerScreen(
                vm = picker,
                snackbarHost = snackbar,
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(R.string.connected_to_pc)) },
                        navigationIcon = {
                            IconButton(onClick = { if (state.phase.isActive) confirmStop = true else finish() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                            }
                        },
                        actions = {
                            IconButton(onClick = { showInfo = true }) { Icon(Icons.Filled.Info, stringResource(R.string.connection_info)) }
                            if (state.phase.isActive) IconButton(onClick = { confirmStop = true }) { Icon(Icons.Filled.Stop, stringResource(R.string.action_stop)) }
                        },
                    )
                },
                bottomBar = {
                    Column {
                        if (state.phase == SessionPhase.FAILED) FailedBar(state, onRestart = { sm.restart() }, onDone = ::finish)
                        if (state.items.isNotEmpty()) TransferBar(state) { showItems = true }
                    }
                },
                onSend = {
                    scope.launch {
                        val sources = picker.buildSources()
                        if (sm.sendToPc(sources)) picker.clearSelection()
                    }
                },
            )
        } else {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(R.string.share_to_pc)) },
                        navigationIcon = {
                            IconButton(onClick = { if (state.phase.isActive) confirmStop = true else finish() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                            }
                        },
                    )
                },
            ) { padding ->
                Column(Modifier.padding(padding).fillMaxSize()) {
                    when {
                        wifi.connected && !started && state.phase == SessionPhase.IDLE -> NetworkChoice(wifi.name, useWifi, { useWifi = it }, sm.networkPrefs) {
                            begin(if (useWifi) NetworkMode.WIFI else NetworkMode.HOTSPOT)
                        }
                        state.phase == SessionPhase.FAILED -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(state.error ?: stringResource(R.string.summary_failed), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (state.restartable) Button(onClick = { sm.restart() }) { Text(stringResource(R.string.restart)) }
                                OutlinedButton(onClick = ::finish) { Text(stringResource(R.string.done)) }
                            }
                        }
                        state.phase == SessionPhase.WAITING_FOR_PEER -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            ConnectInfo(state)
                            Spacer(Modifier.height(20.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(stringResource(R.string.waiting_for_pc), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
                            }
                            Spacer(Modifier.height(20.dp))
                            OutlinedButton(onClick = { confirmStop = true }) { Text(stringResource(R.string.action_stop)) }
                        }
                        else -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(16.dp))
                            Text(state.statusMessage ?: stringResource(R.string.preparing), textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(R.string.stop_title)) },
            text = { Text(stringResource(R.string.stop_message)) },
            confirmButton = { TextButton(onClick = { confirmStop = false; sm.stop() }) { Text(stringResource(R.string.action_stop)) } },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.keep_going)) } },
        )
    }
    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = { Text(stringResource(R.string.connection_info)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { ConnectInfo(state) } },
            confirmButton = { TextButton(onClick = { showInfo = false }) { Text(stringResource(R.string.done)) } },
        )
    }
    if (showItems) {
        val context = LocalContext.current
        ModalBottomSheet(onDismissRequest = { showItems = false }) {
            LazyColumn(Modifier.navigationBarsPadding()) {
                val sent = state.items.filter { !it.incoming }
                val received = state.items.filter { it.incoming }
                if (sent.isNotEmpty()) item(key = "sent-h") { Header(R.string.sent_to_pc) }
                items(sent, key = { it.id }) { ItemRow(it) {} }
                if (received.isNotEmpty()) item(key = "recv-h") { Header(R.string.received_from_pc) }
                items(received, key = { it.id }) { i -> ItemRow(i) { openSaved(context, i.savedUri!!, i.mime, i.name) } }
            }
        }
    }
}

@Composable
private fun Header(res: Int) =
    Text(stringResource(res), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

@Composable
private fun NetworkChoice(
    wifiName: String?,
    useWifi: Boolean,
    onUseWifi: (Boolean) -> Unit,
    prefs: com.dextral.fileshare.transfer.net.NetworkPrefs,
    onStart: () -> Unit,
) {
    var password by remember { mutableStateOf(prefs.pcPassword) }
    val passwordOk = com.dextral.fileshare.transfer.net.NetworkPrefs.isValidPassword(password)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(8.dp)) {
                Row(Modifier.fillMaxWidth().clickable { onUseWifi(true) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = useWifi, onClick = { onUseWifi(true) })
                    Text(if (wifiName.isNullOrBlank()) stringResource(R.string.net_use_wifi_unnamed) else stringResource(R.string.net_use_wifi, wifiName))
                }
                Row(Modifier.fillMaxWidth().clickable { onUseWifi(false) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = !useWifi, onClick = { onUseWifi(false) })
                    Text(stringResource(R.string.net_create_hotspot))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.net_isolation_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!useWifi) {
            Spacer(Modifier.height(16.dp))
            if (Build.VERSION.SDK_INT >= 29) {
                // The PC saves this network once and reconnects by itself next time.
                androidx.compose.material3.OutlinedTextField(
                    value = password, onValueChange = { password = it.take(63) }, singleLine = true,
                    label = { Text(stringResource(R.string.pc_hotspot_password, prefs.pcNetworkName)) },
                    isError = !passwordOk,
                    supportingText = { Text(stringResource(R.string.pc_hotspot_password_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(stringResource(R.string.pc_hotspot_random), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = {
                if (!useWifi && Build.VERSION.SDK_INT >= 29) prefs.setPcPassword(password)
                onStart()
            },
            enabled = useWifi || passwordOk || Build.VERSION.SDK_INT < 29,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.start)) }
    }
}

/** Short URL, PIN, hotspot credentials, QR and hints. Used by the connect screen and the info dialog. */
@Composable
private fun ConnectInfo(state: SessionState) {
    val context = LocalContext.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        state.pcUrl?.let { url ->
            Text(stringResource(R.string.pc_open_url), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            SelectionContainer {
                Text(url, style = MaterialTheme.typography.headlineMedium, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
            }
            TextButton(onClick = { copyToClipboard(context, "URL", url) }) {
                Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.copy))
            }
        }
        state.pin?.let { pin ->
            Text(stringResource(R.string.pin_label), style = MaterialTheme.typography.labelLarge)
            Text(pin, fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, letterSpacing = 12.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.pc_pin_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (state.usingHotspot && !state.networkName.isNullOrBlank()) {
            Spacer(Modifier.height(16.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.hotspot_label), style = MaterialTheme.typography.labelLarge)
                    Text(state.networkName, style = MaterialTheme.typography.titleMedium)
                    if (!state.networkPassword.isNullOrBlank()) Text(stringResource(R.string.password_label, state.networkPassword), style = MaterialTheme.typography.bodyMedium)
                    if (state.networkFixed) {
                        Text(stringResource(R.string.pc_network_fixed, state.pcUrl.orEmpty()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (state.networkRandomEachTime) {
                        Text(stringResource(R.string.pc_hotspot_random), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        (state.qrContent ?: state.pcUrl)?.let {
            Spacer(Modifier.height(16.dp))
            QrImage(it)
        }
        // Tablets/phones can join the hotspot straight from their camera; PCs use the name/password + PIN.
        if (state.usingHotspot && !state.networkName.isNullOrBlank()) {
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.pc_join_wifi_qr), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            QrImage(com.dextral.fileshare.transfer.protocol.QrPayload.wifiJoinQr(state.networkName, state.networkPassword))
        }
        state.statusMessage?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun FailedBar(state: SessionState, onRestart: () -> Unit, onDone: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(state.error ?: stringResource(R.string.summary_failed), Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer)
            if (state.restartable) TextButton(onClick = onRestart) { Text(stringResource(R.string.restart)) }
            TextButton(onClick = onDone) { Text(stringResource(R.string.done)) }
        }
    }
}

/** Slim progress strip: "x of y sent", byte progress, current file. Tap for the full list. */
@Composable
private fun TransferBar(state: SessionState, onClick: () -> Unit) {
    val sent = state.items.filter { !it.incoming }
    val received = state.items.filter { it.incoming }
    val total = sent.sumOf { it.size }
    val done = sent.sumOf { it.bytesDone.coerceAtMost(it.size) }
    val current = (sent + received).firstOrNull { it.status == ItemStatus.ACTIVE }
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val sentText = if (sent.isEmpty()) "" else stringResource(R.string.x_of_y_sent, sent.count { it.status == ItemStatus.DONE }, sent.size)
                val recvText = if (received.isEmpty()) "" else stringResource(R.string.received_count, received.count { it.status == ItemStatus.DONE })
                Text(listOf(sentText, recvText).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (total > 0) Text("${formatSize(done)} / ${formatSize(total)}", style = MaterialTheme.typography.bodySmall)
            }
            if (sent.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(progress = { if (total == 0L) 0f else (done.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
            if (current != null) {
                Text(
                    if (current.incoming) stringResource(R.string.receiving_name, current.name) else current.name,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
