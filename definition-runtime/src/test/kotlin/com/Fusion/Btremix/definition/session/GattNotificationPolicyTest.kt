package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleError
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GattNotificationPolicyTest {
    @Test
    fun onlyDeclaredFramesOnAcknowledgedGattChannelsCanWaitForNotifications() {
        val config = JsonParser.parse("""{"notificationAfterInvalidHandle":{"control":["Ab12"]}}""") as JsonValue.Object
        fun accepts(
            error: BleError = BleError.Gatt(1),
            requires: List<String> = listOf("transport.gattNotificationAfterInvalidHandle"),
            type: TransportType = TransportType.GATT,
            withResponse: Boolean = true,
            channel: String = "control",
            hex: String = "ab12",
        ) = awaitGattNotification(error, requires, type, withResponse, config, channel, hex)

        assertTrue(accepts())
        assertFalse(accepts(BleError.Gatt(133)))
        assertFalse(accepts(BleError.Timeout("timeout")))
        assertFalse(accepts(requires = emptyList()))
        assertFalse(accepts(type = TransportType.RFCOMM))
        assertFalse(accepts(withResponse = false))
        assertFalse(accepts(channel = "other"))
        assertFalse(accepts(hex = "ab1200"))
    }
}
