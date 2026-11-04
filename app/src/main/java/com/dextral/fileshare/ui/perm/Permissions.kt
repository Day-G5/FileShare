package com.dextral.fileshare.ui.perm

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.dextral.fileshare.R
import com.dextral.fileshare.ui.common.findActivity

/** Runtime permission needed to host or join a local Wi-Fi network. */
fun wifiPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION

/**
 * Everything needed to host or join a transfer: the Wi-Fi permission, plus on Android 17+
 * ACCESS_LOCAL_NETWORK (apps targeting API 37 need it for any LAN socket, client or server).
 */
fun transferNetworkPermissions(): List<String> = buildList {
    add(wifiPermission())
    if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
}

fun audioPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

/** Notifications are optional: the transfer continues if they are denied. */
fun optionalNotificationPermissions(): List<String> =
    if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

private fun Context.granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

private fun Context.locationServicesOn(): Boolean =
    LocationManagerCompat.isLocationEnabled(getSystemService(android.location.LocationManager::class.java))

/**
 * Shows a rationale screen until every [required] permission is granted, then [content].
 * [optional] permissions are requested together once (never blocking). On 26..32 with [needLocationServices]
 * the user is also asked to switch location on, since Wi-Fi hotspot APIs need it there.
 */
@Composable
fun PermissionGate(
    required: List<String>,
    rationale: String,
    optional: List<String> = emptyList(),
    needLocationServices: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("permissions", Context.MODE_PRIVATE) }
    var tick by remember { mutableIntStateOf(0) }
    var permanentlyDenied by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }

    @Suppress("UNUSED_EXPRESSION") tick // re-evaluate after returning from settings
    val missing = required.filterNot { context.granted(it) }
    val optionalMissing = optional.filter { !context.granted(it) && !prefs.getBoolean("asked_$it", false) }
    val needLocation = needLocationServices && Build.VERSION.SDK_INT in 26..32 && !context.locationServicesOn()

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        optional.forEach { prefs.edit().putBoolean("asked_$it", true).apply() }
        val activity = context.findActivity()
        permanentlyDenied = missing.any { result[it] == false && activity?.shouldShowRequestPermissionRationale(it) == false }
        tick++
    }

    if (missing.isEmpty() && optionalMissing.isEmpty() && !needLocation) {
        content()
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.height(48.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.perm_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(rationale, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        when {
            missing.isNotEmpty() && permanentlyDenied -> {
                Text(stringResource(R.string.perm_denied_permanently), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { openAppSettings(context) }) { Text(stringResource(R.string.perm_open_settings)) }
            }
            missing.isNotEmpty() || optionalMissing.isNotEmpty() -> {
                Button(onClick = { launcher.launch((missing + optionalMissing).toTypedArray()) }) {
                    Text(stringResource(R.string.perm_continue))
                }
                if (missing.isEmpty()) {
                    TextButton(onClick = {
                        optional.forEach { prefs.edit().putBoolean("asked_$it", true).apply() }
                        tick++
                    }) { Text(stringResource(R.string.perm_skip)) }
                }
            }
            needLocation -> {
                Text(stringResource(R.string.perm_location_off), textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) {
                    Text(stringResource(R.string.perm_open_location))
                }
            }
        }
    }
}

fun openAppSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}
