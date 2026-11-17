package com.dextral.fileshare.ui.appshare

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.core.content.FileProvider
import com.dextral.fileshare.AppContainer
import com.dextral.fileshare.R
import com.dextral.fileshare.transfer.net.NetworkMode
import com.dextral.fileshare.transfer.protocol.QrPayload
import com.dextral.fileshare.transfer.session.SessionPhase
import com.dextral.fileshare.transfer.session.SessionState
import com.dextral.fileshare.ui.common.QrImage
import com.dextral.fileshare.ui.perm.PermissionGate
import com.dextral.fileshare.ui.perm.optionalNotificationPermissions
import com.dextral.fileshare.ui.perm.transferNetworkPermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * "Share this app": a flow of its own (not Share to PC). The other phone needs no FileShare and no
 * PIN. It joins the Wi-Fi (step 1, hotspot only) and opens a plain http://<ip>:8080/app link (step 2).
 * Bluetooth / Nearby Share hand the APK to the system share sheet instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppShareScreen(container: AppContainer, onExit: () -> Unit) {
    val sm = container.sessionManager
    val state by sm.state.collectAsState()
    fun exit() {
        if (state.phase.isActive) sm.stop()
        sm.reset()
        onExit()
    }
    BackHandler { exit() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.share_this_app)) },
                navigationIcon = { IconButton(onClick = ::exit) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            if (sm.selfIsSplit()) {
                Text(stringResource(R.string.appshare_split), style = MaterialTheme.typography.titleMedium)
                return@Column
            }
            when {
                state.phase == SessionPhase.IDLE || state.phase.isTerminal && state.error == null -> StartContent(container)
                state.phase == SessionPhase.FAILED -> {
                    Text(state.error ?: stringResource(R.string.summary_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { sm.reset() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.appshare_try_again)) }
                }
                state.qrContent == null -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(40.dp))
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(state.statusMessage ?: stringResource(R.string.preparing), textAlign = TextAlign.Center)
                }
                else -> ServingContent(state) { sm.stop(); sm.reset() }
            }
        }
    }
}

@Composable
private fun StartContent(container: AppContainer) {
    val sm = container.sessionManager
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wifi = remember { sm.currentWifi() }
    var useWifi by remember { mutableStateOf(wifi.connected && sm.networkPrefs.lastMode != NetworkMode.HOTSPOT) }
    var started by remember { mutableStateOf(false) }
    val apkSize = remember { runCatching { File(context.applicationInfo.sourceDir).length() }.getOrDefault(0L) }

    if (started) {
        PermissionGate(
            required = transferNetworkPermissions(),
            optional = optionalNotificationPermissions(),
            needLocationServices = true,
            rationale = stringResource(R.string.perm_send_rationale_legacy),
        ) {
            androidx.compose.runtime.LaunchedEffect(Unit) {
                if (sm.state.value.phase.isTerminal) sm.reset()
                val mode = if (useWifi) NetworkMode.WIFI else NetworkMode.HOTSPOT
                sm.networkPrefs.lastMode = mode
                sm.startAppShare(mode)
            }
            Text(stringResource(R.string.preparing))
        }
        return
    }

    Text(stringResource(R.string.appshare_intro), style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(12.dp))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp)) {
            if (wifi.connected) {
                Row(Modifier.fillMaxWidth().clickable { useWifi = true }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = useWifi, onClick = { useWifi = true })
                    Text(if (wifi.name.isNullOrBlank()) stringResource(R.string.net_use_wifi_unnamed) else stringResource(R.string.net_use_wifi, wifi.name!!))
                }
            }
            Row(Modifier.fillMaxWidth().clickable { useWifi = false }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = !useWifi, onClick = { useWifi = false })
                Text(stringResource(R.string.net_create_hotspot))
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Button(onClick = { started = true }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
        Text(stringResource(R.string.appshare_start), fontSize = 18.sp)
    }

    Spacer(Modifier.height(28.dp))
    HorizontalDivider()
    Spacer(Modifier.height(16.dp))
    Text(stringResource(R.string.appshare_other_ways), style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { scope.launch { shareApk(context, bluetooth = true) } }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.appshare_bluetooth))
    }
    Text(
        stringResource(R.string.appshare_bluetooth_note, "%.0f".format(apkSize / 1_000_000.0), bluetoothMinutes(apkSize)),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { scope.launch { shareApk(context, bluetooth = false) } }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.appshare_nearby))
    }
}

@Composable
private fun ServingContent(state: SessionState, onStop: () -> Unit) {
    val url = state.qrContent.orEmpty()
    val shortUrl = url.removePrefix("http://")
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.usingHotspot && !state.networkName.isNullOrBlank()) {
            StepTitle(stringResource(R.string.appshare_step1))
            QrImage(QrPayload.wifiJoinQr(state.networkName, state.networkPassword), size = 220.dp)
            Text(stringResource(R.string.appshare_network), style = MaterialTheme.typography.labelLarge)
            Big(state.networkName)
            if (!state.networkPassword.isNullOrBlank()) {
                Text(stringResource(R.string.appshare_password), style = MaterialTheme.typography.labelLarge)
                Big(state.networkPassword)
            }
            Spacer(Modifier.height(16.dp))
            StepTitle(stringResource(R.string.appshare_step2))
        } else {
            StepTitle(stringResource(R.string.appshare_step_wifi, state.networkName ?: stringResource(R.string.appshare_same_wifi)))
        }
        QrImage(url, size = 220.dp)
        Text(stringResource(R.string.appshare_or_type), style = MaterialTheme.typography.labelLarge)
        SelectionContainer { Big(shortUrl, color = MaterialTheme.colorScheme.primary) }
        if (state.usingHotspot) {
            Text(stringResource(R.string.appshare_mobile_data_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (state.appDownloads > 0) {
            Text(stringResource(R.string.appshare_downloads, state.appDownloads), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        state.statusMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onStop) { Text(stringResource(R.string.action_stop)) }
    }
}

@Composable
private fun StepTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())

@Composable
private fun Big(text: String, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface) =
    Text(text, fontSize = 28.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = color, textAlign = TextAlign.Center)

/** Bluetooth OPP is often ~100–150 KB/s on low-end phones. */
private fun bluetoothMinutes(bytes: Long): Int = ((bytes / 120_000.0) / 60.0).toInt().coerceAtLeast(1)

/**
 * Hands FileShare's APK to the share sheet. Bluetooth: many phones refuse `.apk` over Bluetooth, so it
 * goes as `FileShare.apk.zip` (the receiver renames it back), straight to the Bluetooth app if present.
 */
private suspend fun shareApk(context: Context, bluetooth: Boolean) {
    val name = if (bluetooth) "FileShare.apk.zip" else "FileShare.apk"
    val file = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "share").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            File(dir, name).also { File(context.applicationInfo.sourceDir).copyTo(it, overwrite = true) }
        }.getOrNull()
    } ?: return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = if (bluetooth) "application/zip" else "application/vnd.android.package-archive"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = android.content.ClipData.newRawUri(name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val direct = if (bluetooth) Intent(send).setPackage("com.android.bluetooth").takeIf { it.resolveActivity(context.packageManager) != null } else null
    val title = context.getString(if (bluetooth) R.string.appshare_bluetooth else R.string.appshare_nearby)
    runCatching {
        context.startActivity((direct ?: Intent.createChooser(send, title)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    if (bluetooth) {
        android.widget.Toast.makeText(context, R.string.appshare_bluetooth_rename, android.widget.Toast.LENGTH_LONG).show()
    }
}
