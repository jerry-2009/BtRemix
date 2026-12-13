package com.Fusion.Btremix.ui.explorer

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleUuidCatalogTest {
    @Test
    fun standardSigUuids_resolveNameAndShortCode() {
        val batteryService = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val batteryLevel = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
        val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        assertTrue(BleUuidCatalog.isStandardSigUuid(batteryService))
        assertEquals("0x180F", BleUuidCatalog.shortUuid(batteryService))
        assertEquals("Battery Service", BleUuidCatalog.serviceName(batteryService))
        assertEquals("Battery Level", BleUuidCatalog.characteristicName(batteryLevel))
        assertEquals("Client Characteristic Configuration (CCCD)", BleUuidCatalog.descriptorName(cccd))
        assertEquals("Battery Level (0x2A19)", BleUuidCatalog.labelWithShortUuid(batteryLevel))
    }

    @Test
    fun custom128BitUuid_fallsBackGracefully() {
        val custom = UUID.fromString("a1b2c3d4-1122-3344-5566-778899aabbcc")

        assertFalse(BleUuidCatalog.isStandardSigUuid(custom))
        assertEquals("A1B2C3D4", BleUuidCatalog.shortUuid(custom))
        assertNull(BleUuidCatalog.displayName(custom))
        assertEquals("A1B2C3D4", BleUuidCatalog.labelWithShortUuid(custom))
    }
}
