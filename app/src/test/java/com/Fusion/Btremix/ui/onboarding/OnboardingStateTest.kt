package com.Fusion.Btremix.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingStateTest {
    @Test
    fun stepsFollowSetupOrderAndStopAtBothEnds() {
        val steps = listOf(
            OnboardingStep.WELCOME, OnboardingStep.PERMISSIONS, OnboardingStep.PACKAGES,
            OnboardingStep.SETTINGS, OnboardingStep.CACHE, OnboardingStep.BLUETOOTH_REFRESH,
        )
        assertEquals(steps, OnboardingStep.entries)
        assertEquals(steps.first(), steps.first().previous())
        assertEquals(steps.last(), steps.last().next())
        assertFalse(steps.first().canGoBack)
        assertTrue(steps.drop(1).all { it.canGoBack })
        assertTrue(steps.last().isLast)
        assertTrue(steps.dropLast(1).none { it.isLast })
        steps.zipWithNext().forEach { (from, to) ->
            assertEquals(to, from.next())
            assertEquals(from, to.previous())
        }
    }

    @Test
    fun autoOpenRequiresLoadedIncompleteSettingsAndFreshNormalLaunch() {
        assertFalse(shouldAutoOpenOnboarding(null, null, false))
        assertFalse(shouldAutoOpenOnboarding(true, null, false))
        assertTrue(shouldAutoOpenOnboarding(false, null, false))
        assertFalse(shouldAutoOpenOnboarding(false, "melody", false))
        assertFalse(shouldAutoOpenOnboarding(false, "devices/session/abc", false))
        assertFalse(shouldAutoOpenOnboarding(false, null, true))
    }

    @Test
    fun readinessReportsEachConditionIndependently() {
        for (mask in 0..31) {
            val flags = List(5) { mask and (1 shl it) != 0 }
            val items = evaluateReadiness(flags[0], flags[1], flags[2], if (flags[3]) 2 else 0, flags[4])
            assertEquals(flags, items.map { it.ready })
        }
    }
}
