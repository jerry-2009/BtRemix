package com.Fusion.Btremix.ui.shell

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import com.example.liquidglass.GlassAccessibilityMode
import com.example.liquidglass.GlassMaterial
import com.example.liquidglass.LiquidGlassTabBar

/**
 * Bridges Compose navigation/theme state to a native [LiquidGlassTabBar] sibling living alongside
 * the root `ComposeView` inside `MainActivity`'s `FrameLayout`.
 *
 * Hosting the bar as a plain View sibling (instead of inside an `AndroidView`) lets
 * `LiquidGlassTabBar` capture the `ComposeView` directly without render-node re-entry or cycles.
 */
class LiquidGlassNavBarController {

    var onTabSelected: ((AppTab) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private var tabBar: LiquidGlassTabBar? = null
    private var syncingFromCompose = false
    private var activityActive = true
    private var lastVisible = true
    private var lastGlassEnabled = true
    private var lastSelectedIndex = 0
    private var lastDarkTheme: Boolean? = null
    private var lastSelectedColorArgb: Int? = null
    private var lastGlassTintArgb: Int? = null
    private var baseBottomMarginPx = 0
    private var lastInvalidateUptimeMs = 0L

    private val trailingSettleRunnable = Runnable {
        invalidateIfActive()
    }
    private val scheduledRunnables = mutableListOf<Runnable>()

    fun attachTo(container: FrameLayout, backdropSource: View): LiquidGlassTabBar {
        val context = container.context
        val density = context.resources.displayMetrics.density
        val horizontalMarginPx = (16f * density).toInt()
        baseBottomMarginPx = (8f * density).toInt()

        val bar = LiquidGlassTabBar(context).apply {
            this.backdropSource = backdropSource
            material = GlassMaterial.REGULAR
            cornerRadius = 999f
            enableSensorHighlight = false
            enableAdaptiveTint = false
            enableDynamicBackground = false
            refractionHeight = 12f * density
            bevelWidth = 20f * density
            dispersionStrength = 0.08f
            setTabs(
                AppTab.entries.map { tab ->
                    LiquidGlassTabBar.TabItem(
                        title = tab.label,
                        icon = ContextCompat.getDrawable(context, tab.iconRes),
                    )
                },
            )
            onTabSelected = { index ->
                if (!syncingFromCompose) {
                    AppTab.entries.getOrNull(index)?.let { tab ->
                        this@LiquidGlassNavBarController.onTabSelected?.invoke(tab)
                    }
                }
            }
        }

        val layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            leftMargin = horizontalMarginPx
            rightMargin = horizontalMarginPx
            bottomMargin = baseBottomMarginPx
        }
        container.addView(bar, layoutParams)

        ViewCompat.setOnApplyWindowInsetsListener(bar) { view, insets ->
            val navBarBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.updateLayoutParams<FrameLayout.LayoutParams> {
                bottomMargin = baseBottomMarginPx + navBarBottom
            }
            insets
        }
        ViewCompat.requestApplyInsets(bar)

        tabBar = bar
        return bar
    }

    fun syncState(
        selectedTab: AppTab?,
        visible: Boolean,
        glassEnabled: Boolean,
        darkTheme: Boolean,
        selectedColorArgb: Int,
        glassTintArgb: Int,
    ) {
        val bar = tabBar ?: return
        val glassChanged = lastGlassEnabled != glassEnabled
        lastGlassEnabled = glassEnabled

        val targetIndex = AppTab.entries.indexOf(selectedTab).takeIf { it >= 0 } ?: lastSelectedIndex
        val tabChanged = targetIndex != lastSelectedIndex
        lastSelectedIndex = targetIndex
        if (targetIndex != bar.selectedIndex) {
            syncingFromCompose = true
            try {
                bar.selectedIndex = targetIndex
            } finally {
                syncingFromCompose = false
            }
        }

        val themeChanged = lastDarkTheme != darkTheme
        lastDarkTheme = darkTheme
        val selectedColorChanged = lastSelectedColorArgb != selectedColorArgb
        lastSelectedColorArgb = selectedColorArgb
        val tintChanged = lastGlassTintArgb != glassTintArgb
        lastGlassTintArgb = glassTintArgb

        bar.accessibilityMode = if (glassEnabled) {
            GlassAccessibilityMode.AUTO
        } else {
            GlassAccessibilityMode.FORCE_OPAQUE
        }
        bar.overLight = !darkTheme
        bar.selectedTintColor = selectedColorArgb
        bar.setGlassTint(glassTintArgb, 0.12f)

        val density = bar.resources.displayMetrics.density
        val visibilityChanged = visible != lastVisible
        if (visibilityChanged) {
            lastVisible = visible
            bar.animate().cancel()
            if (visible) {
                bar.visibility = View.VISIBLE
                bar.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(240L)
                    .setInterpolator(OvershootInterpolator(0.8f))
                    .start()
            } else {
                cancelPendingRefreshes()
                bar.animate()
                    .translationY(96f * density)
                    .alpha(0f)
                    .scaleX(0.94f)
                    .scaleY(0.94f)
                    .setDuration(200L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        if (!lastVisible) {
                            bar.visibility = View.GONE
                        }
                    }
                    .start()
            }
        }

        if (visible && (tabChanged || visibilityChanged || glassChanged || themeChanged || selectedColorChanged || tintChanged)) {
            notifyTransition()
        }
    }

    /** Throttled backdrop refresh during scroll / elastic overscroll without saturating 120Hz frames. */
    fun notifyContentMoved() {
        if (!activityActive || !lastVisible || !lastGlassEnabled) return
        val now = SystemClock.uptimeMillis()
        if (now - lastInvalidateUptimeMs >= SCROLL_INVALIDATE_INTERVAL_MS) {
            lastInvalidateUptimeMs = now
            tabBar?.invalidate()
        }
        handler.removeCallbacks(trailingSettleRunnable)
        handler.postDelayed(trailingSettleRunnable, TRAILING_SETTLE_DELAY_MS)
    }

    /** Spaced settle refreshes while fling or elastic overscroll springs back to rest. */
    fun notifyScrollSettling() {
        scheduleRefreshes(SETTLE_DELAYS_MS)
    }

    /** Refreshes the backdrop across tab switches, route transitions, or theme updates. */
    fun notifyTransition() {
        scheduleRefreshes(TRANSITION_DELAYS_MS)
    }

    fun setActivityActive(active: Boolean) {
        activityActive = active
        if (!active) {
            cancelPendingRefreshes()
        } else if (lastVisible && lastGlassEnabled) {
            notifyTransition()
        }
    }

    private fun invalidateIfActive() {
        if (!activityActive || !lastVisible || !lastGlassEnabled) return
        lastInvalidateUptimeMs = SystemClock.uptimeMillis()
        tabBar?.invalidate()
    }

    private fun scheduleRefreshes(delaysMs: LongArray) {
        if (!activityActive || !lastVisible || !lastGlassEnabled) return
        cancelScheduledRunnables()
        for (delay in delaysMs) {
            val task = Runnable { invalidateIfActive() }
            scheduledRunnables.add(task)
            handler.postDelayed(task, delay)
        }
    }

    private fun cancelScheduledRunnables() {
        scheduledRunnables.forEach(handler::removeCallbacks)
        scheduledRunnables.clear()
    }

    private fun cancelPendingRefreshes() {
        handler.removeCallbacks(trailingSettleRunnable)
        cancelScheduledRunnables()
    }

    private companion object {
        const val SCROLL_INVALIDATE_INTERVAL_MS = 32L
        const val TRAILING_SETTLE_DELAY_MS = 220L
        val SETTLE_DELAYS_MS = longArrayOf(90L, 200L, 360L)
        val TRANSITION_DELAYS_MS = longArrayOf(0L, 120L, 280L)
    }
}
