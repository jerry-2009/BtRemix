package com.Fusion.Btremix

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.Fusion.Btremix.melody.bridge.MelodyHostUpdateTracker
import com.Fusion.Btremix.ui.shell.DeviceCenterApp
import com.Fusion.Btremix.ui.shell.DevicePanelDeepLink
import com.Fusion.Btremix.ui.shell.LiquidGlassNavBarController
import com.Fusion.Btremix.ui.shell.Routes

/**
 * Single activity hosting the Device Center shell (DEVICE_CENTER_UI_PLAN §6).
 *
 * Edge-to-edge is enabled here. A root [FrameLayout] hosts the full-screen [ComposeView] and the
 * native `LiquidGlassTabBar` as direct siblings so the glass bar can refract the Compose layer
 * directly without wrapping a View inside Compose.
 */
class MainActivity : ComponentActivity() {

    /** Set from notifications or validated Tier-3 DeepLinks so cold/warm starts navigate cleanly. */
    private val requestedPage = mutableStateOf<String?>(null)
    private val navBarController = LiquidGlassNavBarController()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            (application as BtRemixApplication).settings.settings.collect { settings ->
                runCatching {
                    getSystemService(android.app.ActivityManager::class.java)?.appTasks?.forEach {
                        it.setExcludeFromRecents(settings.excludeFromRecents)
                    }
                }
            }
        }
        if (savedInstanceState == null) requestedPage.value = resolveRouteFromIntent(intent)

        val root = FrameLayout(this)
        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                DeviceCenterApp(
                    initialRoute = requestedPage.value,
                    onInitialRouteConsumed = { requestedPage.value = null },
                    navBarController = navBarController,
                )
            }
        }
        root.addView(
            composeView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        navBarController.attachTo(root, backdropSource = composeView)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        navBarController.setActivityActive(true)
        (application as? BtRemixApplication)?.ensureBackgroundServicesRunningAsync("activity_start")
    }

    override fun onStop() {
        navBarController.setActivityActive(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedPage.value = resolveRouteFromIntent(intent)
    }

    private fun resolveRouteFromIntent(intent: Intent?): String? {
        if (intent?.action == DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL) {
            return DevicePanelDeepLink.fromIntent(intent)?.toRoute()
        }
        return intent?.getStringExtra(MelodyHostUpdateTracker.EXTRA_PAGE)?.takeIf { it == Routes.MELODY_PAGE }
    }
}
