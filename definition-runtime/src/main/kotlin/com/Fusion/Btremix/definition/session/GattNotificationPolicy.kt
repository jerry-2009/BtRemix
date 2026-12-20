package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleError
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.json.JsonValue

private const val ATT_INVALID_HANDLE = 1
private const val NOTIFICATION_AFTER_ERROR = "transport.gattNotificationAfterInvalidHandle"

/** An opt-in exception for acknowledged GATT writes with an independent device response. */
internal fun awaitGattNotification(
    error: BleError,
    requires: List<String>,
    type: TransportType?,
    withResponse: Boolean?,
    config: JsonValue.Object?,
    channel: String,
    hex: String,
): Boolean {
    if (error !is BleError.Gatt || error.status != ATT_INVALID_HANDLE) return false
    if (type != TransportType.GATT || withResponse != true || NOTIFICATION_AFTER_ERROR !in requires) return false
    val rules = config?.values?.get("notificationAfterInvalidHandle") as? JsonValue.Object ?: return false
    val frames = rules.values[channel] as? JsonValue.Array ?: return false
    return hex.isNotEmpty() && frames.values.any { it is JsonValue.StringValue && it.value.equals(hex, ignoreCase = true) }
}
