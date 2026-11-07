package com.dextral.fileshare

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dextral.fileshare.transfer.session.SessionPhase
import com.dextral.fileshare.ui.AppNav
import com.dextral.fileshare.ui.theme.FileShareTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var lastPhase = SessionPhase.IDLE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as FileShareApp).container

        container.billingManager.start()
        // Idempotent; must also run after process death when the activity is restored.
        container.adsManager.start(this)

        // Interstitial only on the transition into COMPLETED.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.sessionManager.state.collect { s ->
                    if (s.phase == SessionPhase.COMPLETED && lastPhase != SessionPhase.COMPLETED) {
                        container.adsManager.onTransferCompleted(this@MainActivity, s.startedAtMs) { container.sessionManager.state.value.phase.isActive }
                    }
                    lastPhase = s.phase
                }
            }
        }

        // In-app installs of received .apk/.apks: show the system confirmation, then the result.
        lifecycleScope.launch {
            com.dextral.fileshare.transfer.apps.AppInstaller.events.collect { e ->
                when (e) {
                    is com.dextral.fileshare.transfer.apps.InstallEvent.NeedsConfirmation ->
                        runCatching { startActivity(e.intent) }
                    is com.dextral.fileshare.transfer.apps.InstallEvent.Finished ->
                        android.widget.Toast.makeText(this@MainActivity, e.message, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }

        setContent {
            FileShareTheme {
                Surface(Modifier.fillMaxSize()) { AppNav(container) }
            }
        }
    }
}
