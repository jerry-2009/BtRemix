package com.Fusion.Btremix.ui.studio

import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter

/**
 * Lossless JSON-AST read/write patcher for Definition Studio v2.
 *
 * Every visual editor reads from and writes back into a [JsonValue.Object] tree while preserving
 * sibling fields (such as v5/v6 `framing`, `tlvLayouts`, `inboundDecoders`, `melody`, `triggers`,
 * and `script` programs) untouched.
 */
object StudioDocumentPatcher {
    fun parseRootObject(json: String): Result<JsonValue.Object> = runCatching {
        JsonParser.parse(json) as? JsonValue.Object ?: error("根节点必须是 JSON 对象")
    }

    fun writeRoot(root: JsonValue.Object): String = JsonWriter.writePretty(root)

    // --- Draft models ---

    data class ManifestDraft(
        val id: String = "vendor.sample",
        val displayName: String = "Sample Device",
        val version: String = "1.0.0",
        val schemaVersion: Int = 2,
        val runtimeApi: Int = 1,
        val deviceType: String = "",
        val author: String = "",
        val description: String = "",
        val capabilities: List<String> = emptyList(),
    )

    data class MatcherDraft(
        val type: String = "namePrefix",
        val value: String = "",
        val companyId: Int = 0,
        val prefix: String = "",
        val values: List<String> = emptyList(),
        val priority: Int = 50,
    )

    data class TransportDraft(
        val enabled: Boolean = true,
        val type: String = "gatt",
        val service: String = "",
        val characteristic: String = "",
        val writeCharacteristic: String = "",
        val notifyCharacteristic: String = "",
        val splitCharacteristics: Boolean = false,
        val withResponse: Boolean = true,
        val mtu: Int? = null,
        val bonded: Boolean = true,
        val psm: Int? = null,
        val endianness: String = "little",
        val includesSequence: Boolean = true,
    )

    data class EnumEntryDraft(val key: String, val code: Int, val label: String)

    data class EnumTableDraft(val id: String, val entries: List<EnumEntryDraft>)

    data class FieldDraft(
        val name: String,
        val type: String = "uint8",
        val length: Int? = null,
        val offset: Int = 0,
        val enumValues: Map<Int, String> = emptyMap(),
        val enumRef: String? = null,
        val mask: Int? = null,
        val shift: Int? = null,
    )

    data class MessageDraft(
        val name: String,
        val fields: List<FieldDraft> = emptyList(),
        val endianness: String? = null,
        val allowTrailingBytes: Boolean? = null,
    )

    data class TransactionDraft(
        val name: String,
        val requestCommand: Int = 1,
        val requestMessage: String? = null,
        val expectedCommand: Int? = null,
        val responseMessage: String? = null,
        val timeoutMs: Long? = null,
        val retries: Int = 0,
        val expectsResponse: Boolean = true,
    )

    enum class NotifyDecodePreset(val label: String) {
        NONE("无自动解析"),
        RAW_AT("raw[偏移] (单字节)"),
        UINT16_LE("u16le(raw, 偏移)"),
        UINT16_BE("u16be(raw, 偏移)"),
        RAW_BYTES("直接保存原始字节"),
        CUSTOM("自定义表达式"),
    }

    data class StateDraft(
        val key: String,
        val type: String = "boolean",
        val displayName: String = "",
        val description: String = "",
        val unit: String = "",
        val defaultText: String = "",
        val min: Double? = null,
        val max: Double? = null,
        val step: Double? = null,
        val enumValues: Map<String, String> = emptyMap(),
        val enumRef: String? = null,
        val notifyService: String = "",
        val notifyCharacteristic: String = "",
        val notifyPreset: NotifyDecodePreset = NotifyDecodePreset.NONE,
        val notifyOffset: Int = 0,
        val notifyDecodeCustomJson: String? = null,
    )

    data class ActionParameterDraft(
        val name: String,
        val type: String = "boolean",
        val required: Boolean = true,
        val displayName: String = "",
        val min: Double? = null,
        val max: Double? = null,
        val step: Double? = null,
        val enumValues: Map<String, String> = emptyMap(),
        val enumRef: String? = null,
    )

    data class ActionDraft(
        val id: String,
        val displayName: String = "",
        val description: String = "",
        val parameters: List<ActionParameterDraft> = emptyList(),
        val resultState: String? = null,
        val transaction: String? = null,
        val argumentBindings: Map<String, String> = emptyMap(),
        val isScript: Boolean = false,
        val scriptStepCount: Int = 0,
    )

    data class UiNodeDraft(
        val type: String,
        val id: String? = null,
        val title: String? = null,
        val label: String? = null,
        val text: String? = null,
        val state: String? = null,
        val action: String? = null,
        val options: List<String> = emptyList(),
        val target: String? = null,
        val subtitleState: String? = null,
        val melodyPresentation: String? = null,
        val linkTarget: String? = null,
        val visibleWhenJson: String? = null,
        val enabledWhenJson: String? = null,
        val children: List<UiNodeDraft> = emptyList(),
        val extraFields: Map<String, JsonValue> = emptyMap(),
    )

    data class SimpleGate(val stateKey: String, val valueText: String)

    data class ByteSpan(val fieldName: String, val type: String, val startOffset: Int, val byteLength: Int)

    // --- Manifest ---

    fun readManifest(root: JsonValue.Object): ManifestDraft {
        val m = root.optObj("manifest") ?: root
        return ManifestDraft(
            id = m.optString("id") ?: "",
            displayName = m.optString("displayName") ?: "",
            version = m.optString("version") ?: "1.0.0",
            schemaVersion = m.optInt("schemaVersion") ?: 2,
            runtimeApi = m.optInt("runtimeApi") ?: 1,
            deviceType = m.optString("deviceType") ?: "",
            author = m.optString("author") ?: "",
            description = m.optString("description") ?: "",
            capabilities = m.optArray("capabilities")?.values?.mapNotNull { (it as? JsonValue.StringValue)?.value }.orEmpty(),
        )
    }

    fun patchManifest(root: JsonValue.Object, draft: ManifestDraft): JsonValue.Object {
        val existing = root.optObj("manifest")?.values ?: emptyMap()
        val updated = existing.toMutableMap()
        updated["id"] = JsonValue.StringValue(draft.id.trim())
        updated["displayName"] = JsonValue.StringValue(draft.displayName.trim())
        updated["version"] = JsonValue.StringValue(draft.version.trim().ifEmpty { "1.0.0" })
        updated["schemaVersion"] = JsonValue.NumberValue(draft.schemaVersion.toString())
        if (draft.runtimeApi > 1 || "runtimeApi" in updated) {
            updated["runtimeApi"] = JsonValue.NumberValue(draft.runtimeApi.toString())
        }
        setOrRemoveOptionalString(updated, "deviceType", draft.deviceType)
        setOrRemoveOptionalString(updated, "author", draft.author)
        setOrRemoveOptionalString(updated, "description", draft.description)
        if (draft.capabilities.isNotEmpty()) {
            updated["capabilities"] = JsonValue.Array(draft.capabilities.map { JsonValue.StringValue(it) })
        } else {
            updated.remove("capabilities")
        }
        return root.withKey("manifest", JsonValue.Object(updated))
    }

    // --- Matchers ---

    fun readMatchers(root: JsonValue.Object): List<MatcherDraft> {
        val m = root.optObj("manifest") ?: root
        val arr = m.optArray("matchers") ?: return emptyList()
        return arr.values.mapNotNull { item ->
            val obj = item as? JsonValue.Object ?: return@mapNotNull null
            val type = obj.optString("type") ?: return@mapNotNull null
            MatcherDraft(
                type = type,
                value = obj.optString("value") ?: "",
                companyId = obj.optInt("companyId") ?: 0,
                prefix = obj.optString("prefix") ?: "",
                values = obj.optArray("values")?.values?.mapNotNull { (it as? JsonValue.StringValue)?.value }.orEmpty(),
                priority = obj.optInt("priority") ?: defaultMatcherPriority(type),
            )
        }
    }

    fun patchMatchers(root: JsonValue.Object, matchers: List<MatcherDraft>): JsonValue.Object {
        val existingManifest = root.optObj("manifest")?.values?.toMutableMap() ?: linkedMapOf()
        val encoded = matchers.map { matcher ->
            val obj = linkedMapOf<String, JsonValue>(
                "type" to JsonValue.StringValue(matcher.type),
            )
            when (matcher.type) {
                "manufacturerData" -> {
                    obj["companyId"] = JsonValue.NumberValue(matcher.companyId.toString())
                    if (matcher.prefix.isNotBlank()) obj["prefix"] = JsonValue.StringValue(matcher.prefix.trim())
                }
                "macOui" -> {
                    val items = matcher.values.ifEmpty { listOfNotNull(matcher.value.takeIf { it.isNotBlank() }) }
                    obj["values"] = JsonValue.Array(items.map { JsonValue.StringValue(it) })
                }
                else -> {
                    obj["value"] = JsonValue.StringValue(matcher.value.trim())
                }
            }
            obj["priority"] = JsonValue.NumberValue(matcher.priority.toString())
            JsonValue.Object(obj)
        }
        existingManifest["matchers"] = JsonValue.Array(encoded)
        return root.withKey("manifest", JsonValue.Object(existingManifest))
    }

    fun defaultMatcherPriority(type: String): Int = when (type) {
        "nameExact" -> 100
        "namePrefix" -> 50
        "nameRegex" -> 25
        "addressRegex" -> 150
        "serviceUuid" -> 200
        "manufacturerData" -> 300
        "macOui" -> 80
        else -> 100
    }

    // --- Transport & Protocol ---

    fun hasAdvancedProtocolFeatures(root: JsonValue.Object): List<String> {
        val protocol = root.optObj("protocol") ?: return emptyList()
        return buildList {
            if ("framing" in protocol.values) add("framing")
            if ("tlvLayouts" in protocol.values) add("tlvLayouts")
            if ("inboundDecoders" in protocol.values) add("inboundDecoders")
            if (protocol.optObj("transport")?.values?.containsKey("channels") == true) add("channels")
            if ("initialize" in protocol.values || "initialization" in protocol.values) add("initialize")
        }
    }

    fun readTransport(root: JsonValue.Object): TransportDraft {
        val protocol = root.optObj("protocol")
        val transport = protocol?.optObj("transport")
        val packet = protocol?.optObj("packet")
        val writeChar = transport?.optString("writeCharacteristic").orEmpty()
        val notifyChar = transport?.optString("notifyCharacteristic").orEmpty()
        return TransportDraft(
            enabled = transport != null,
            type = transport?.optString("type")?.lowercase() ?: "gatt",
            service = transport?.optString("service").orEmpty(),
            characteristic = transport?.optString("characteristic").orEmpty(),
            writeCharacteristic = writeChar,
            notifyCharacteristic = notifyChar,
            splitCharacteristics = writeChar.isNotBlank() || notifyChar.isNotBlank(),
            withResponse = transport?.optBoolean("withResponse") ?: true,
            mtu = transport?.optInt("mtu"),
            bonded = transport?.optBoolean("bonded") ?: true,
            psm = transport?.optInt("psm"),
            endianness = protocol?.optString("endianness")?.lowercase() ?: "little",
            includesSequence = packet?.optBoolean("includesSequence") ?: true,
        )
    }

    fun patchTransport(root: JsonValue.Object, draft: TransportDraft): JsonValue.Object {
        val protocolMap = root.optObj("protocol")?.values?.toMutableMap() ?: linkedMapOf()
        protocolMap["endianness"] = JsonValue.StringValue(draft.endianness)
        val packetMap = (protocolMap["packet"] as? JsonValue.Object)?.values?.toMutableMap() ?: linkedMapOf()
        packetMap["includesSequence"] = JsonValue.BooleanValue(draft.includesSequence)
        protocolMap["packet"] = JsonValue.Object(packetMap)

        var nextRoot = root
        if (!draft.enabled) {
            protocolMap.remove("transport")
        } else {
            val transportMap = (protocolMap["transport"] as? JsonValue.Object)?.values?.toMutableMap() ?: linkedMapOf()
            transportMap["type"] = JsonValue.StringValue(draft.type)
            transportMap["service"] = JsonValue.StringValue(draft.service.trim())
            when (draft.type) {
                "gatt" -> {
                    transportMap.remove("bonded")
                    transportMap.remove("psm")
                    transportMap["withResponse"] = JsonValue.BooleanValue(draft.withResponse)
                    if (draft.splitCharacteristics) {
                        transportMap.remove("characteristic")
                        setOrRemoveOptionalString(transportMap, "writeCharacteristic", draft.writeCharacteristic)
                        setOrRemoveOptionalString(transportMap, "notifyCharacteristic", draft.notifyCharacteristic)
                        val manifest = readManifest(nextRoot)
                        if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                            nextRoot = patchManifest(nextRoot, manifest.copy(schemaVersion = DefinitionSchema.VERSION_V6))
                        }
                    } else {
                        transportMap.remove("writeCharacteristic")
                        transportMap.remove("notifyCharacteristic")
                        setOrRemoveOptionalString(transportMap, "characteristic", draft.characteristic)
                    }
                    if (draft.mtu != null) {
                        transportMap["mtu"] = JsonValue.NumberValue(draft.mtu.toString())
                        val manifest = readManifest(nextRoot)
                        if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                            nextRoot = patchManifest(nextRoot, manifest.copy(schemaVersion = DefinitionSchema.VERSION_V6))
                        }
                    } else {
                        transportMap.remove("mtu")
                    }
                }
                "rfcomm" -> {
                    transportMap.remove("characteristic")
                    transportMap.remove("writeCharacteristic")
                    transportMap.remove("notifyCharacteristic")
                    transportMap.remove("withResponse")
                    transportMap.remove("mtu")
                    transportMap.remove("psm")
                    transportMap["bonded"] = JsonValue.BooleanValue(draft.bonded)
                }
                "l2cap" -> {
                    transportMap.remove("characteristic")
                    transportMap.remove("writeCharacteristic")
                    transportMap.remove("notifyCharacteristic")
                    transportMap.remove("withResponse")
                    transportMap.remove("mtu")
                    transportMap.remove("bonded")
                    if (draft.psm != null) {
                        transportMap["psm"] = JsonValue.NumberValue(draft.psm.toString())
                    }
                }
            }
            protocolMap["transport"] = JsonValue.Object(transportMap)
        }
        return nextRoot.withKey("protocol", JsonValue.Object(protocolMap))
    }

    // --- Enums (v6) ---

    fun readEnums(root: JsonValue.Object): List<EnumTableDraft> {
        val enumsObj = root.optObj("enums") ?: return emptyList()
        return enumsObj.values.entries.mapNotNull { (id, v) ->
            val obj = v as? JsonValue.Object ?: return@mapNotNull null
            val entries = obj.optArray("entries")?.values?.mapNotNull { item ->
                val e = item as? JsonValue.Object ?: return@mapNotNull null
                EnumEntryDraft(
                    key = e.optString("key") ?: return@mapNotNull null,
                    code = e.optInt("code") ?: 0,
                    label = e.optString("label") ?: "",
                )
            }.orEmpty()
            EnumTableDraft(id = id, entries = entries)
        }
    }

    fun patchEnums(root: JsonValue.Object, enums: List<EnumTableDraft>): JsonValue.Object {
        if (enums.isEmpty()) return root.withoutKey("enums")
        val map = linkedMapOf<String, JsonValue>()
        enums.forEach { table ->
            val arr = table.entries.map { entry ->
                JsonValue.Object(
                    linkedMapOf(
                        "key" to JsonValue.StringValue(entry.key),
                        "code" to JsonValue.NumberValue(entry.code.toString()),
                        "label" to JsonValue.StringValue(entry.label),
                    ),
                )
            }
            map[table.id] = JsonValue.Object(linkedMapOf("entries" to JsonValue.Array(arr)))
        }
        var next = root.withKey("enums", JsonValue.Object(map))
        val manifest = readManifest(next)
        if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
            next = patchManifest(next, manifest.copy(schemaVersion = DefinitionSchema.VERSION_V6))
        }
        return next
    }

    // --- Messages ---

    fun readMessages(root: JsonValue.Object): List<MessageDraft> {
        val messagesObj = root.optObj("protocol")?.optObj("messages") ?: return emptyList()
        return messagesObj.values.entries.mapNotNull { (name, v) ->
            val obj = v as? JsonValue.Object ?: return@mapNotNull null
            val fields = obj.optArray("fields")?.values?.mapNotNull { item ->
                val f = item as? JsonValue.Object ?: return@mapNotNull null
                val fieldName = f.optString("name") ?: return@mapNotNull null
                val enums = f.optObj("enumValues")?.values?.mapNotNull { (k, ev) ->
                    val code = k.toIntOrNull() ?: return@mapNotNull null
                    val label = (ev as? JsonValue.StringValue)?.value ?: return@mapNotNull null
                    code to label
                }?.toMap().orEmpty()
                FieldDraft(
                    name = fieldName,
                    type = f.optString("type")?.lowercase() ?: "uint8",
                    length = f.optInt("length"),
                    offset = f.optInt("offset") ?: 0,
                    enumValues = enums,
                    enumRef = f.optString("enumRef"),
                    mask = f.optInt("mask"),
                    shift = f.optInt("shift"),
                )
            }.orEmpty()
            MessageDraft(
                name = name,
                fields = fields,
                endianness = obj.optString("endianness"),
                allowTrailingBytes = obj.optBoolean("allowTrailingBytes"),
            )
        }
    }

    fun patchMessages(root: JsonValue.Object, messages: List<MessageDraft>): JsonValue.Object {
        val protocolMap = root.optObj("protocol")?.values?.toMutableMap() ?: linkedMapOf()
        val existingMsgs = (protocolMap["messages"] as? JsonValue.Object)?.values ?: emptyMap()
        if (messages.isEmpty()) {
            protocolMap.remove("messages")
        } else {
            val outMsgs = linkedMapOf<String, JsonValue>()
            messages.forEach { msg ->
                val prevObj = (existingMsgs[msg.name] as? JsonValue.Object)?.values?.toMutableMap() ?: linkedMapOf()
                prevObj["fields"] = JsonValue.Array(
                    msg.fields.map { field ->
                        val fMap = linkedMapOf<String, JsonValue>(
                            "name" to JsonValue.StringValue(field.name),
                            "type" to JsonValue.StringValue(field.type),
                        )
                        if (field.length != null) fMap["length"] = JsonValue.NumberValue(field.length.toString())
                        if (field.offset != 0) fMap["offset"] = JsonValue.NumberValue(field.offset.toString())
                        if (field.enumValues.isNotEmpty()) {
                            fMap["enumValues"] = JsonValue.Object(
                                field.enumValues.entries.associate { (k, v) -> k.toString() to JsonValue.StringValue(v) },
                            )
                        }
                        if (!field.enumRef.isNullOrBlank()) fMap["enumRef"] = JsonValue.StringValue(field.enumRef)
                        if (field.mask != null) fMap["mask"] = JsonValue.NumberValue(field.mask.toString())
                        if (field.shift != null) fMap["shift"] = JsonValue.NumberValue(field.shift.toString())
                        JsonValue.Object(fMap)
                    },
                )
                if (!msg.endianness.isNullOrBlank()) prevObj["endianness"] = JsonValue.StringValue(msg.endianness)
                if (msg.allowTrailingBytes != null) prevObj["allowTrailingBytes"] = JsonValue.BooleanValue(msg.allowTrailingBytes)
                outMsgs[msg.name] = JsonValue.Object(prevObj)
            }
            protocolMap["messages"] = JsonValue.Object(outMsgs)
        }
        return root.withKey("protocol", JsonValue.Object(protocolMap))
    }

    fun estimateFieldByteSpans(fields: List<FieldDraft>): List<ByteSpan> {
        var cursor = 0
        return fields.map { field ->
            val start = if (field.offset > 0) field.offset else cursor
            val len = when (field.type.lowercase()) {
                "uint8", "int8", "enum", "bitfield" -> 1
                "uint16", "int16" -> 2
                "uint32", "int32", "float32" -> 4
                "bytes", "string", "slice" -> field.length ?: 1
                else -> 1
            }
            cursor = start + len
            ByteSpan(field.name, field.type, start, len)
        }
    }

    // --- Transactions ---

    fun readTransactions(root: JsonValue.Object): List<TransactionDraft> {
        val txObj = root.optObj("protocol")?.optObj("transactions") ?: return emptyList()
        return txObj.values.entries.mapNotNull { (name, v) ->
            val obj = v as? JsonValue.Object ?: return@mapNotNull null
            TransactionDraft(
                name = name,
                requestCommand = obj.optIntToken("requestCommand") ?: 0,
                requestMessage = obj.optString("requestMessage"),
                expectedCommand = obj.optIntToken("expectedCommand"),
                responseMessage = obj.optString("responseMessage"),
                timeoutMs = obj.optLong("timeoutMs"),
                retries = obj.optInt("retries") ?: 0,
                expectsResponse = obj.optBoolean("expectsResponse") ?: true,
            )
        }
    }

    fun patchTransactions(root: JsonValue.Object, transactions: List<TransactionDraft>): JsonValue.Object {
        val protocolMap = root.optObj("protocol")?.values?.toMutableMap() ?: linkedMapOf()
        val existingTx = (protocolMap["transactions"] as? JsonValue.Object)?.values ?: emptyMap()
        if (transactions.isEmpty()) {
            protocolMap.remove("transactions")
        } else {
            val out = linkedMapOf<String, JsonValue>()
            transactions.forEach { tx ->
                val map = (existingTx[tx.name] as? JsonValue.Object)?.values?.toMutableMap() ?: linkedMapOf()
                map["requestCommand"] = JsonValue.NumberValue(tx.requestCommand.toString())
                setOrRemoveOptionalString(map, "requestMessage", tx.requestMessage)
                if (tx.expectsResponse) {
                    map.remove("expectsResponse")
                    if (tx.expectedCommand != null) {
                        map["expectedCommand"] = JsonValue.NumberValue(tx.expectedCommand.toString())
                    } else {
                        map.remove("expectedCommand")
                    }
                    setOrRemoveOptionalString(map, "responseMessage", tx.responseMessage)
                } else {
                    map["expectsResponse"] = JsonValue.BooleanValue(false)
                    map.remove("expectedCommand")
                    map.remove("responseMessage")
                }
                if (tx.timeoutMs != null && tx.timeoutMs > 0) {
                    map["timeoutMs"] = JsonValue.NumberValue(tx.timeoutMs.toString())
                } else {
                    map.remove("timeoutMs")
                }
                if (tx.retries > 0) {
                    map["retries"] = JsonValue.NumberValue(tx.retries.toString())
                } else {
                    map.remove("retries")
                }
                out[tx.name] = JsonValue.Object(map)
            }
            protocolMap["transactions"] = JsonValue.Object(out)
        }
        return root.withKey("protocol", JsonValue.Object(protocolMap))
    }

    // --- States ---

    fun readStates(root: JsonValue.Object): List<StateDraft> {
        val statesObj = root.optObj("states") ?: return emptyList()
        return statesObj.values.entries.mapNotNull { (key, v) ->
            val obj = v as? JsonValue.Object ?: return@mapNotNull null
            val type = obj.optString("type")?.lowercase() ?: "boolean"
            val notify = obj.optObj("notify")
            val decodeVal = notify?.values?.get("decode")
            val (preset, offset, customJson) = classifyNotifyDecode(type, notify, decodeVal)
            val enums = obj.optObj("enumValues")?.values?.mapNotNull { (ek, ev) ->
                val label = (ev as? JsonValue.StringValue)?.value ?: return@mapNotNull null
                ek to label
            }?.toMap().orEmpty()
            StateDraft(
                key = key,
                type = type,
                displayName = obj.optString("displayName") ?: obj.optString("label") ?: "",
                description = obj.optString("description") ?: "",
                unit = obj.optString("unit") ?: "",
                defaultText = formatDefaultValue(obj.values["default"]),
                min = obj.optDouble("min"),
                max = obj.optDouble("max"),
                step = obj.optDouble("step"),
                enumValues = enums,
                enumRef = obj.optString("enumRef"),
                notifyService = notify?.optString("service") ?: "",
                notifyCharacteristic = notify?.optString("characteristic") ?: "",
                notifyPreset = preset,
                notifyOffset = offset,
                notifyDecodeCustomJson = customJson,
            )
        }
    }

    fun patchStates(root: JsonValue.Object, states: List<StateDraft>): JsonValue.Object {
        val existingStates = root.optObj("states")?.values ?: emptyMap()
        val out = linkedMapOf<String, JsonValue>()
        var needsRuntimeApiV2 = false

        states.forEach { st ->
            val map = (existingStates[st.key] as? JsonValue.Object)?.values?.toMutableMap() ?: linkedMapOf()
            map["type"] = JsonValue.StringValue(st.type)
            setOrRemoveOptionalString(map, "displayName", st.displayName)
            setOrRemoveOptionalString(map, "description", st.description)
            setOrRemoveOptionalString(map, "unit", st.unit)

            val encodedDefault = parseDefaultValue(st.type, st.defaultText)
            if (encodedDefault != null) map["default"] = encodedDefault else map.remove("default")

            if (st.type == "integer" || st.type == "number") {
                if (st.min != null) map["min"] = formatNumberJson(st.min) else map.remove("min")
                if (st.max != null) map["max"] = formatNumberJson(st.max) else map.remove("max")
                if (st.step != null) map["step"] = formatNumberJson(st.step) else map.remove("step")
            } else {
                map.remove("min")
                map.remove("max")
                map.remove("step")
            }

            if (st.type == "enum") {
                if (st.enumValues.isNotEmpty()) {
                    map["enumValues"] = JsonValue.Object(st.enumValues.mapValues { JsonValue.StringValue(it.value) })
                } else {
                    map.remove("enumValues")
                }
                setOrRemoveOptionalString(map, "enumRef", st.enumRef)
            } else {
                map.remove("enumValues")
                map.remove("enumRef")
            }

            val hasNotify = st.notifyService.isNotBlank() && st.notifyCharacteristic.isNotBlank()
            if (hasNotify && st.notifyPreset != NotifyDecodePreset.NONE) {
                val notifyMap = (map["notify"] as? JsonValue.Object)?.values?.toMutableMap() ?: linkedMapOf()
                notifyMap["service"] = JsonValue.StringValue(st.notifyService.trim())
                notifyMap["characteristic"] = JsonValue.StringValue(st.notifyCharacteristic.trim())
                when (st.notifyPreset) {
                    NotifyDecodePreset.RAW_AT -> notifyMap["decode"] = buildRawReadExpr("at", st.notifyOffset)
                    NotifyDecodePreset.UINT16_LE -> {
                        needsRuntimeApiV2 = true
                        notifyMap["decode"] = buildRawReadExpr("u16le", st.notifyOffset)
                    }
                    NotifyDecodePreset.UINT16_BE -> {
                        needsRuntimeApiV2 = true
                        notifyMap["decode"] = buildRawReadExpr("u16be", st.notifyOffset)
                    }
                    NotifyDecodePreset.RAW_BYTES -> notifyMap.remove("decode")
                    NotifyDecodePreset.CUSTOM -> {
                        st.notifyDecodeCustomJson?.let { raw ->
                            runCatching { JsonParser.parse(raw) }.getOrNull()?.let { parsed ->
                                notifyMap["decode"] = parsed
                            }
                        }
                    }
                    NotifyDecodePreset.NONE -> Unit
                }
                map["notify"] = JsonValue.Object(notifyMap)
            } else if (!hasNotify && st.notifyPreset == NotifyDecodePreset.NONE) {
                map.remove("notify")
            }

            out[st.key] = JsonValue.Object(map)
        }

        var nextRoot = if (out.isEmpty()) root.withoutKey("states") else root.withKey("states", JsonValue.Object(out))
        if (needsRuntimeApiV2) {
            val manifest = readManifest(nextRoot)
            if (manifest.runtimeApi < 2) {
                nextRoot = patchManifest(nextRoot, manifest.copy(runtimeApi = 2))
            }
        }
        return nextRoot
    }

    // --- Actions ---

    fun readActions(root: JsonValue.Object): List<ActionDraft> {
        val actionsObj = root.optObj("actions") ?: return emptyList()
        return actionsObj.values.entries.mapNotNull { (id, v) ->
            val obj = v as? JsonValue.Object ?: return@mapNotNull null
            val params = obj.optArray("parameters")?.values?.mapNotNull { item ->
                val p = item as? JsonValue.Object ?: return@mapNotNull null
                val pName = p.optString("name") ?: return@mapNotNull null
                val enums = p.optObj("enumValues")?.values?.mapNotNull { (ek, ev) ->
                    val label = (ev as? JsonValue.StringValue)?.value ?: return@mapNotNull null
                    ek to label
                }?.toMap().orEmpty()
                ActionParameterDraft(
                    name = pName,
                    type = p.optString("type")?.lowercase() ?: "boolean",
                    required = p.optBoolean("required") ?: true,
                    displayName = p.optString("displayName") ?: p.optString("label") ?: "",
                    min = p.optDouble("min"),
                    max = p.optDouble("max"),
                    step = p.optDouble("step"),
                    enumValues = enums,
                    enumRef = p.optString("enumRef"),
                )
            }.orEmpty()
            val args = obj.optObj("arguments")?.values?.mapNotNull { (fieldName, expr) ->
                val exprObj = expr as? JsonValue.Object
                val argName = exprObj?.optString("arg")
                if (argName != null) fieldName to argName else null
            }?.toMap().orEmpty()
            val scriptSteps = (obj.values["script"] as? JsonValue.Array)?.values?.size ?: 0
            ActionDraft(
                id = id,
                displayName = obj.optString("displayName") ?: obj.optString("label") ?: id,
                description = obj.optString("description") ?: "",
                parameters = params,
                resultState = obj.optString("resultState"),
                transaction = obj.optString("transaction"),
                argumentBindings = args,
                isScript = "script" in obj.values,
                scriptStepCount = scriptSteps,
            )
        }
    }

    fun patchActions(root: JsonValue.Object, actions: List<ActionDraft>): JsonValue.Object {
        val existingActions = root.optObj("actions")?.values ?: emptyMap()
        if (actions.isEmpty()) return root.withoutKey("actions")
        val out = linkedMapOf<String, JsonValue>()
        actions.forEach { act ->
            val map = (existingActions[act.id] as? JsonValue.Object)?.values?.toMutableMap() ?: linkedMapOf()
            map["displayName"] = JsonValue.StringValue(act.displayName.ifBlank { act.id })
            setOrRemoveOptionalString(map, "description", act.description)
            if (act.parameters.isNotEmpty()) {
                map["parameters"] = JsonValue.Array(
                    act.parameters.map { p ->
                        val pMap = linkedMapOf<String, JsonValue>(
                            "name" to JsonValue.StringValue(p.name),
                            "type" to JsonValue.StringValue(p.type),
                        )
                        if (!p.required) pMap["required"] = JsonValue.BooleanValue(false)
                        if (p.displayName.isNotBlank()) pMap["displayName"] = JsonValue.StringValue(p.displayName)
                        if (p.min != null) pMap["min"] = formatNumberJson(p.min)
                        if (p.max != null) pMap["max"] = formatNumberJson(p.max)
                        if (p.step != null) pMap["step"] = formatNumberJson(p.step)
                        if (p.enumValues.isNotEmpty()) {
                            pMap["enumValues"] = JsonValue.Object(p.enumValues.mapValues { JsonValue.StringValue(it.value) })
                        }
                        if (!p.enumRef.isNullOrBlank()) pMap["enumRef"] = JsonValue.StringValue(p.enumRef)
                        JsonValue.Object(pMap)
                    },
                )
            } else {
                map.remove("parameters")
            }
            setOrRemoveOptionalString(map, "resultState", act.resultState)
            if (!act.isScript) {
                setOrRemoveOptionalString(map, "transaction", act.transaction)
                if (act.argumentBindings.isNotEmpty()) {
                    val prevArgs = (map["arguments"] as? JsonValue.Object)?.values?.toMutableMap() ?: linkedMapOf()
                    act.argumentBindings.forEach { (field, argName) ->
                        prevArgs[field] = JsonValue.Object(linkedMapOf("arg" to JsonValue.StringValue(argName)))
                    }
                    // Remove dropped simple arg bindings not present anymore
                    val keepKeys = act.argumentBindings.keys
                    prevArgs.keys.toList().forEach { k ->
                        val v = prevArgs[k] as? JsonValue.Object
                        if (k !in keepKeys && v?.optString("arg") != null) prevArgs.remove(k)
                    }
                    map["arguments"] = JsonValue.Object(prevArgs)
                } else {
                    map.remove("arguments")
                }
            }
            out[act.id] = JsonValue.Object(map)
        }
        return root.withKey("actions", JsonValue.Object(out))
    }

    // --- UI Schema ---

    fun readUiTitle(root: JsonValue.Object): String = root.optObj("ui")?.optString("title") ?: ""

    fun readUiChildren(root: JsonValue.Object): List<UiNodeDraft> {
        val arr = root.optObj("ui")?.optArray("children") ?: return emptyList()
        return arr.values.mapNotNull { it as? JsonValue.Object }.map(::decodeUiNodeDraft)
    }

    fun patchUiSchema(root: JsonValue.Object, title: String?, children: List<UiNodeDraft>): JsonValue.Object {
        val existingUi = root.optObj("ui")?.values?.toMutableMap() ?: linkedMapOf()
        setOrRemoveOptionalString(existingUi, "title", title)
        existingUi["children"] = JsonValue.Array(children.map(::encodeUiNodeDraft))
        return root.withKey("ui", JsonValue.Object(existingUi))
    }

    private fun decodeUiNodeDraft(obj: JsonValue.Object): UiNodeDraft {
        val type = obj.optString("type")?.lowercase() ?: "text"
        val knownKeys = setOf(
            "type", "id", "title", "label", "text", "state", "action", "options",
            "target", "subtitleState", "melodyPresentation", "linkTarget",
            "visibleWhen", "enabledWhen", "children",
        )
        val extra = obj.values.filterKeys { it !in knownKeys }
        return UiNodeDraft(
            type = type,
            id = obj.optString("id"),
            title = obj.optString("title"),
            label = obj.optString("label"),
            text = obj.optString("text"),
            state = obj.optString("state"),
            action = obj.optString("action"),
            options = obj.optArray("options")?.values?.mapNotNull { (it as? JsonValue.StringValue)?.value }.orEmpty(),
            target = obj.optString("target"),
            subtitleState = obj.optString("subtitleState"),
            melodyPresentation = obj.optString("melodyPresentation"),
            linkTarget = obj.optString("linkTarget"),
            visibleWhenJson = obj.values["visibleWhen"]?.let(JsonWriter::write),
            enabledWhenJson = obj.values["enabledWhen"]?.let(JsonWriter::write),
            children = obj.optArray("children")?.values?.mapNotNull { it as? JsonValue.Object }?.map(::decodeUiNodeDraft).orEmpty(),
            extraFields = extra,
        )
    }

    private fun encodeUiNodeDraft(node: UiNodeDraft): JsonValue.Object {
        val map = linkedMapOf<String, JsonValue>("type" to JsonValue.StringValue(node.type))
        setOrRemoveOptionalString(map, "id", node.id)
        when (node.type) {
            "section" -> {
                map["title"] = JsonValue.StringValue(node.title ?: "分组")
                setOrRemoveOptionalString(map, "melodyPresentation", node.melodyPresentation)
                setOrRemoveOptionalString(map, "linkTarget", node.linkTarget)
                map["children"] = JsonValue.Array(node.children.map(::encodeUiNodeDraft))
            }
            "column" -> {
                map["children"] = JsonValue.Array(node.children.map(::encodeUiNodeDraft))
            }
            "text" -> {
                setOrRemoveOptionalString(map, "text", node.text)
                setOrRemoveOptionalString(map, "state", node.state)
            }
            "value", "progress" -> {
                map["state"] = JsonValue.StringValue(node.state ?: "")
            }
            "switch", "slider" -> {
                map["state"] = JsonValue.StringValue(node.state ?: "")
                map["action"] = JsonValue.StringValue(node.action ?: "")
            }
            "button" -> {
                map["label"] = JsonValue.StringValue(node.label ?: "执行")
                map["action"] = JsonValue.StringValue(node.action ?: "")
            }
            "segmented" -> {
                map["state"] = JsonValue.StringValue(node.state ?: "")
                map["action"] = JsonValue.StringValue(node.action ?: "")
                if (node.options.isNotEmpty()) {
                    map["options"] = JsonValue.Array(node.options.map { JsonValue.StringValue(it) })
                }
            }
            "link" -> {
                map["title"] = JsonValue.StringValue(node.title ?: "更多")
                setOrRemoveOptionalString(map, "subtitleState", node.subtitleState)
                map["target"] = JsonValue.StringValue(node.target ?: "device")
            }
        }
        node.visibleWhenJson?.let { raw ->
            runCatching { JsonParser.parse(raw) }.getOrNull()?.let { map["visibleWhen"] = it }
        }
        node.enabledWhenJson?.let { raw ->
            runCatching { JsonParser.parse(raw) }.getOrNull()?.let { map["enabledWhen"] = it }
        }
        node.extraFields.forEach { (k, v) -> map.putIfAbsent(k, v) }
        return JsonValue.Object(map)
    }

    fun buildEqualsGateJson(stateKey: String, valueText: String, stateType: String?): String {
        val literal: JsonValue = when (stateType?.lowercase()) {
            "boolean" -> JsonValue.BooleanValue(valueText.equals("true", ignoreCase = true))
            "integer" -> valueText.toIntOrNull()?.let { JsonValue.NumberValue(it.toString()) } ?: JsonValue.StringValue(valueText)
            "number" -> valueText.toDoubleOrNull()?.let { formatNumberJson(it) } ?: JsonValue.StringValue(valueText)
            else -> JsonValue.StringValue(valueText)
        }
        val expr = JsonValue.Object(
            linkedMapOf(
                "eq" to JsonValue.Array(
                    listOf(
                        JsonValue.Object(linkedMapOf("state" to JsonValue.StringValue(stateKey))),
                        literal,
                    ),
                ),
            ),
        )
        return JsonWriter.write(expr)
    }

    fun parseSimpleEqualsGate(exprJson: String?): SimpleGate? {
        if (exprJson.isNullOrBlank()) return null
        val obj = runCatching { JsonParser.parse(exprJson) as? JsonValue.Object }.getOrNull() ?: return null
        val eqArr = (obj.values["eq"] as? JsonValue.Array)?.values ?: return null
        if (eqArr.size != 2) return null
        val stateKey = (eqArr[0] as? JsonValue.Object)?.optString("state") ?: return null
        val literalText = when (val v = eqArr[1]) {
            is JsonValue.BooleanValue -> v.value.toString()
            is JsonValue.NumberValue -> v.raw
            is JsonValue.StringValue -> v.value
            else -> return null
        }
        return SimpleGate(stateKey, literalText)
    }

    // --- Helpers ---

    private fun classifyNotifyDecode(
        stateType: String,
        notify: JsonValue.Object?,
        decodeVal: JsonValue?,
    ): Triple<NotifyDecodePreset, Int, String?> {
        if (notify == null) return Triple(NotifyDecodePreset.NONE, 0, null)
        if (decodeVal == null) {
            return if (stateType == "bytes") Triple(NotifyDecodePreset.RAW_BYTES, 0, null)
            else Triple(NotifyDecodePreset.NONE, 0, null)
        }
        val obj = decodeVal as? JsonValue.Object
        if (obj != null && obj.values.size == 1) {
            val (op, arg) = obj.values.entries.single()
            val parts = (arg as? JsonValue.Array)?.values
            if (parts != null && parts.size == 2 && (parts[0] as? JsonValue.Object)?.optString("var") == "raw") {
                val offset = (parts[1] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
                if (offset != null) {
                    when (op) {
                        "at" -> return Triple(NotifyDecodePreset.RAW_AT, offset, null)
                        "u16le" -> return Triple(NotifyDecodePreset.UINT16_LE, offset, null)
                        "u16be" -> return Triple(NotifyDecodePreset.UINT16_BE, offset, null)
                    }
                }
            }
        }
        return Triple(NotifyDecodePreset.CUSTOM, 0, JsonWriter.write(decodeVal))
    }

    private fun buildRawReadExpr(op: String, offset: Int): JsonValue = JsonValue.Object(
        linkedMapOf(
            op to JsonValue.Array(
                listOf(
                    JsonValue.Object(linkedMapOf("var" to JsonValue.StringValue("raw"))),
                    JsonValue.NumberValue(offset.coerceAtLeast(0).toString()),
                ),
            ),
        ),
    )

    private fun formatDefaultValue(value: JsonValue?): String = when (value) {
        is JsonValue.BooleanValue -> value.value.toString()
        is JsonValue.NumberValue -> value.raw
        is JsonValue.StringValue -> value.value
        else -> ""
    }

    private fun parseDefaultValue(type: String, text: String): JsonValue? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return when (type.lowercase()) {
            "boolean" -> trimmed.toBooleanStrictOrNull()?.let { JsonValue.BooleanValue(it) }
            "integer" -> trimmed.toIntOrNull()?.let { JsonValue.NumberValue(it.toString()) }
            "number" -> trimmed.toDoubleOrNull()?.takeIf(Double::isFinite)?.let { formatNumberJson(it) }
            else -> JsonValue.StringValue(trimmed)
        }
    }

    private fun formatNumberJson(value: Double): JsonValue.NumberValue {
        val raw = if (value % 1.0 == 0.0 && value in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) {
            value.toInt().toString()
        } else {
            value.toString()
        }
        return JsonValue.NumberValue(raw)
    }

    private fun setOrRemoveOptionalString(map: MutableMap<String, JsonValue>, key: String, value: String?) {
        val trimmed = value?.trim()
        if (trimmed.isNullOrEmpty()) map.remove(key) else map[key] = JsonValue.StringValue(trimmed)
    }

    private fun JsonValue.Object.withKey(key: String, value: JsonValue): JsonValue.Object {
        val copy = values.toMutableMap()
        copy[key] = value
        return JsonValue.Object(copy)
    }

    private fun JsonValue.Object.withoutKey(key: String): JsonValue.Object {
        val copy = values.toMutableMap()
        copy.remove(key)
        return JsonValue.Object(copy)
    }

    private fun JsonValue.Object.optObj(key: String): JsonValue.Object? = values[key] as? JsonValue.Object
    private fun JsonValue.Object.optArray(key: String): JsonValue.Array? = values[key] as? JsonValue.Array
    private fun JsonValue.Object.optString(key: String): String? = (values[key] as? JsonValue.StringValue)?.value
    private fun JsonValue.Object.optBoolean(key: String): Boolean? = (values[key] as? JsonValue.BooleanValue)?.value
    private fun JsonValue.Object.optInt(key: String): Int? = (values[key] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
    private fun JsonValue.Object.optLong(key: String): Long? = (values[key] as? JsonValue.NumberValue)?.raw?.toLongOrNull()
    private fun JsonValue.Object.optDouble(key: String): Double? = (values[key] as? JsonValue.NumberValue)?.raw?.toDoubleOrNull()
    private fun JsonValue.Object.optIntToken(key: String): Int? = when (val v = values[key]) {
        is JsonValue.NumberValue -> v.raw.toIntOrNull()
        is JsonValue.StringValue -> {
            val raw = v.value.trim()
            if (raw.startsWith("0x", ignoreCase = true)) raw.substring(2).toIntOrNull(16) else raw.toIntOrNull()
        }
        else -> null
    }
}

data class StudioTemplate(
    val id: String,
    val title: String,
    val subtitle: String,
    val json: String,
)

object StudioTemplates {
    val all: List<StudioTemplate> = listOf(
        StudioTemplate(
            id = "ble_minimal",
            title = "极简 BLE GATT 设备",
            subtitle = "开关控制 + 标准电量通知 (Schema v2)",
            json = """
                {
                  "manifest": {
                    "id": "vendor.sample",
                    "displayName": "Sample Device",
                    "version": "1.0.0",
                    "schemaVersion": 2,
                    "matchers": [
                      { "type": "namePrefix", "value": "Sample", "priority": 50 }
                    ]
                  },
                  "protocol": {
                    "endianness": "little",
                    "packet": { "includesSequence": true },
                    "transport": {
                      "type": "gatt",
                      "service": "0000ffe0-0000-1000-8000-00805f9b34fb",
                      "characteristic": "0000ffe1-0000-1000-8000-00805f9b34fb",
                      "withResponse": true
                    },
                    "messages": {
                      "setMode": {
                        "fields": [
                          { "name": "mode", "type": "uint8" }
                        ]
                      }
                    },
                    "transactions": {
                      "mode.set": {
                        "requestCommand": 17,
                        "requestMessage": "setMode",
                        "expectedCommand": 145,
                        "responseMessage": "setMode"
                      }
                    }
                  },
                  "states": {
                    "enabled": { "type": "boolean", "displayName": "开关", "default": false },
                    "battery": {
                      "type": "integer",
                      "displayName": "电量",
                      "unit": "%",
                      "default": 100,
                      "min": 0,
                      "max": 100,
                      "notify": {
                        "service": "0000180f-0000-1000-8000-00805f9b34fb",
                        "characteristic": "00002a19-0000-1000-8000-00805f9b34fb",
                        "decode": { "at": [{ "var": "raw" }, 0] }
                      }
                    }
                  },
                  "actions": {
                    "power.set": {
                      "displayName": "设置开关",
                      "parameters": [{ "name": "value", "type": "boolean" }],
                      "resultState": "enabled",
                      "transaction": "mode.set",
                      "arguments": { "mode": { "arg": "value" } }
                    }
                  },
                  "ui": {
                    "title": "Sample Device",
                    "children": [
                      { "type": "progress", "state": "battery" },
                      { "type": "switch", "state": "enabled", "action": "power.set" }
                    ]
                  }
                }
            """.trimIndent(),
        ),
        StudioTemplate(
            id = "ble_audio",
            title = "蓝牙音频耳机模板",
            subtitle = "电量 + 音量滑块 + ANC 分段 + 静音开关 (Schema v2)",
            json = """
                {
                  "manifest": {
                    "id": "vendor.audio.buds",
                    "displayName": "无线降噪耳机",
                    "version": "1.0.0",
                    "schemaVersion": 2,
                    "deviceType": "headset",
                    "capabilities": ["battery", "noise-control", "volume"],
                    "matchers": [
                      { "type": "namePrefix", "value": "Buds", "priority": 50 }
                    ]
                  },
                  "protocol": {
                    "endianness": "little",
                    "packet": { "includesSequence": true },
                    "transport": {
                      "type": "gatt",
                      "service": "0000ffe0-0000-1000-8000-00805f9b34fb",
                      "characteristic": "0000ffe1-0000-1000-8000-00805f9b34fb",
                      "withResponse": true
                    },
                    "messages": {
                      "setVolume": {
                        "fields": [{ "name": "value", "type": "uint8" }]
                      },
                      "setAncMode": {
                        "fields": [
                          { "name": "mode", "type": "enum", "enumValues": { "0": "off", "1": "transparency", "2": "anc" } }
                        ]
                      }
                    },
                    "transactions": {
                      "volume.set": {
                        "requestCommand": 16,
                        "requestMessage": "setVolume",
                        "expectedCommand": 144,
                        "responseMessage": "setVolume"
                      },
                      "anc.set": {
                        "requestCommand": 17,
                        "requestMessage": "setAncMode",
                        "expectedCommand": 145,
                        "responseMessage": "setAncMode"
                      }
                    }
                  },
                  "states": {
                    "battery": {
                      "type": "integer",
                      "displayName": "电量",
                      "unit": "%",
                      "default": 85,
                      "min": 0,
                      "max": 100,
                      "notify": {
                        "service": "0000180f-0000-1000-8000-00805f9b34fb",
                        "characteristic": "00002a19-0000-1000-8000-00805f9b34fb",
                        "decode": { "at": [{ "var": "raw" }, 0] }
                      }
                    },
                    "ancMode": {
                      "type": "enum",
                      "displayName": "降噪模式",
                      "default": "anc",
                      "enumValues": { "anc": "降噪", "transparency": "通透", "off": "关闭" }
                    },
                    "volume": {
                      "type": "integer",
                      "displayName": "音量",
                      "default": 60,
                      "min": 0,
                      "max": 100,
                      "step": 5
                    }
                  },
                  "actions": {
                    "volume.set": {
                      "displayName": "设置音量",
                      "parameters": [{ "name": "value", "type": "integer", "min": 0, "max": 100 }],
                      "resultState": "volume",
                      "transaction": "volume.set",
                      "arguments": { "value": { "arg": "value" } }
                    },
                    "anc.setMode": {
                      "displayName": "设置降噪模式",
                      "parameters": [{ "name": "value", "type": "enum", "enumValues": { "anc": "降噪", "transparency": "通透", "off": "关闭" } }],
                      "resultState": "ancMode",
                      "transaction": "anc.set",
                      "arguments": { "mode": { "arg": "value" } }
                    }
                  },
                  "ui": {
                    "title": "无线降噪耳机",
                    "children": [
                      {
                        "type": "section",
                        "title": "概览",
                        "children": [
                          { "type": "progress", "state": "battery" }
                        ]
                      },
                      {
                        "type": "section",
                        "title": "控制",
                        "children": [
                          { "type": "segmented", "state": "ancMode", "action": "anc.setMode", "options": ["anc", "transparency", "off"] },
                          { "type": "slider", "state": "volume", "action": "volume.set" }
                        ]
                      }
                    ]
                  }
                }
            """.trimIndent(),
        ),
        StudioTemplate(
            id = "ble_split_v6",
            title = "读写分离通道 BLE 设备 (v6)",
            subtitle = "独立 Write / Notify 特征 + MTU 247 (Schema v6)",
            json = """
                {
                  "manifest": {
                    "id": "vendor.split.ble",
                    "displayName": "Split GATT Device",
                    "version": "1.0.0",
                    "schemaVersion": 6,
                    "matchers": [
                      { "type": "serviceUuid", "value": "0000fff0-0000-1000-8000-00805f9b34fb", "priority": 200 }
                    ]
                  },
                  "protocol": {
                    "endianness": "little",
                    "packet": { "includesSequence": false },
                    "transport": {
                      "type": "gatt",
                      "service": "0000fff0-0000-1000-8000-00805f9b34fb",
                      "writeCharacteristic": "0000fff1-0000-1000-8000-00805f9b34fb",
                      "notifyCharacteristic": "0000fff2-0000-1000-8000-00805f9b34fb",
                      "withResponse": false,
                      "mtu": 247
                    },
                    "messages": {
                      "togglePayload": {
                        "fields": [{ "name": "enabled", "type": "uint8" }]
                      }
                    },
                    "transactions": {
                      "toggle": {
                        "requestCommand": 1,
                        "requestMessage": "togglePayload",
                        "expectsResponse": false
                      }
                    }
                  },
                  "states": {
                    "active": { "type": "boolean", "displayName": "工作状态", "default": false }
                  },
                  "actions": {
                    "active.set": {
                      "displayName": "切换状态",
                      "parameters": [{ "name": "value", "type": "boolean" }],
                      "resultState": "active",
                      "transaction": "toggle",
                      "arguments": { "enabled": { "arg": "value" } }
                    }
                  },
                  "ui": {
                    "title": "Split GATT Device",
                    "children": [
                      { "type": "switch", "state": "active", "action": "active.set" }
                    ]
                  }
                }
            """.trimIndent(),
        ),
        StudioTemplate(
            id = "rfcomm_spp",
            title = "经典蓝牙 SPP / RFCOMM 设备 (v3)",
            subtitle = "RFCOMM 串口流 + Delimited 帧定界 (Schema v3)",
            json = """
                {
                  "manifest": {
                    "id": "vendor.spp.device",
                    "displayName": "SPP Classic Device",
                    "version": "1.0.0",
                    "schemaVersion": 3,
                    "matchers": [
                      { "type": "namePrefix", "value": "SPP-", "priority": 50 }
                    ]
                  },
                  "protocol": {
                    "endianness": "big",
                    "packet": { "includesSequence": true },
                    "transport": {
                      "type": "rfcomm",
                      "service": "00001101-0000-1000-8000-00805f9b34fb",
                      "bonded": true
                    },
                    "framing": {
                      "codec": "framed",
                      "header": 170,
                      "trailer": 85,
                      "checksum": "sum8"
                    },
                    "messages": {
                      "ping": { "fields": [{ "name": "code", "type": "uint8" }] }
                    },
                    "transactions": {
                      "ping": {
                        "requestCommand": 1,
                        "requestMessage": "ping",
                        "expectsResponse": false
                      }
                    }
                  },
                  "states": {
                    "status": { "type": "string", "displayName": "链路状态", "default": "就绪" }
                  },
                  "actions": {
                    "ping.send": {
                      "displayName": "发送心跳",
                      "transaction": "ping",
                      "arguments": { "code": 1 }
                    }
                  },
                  "ui": {
                    "title": "SPP Classic Device",
                    "children": [
                      { "type": "value", "state": "status" },
                      { "type": "button", "label": "发送心跳", "action": "ping.send" }
                    ]
                  }
                }
            """.trimIndent(),
        ),
    )
}
