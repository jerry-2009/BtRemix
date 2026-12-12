package com.Fusion.Btremix

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.simulator.DeviceSimulator
import com.Fusion.Btremix.ui.devices.DeviceSessionScreen
import com.Fusion.Btremix.ui.devices.SessionUiState
import com.Fusion.Btremix.ui.shell.DevicePanelDeepLink
import com.Fusion.Btremix.ui.theme.BtRemixTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

private val panelDefinition = DefinitionJsonCodec.decode(
    """
    {
      "manifest":{"id":"lab.navigation","version":"1.0.0","displayName":"Lab","schemaVersion":6,
                  "matchers":[{"type":"nameExact","value":"Panel Lab"}]},
      "ui":{"children":[
        {"type":"link","title":"Open EQ","target":"eq"},
        ${(1..45).joinToString(",") { """{"type":"text","text":"Item $it"}""" }},
        {"type":"section","title":"EQ controls","melodyPresentation":"link","linkTarget":"eq",
         "children":[{"type":"text","text":"Gain"}]}
      ]}
    }
    """.trimIndent(),
)

class PanelNavigationTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun linkScrollsToSectionOnceAndMissingTargetReturnsToOverview() {
        var target by mutableStateOf<String?>("eq")
        rule.setContent {
            BtRemixTheme {
                DeviceSessionScreen(
                    state = SessionUiState(definition = panelDefinition, opening = false),
                    developerMode = false,
                    onBack = {},
                    onAction = {},
                    onClearActionError = {},
                    onRetry = {},
                    pendingTab = target,
                    onTabRequest = { target = it },
                )
            }
        }
        rule.onNodeWithText("EQ controls").assertIsDisplayed()
        rule.runOnIdle {
            assertNull(target)
            target = "gestures"
        }
        rule.onNodeWithText("Open EQ").assertIsDisplayed().performClick()
        rule.onNodeWithText("EQ controls").assertIsDisplayed()
        rule.runOnIdle { assertNull(target) }
    }
}

class PanelIntentTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @Test
    fun explicitColdAndWarmIntents_reuseOneSessionAndRejectUnlistedTabs() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BtRemixApplication
        val mac = "02:00:00:00:01:23"
        val other = "02:00:00:00:01:24"
        fun intent(address: String, tab: String) = Intent(app, MainActivity::class.java)
            .setAction(DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL)
            .putExtra(DevicePanelDeepLink.EXTRA_MAC, address)
            .putExtra(DevicePanelDeepLink.EXTRA_TAB, tab)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // The unnamed virtual device uses its address for both the card title and the address line.
        fun assertCurrentAddress() {
            val matches = rule.onAllNodesWithText(mac).assertCountEquals(2)
            matches[0].assertIsDisplayed()
            matches[1].assertIsDisplayed()
            rule.onNodeWithText(other).assertDoesNotExist()
        }
        val simulator = DeviceSimulator(panelDefinition)
        app.sessions.register(mac, runBlocking { simulator.start() })
        try {
            ActivityScenario.launch<MainActivity>(intent(mac, "eq")).use { scenario ->
                assertCurrentAddress()
                assertEquals(2, app.sessions.refCount(mac))
                scenario.onActivity { it.startActivity(intent(mac, "gestures")) }
                rule.waitUntil(15_000) {
                    var current: String? = null
                    scenario.onActivity { current = it.intent.getStringExtra(DevicePanelDeepLink.EXTRA_TAB) }
                    current == "gestures"
                }
                assertCurrentAddress()
                assertEquals(2, app.sessions.refCount(mac))
                scenario.onActivity { it.startActivity(intent(other, "arbitrary_route")) }
                rule.waitUntil(15_000) {
                    var current: String? = null
                    scenario.onActivity { current = it.intent.getStringExtra(DevicePanelDeepLink.EXTRA_MAC) }
                    current == other
                }
                assertCurrentAddress()
                assertEquals(0, app.sessions.refCount(other))
            }
        } finally {
            app.sessions.remove(mac)
            runBlocking { simulator.stop() }
        }
    }
}
