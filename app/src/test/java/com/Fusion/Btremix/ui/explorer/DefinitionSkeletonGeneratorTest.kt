package com.Fusion.Btremix.ui.explorer

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefinitionSkeletonGeneratorTest {
    @Test
    fun generate_combinedCharacteristicWithBattery_producesValidDefinition() {
        val customSvc = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        val customChar = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
        val batterySvc = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val batteryChar = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

        val device = BleDevice("AA:BB:CC:DD:EE:FF", "Lab Audio Buds")
        val scan = BleScanResult(
            device = device,
            rssi = -52,
            manufacturerData = mapOf(0x004C to byteArrayOf(0x01, 0x02)),
            serviceUuids = listOf(customSvc),
        )
        val services = listOf(
            BleService(
                batterySvc,
                characteristics = listOf(BleCharacteristic(batterySvc, batteryChar, setOf(BleCharacteristicProperty.READ, BleCharacteristicProperty.NOTIFY))),
            ),
            BleService(
                customSvc,
                characteristics = listOf(
                    BleCharacteristic(
                        customSvc,
                        customChar,
                        setOf(BleCharacteristicProperty.WRITE, BleCharacteristicProperty.NOTIFY),
                    ),
                ),
            ),
        )

        val json = DefinitionSkeletonGenerator.generate(device, scan, services)
        val decoded = DefinitionJsonCodec.decode(json, validate = true)

        assertEquals(DefinitionSchema.VERSION_DECLARATIVE, decoded.manifest.schemaVersion)
        assertEquals(TransportType.GATT, decoded.protocol.transport?.type)
        assertEquals(customChar.toString(), decoded.protocol.transport?.characteristic)
        assertTrue("battery" in decoded.states)
        assertTrue("enabled" in decoded.states)
        assertTrue(decoded.manifest.matchers.isNotEmpty())
    }

    @Test
    fun generate_splitWriteAndNotifyCharacteristics_upgradesToV6AndValidates() {
        val svc = UUID.fromString("12345678-0000-1000-8000-00805f9b34fb")
        val writeChar = UUID.fromString("12345679-0000-1000-8000-00805f9b34fb")
        val notifyChar = UUID.fromString("1234567a-0000-1000-8000-00805f9b34fb")

        val device = BleDevice("11:22:33:44:55:66", null)
        val services = listOf(
            BleService(
                svc,
                characteristics = listOf(
                    BleCharacteristic(svc, writeChar, setOf(BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE)),
                    BleCharacteristic(svc, notifyChar, setOf(BleCharacteristicProperty.NOTIFY)),
                ),
            ),
        )

        val json = DefinitionSkeletonGenerator.generate(
            device = device,
            scanResult = null,
            services = services,
            notifyingKeys = setOf("$svc/$notifyChar"),
        )
        val decoded = DefinitionJsonCodec.decode(json, validate = true)

        assertEquals(DefinitionSchema.VERSION_V6, decoded.manifest.schemaVersion)
        assertNotNull(decoded.protocol.transport?.writeCharacteristic)
        assertNotNull(decoded.protocol.transport?.notifyCharacteristic)
        assertTrue(decoded.states.keys.any { it.startsWith("notify_") })
    }
}
