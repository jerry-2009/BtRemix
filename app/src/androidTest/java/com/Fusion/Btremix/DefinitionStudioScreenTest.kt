package com.Fusion.Btremix

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.Fusion.Btremix.ui.devtools.StudioScreen
import com.Fusion.Btremix.ui.studio.StudioViewModel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import com.Fusion.Btremix.ui.studio.DefinitionStudioScreen
import com.Fusion.Btremix.ui.studio.StudioUiState
import com.Fusion.Btremix.ui.theme.BtRemixTheme
import org.junit.Rule
import org.junit.Test

/** Milestone 5 UI wiring: the studio renders the editor, validation errors and drafts. */
class DefinitionStudioScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun studio_rendersEditorAndActions() {
        composeRule.setContent {
            BtRemixTheme {
                DefinitionStudioScreen(
                    state = StudioUiState(),
                    onEditorChange = {},
                    onValidate = {},
                    onSaveDraft = {},
                    onLoadDraft = {},
                    onDeleteDraft = {},
                    onToggleSimulation = {},
                    onAction = {},
                    onSelectTarget = {},
                    onNotificationHex = {},
                    onInject = {},
                    onExport = {},
                    onDismissMessage = {},
                )
            }
        }

        composeRule.onNodeWithText("Definition Studio").assertIsDisplayed()
        composeRule.onNodeWithText("Validate").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Simulate").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("No drafts yet").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun studio_surfacesValidationErrors() {
        composeRule.setContent {
            BtRemixTheme {
                DefinitionStudioScreen(
                    state = StudioUiState(errors = listOf("manifest.matchers: must contain at least one rule")),
                    onEditorChange = {},
                    onValidate = {},
                    onSaveDraft = {},
                    onLoadDraft = {},
                    onDeleteDraft = {},
                    onToggleSimulation = {},
                    onAction = {},
                    onSelectTarget = {},
                    onNotificationHex = {},
                    onInject = {},
                    onExport = {},
                    onDismissMessage = {},
                )
            }
        }

        composeRule.onNodeWithText("Validation errors").assertIsDisplayed()
        composeRule.onNodeWithText("manifest.matchers: must contain at least one rule").assertIsDisplayed()
    }

    @Test
    fun studio_validationAndOverrideResetUpdateBothPreviews() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BtRemixApplication
        val vm = StudioViewModel(app)
        val manifest = """
            {"id":"lab.studio","displayName":"Studio","schemaVersion":6,"version":"1.0.0",
             "matchers":[{"type":"nameExact","value":"Lab"}]}
        """.trimIndent()
        val bad = """{"manifest":$manifest,"extra":true}"""
        composeRule.setContent { BtRemixTheme { StudioScreen(vm) } }
        composeRule.runOnIdle {
            vm.updateEditor(bad.replace("Version\":6", "Version\":5"))
            assertTrue(vm.validate())
        }
        composeRule.onNodeWithText("WARNING · extra: unknown field").performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle {
            vm.updateEditor(bad)
            assertFalse(vm.validate())
            assertNull(vm.state.value.preview)
        }
        composeRule.onNodeWithText("ERROR · extra: unknown field").performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle {
            vm.updateEditor(
                """
                {
                    "manifest":$manifest,
                    "states":{"show":{"type":"boolean","default":false}},
                    "melody":{"support":{"name":"Lab","productType":2,"supportSpp":false}},
                    "ui":{"children":[
                        {"type":"section","title":"EQ","melodyPresentation":"link","linkTarget":"eq",
                         "visibleWhen":{"state":"show"},"children":[{"type":"text","text":"Gain"}]}
                    ]}
                }
                """.trimIndent(),
            )
            assertTrue(vm.validate())
        }
        composeRule.onNodeWithText("Gain").assertDoesNotExist()
        composeRule.onNode(isToggleable()).performScrollTo().performClick()
        composeRule.onNodeWithText("EQ · LINK → eq").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Gain").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Reset overrides").performScrollTo().performClick()
        composeRule.onNodeWithText("Gain").assertDoesNotExist()
        composeRule.onNodeWithText("EQ · LINK → eq").assertDoesNotExist()
    }
}
