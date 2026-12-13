package com.Fusion.Btremix.ui.explorer

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import java.util.Locale
import java.util.UUID

/**
 * Synthesizes a valid `definition.json` skeleton from live BLE Explorer discoveries (scan record,
 * GATT service/characteristic topology, and active notify subscriptions) so authors can jump
 * directly into Definition Studio without writing boilerplate from scratch.
 */
object DefinitionSkeletonGenerator {
    private val BATTERY_SERVICE_UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val BATTERY_LEVEL_UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

    fun generate(
        device: BleDevice,
        scanResult: BleScanResult?,
        services: List<BleService>,
        notifyingKeys: Set<String> = emptySet(),
    ): String {
        val cleanName = device.name?.trim()?.takeIf { it.isNotEmpty() }
        val slug = (cleanName ?: device.address)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "ble_device" }
            .take(28)
        val definitionId = "custom.$slug"
        val displayName = cleanName ?: "BLE ${device.address.takeLast(5)}"

        val transportCandidate = selectTransportCandidate(services, notifyingKeys)
        val useV6 = transportCandidate?.splitWrite != null && transportCandidate.splitNotify != null
        val schemaVersion = if (useV6) DefinitionSchema.VERSION_V6 else DefinitionSchema.VERSION_DECLARATIVE

        val matchers = buildMatchers(cleanName, device.address, scanResult, services)
        val manifestObj = JsonValue.Object(
            linkedMapOf(
                "id" to JsonValue.StringValue(definitionId),
                "displayName" to JsonValue.StringValue(displayName),
                "version" to JsonValue.StringValue("1.0.0"),
                "schemaVersion" to JsonValue.NumberValue(schemaVersion.toString()),
                "matchers" to JsonValue.Array(matchers),
            ),
        )

        val root = linkedMapOf<String, JsonValue>("manifest" to manifestObj)

        if (transportCandidate != null) {
            val transportEntries = linkedMapOf<String, JsonValue>(
                "type" to JsonValue.StringValue("gatt"),
                "service" to JsonValue.StringValue(transportCandidate.serviceUuid.toString()),
                "withResponse" to JsonValue.BooleanValue(transportCandidate.withResponse),
            )
            if (transportCandidate.splitWrite != null && transportCandidate.splitNotify != null) {
                transportEntries["writeCharacteristic"] = JsonValue.StringValue(transportCandidate.splitWrite.toString())
                transportEntries["notifyCharacteristic"] = JsonValue.StringValue(transportCandidate.splitNotify.toString())
            } else {
                transportEntries["characteristic"] = JsonValue.StringValue(transportCandidate.combinedCharacteristic.toString())
            }

            val messages = JsonValue.Object(
                linkedMapOf(
                    "setMode" to JsonValue.Object(
                        linkedMapOf(
                            "fields" to JsonValue.Array(
                                listOf(
                                    JsonValue.Object(
                                        linkedMapOf(
                                            "name" to JsonValue.StringValue("mode"),
                                            "type" to JsonValue.StringValue("uint8"),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            val transactions = JsonValue.Object(
                linkedMapOf(
                    "mode.set" to JsonValue.Object(
                        linkedMapOf(
                            "requestCommand" to JsonValue.NumberValue("1"),
                            "requestMessage" to JsonValue.StringValue("setMode"),
                            "expectsResponse" to JsonValue.BooleanValue(false),
                        ),
                    ),
                ),
            )
            root["protocol"] = JsonValue.Object(
                linkedMapOf(
                    "endianness" to JsonValue.StringValue("little"),
                    "packet" to JsonValue.Object(linkedMapOf("includesSequence" to JsonValue.BooleanValue(true))),
                    "transport" to JsonValue.Object(transportEntries),
                    "messages" to messages,
                    "transactions" to transactions,
                ),
            )
        }

        val states = linkedMapOf<String, JsonValue>()
        val actions = linkedMapOf<String, JsonValue>()
        val uiChildren = mutableListOf<JsonValue>()

        val hasBattery = services.any { service ->
            service.uuid == BATTERY_SERVICE_UUID && service.characteristics.any { it.uuid == BATTERY_LEVEL_UUID }
        }
        if (hasBattery) {
            states["battery"] = JsonValue.Object(
                linkedMapOf(
                    "type" to JsonValue.StringValue("integer"),
                    "displayName" to JsonValue.StringValue("电量"),
                    "unit" to JsonValue.StringValue("%"),
                    "default" to JsonValue.NumberValue("100"),
                    "min" to JsonValue.NumberValue("0"),
                    "max" to JsonValue.NumberValue("100"),
                    "notify" to JsonValue.Object(
                        linkedMapOf(
                            "service" to JsonValue.StringValue(BATTERY_SERVICE_UUID.toString()),
                            "characteristic" to JsonValue.StringValue(BATTERY_LEVEL_UUID.toString()),
                            "decode" to JsonValue.Object(
                                linkedMapOf(
                                    "at" to JsonValue.Array(
                                        listOf(
                                            JsonValue.Object(linkedMapOf("var" to JsonValue.StringValue("raw"))),
                                            JsonValue.NumberValue("0"),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            uiChildren += JsonValue.Object(
                linkedMapOf(
                    "type" to JsonValue.StringValue("progress"),
                    "state" to JsonValue.StringValue("battery"),
                ),
            )
        }

        val subscribedCustom = services.flatMap { it.characteristics }
            .filter { "${it.serviceUuid}/${it.uuid}" in notifyingKeys && it.uuid != BATTERY_LEVEL_UUID }
            .take(3)
        subscribedCustom.forEachIndexed { index, ch ->
            val key = "notify_${BleUuidCatalog.shortUuid(ch.uuid).lowercase(Locale.ROOT).replace("0x", "")}_${index + 1}"
            states[key] = JsonValue.Object(
                linkedMapOf(
                    "type" to JsonValue.StringValue("bytes"),
                    "displayName" to JsonValue.StringValue("通知 ${BleUuidCatalog.shortUuid(ch.uuid)}"),
                    "notify" to JsonValue.Object(
                        linkedMapOf(
                            "service" to JsonValue.StringValue(ch.serviceUuid.toString()),
                            "characteristic" to JsonValue.StringValue(ch.uuid.toString()),
                        ),
                    ),
                ),
            )
            uiChildren += JsonValue.Object(
                linkedMapOf(
                    "type" to JsonValue.StringValue("value"),
                    "state" to JsonValue.StringValue(key),
                ),
            )
        }

        if (transportCandidate != null) {
            states["enabled"] = JsonValue.Object(
                linkedMapOf(
                    "type" to JsonValue.StringValue("boolean"),
                    "displayName" to JsonValue.StringValue("开关"),
                    "default" to JsonValue.BooleanValue(false),
                ),
            )
            actions["power.set"] = JsonValue.Object(
                linkedMapOf(
                    "displayName" to JsonValue.StringValue("设置开关"),
                    "parameters" to JsonValue.Array(
                        listOf(
                            JsonValue.Object(
                                linkedMapOf(
                                    "name" to JsonValue.StringValue("value"),
                                    "type" to JsonValue.StringValue("boolean"),
                                ),
                            ),
                        ),
                    ),
                    "resultState" to JsonValue.StringValue("enabled"),
                    "transaction" to JsonValue.StringValue("mode.set"),
                    "arguments" to JsonValue.Object(
                        linkedMapOf(
                            "mode" to JsonValue.Object(linkedMapOf("arg" to JsonValue.StringValue("value"))),
                        ),
                    ),
                ),
            )
            uiChildren += JsonValue.Object(
                linkedMapOf(
                    "type" to JsonValue.StringValue("switch"),
                    "state" to JsonValue.StringValue("enabled"),
                    "action" to JsonValue.StringValue("power.set"),
                ),
            )
        }

        if (states.isEmpty()) {
            states["connectedInfo"] = JsonValue.Object(
                linkedMapOf(
                    "type" to JsonValue.StringValue("string"),
                    "displayName" to JsonValue.StringValue("设备地址"),
                    "default" to JsonValue.StringValue(device.address),
                ),
            )
            uiChildren += JsonValue.Object(
                linkedMapOf(
                    "type" to JsonValue.StringValue("value"),
                    "state" to JsonValue.StringValue("connectedInfo"),
                ),
            )
        }

        root["states"] = JsonValue.Object(states)
        if (actions.isNotEmpty()) root["actions"] = JsonValue.Object(actions)
        root["ui"] = JsonValue.Object(
            linkedMapOf(
                "title" to JsonValue.StringValue(displayName),
                "children" to JsonValue.Array(
                    listOf(
                        JsonValue.Object(
                            linkedMapOf(
                                "type" to JsonValue.StringValue("section"),
                                "title" to JsonValue.StringValue("设备概览"),
                                "children" to JsonValue.Array(uiChildren),
                            ),
                        ),
                    ),
                ),
            ),
        )

        return JsonWriter.writePretty(JsonValue.Object(root))
    }

    private fun buildMatchers(
        name: String?,
        address: String,
        scanResult: BleScanResult?,
        services: List<BleService>,
    ): List<JsonValue> = buildList {
        if (name != null) {
            add(
                JsonValue.Object(
                    linkedMapOf(
                        "type" to JsonValue.StringValue("namePrefix"),
                        "value" to JsonValue.StringValue(name),
                        "priority" to JsonValue.NumberValue("60"),
                    ),
                ),
            )
        }
        val advServices = scanResult?.serviceUuids.orEmpty()
        val customServices = (advServices + services.map { it.uuid })
            .distinct()
            .filterNot(BleUuidCatalog::isStandardSigUuid)
            .take(2)
        customServices.forEach { uuid ->
            add(
                JsonValue.Object(
                    linkedMapOf(
                        "type" to JsonValue.StringValue("serviceUuid"),
                        "value" to JsonValue.StringValue(uuid.toString()),
                        "priority" to JsonValue.NumberValue("200"),
                    ),
                ),
            )
        }
        scanResult?.manufacturerData?.entries?.firstOrNull()?.let { (companyId, data) ->
            val prefixHex = data.take(2).joinToString("") { "%02X".format(it.toInt() and 0xff) }
            add(
                JsonValue.Object(
                    linkedMapOf(
                        "type" to JsonValue.StringValue("manufacturerData"),
                        "companyId" to JsonValue.NumberValue(companyId.toString()),
                        "prefix" to JsonValue.StringValue(prefixHex),
                        "priority" to JsonValue.NumberValue("300"),
                    ),
                ),
            )
        }
        if (isEmpty()) {
            add(
                JsonValue.Object(
                    linkedMapOf(
                        "type" to JsonValue.StringValue("addressRegex"),
                        "value" to JsonValue.StringValue(Regex.escape(address)),
                        "priority" to JsonValue.NumberValue("150"),
                    ),
                ),
            )
        }
    }

    private data class TransportCandidate(
        val serviceUuid: UUID,
        val combinedCharacteristic: UUID? = null,
        val splitWrite: UUID? = null,
        val splitNotify: UUID? = null,
        val withResponse: Boolean = true,
    )

    private fun selectTransportCandidate(services: List<BleService>, notifyingKeys: Set<String>): TransportCandidate? {
        val ordered = services.sortedBy { BleUuidCatalog.isStandardSigUuid(it.uuid) }
        for (service in ordered) {
            val combined = service.characteristics.firstOrNull { ch ->
                ch.isWritable() && ch.isNotifiable()
            }
            if (combined != null) {
                return TransportCandidate(
                    serviceUuid = service.uuid,
                    combinedCharacteristic = combined.uuid,
                    withResponse = BleCharacteristicProperty.WRITE in combined.properties,
                )
            }
            val writeChar = service.characteristics.firstOrNull { it.isWritable() }
            val notifyChar = service.characteristics.firstOrNull {
                it.isNotifiable() && "${it.serviceUuid}/${it.uuid}" in notifyingKeys
            } ?: service.characteristics.firstOrNull { it.isNotifiable() }
            if (writeChar != null && notifyChar != null) {
                return TransportCandidate(
                    serviceUuid = service.uuid,
                    splitWrite = writeChar.uuid,
                    splitNotify = notifyChar.uuid,
                    withResponse = BleCharacteristicProperty.WRITE in writeChar.properties,
                )
            }
        }
        return null
    }

    private fun BleCharacteristic.isWritable(): Boolean =
        BleCharacteristicProperty.WRITE in properties ||
            BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE in properties

    private fun BleCharacteristic.isNotifiable(): Boolean =
        BleCharacteristicProperty.NOTIFY in properties ||
            BleCharacteristicProperty.INDICATE in properties
}
