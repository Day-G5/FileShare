package com.dextral.fileshare.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dextral.fileshare.AppContainer
import com.dextral.fileshare.R
import com.dextral.fileshare.ads.BannerAd
import com.dextral.fileshare.ui.common.findActivity

@Composable
fun HomeScreen(
    container: AppContainer,
    onSend: () -> Unit,
    onReceive: () -> Unit,
    onPcShare: () -> Unit,
    onHistory: () -> Unit,
    onResume: () -> Unit,
    onShareSelf: () -> Unit,
) {
    val context = LocalContext.current
    val state by container.sessionManager.state.collectAsStateWithLifecycle()
    val adsRemoved by container.billingManager.adsRemoved.collectAsStateWithLifecycle()
    val adsReady by container.adsManager.ready.collectAsStateWithLifecycle()
    val price by container.billingManager.price.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        container.billingManager.messages.collect { snackbar.showSnackbar(context.getString(it)) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        // Never show ads while a transfer is running.
        bottomBar = { if (!adsRemoved && adsReady && !state.phase.isActive) BannerAd() },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.tagline), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (state.phase.isActive) {
                Card(
                    onClick = onResume,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(stringResource(R.string.transfer_in_progress), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.return_to_transfer))
                    }
                }
            }

            BigAction(Icons.Filled.Send, R.string.send, R.string.send_desc, onSend)
            BigAction(Icons.Filled.QrCodeScanner, R.string.receive, R.string.receive_desc, onReceive)
            BigAction(Icons.Filled.Computer, R.string.share_to_pc, R.string.pc_desc, onPcShare)
            BigAction(Icons.Filled.Share, R.string.share_this_app, R.string.share_this_app_desc, onShareSelf)

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onHistory) {
                    Icon(Icons.Filled.History, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.history))
                }
                Spacer(Modifier.weight(1f))
                if (!adsRemoved) {
                    TextButton(onClick = { context.findActivity()?.let { container.billingManager.purchase(it) } }) {
                        Text(price?.let { stringResource(R.string.remove_ads_price, it) } ?: stringResource(R.string.remove_ads))
                    }
                }
            }
        }
    }
}

@Composable
private fun BigAction(icon: ImageVector, title: Int, desc: Int, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.size(16.dp))
            Column {
                Text(stringResource(title), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(stringResource(desc), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}
