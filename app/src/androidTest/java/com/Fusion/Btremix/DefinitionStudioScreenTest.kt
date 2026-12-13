package com.Fusion.Btremix

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.Fusion.Btremix.ui.devtools.StudioScreen
import com.Fusion.Btremix.ui.studio.StudioTab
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

/** Studio v2 UI wiring: tabs, visual authoring, validation diagnostics and live preview. */
class DefinitionStudioScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun studio_rendersTabsAndManifestForm() {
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

        composeRule.onNodeWithText("基础").assertIsDisplayed()
        composeRule.onNodeWithText("协议").assertIsDisplayed()
        composeRule.onNodeWithText("界面").assertIsDisplayed()
        composeRule.onNodeWithText("预览模拟").assertIsDisplayed()
        composeRule.onNodeWithText("源码").assertIsDisplayed()
        composeRule.onNodeWithText("设备包信息 (Manifest)").assertIsDisplayed()
    }

    @Test
    fun studio_surfacesValidationErrorsInCodeTab() {
        composeRule.setContent {
            BtRemixTheme {
                DefinitionStudioScreen(
                    state = StudioUiState(
                        activeTab = StudioTab.CODE,
                        errors = listOf("manifest.matchers: must contain at least one rule"),
                    ),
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

        composeRule.onNodeWithText("校验错误 (1)").assertIsDisplayed()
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
            vm.selectTab(StudioTab.CODE)
            vm.updateEditor(bad.replace("Version\":6", "Version\":5"))
            assertTrue(vm.validate())
        }
        composeRule.onNodeWithText("警告 · extra: unknown field").performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle {
            vm.updateEditor(bad)
            assertFalse(vm.validate())
            assertNull(vm.state.value.preview)
        }
        composeRule.onNodeWithText("错误 · extra: unknown field").performScrollTo().assertIsDisplayed()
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
            vm.selectTab(StudioTab.PREVIEW)
        }
        composeRule.onNodeWithText("Gain").assertDoesNotExist()
        composeRule.onNode(isToggleable()).performScrollTo().performClick()
        composeRule.onNodeWithText("EQ · LINK → eq").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Gain").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("重置").performScrollTo().performClick()
        composeRule.onNodeWithText("Gain").assertDoesNotExist()
        composeRule.onNodeWithText("EQ · LINK → eq").assertDoesNotExist()
    }
}
