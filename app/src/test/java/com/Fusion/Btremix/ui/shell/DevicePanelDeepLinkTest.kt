package com.Fusion.Btremix.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DevicePanelDeepLinkTest {

    @Test
    fun parse_normalizesValidMacAndTab() {
        val parsed = DevicePanelDeepLink.parse(
            action = DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL,
            rawMac = "aa-bb-cc-dd-ee-ff",
            rawTab = " EQ ",
        )
        assertNotNull(parsed)
        assertEquals("AA:BB:CC:DD:EE:FF", parsed?.mac)
        assertEquals("eq", parsed?.tab)
    }

    @Test
    fun parse_defaultsBlankTabToOverview() {
        val parsed = DevicePanelDeepLink.parse(
            action = DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL,
            rawMac = "112233445566",
            rawTab = " ",
        )
        assertEquals(DevicePanelDeepLink.DEFAULT_TAB, parsed?.tab)
        assertEquals("11:22:33:44:55:66", parsed?.mac)
    }

    @Test
    fun parse_rejectsInvalidActionMacOrTab() {
        assertNull(DevicePanelDeepLink.parse("other.action", "AA:BB:CC:DD:EE:FF", "eq"))
        assertNull(DevicePanelDeepLink.parse(DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL, "bad-mac", "eq"))
        assertNull(DevicePanelDeepLink.parse(DevicePanelDeepLink.ACTION_OPEN_DEVICE_PANEL, "AA:BB:CC:DD:EE:FF", "secret"))
    }

    @Test
    fun normalizeMacOrNull_handlesColonDashAndCompact() {
        assertEquals("AA:BB:CC:DD:EE:FF", DevicePanelDeepLink.normalizeMacOrNull("aa:bb:cc:dd:ee:ff"))
        assertEquals("AA:BB:CC:DD:EE:FF", DevicePanelDeepLink.normalizeMacOrNull("aa-bb-cc-dd-ee-ff"))
        assertEquals("AA:BB:CC:DD:EE:FF", DevicePanelDeepLink.normalizeMacOrNull("aabbccddeeff"))
        assertNull(DevicePanelDeepLink.normalizeMacOrNull("aa:bb-cc:dd:ee:ff"))
    }
}
