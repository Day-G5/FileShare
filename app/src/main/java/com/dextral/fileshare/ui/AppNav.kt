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
import com.dextral.fileshare.ui.picker.PickerViewModel
import com.dextral.fileshare.ui.session.SessionKind
import com.dextral.fileshare.ui.session.SessionScreen
import androidx.activity.ComponentActivity

@Composable
fun AppNav(container: AppContainer) {
    val nav = rememberNavController()
    val owner = LocalContext.current.findActivity() as ComponentActivity
    val picker: PickerViewModel = viewModel(owner)
    val sm = container.sessionManager

    fun home() {
        nav.navigate("home") { popUpTo("home") { inclusive = true } }
    }

    // If a session is already active, any entry point returns to it instead of starting another.
    fun start(route: String) {
        if (sm.state.value.phase.isActive) nav.navigate("session") else {
            sm.reset()
            picker.clear()
            nav.navigate(route)
        }
    }

    NavHost(nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                container,
                onSend = { start("picker/send") },
                onReceive = { start("receive") },
                onPcShare = { start("picker/pc") },
                onHistory = { nav.navigate("history") },
                onResume = { nav.navigate("session") },
            )
        }
        composable("picker/{mode}") { entry ->
            val pc = entry.arguments?.getString("mode") == "pc"
            PickerScreen(picker, pc, onBack = { nav.popBackStack() }, onSend = {
                nav.navigate(if (pc) "pc" else "send") { popUpTo("home") }
            })
        }
        composable("send") { SessionScreen(SessionKind.SEND, container, picker, ::home) }
        composable("pc") { SessionScreen(SessionKind.PC_SHARE, container, picker, ::home) }
        composable("receive") { SessionScreen(SessionKind.RECEIVE, container, picker, ::home) }
        composable("session") { SessionScreen(SessionKind.RESUME, container, picker, ::home) }
        composable("history") { HistoryScreen(container) { nav.popBackStack() } }
    }
}
