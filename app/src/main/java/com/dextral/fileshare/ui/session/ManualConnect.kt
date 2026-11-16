package com.dextral.fileshare.ui.session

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dextral.fileshare.R
import com.dextral.fileshare.transfer.session.TransferSessionManager
import kotlinx.coroutines.delay

/**
 * Receive without a camera: pick (or type) the sender's network, then type its password and code.
 * "Same Wi-Fi" mode asks for the sender's address instead of a network.
 */
@Composable
internal fun ManualConnect(sm: TransferSessionManager, onBack: () -> Unit) {
    var networks by remember { mutableStateOf(sm.nearbyNetworks(rescan = true)) }
    var ssid by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var sameWifi by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }

    // Scan results arrive a few seconds after a scan; Android allows only a few scans per minutes.
    LaunchedEffect(Unit) {
        repeat(6) {
            delay(3_000)
            networks = sm.nearbyNetworks(rescan = it == 3)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.manual_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.manual_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().clickable { sameWifi = !sameWifi }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = sameWifi, onCheckedChange = { sameWifi = it })
            Text(stringResource(R.string.manual_same_wifi))
        }
        if (sameWifi) {
            OutlinedTextField(
                value = address, onValueChange = { address = it.trim() }, singleLine = true,
                label = { Text(stringResource(R.string.manual_address)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            OutlinedTextField(
                value = ssid, onValueChange = { ssid = it }, singleLine = true,
                label = { Text(stringResource(R.string.manual_network)) }, modifier = Modifier.fillMaxWidth(),
            )
            val shown = networks.take(8)
            if (shown.isNotEmpty()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        shown.forEach { n ->
                            Text(
                                n,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (n == ssid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.fillMaxWidth().clickable { ssid = n }.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            } else {
                Text(stringResource(R.string.manual_no_networks), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedTextField(
                value = password, onValueChange = { password = it }, singleLine = true,
                label = { Text(stringResource(R.string.manual_password)) }, modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedTextField(
            value = code, onValueChange = { v -> code = v.filter(Char::isDigit).take(8) }, singleLine = true,
            label = { Text(stringResource(R.string.manual_code)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )
        if (error) Text(stringResource(R.string.manual_incomplete), color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(4.dp))
        Button(
            onClick = {
                val ok = code.length >= 4 && sm.startReceiveWithCode(
                    ssid = if (sameWifi) null else ssid,
                    password = if (sameWifi) null else password,
                    code = code,
                    address = if (sameWifi) address else null,
                )
                error = !ok
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.manual_connect)) }
        TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(stringResource(R.string.manual_back_to_scan)) }
    }
}
