package com.Fusion.Btremix.ui.shell

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.MelodyDeepLinkContract
import com.Fusion.Btremix.melody.api.MelodyPanelRow
import com.Fusion.Btremix.melody.api.MelodyPanelRowKind
import com.Fusion.Btremix.melody.hook.injection.MelodyGroupLog
import com.Fusion.Btremix.melody.hook.injection.MelodyPanelActionBinder
import com.Fusion.Btremix.melody.hook.injection.MelodyPanelChoicePresenter
import com.Fusion.Btremix.melody.hook.injection.MelodyPanelExecutor
import com.Fusion.Btremix.melody.hook.injection.MelodyPanelLinkLauncher
import com.Fusion.Btremix.melody.hook.injection.MelodyPanelSliderPresenter
import com.Fusion.Btremix.melody.hook.injection.MelodyRowStateText
import com.Fusion.Btremix.ui.devices.visibleSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyDeepLinkRoutingTest {

    @Test
    fun devicePanelDeepLink_validatesActionMacAndWhitelistedTabs() {
        val valid = DevicePanelDeepLink.parse(
            action = DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL,
            rawMac = "aa-bb-cc-dd-ee-ff",
            rawTab = "EQ",
        )
        assertEquals(DevicePanelDeepLinkRequest(mac = "AA:BB:CC:DD:EE:FF", tab = "eq"), valid)
        assertEquals("devices/session/AA:BB:CC:DD:EE:FF?tab=eq", valid!!.toRoute())

        val defaultTab = DevicePanelDeepLink.parse(
            action = DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL,
            rawMac = "112233445566",
            rawTab = null,
        )
        assertEquals("overview", defaultTab?.tab)
        assertEquals("devices/session/11:22:33:44:55:66", defaultTab?.toRoute())
        assertNull(DevicePanelDeepLink.normalizeMacOrNull("AA/BB/CC/DD/EE/FF"))
        assertNull(DevicePanelDeepLink.normalizeMacOrNull("AA-BB:CC:DD:EE:FF"))

        assertNull(DevicePanelDeepLink.parse("other.action", "AA:BB:CC:DD:EE:FF", "eq"))
        assertNull(DevicePanelDeepLink.parse(DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL, "not-a-mac", "eq"))
        assertNull(DevicePanelDeepLink.parse(DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL, "AA:BB:CC:DD:EE:FF", "arbitrary_route"))
        assertNull(MelodyDeepLinkContract.sanitizeTarget("evil"))
    }

    @Test
    fun sectionTarget_respectsHiddenAncestorsAndSelectsFirstVisibleMatch() {
        val definition = DefinitionJsonCodec.decode(
            """
            {
              "manifest":{"id":"lab.target","displayName":"Target","version":"1.0.0","schemaVersion":6,
                          "matchers":[{"type":"nameExact","value":"Target"}]},
              "states":{"ready":{"type":"boolean","default":false}},
              "ui":{"children":[
                {"type":"column","visibleWhen":{"state":"ready"},"children":[
                  {"type":"section","title":"First","linkTarget":"eq","melodyPresentation":"link",
                   "children":[{"type":"text","text":"1"}]}]},
                {"type":"section","title":"Second","linkTarget":"eq","melodyPresentation":"link",
                 "children":[{"type":"text","text":"2"}]}
              ]}
            }
            """.trimIndent(),
        )
        assertNull(definition.visibleSection("gestures", emptyMap()))
        assertEquals("Second", definition.visibleSection("eq", emptyMap())?.title)
        val ready = mapOf("ready" to StateValue.BooleanValue(true))
        assertEquals("First", definition.visibleSection("eq", ready)?.title)
    }

    @Test
    fun panelActionBinder_dispatchesLinkRow_andLogsFailureWhenLauncherReturnsFalse() {
        val launched = mutableListOf<Pair<String, String>>()
        val logs = mutableListOf<Pair<String, List<Pair<String, Any?>>>>()
        val binder = MelodyPanelActionBinder.binder(
            mac = "AA:BB:CC:DD:EE:FF",
            currentMac = { "AA:BB:CC:DD:EE:FF" },
            stateText = MelodyRowStateText { null },
            executor = MelodyPanelExecutor { _, _, _ -> },
            choicePresenter = MelodyPanelChoicePresenter { _, _, _, _, _ -> false },
            sliderPresenter = MelodyPanelSliderPresenter { _, _, _, _, _, _, _, _ -> false },
            loader = javaClass.classLoader!!,
            log = MelodyGroupLog { name, fields -> logs += name to fields },
            linkLauncher = MelodyPanelLinkLauncher { _, mac, target ->
                launched += mac to target
                target == "eq"
            },
        )
        val pref = FakeClickablePref()
        val okRow = MelodyPanelRow(
            kind = MelodyPanelRowKind.LINK,
            key = "melody_bridge_eq_link",
            title = "Equalizer Studio",
            target = "eq",
        )
        assertTrue(binder.bind(pref, okRow, null))
        pref.click()
        assertEquals(listOf("AA:BB:CC:DD:EE:FF" to "eq"), launched)
        assertTrue(logs.none { it.first == "melody.panel.link_failed" })

        val prefFail = FakeClickablePref()
        val badLaunchRow = MelodyPanelRow(
            kind = MelodyPanelRowKind.LINK,
            key = "melody_bridge_gestures_link",
            title = "Gestures",
            target = "gestures",
        )
        assertTrue(binder.bind(prefFail, badLaunchRow, null))
        prefFail.click()
        assertTrue(logs.any { it.first == "melody.panel.link_failed" })
    }

    interface SimpleClickListener {
        fun onClick(pref: Any): Boolean
    }

    class FakeClickablePref {
        var listener: SimpleClickListener? = null
        fun setOnPreferenceClickListener(l: SimpleClickListener) {
            listener = l
        }
        fun click() {
            listener?.onClick(this)
        }
    }
}
