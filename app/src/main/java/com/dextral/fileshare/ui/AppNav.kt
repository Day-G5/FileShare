package com.dextral.fileshare.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.dextral.fileshare.AppContainer
import com.dextral.fileshare.ui.history.HistoryScreen
import com.dextral.fileshare.ui.home.HomeScreen
import com.dextral.fileshare.ui.common.findActivity
import com.dextral.fileshare.ui.picker.PickerScreen
import com.dextral.fileshare.ui.pc.PcShareScreen
import com.dextral.fileshare.R
import com.dextral.fileshare.transfer.session.SessionRole
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import com.dextral.fileshare.ui.picker.PickerViewModel
import com.dextral.fileshare.ui.session.SessionKind
import com.dextral.fileshare.ui.session.SessionScreen
import androidx.activity.ComponentActivity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNav(container: AppContainer) {
    val nav = rememberNavController()
    val owner = LocalContext.current.findActivity() as ComponentActivity
    val picker: PickerViewModel = viewModel(owner)
    val sm = container.sessionManager

    fun home() {
        nav.navigate("home") { popUpTo("home") { inclusive = true } }
    }

    fun resume() {
        nav.navigate(if (sm.state.value.role == SessionRole.PC_SHARE) "pc" else "session")
    }

    // If a session is already active, any entry point returns to it instead of starting another.
    fun start(route: String) {
        if (sm.state.value.phase.isActive) resume() else {
            sm.reset()
            picker.clear()
            nav.navigate(route)
        }
    }

    // Requests from outside Compose (e.g. the "Files received" notification).
    androidx.compose.runtime.LaunchedEffect(Unit) {
        NavRequests.flow.collect { route -> runCatching { nav.navigate(route) { launchSingleTop = true } } }
    }

    NavHost(nav, startDestination = "home") {
        composable("home") {
            val homeScope = rememberCoroutineScope()
            val ctx = androidx.compose.ui.platform.LocalContext.current
            HomeScreen(
                container,
                onSend = { start("picker/send") },
                onReceive = { start("receive") },
                onPcShare = { start("pc") },
                onHistory = { nav.navigate("history") },
                onResume = ::resume,
                // Send FileShare itself (phone-to-phone QR flow) without going through the picker.
                onShareSelf = {
                    if (sm.state.value.phase.isActive) resume() else homeScope.launch {
                        sm.reset()
                        picker.clear()
                        picker.pendingSources = listOf(com.dextral.fileshare.transfer.apps.AppPackager.self(ctx))
                        nav.navigate("send")
                    }
                },
            )
        }
        composable("picker/send") {
            val scope = rememberCoroutineScope()
            PickerScreen(
                picker,
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(R.string.send)) },
                        navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                    )
                },
                onSend = { scope.launch { picker.buildSources(); nav.navigate("send") { popUpTo("home") } } },
            )
        }
        composable("send") { SessionScreen(SessionKind.SEND, container, picker, ::home) }
        composable("pc") { PcShareScreen(container, picker, ::home) }
        composable("receive") { SessionScreen(SessionKind.RECEIVE, container, picker, ::home) }
        composable("session") { SessionScreen(SessionKind.RESUME, container, picker, ::home) }
        composable("history") { HistoryScreen(container) { nav.popBackStack() } }
    }
}
