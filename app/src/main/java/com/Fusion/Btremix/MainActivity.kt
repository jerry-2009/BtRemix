package com.Fusion.Btremix

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.Fusion.Btremix.melody.bridge.MelodyHostUpdateTracker
import com.Fusion.Btremix.ui.shell.DeviceCenterApp
import com.Fusion.Btremix.ui.shell.DevicePanelDeepLink

/**
 * Single activity hosting the Device Center shell (DEVICE_CENTER_UI_PLAN §6).
 *
 * Edge-to-edge is enabled here; the shell owns status/navigation bar insets and the Liquid Glass
 * bottom bar, so the activity itself stays thin.
 */
class MainActivity : ComponentActivity() {

    /** Set from notifications or validated Tier-3 DeepLinks so cold/warm starts navigate cleanly. */
    private val requestedPage = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestedPage.value = resolveRouteFromIntent(intent)
        setContent {
            DeviceCenterApp(
                initialRoute = requestedPage.value,
                onInitialRouteConsumed = { requestedPage.value = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedPage.value = resolveRouteFromIntent(intent)
    }

    private fun resolveRouteFromIntent(intent: Intent?): String? {
        DevicePanelDeepLink.fromIntent(intent)?.let { return it.toRoute() }
        return intent?.getStringExtra(MelodyHostUpdateTracker.EXTRA_PAGE)
    }
}
