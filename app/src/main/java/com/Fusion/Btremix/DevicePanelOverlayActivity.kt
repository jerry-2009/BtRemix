package com.Fusion.Btremix

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.Fusion.Btremix.core.settings.AppSettings
import com.Fusion.Btremix.core.settings.ThemeMode
import com.Fusion.Btremix.ui.devices.DevicePanelOverlaySheet
import com.Fusion.Btremix.ui.devices.SessionViewModel
import com.Fusion.Btremix.ui.shell.DevicePanelDeepLink
import com.Fusion.Btremix.ui.shell.DevicePanelDeepLinkRequest
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController

/**
 * Translucent modal bottom-sheet host for Tier-3 DeepLinks (`ACTION_OPEN_DEVICE_PANEL`).
 *
 * Uses its own `taskAffinity` and `excludeFromRecents=true` so returning from a section sheet goes
 * straight back to the caller without pulling [MainActivity] forward.
 */
class DevicePanelOverlayActivity : ComponentActivity() {

    private val sessionViewModel: SessionViewModel by viewModels()
    private val requestState = mutableStateOf<DevicePanelDeepLinkRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        disableSystemTransition()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialRequest = DevicePanelDeepLink.fromIntent(intent)
        if (initialRequest == null) {
            finish()
            return
        }
        requestState.value = initialRequest

        val app = application as BtRemixApplication
        setContent {
            val request = requestState.value ?: return@setContent
            val settings by app.settings.settings.collectAsState(initial = AppSettings())
            val sessionState by sessionViewModel.state.collectAsState()

            LaunchedEffect(request.mac) {
                sessionViewModel.open(mac = request.mac, name = null)
            }

            val colorSchemeMode = if (settings.dynamicColor) {
                when (settings.themeMode) {
                    ThemeMode.SYSTEM -> ColorSchemeMode.MonetSystem
                    ThemeMode.LIGHT -> ColorSchemeMode.MonetLight
                    ThemeMode.DARK -> ColorSchemeMode.MonetDark
                }
            } else {
                when (settings.themeMode) {
                    ThemeMode.SYSTEM -> ColorSchemeMode.System
                    ThemeMode.LIGHT -> ColorSchemeMode.Light
                    ThemeMode.DARK -> ColorSchemeMode.Dark
                }
            }
            val themeController = remember(colorSchemeMode) {
                ThemeController(colorSchemeMode = colorSchemeMode)
            }
            COUITheme(controller = themeController) {
                DevicePanelOverlaySheet(
                    state = sessionState,
                    initialTab = request.tab,
                    onAction = sessionViewModel::execute,
                    onRetry = {
                        // The session only stores its address after the first successful open.
                        if (sessionState.mac == request.mac) sessionViewModel.retry()
                        else sessionViewModel.open(mac = request.mac, name = null)
                    },
                    onClearActionError = sessionViewModel::clearActionError,
                    onOpenFullPage = { activeTab ->
                        startActivity(DevicePanelDeepLink.fullPageIntent(this, request.mac, activeTab))
                        finish()
                    },
                    onDismiss = ::finish,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val updated = DevicePanelDeepLink.fromIntent(intent)
        if (updated != null) {
            requestState.value = updated
        }
    }

    override fun finish() {
        super.finish()
        disableSystemTransition()
    }

    private fun disableSystemTransition() {
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
