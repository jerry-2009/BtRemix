package com.Fusion.Btremix.definition.json

import com.Fusion.Btremix.core.l2cap.api.L2capTransportMode
import com.Fusion.Btremix.definition.api.DEFAULT_TRANSPORT_CHANNEL
import com.Fusion.Btremix.definition.api.DefinitionManifest
import com.Fusion.Btremix.definition.api.DeviceMatchRule
import com.Fusion.Btremix.definition.api.DriverReferenceDefinition
import com.Fusion.Btremix.definition.api.DualLifecycleMode
import com.Fusion.Btremix.definition.api.EnumDefinition
import com.Fusion.Btremix.definition.api.EnumEntryDefinition
import com.Fusion.Btremix.definition.api.InboundDecoderDefinition
import com.Fusion.Btremix.definition.api.InitializationPhase
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.MessageDefinition
import com.Fusion.Btremix.definition.api.PacketDefinition
import com.Fusion.Btremix.definition.api.ProtocolDefinition
import com.Fusion.Btremix.definition.api.ProtocolFieldDefinition
import com.Fusion.Btremix.definition.api.ProtocolFieldType
import com.Fusion.Btremix.definition.api.ProtocolExtensionDeclaration
import com.Fusion.Btremix.definition.api.TlvExtractSpec
import com.Fusion.Btremix.definition.api.TransactionDefinition
import com.Fusion.Btremix.definition.api.ActionDefinition
import com.Fusion.Btremix.definition.api.ActionParameterDefinition
import com.Fusion.Btremix.definition.api.InitializationStepDefinition
import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.api.MelodyPanelDefinition
import com.Fusion.Btremix.definition.api.MelodyAncBinding
import com.Fusion.Btremix.definition.api.MelodyAncDefinition
import com.Fusion.Btremix.definition.api.MelodyAncStrengthDefinition
import com.Fusion.Btremix.definition.api.MelodyAncStrengthLevel
import com.Fusion.Btremix.definition.api.MelodyAncMode
import com.Fusion.Btremix.definition.api.MelodyBatteryBinding
import com.Fusion.Btremix.definition.api.MelodyBindingsDefinition
import com.Fusion.Btremix.definition.api.MelodyProductId
import com.Fusion.Btremix.definition.api.MelodySectionDefinition
import com.Fusion.Btremix.definition.api.MelodySectionPresentation
import com.Fusion.Btremix.definition.api.MelodySupportDefinition
import com.Fusion.Btremix.definition.api.MelodyWearBinding
import com.Fusion.Btremix.definition.api.NotifyDefinition
import com.Fusion.Btremix.definition.api.StateDefinition
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.TransportChannelDefinition
import com.Fusion.Btremix.definition.api.TransportDefinition
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.api.TriggerDefinition
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.UiLayoutMode
import com.Fusion.Btremix.definition.api.UiSchema
import com.Fusion.Btremix.protocol.api.ChecksumCoverage
import com.Fusion.Btremix.protocol.api.ChecksumSpec
import com.Fusion.Btremix.protocol.api.Endianness
import com.Fusion.Btremix.protocol.api.FrameLayoutSpec
import com.Fusion.Btremix.protocol.api.FrameSegmentRole
import com.Fusion.Btremix.protocol.api.FrameSegmentSpec
import com.Fusion.Btremix.protocol.api.FrameSplitterSpec
import com.Fusion.Btremix.protocol.api.PacketMatcherSpec
import com.Fusion.Btremix.protocol.api.ReassemblyMode
import com.Fusion.Btremix.protocol.api.ReassemblySpec
import com.Fusion.Btremix.protocol.api.SegmentedFramingSpec
import com.Fusion.Btremix.protocol.api.SequenceFunction
import com.Fusion.Btremix.protocol.api.SequenceSpec
import com.Fusion.Btremix.protocol.api.SequenceStart
import com.Fusion.Btremix.protocol.api.StatusRuleSpec
import com.Fusion.Btremix.protocol.api.TlvLayoutSpec
import com.Fusion.Btremix.protocol.api.TlvLengthScope
import com.Fusion.Btremix.protocol.api.TlvOrder
import com.Fusion.Btremix.protocol.extension.ExtensionValue
import com.Fusion.Btremix.scripting.api.ScriptCodec
import com.Fusion.Btremix.scripting.api.ScriptExpression
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

class DefinitionJsonException(val path: String, message: String) : IllegalArgumentException("$path: $message")

data class DecodedDefinition(
    val definition: LoadedDeviceDefinition,
    val unknownKeyPaths: List<String> = emptyList(),
    val usedLegacyInitializationKey: Boolean = false,
)

object DefinitionJsonCodec {
    fun decode(
        text: String,
        validate: Boolean = true,
        extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
    ): LoadedDeviceDefinition {
        val decoded = decodeWithDiagnostics(text)
        return if (validate) {
            DefinitionValidator.requireValid(
                definition = decoded.definition,
                extensionRegistry = extensionRegistry,
                unknownKeyPaths = decoded.unknownKeyPaths,
                usedLegacyInitializationKey = decoded.usedLegacyInitializationKey,
            )
        } else {
            decoded.definition
        }
    }

    fun decodeWithDiagnostics(text: String): DecodedDefinition {
        val unknownKeyPaths = mutableListOf<String>()
        var usedLegacyInitializationKey = false
        val root = JsonParser.parse(text).obj("$")
        val manifestObject = root.optionalObj("manifest")
        val manifest = parseManifest(manifestObject ?: root, if (manifestObject != null) "manifest" else "$", unknownKeyPaths, hasManifestWrapper = manifestObject != null)
        if (manifestObject != null) {
            collectUnknownKeys(root, "$", ROOT_KEYS, unknownKeyPaths)
        }
        val protocolObject = root.optionalObj("protocol")
        val protocol = protocolObject?.let {
            if ("initialization" in it.values) usedLegacyInitializationKey = true
            parseProtocol(it, manifest.schemaVersion, unknownKeyPaths)
        } ?: ProtocolDefinition()
        val states = root.values["states"]?.let { parseStates(it, unknownKeyPaths) } ?: emptyMap()
        val actions = root.values["actions"]?.let { parseActions(it, unknownKeyPaths) } ?: emptyMap()
        val triggers = root.values["triggers"]?.let { parseTriggers(it) } ?: emptyMap()
        val ui = root.optionalObj("ui")?.let { parseUi(it, unknownKeyPaths) } ?: UiSchema()
        val melody = root.optionalObj("melody")?.let { parseMelody(it, unknownKeyPaths) }
        val enums = root.optionalObj("enums")?.let(::parseEnums) ?: emptyMap()
        val driverRef = root.optionalObj("driverRef")?.let { parseDriverRef(it, unknownKeyPaths) }
        val definition = LoadedDeviceDefinition(
            manifest = manifest,
            protocol = protocol,
            states = states,
            actions = actions,
            triggers = triggers,
            ui = ui,
            melody = melody,
            enums = enums,
            driverRef = driverRef,
        )
        return DecodedDefinition(
            definition = definition,
            unknownKeyPaths = unknownKeyPaths.distinct(),
            usedLegacyInitializationKey = usedLegacyInitializationKey,
        )
    }

    private fun collectUnknownKeys(
        obj: JsonValue.Object,
        path: String,
        allowed: Set<String>,
        unknownOut: MutableList<String>,
    ) {
        obj.values.keys.forEach { key ->
            if (key !in allowed) {
                unknownOut += if (path == "$") key else "$path.$key"
            }
        }
    }

    private fun parseDriverRef(
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
    ): DriverReferenceDefinition {
        collectUnknownKeys(obj, "driverRef", DRIVER_REF_KEYS, unknownOut)
        val id = (obj.values["id"] as? JsonValue.StringValue)?.value
            ?: throw DefinitionJsonException("driverRef.id", "is required and must be a string")
        val config = when (val rawConfig = obj.values["config"]) {
            null, JsonValue.NullValue -> null
            is JsonValue.Object -> rawConfig
            else -> throw DefinitionJsonException("driverRef.config", "must be an object")
        }
        val overrideActions = obj.optionalArray("overrideActions")?.values?.mapIndexedTo(linkedSetOf()) { index, value ->
            value.string("driverRef.overrideActions[$index]")
        } ?: emptySet()
        return DriverReferenceDefinition(
            id = id,
            config = config,
            overrideActions = overrideActions,
        )
    }

    private fun parseManifest(
        obj: JsonValue.Object,
        path: String = "manifest",
        unknownOut: MutableList<String> = mutableListOf(),
        hasManifestWrapper: Boolean = true,
    ): DefinitionManifest {
        collectUnknownKeys(
            obj,
            path,
            if (hasManifestWrapper) MANIFEST_KEYS else (MANIFEST_KEYS + ROOT_KEYS),
            unknownOut,
        )
        return DefinitionManifest(
            id = obj.requiredString("id"),
            displayName = obj.requiredString("displayName"),
            version = obj.requiredString("version"),
            schemaVersion = obj.optionalInt("schemaVersion") ?: DefinitionSchema.VERSION_SCRIPT_ONLY,
            runtimeApi = obj.optionalInt("runtimeApi") ?: com.Fusion.Btremix.definition.api.DefinitionRuntimeApi.V1,
            requires = obj.optionalArray("requires")?.values?.mapIndexed { index, value ->
                value.string("manifest.requires[$index]")
            } ?: emptyList(),
            extensions = obj.optionalArray("extensions")?.values?.mapIndexed { index, value ->
                parseProtocolExtensionDeclaration(
                    value.obj("manifest.extensions[$index]"),
                    "manifest.extensions[$index]",
                )
            } ?: emptyList(),
            runtime = obj.optionalString("runtime"),
            // Optional product metadata (§3.5A); absent keys fall back to null and never fail a load.
            author = obj.optionalString("author"),
            description = obj.optionalString("description"),
            homepage = obj.optionalString("homepage"),
            deviceType = obj.optionalString("deviceType"),
            minRuntime = obj.optionalString("minRuntime"),
            capabilities = obj.optionalArray("capabilities")?.values?.mapIndexed { index, value -> value.string("manifest.capabilities[$index]") }?.toSet() ?: emptySet(),
            matchers = obj.optionalArray("matchers")?.values?.mapIndexed { index, value ->
                parseMatcher(value.obj("manifest.matchers[$index]"), "manifest.matchers[$index]", depth = 0, unknownOut = unknownOut)
            } ?: emptyList(),
        )
    }

    private fun parseProtocolExtensionDeclaration(
        obj: JsonValue.Object,
        path: String,
    ): ProtocolExtensionDeclaration {
        val known = setOf("id", "apiVersion", "entry", "config")
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown extension declaration field")
        }
        val config = obj.optionalObj("config")?.values?.mapValues { (key, value) ->
            parseExtensionValue(value, "$path.config.$key")
        } ?: emptyMap()
        return ProtocolExtensionDeclaration(
            id = obj.requiredString("id"),
            apiVersion = obj.optionalInt("apiVersion")
                ?: throw DefinitionJsonException("$path.apiVersion", "is required"),
            entry = obj.requiredString("entry"),
            config = config,
        )
    }

    private fun parseExtensionValue(value: JsonValue, path: String): ExtensionValue = when (value) {
        is JsonValue.BooleanValue -> ExtensionValue.Bool(value.value)
        is JsonValue.StringValue -> ExtensionValue.Text(value.value)
        is JsonValue.NumberValue -> value.raw.toLongOrNull()?.let(ExtensionValue::Int64)
            ?: value.raw.toDoubleOrNull()?.takeIf(Double::isFinite)?.let(ExtensionValue::Float64)
            ?: throw DefinitionJsonException(path, "invalid number")
        is JsonValue.Array -> ExtensionValue.ListVal(
            value.values.mapIndexed { index, item -> parseExtensionValue(item, "$path[$index]") },
        )
        is JsonValue.Object -> ExtensionValue.MapVal(
            value.values.mapValues { (key, item) -> parseExtensionValue(item, "$path.$key") },
        )
        JsonValue.NullValue -> throw DefinitionJsonException(path, "extension config values cannot be null")
    }

    private fun parseMatcher(
        obj: JsonValue.Object,
        path: String,
        depth: Int,
        unknownOut: MutableList<String> = mutableListOf(),
    ): DeviceMatchRule {
        val type = obj.requiredString("type")
        val allowedKeys = when (type) {
            "nameExact", "namePrefix", "nameRegex", "addressRegex", "serviceUuid", "bondedServiceUuid" ->
                setOf("type", "priority", "value")
            "manufacturerData" -> setOf("type", "priority", "companyId", "prefix")
            "deviceId" -> setOf("type", "priority", "vendorId", "productId", "vendorIdSource")
            "macOui" -> setOf("type", "priority", "value", "values")
            "allOf" -> setOf("type", "priority", "rules")
            else -> emptySet()
        }
        if (allowedKeys.isNotEmpty()) collectUnknownKeys(obj, path, allowedKeys, unknownOut)
        val priority = obj.optionalInt("priority") ?: when (type) {
            "nameExact" -> 100
            "namePrefix" -> 50
            "nameRegex" -> 25
            "addressRegex" -> 150
            "serviceUuid" -> 200
            "manufacturerData" -> 300
            "bondedServiceUuid" -> 180
            "deviceId" -> 250
            "macOui" -> 80
            "allOf" -> 220
            else -> 0
        }
        return when (type) {
            "nameExact" -> DeviceMatchRule.NameExact(obj.requiredString("value"), priority)
            "namePrefix" -> DeviceMatchRule.NamePrefix(obj.requiredString("value"), priority)
            "nameRegex" -> runCatching { DeviceMatchRule.NameRegex(obj.requiredString("value"), priority) }
                .getOrElse { throw DefinitionJsonException("$path.value", "invalid regular expression") }
            "addressRegex" -> runCatching { DeviceMatchRule.AddressRegex(obj.requiredString("value"), priority) }
                .getOrElse { throw DefinitionJsonException("$path.value", "invalid regular expression") }
            "serviceUuid" -> DeviceMatchRule.ServiceUuid(parseUuid(obj.requiredString("value"), "$path.value"), priority)
            "manufacturerData" -> DeviceMatchRule.ManufacturerData(
                companyId = obj.requiredInt("companyId"),
                prefix = parseBytes(obj.optionalString("prefix") ?: "", "$path.prefix"),
                priority = priority,
            )
            "bondedServiceUuid" -> DeviceMatchRule.BondedServiceUuid(
                uuid = parseUuid(obj.requiredString("value"), "$path.value"),
                priority = priority,
            )
            "deviceId" -> {
                val vendorId = obj.optionalIntegerToken("vendorId")
                    ?: throw DefinitionJsonException("$path.vendorId", "is required")
                val productId = obj.optionalIntegerToken("productId")
                val vendorIdSource = obj.optionalIntegerToken("vendorIdSource")
                runCatching {
                    DeviceMatchRule.DeviceId(
                        vendorId = vendorId,
                        productId = productId,
                        vendorIdSource = vendorIdSource,
                        priority = priority,
                    )
                }.getOrElse { error ->
                    throw DefinitionJsonException(path, error.message ?: "invalid deviceId matcher")
                }
            }
            "macOui" -> {
                val prefixes = obj.optionalArray("values")?.values?.mapIndexed { index, value ->
                    value.string("$path.values[$index]")
                } ?: obj.optionalString("value")?.let(::listOf)
                    ?: throw DefinitionJsonException("$path.values", "is required")
                DeviceMatchRule.MacOui(prefixes = prefixes, priority = priority)
            }
            "allOf" -> {
                if (depth >= 4) {
                    throw DefinitionJsonException("$path.rules", "allOf nesting exceeds maximum depth 4")
                }
                val rulesArray = obj.requiredArray("rules")
                val rules = rulesArray.values.mapIndexed { index, child ->
                    parseMatcher(child.obj("$path.rules[$index]"), "$path.rules[$index]", depth + 1, unknownOut)
                }
                DeviceMatchRule.AllOf(rules = rules, priority = priority)
            }
            else -> throw DefinitionJsonException("$path.type", "unknown matcher type")
        }
    }

    private fun parseProtocol(
        obj: JsonValue.Object,
        schemaVersion: Int,
        unknownOut: MutableList<String> = mutableListOf(),
    ): ProtocolDefinition {
        collectUnknownKeys(obj, "protocol", PROTOCOL_KEYS, unknownOut)
        val messages = obj.optionalObj("messages")?.values?.mapValues { (name, value) ->
            parseMessage(name, value.obj("protocol.messages.$name"), unknownOut)
        } ?: emptyMap()
        val transactions = obj.optionalObj("transactions")?.values?.mapValues { (name, value) ->
            parseTransaction(name, value.obj("protocol.transactions.$name"), unknownOut)
        } ?: emptyMap()
        val packetObj = obj.optionalObj("packet")?.also {
            collectUnknownKeys(it, "protocol.packet", PACKET_KEYS, unknownOut)
        }
        val packet = packetObj?.let { PacketDefinition(it.optionalBoolean("includesSequence") ?: true) } ?: PacketDefinition()
        val legacyInitialize = mutableListOf<String>()
        val initialization = mutableListOf<InitializationStepDefinition>()
        val legacyInitArray = obj.optionalArray("initialization")
        val effectiveInitArray = obj.optionalArray("initialize")
            ?: if (schemaVersion < DefinitionSchema.VERSION_V6) legacyInitArray else null
        val initKeyPath = if (obj.values.containsKey("initialize")) "protocol.initialize" else "protocol.initialization"
        effectiveInitArray?.values?.forEachIndexed { index, value ->
            val path = "$initKeyPath[$index]"
            when (value) {
                is JsonValue.StringValue -> legacyInitialize += value.string(path)
                is JsonValue.Object -> initialization += parseInitializationStep(value, path)
                else -> throw DefinitionJsonException(path, "must be a transaction name or an initialization object")
            }
        }
        val tlvLayouts = obj.optionalObj("tlvLayouts")?.values?.mapValues { (name, value) ->
            parseTlvLayoutSpec(value.obj("protocol.tlvLayouts.$name"), "protocol.tlvLayouts.$name")
        } ?: emptyMap()
        val inboundDecoders = obj.optionalObj("inboundDecoders")?.values?.mapValues { (id, value) ->
            parseInboundDecoder(id, value.obj("protocol.inboundDecoders.$id"), "protocol.inboundDecoders.$id")
        } ?: emptyMap()
        return ProtocolDefinition(
            endianness = when ((obj.optionalString("endianness") ?: "little").lowercase()) {
                "little", "little_endian", "le" -> com.Fusion.Btremix.protocol.api.Endianness.LITTLE
                "big", "big_endian", "be" -> com.Fusion.Btremix.protocol.api.Endianness.BIG
                else -> throw DefinitionJsonException("protocol.endianness", "must be 'little' or 'big'")
            },
            packet = packet,
            transport = obj.optionalObj("transport")?.let { parseTransport(it, schemaVersion, unknownOut) },
            framing = obj.optionalObj("framing")?.let { parseFraming(it, "protocol.framing", schemaVersion) },
            messages = messages,
            transactions = transactions,
            initialize = legacyInitialize,
            initialization = initialization,
            tlvLayouts = tlvLayouts,
            inboundDecoders = inboundDecoders,
        )
    }

    private fun parseEnums(obj: JsonValue.Object): Map<String, EnumDefinition> =
        obj.values.mapValues { (enumId, raw) ->
            val path = "enums.$enumId"
            val array = raw as? JsonValue.Array
                ?: throw DefinitionJsonException(path, "must be an array of { key, code, label } entries")
            val entries = array.values.mapIndexed { index, item ->
                val entryPath = "$path[$index]"
                val entryObj = item.obj(entryPath)
                val known = setOf("key", "code", "label")
                entryObj.values.keys.firstOrNull { it !in known }?.let { unknown ->
                    throw DefinitionJsonException("$entryPath.$unknown", "unknown enum entry field")
                }
                val key = entryObj.requiredString("key")
                val code = entryObj.optionalIntegerToken("code")
                    ?: throw DefinitionJsonException("$entryPath.code", "is required")
                val label = entryObj.optionalString("label") ?: key
                EnumEntryDefinition(key = key, code = code, label = label)
            }
            EnumDefinition(id = enumId, entries = entries)
        }

    private fun parseTlvLayoutSpec(obj: JsonValue.Object, path: String): TlvLayoutSpec {
        val known = setOf(
            "order",
            "tagWidth",
            "tagOrder",
            "lengthWidth",
            "lengthOrder",
            "lengthScope",
            "offset",
            "allowTrailingPadding",
        )
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown tlvLayout field")
        }
        val order = when (val raw = (obj.optionalString("order") ?: "tlv").trim().lowercase()) {
            "tlv" -> TlvOrder.TLV
            "ltv" -> TlvOrder.LTV
            else -> throw DefinitionJsonException("$path.order", "must be 'tlv' or 'ltv', not '$raw'")
        }
        val lengthScope = when (
            val raw = (obj.optionalString("lengthScope") ?: "valueOnly").trim().lowercase().replace("_", "")
        ) {
            "valueonly", "value" -> TlvLengthScope.VALUE_ONLY
            "typeandvalue", "tagandvalue" -> TlvLengthScope.TYPE_AND_VALUE
            "entirerecord", "total" -> TlvLengthScope.ENTIRE_RECORD
            else -> throw DefinitionJsonException(
                "$path.lengthScope",
                "must be 'valueOnly', 'typeAndValue', or 'entireRecord', not '$raw'",
            )
        }
        return runCatching {
            TlvLayoutSpec(
                order = order,
                tagWidth = obj.optionalInt("tagWidth") ?: 1,
                tagOrder = obj.optionalString("tagOrder")?.let { parseEndianness(it, "$path.tagOrder") }
                    ?: com.Fusion.Btremix.protocol.api.Endianness.BIG,
                lengthWidth = obj.optionalInt("lengthWidth") ?: 1,
                lengthOrder = obj.optionalString("lengthOrder")?.let { parseEndianness(it, "$path.lengthOrder") }
                    ?: com.Fusion.Btremix.protocol.api.Endianness.BIG,
                lengthScope = lengthScope,
                offset = obj.optionalInt("offset") ?: 0,
                allowTrailingPadding = obj.optionalBoolean("allowTrailingPadding") ?: true,
            )
        }.getOrElse { error ->
            throw DefinitionJsonException(path, error.message ?: "invalid tlvLayout")
        }
    }

    private fun parseTlvExtractSpec(obj: JsonValue.Object, path: String): TlvExtractSpec {
        val known = setOf("layout", "tag", "tags")
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown tlv extract field")
        }
        val layout = obj.requiredString("layout")
        val tags = buildSet {
            obj.optionalIntegerToken("tag")?.let(::add)
            obj.optionalArray("tags")?.values?.forEachIndexed { index, value ->
                add(parseIntTokenValue(value, "$path.tags[$index]"))
            }
        }
        if (tags.isEmpty()) {
            throw DefinitionJsonException(path, "tlv extraction requires 'tag' or non-empty 'tags'")
        }
        return TlvExtractSpec(layout = layout, tags = tags)
    }

    private fun parseInboundDecoder(
        id: String,
        obj: JsonValue.Object,
        path: String,
    ): InboundDecoderDefinition {
        val known = setOf("id", "channel", "matcher", "tlv", "message", "if", "writes", "skipWhen")
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown inboundDecoder field")
        }
        val declaredId = obj.optionalString("id") ?: id
        val matcher = obj.optionalObj("matcher")?.let { parsePacketMatcher(it, "$path.matcher") }
            ?: throw DefinitionJsonException("$path.matcher", "is required")
        val writesObj = obj.optionalObj("writes")
            ?: throw DefinitionJsonException("$path.writes", "is required")
        val writes = writesObj.values.mapValues { (stateKey, expr) ->
            ScriptCodec.parseExpression(expr, "$path.writes.$stateKey")
        }
        val skipWhen = obj.optionalObj("skipWhen")?.values?.mapValues { (stateKey, expr) ->
            ScriptCodec.parseExpression(expr, "$path.skipWhen.$stateKey")
        } ?: emptyMap()
        return InboundDecoderDefinition(
            id = declaredId,
            channel = obj.optionalString("channel") ?: DEFAULT_TRANSPORT_CHANNEL,
            matcher = matcher,
            tlv = obj.optionalObj("tlv")?.let { parseTlvExtractSpec(it, "$path.tlv") },
            message = obj.optionalString("message"),
            condition = obj.values["if"]?.let { ScriptCodec.parseExpression(it, "$path.if") },
            writes = writes,
            skipWhen = skipWhen,
        )
    }

    private fun parseInitializationStep(obj: JsonValue.Object, path: String): InitializationStepDefinition {
        val known = setOf("transaction", "action", "program", "script", "required", "phase")
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown initialization field")
        }
        val programValue = obj.values["program"] ?: obj.values["script"]
        if (obj.values["program"] != null && obj.values["script"] != null) {
            throw DefinitionJsonException("$path.script", "cannot be combined with 'program'")
        }
        val transaction = obj.optionalString("transaction")
        val action = obj.optionalString("action")
        val program = programValue?.let { ScriptCodec.parse(it, "$path.program") }
        if (listOf(transaction != null, action != null, program != null).count { it } != 1) {
            throw DefinitionJsonException(
                path,
                "requires exactly one of transaction, action or program",
            )
        }
        val phase = obj.optionalString("phase")?.let { raw ->
            when (raw.trim().lowercase()) {
                "bootstrap" -> InitializationPhase.BOOTSTRAP
                "primary" -> InitializationPhase.PRIMARY
                else -> throw DefinitionJsonException("$path.phase", "must be 'bootstrap' or 'primary', not '$raw'")
            }
        } ?: InitializationPhase.PRIMARY
        return InitializationStepDefinition(
            transaction = transaction,
            action = action,
            program = program,
            required = obj.optionalBoolean("required") ?: true,
            phase = phase,
        )
    }

    private fun parseTransport(
        obj: JsonValue.Object,
        schemaVersion: Int,
        unknownOut: MutableList<String> = mutableListOf(),
    ): TransportDefinition {
        collectUnknownKeys(obj, "protocol.transport", TRANSPORT_KEYS, unknownOut)
        val type = when (val type = (obj.optionalString("type") ?: "gatt").lowercase()) {
            "gatt" -> TransportType.GATT
            "rfcomm", "spp", "classic" -> TransportType.RFCOMM
            "l2cap" -> TransportType.L2CAP
            "dual" -> TransportType.DUAL
            else -> throw DefinitionJsonException(
                "protocol.transport.type",
                "must be 'gatt', 'rfcomm', 'l2cap', or 'dual', not '$type'",
            )
        }
        val l2capMode = obj.optionalString("l2capMode")?.let {
            parseL2capMode(it, "protocol.transport.l2capMode")
        } ?: L2capTransportMode.LE_COC
        val dualMode = obj.optionalString("mode")?.let { raw ->
            when (raw.trim().lowercase()) {
                "concurrent" -> DualLifecycleMode.CONCURRENT
                "handoff" -> DualLifecycleMode.HANDOFF
                else -> throw DefinitionJsonException(
                    "protocol.transport.mode",
                    "must be 'concurrent' or 'handoff', not '$raw'",
                )
            }
        }
        val fallbackChannels = obj.optionalArray("fallbackChannels")?.values?.mapIndexed { index, value ->
            value.number("protocol.transport.fallbackChannels[$index]").raw.toIntOrNull()
                ?: throw DefinitionJsonException("protocol.transport.fallbackChannels[$index]", "must be an integer")
        } ?: emptyList()
        val requiredChannels = obj.optionalArray("requiredChannels")?.values?.mapIndexed { index, value ->
            value.string("protocol.transport.requiredChannels[$index]")
        }?.toSet() ?: emptySet()
        return TransportDefinition(
            service = obj.optionalString("service") ?: "",
            characteristic = obj.optionalString("characteristic"),
            withResponse = obj.optionalBoolean("withResponse") ?: true,
            type = type,
            bonded = obj.optionalBoolean("bonded") ?: true,
            fallbackServices = obj.optionalArray("fallbackServices")?.values?.mapIndexed { index, value ->
                value.string("protocol.transport.fallbackServices[$index]")
            } ?: emptyList(),
            fallbackChannels = fallbackChannels,
            psm = obj.optionalIntegerToken("psm"),
            l2capMode = l2capMode,
            secure = obj.optionalBoolean("secure") ?: true,
            dualMode = dualMode,
            bootstrapChannel = obj.optionalString("bootstrapChannel"),
            primaryChannel = obj.optionalString("primaryChannel"),
            closeBootstrapOnHandoff = obj.optionalBoolean("closeBootstrapOnHandoff") ?: true,
            requiredChannels = requiredChannels,
            writeCharacteristic = obj.optionalString("writeCharacteristic"),
            notifyCharacteristic = obj.optionalString("notifyCharacteristic"),
            mtu = obj.optionalInt("mtu"),
            maxWriteChunkBytes = obj.optionalInt("maxWriteChunkBytes"),
            channels = obj.optionalObj("channels")?.values?.mapValues { (name, value) ->
                parseTransportChannel(name, value.obj("protocol.transport.channels.$name"), schemaVersion)
            } ?: emptyMap(),
        )
    }

    private fun parseTransportChannel(name: String, obj: JsonValue.Object, schemaVersion: Int): TransportChannelDefinition {
        val path = "protocol.transport.channels.$name"
        val known = setOf(
            "type",
            "service",
            "characteristic",
            "writeCharacteristic",
            "notifyCharacteristic",
            "withResponse",
            "mtu",
            "maxWriteChunkBytes",
            "bonded",
            "fallbackServices",
            "fallbackChannels",
            "psm",
            "l2capMode",
            "secure",
            "framing",
            "dynamicServiceState",
            "dynamicChannelState",
            "dynamicPsmState",
        )
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown transport channel field")
        }
        val type = obj.optionalString("type")?.let { raw ->
            when (raw.lowercase()) {
                "gatt" -> TransportType.GATT
                "rfcomm", "spp", "classic" -> TransportType.RFCOMM
                "l2cap" -> TransportType.L2CAP
                else -> throw DefinitionJsonException("$path.type", "must be 'gatt', 'rfcomm', or 'l2cap', not '$raw'")
            }
        }
        val fallbackChannels = obj.optionalArray("fallbackChannels")?.values?.mapIndexed { index, value ->
            value.number("$path.fallbackChannels[$index]").raw.toIntOrNull()
                ?: throw DefinitionJsonException("$path.fallbackChannels[$index]", "must be an integer")
        } ?: emptyList()
        val l2capMode = obj.optionalString("l2capMode")?.let {
            parseL2capMode(it, "$path.l2capMode")
        } ?: L2capTransportMode.LE_COC
        return TransportChannelDefinition(
            type = type,
            service = obj.optionalString("service"),
            characteristic = obj.optionalString("characteristic"),
            writeCharacteristic = obj.optionalString("writeCharacteristic"),
            notifyCharacteristic = obj.optionalString("notifyCharacteristic"),
            withResponse = obj.optionalBoolean("withResponse"),
            mtu = obj.optionalInt("mtu"),
            maxWriteChunkBytes = obj.optionalInt("maxWriteChunkBytes"),
            bonded = obj.optionalBoolean("bonded"),
            fallbackServices = obj.optionalArray("fallbackServices")?.values?.mapIndexed { index, value ->
                value.string("$path.fallbackServices[$index]")
            } ?: emptyList(),
            fallbackChannels = fallbackChannels,
            psm = obj.optionalIntegerToken("psm"),
            l2capMode = l2capMode,
            secure = obj.optionalBoolean("secure"),
            framing = obj.optionalObj("framing")?.let { parseFraming(it, "$path.framing", schemaVersion) },
            dynamicServiceState = obj.optionalString("dynamicServiceState"),
            dynamicChannelState = obj.optionalString("dynamicChannelState"),
            dynamicPsmState = obj.optionalString("dynamicPsmState"),
        )
    }

    private fun parseL2capMode(raw: String, path: String): L2capTransportMode =
        when (raw.trim().lowercase()) {
            "le_coc", "lecoc" -> L2capTransportMode.LE_COC
            "classic_l2cap", "classicl2cap" -> L2capTransportMode.CLASSIC_L2CAP
            else -> throw DefinitionJsonException(path, "must be 'le_coc' or 'classic_l2cap', not '$raw'")
        }

    private fun parseFraming(
        obj: JsonValue.Object,
        pathPrefix: String = "protocol.framing",
        schemaVersion: Int = DefinitionSchema.VERSION_V6,
    ): com.Fusion.Btremix.definition.api.FramingDefinition {
        val codec = obj.requiredString("codec")
        val known = setOf(
            "codec",
            "header",
            "trailer",
            "escape",
            "escapeMask",
            "checksum",
            "layout",
            "acknowledge",
            "splitter",
            "request",
            "response",
            "inbound",
            "sequence",
            "requireMagic",
            "defaultStatusRule",
            "reassembly",
        )
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$pathPrefix.$unknown", "unknown framing field")
        }
        if (codec == "segmented") {
            obj.values.keys.firstOrNull {
                it in setOf("header", "trailer", "escape", "escapeMask", "layout", "acknowledge")
            }?.let { legacyOnly ->
                throw DefinitionJsonException(
                    "$pathPrefix.$legacyOnly",
                    "is not valid with the segmented codec",
                )
            }
        } else if ("request" in obj.values || "response" in obj.values || "inbound" in obj.values) {
            val bad = when {
                "request" in obj.values -> "request"
                "response" in obj.values -> "response"
                else -> "inbound"
            }
            throw DefinitionJsonException(
                "$pathPrefix.$bad",
                "requires codec 'segmented'",
            )
        }
        var legacyChecksum: String? = null
        var structuredChecksum: ChecksumSpec? = null
        when (val checksum = obj.values["checksum"]) {
            null -> Unit
            is JsonValue.StringValue -> legacyChecksum = checksum.value
            is JsonValue.Object -> structuredChecksum = parseChecksum(
                checksum,
                "$pathPrefix.checksum",
                defaultCoverage = if (codec == "segmented") {
                    ChecksumCoverage.SEGMENTS
                } else {
                    ChecksumCoverage.BODY
                },
            )
            else -> throw DefinitionJsonException("$pathPrefix.checksum", "must be a string or an object")
        }
        val requestSegments = obj.values["request"]?.let { parseFrameLayout(it, "$pathPrefix.request", schemaVersion) }
        val responseSegments = obj.values["response"]?.let { parseFrameLayout(it, "$pathPrefix.response", schemaVersion) }
        val inboundLayouts = obj.optionalObj("inbound")?.let { inboundObj ->
            if (inboundObj.values.isEmpty()) {
                throw DefinitionJsonException("$pathPrefix.inbound", "must not be empty")
            }
            linkedMapOf<String, FrameLayoutSpec>().apply {
                inboundObj.values.forEach { (layoutName, layoutValue) ->
                    if (layoutName.isBlank()) {
                        throw DefinitionJsonException("$pathPrefix.inbound", "layout name must not be blank")
                    }
                    put(layoutName, parseFrameLayout(layoutValue, "$pathPrefix.inbound.$layoutName", schemaVersion))
                }
            }
        } ?: emptyMap()
        val effectiveResponse = responseSegments ?: inboundLayouts.values.firstOrNull()
        val segmented = when {
            requestSegments != null && effectiveResponse != null ->
                SegmentedFramingSpec(
                    request = requestSegments,
                    response = effectiveResponse,
                    inboundLayouts = inboundLayouts,
                )
            requestSegments != null || responseSegments != null || inboundLayouts.isNotEmpty() ->
                throw DefinitionJsonException(
                    if (requestSegments == null) "$pathPrefix.request" else "$pathPrefix.response",
                    "is required when segmented layouts are declared",
                )
            else -> null
        }
        return com.Fusion.Btremix.definition.api.FramingDefinition(
            codec = codec,
            header = obj.optionalInt("header"),
            trailer = obj.optionalInt("trailer"),
            escape = obj.optionalInt("escape"),
            escapeMask = obj.optionalInt("escapeMask") ?: 0xEF,
            checksum = legacyChecksum,
            checksumSpec = structuredChecksum,
            splitter = obj.values["splitter"]?.let { parseSplitter(it, "$pathPrefix.splitter") } ?: FrameSplitterSpec(),
            messageTypeOffset = obj.optionalObj("layout")?.optionalInt("messageTypeOffset") ?: 0,
            sequenceOffset = obj.optionalObj("layout")?.let { layout ->
                if ("sequenceOffset" in layout.values) layout.optionalNullableInt("sequenceOffset") else 1
            } ?: 1,
            lengthOffset = obj.optionalObj("layout")?.optionalInt("lengthOffset") ?: 2,
            lengthBytes = obj.optionalObj("layout")?.optionalInt("lengthBytes") ?: 4,
            lengthByteOrder = obj.optionalObj("layout")?.optionalString("lengthByteOrder")
                ?.let { parseEndianness(it, "$pathPrefix.layout.lengthByteOrder") }
                ?: com.Fusion.Btremix.protocol.api.Endianness.BIG,
            acknowledgeMessageTypes = obj.optionalObj("acknowledge")?.optionalArray("messageTypes")
                ?.values?.mapIndexed { index, value -> value.number("$pathPrefix.acknowledge.messageTypes[$index]").raw.toIntOrNull() ?: throw DefinitionJsonException("$pathPrefix.acknowledge.messageTypes[$index]", "must be an integer") }
                ?: emptyList(),
            acknowledgeReplyMessageType = obj.optionalObj("acknowledge")?.optionalInt("replyMessageType"),
            acknowledgeSequence = obj.optionalObj("acknowledge")?.optionalString("sequence") ?: "complement",
            segmented = segmented,
            sequence = obj.values["sequence"]?.let { parseSequence(it, "$pathPrefix.sequence") },
            allowSequence16 = schemaVersion >= DefinitionSchema.VERSION_V6,
            requireMagic = obj.optionalBoolean("requireMagic") ?: true,
            defaultStatusRule = obj.optionalObj("defaultStatusRule")?.let {
                parseStatusRule(it, "$pathPrefix.defaultStatusRule")
            },
            reassembly = obj.optionalObj("reassembly")?.let {
                parseReassembly(it, "$pathPrefix.reassembly")
            },
        )
    }

    private fun parseStatusRule(obj: JsonValue.Object, path: String): StatusRuleSpec {
        val known = setOf("header", "ok", "okValues", "failFast")
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown statusRule field")
        }
        val header = obj.optionalString("header") ?: "status"
        if (header.isBlank()) throw DefinitionJsonException("$path.header", "must not be blank")
        val okValues = buildSet {
            obj.optionalIntegerToken("ok")?.let(::add)
            obj.optionalArray("okValues")?.values?.forEachIndexed { index, value ->
                val raw = when (value) {
                    is JsonValue.NumberValue -> value.raw.toIntOrNull()
                    is JsonValue.StringValue -> value.value.trim().let { s ->
                        if (s.startsWith("0x", ignoreCase = true)) s.substring(2).toIntOrNull(16) else s.toIntOrNull()
                    }
                    else -> null
                } ?: throw DefinitionJsonException("$path.okValues[$index]", "must be an integer")
                add(raw)
            }
        }.ifEmpty { setOf(0) }
        return StatusRuleSpec(
            header = header,
            okValues = okValues,
            failFast = obj.optionalBoolean("failFast") ?: true,
        )
    }

    private fun parseReassembly(obj: JsonValue.Object, path: String): ReassemblySpec {
        val known = setOf(
            "mode",
            "indicatorHeader",
            "moreFragmentsMask",
            "totalCountOffset",
            "indexOffset",
            "indexBase",
            "stripHeaderBytes",
            "groupBy",
            "maxTotalBytes",
            "timeoutMs",
        )
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown reassembly field")
        }
        val mode = when (val raw = obj.requiredString("mode").trim().lowercase()) {
            "indicatorbit", "indicator_bit" -> ReassemblyMode.INDICATOR_BIT
            "countandindex", "count_and_index" -> ReassemblyMode.COUNT_AND_INDEX
            else -> throw DefinitionJsonException("$path.mode", "must be 'indicatorBit' or 'countAndIndex', not '$raw'")
        }
        val groupBy = obj.optionalArray("groupBy")?.values?.mapIndexed { index, value ->
            value.string("$path.groupBy[$index]")
        } ?: listOf("command")
        return runCatching {
            ReassemblySpec(
                mode = mode,
                indicatorHeader = obj.optionalString("indicatorHeader"),
                moreFragmentsMask = obj.optionalIntegerToken("moreFragmentsMask") ?: 0x01,
                totalCountOffset = obj.optionalInt("totalCountOffset"),
                indexOffset = obj.optionalInt("indexOffset"),
                indexBase = obj.optionalInt("indexBase") ?: 0,
                stripHeaderBytes = obj.optionalInt("stripHeaderBytes") ?: 0,
                groupBy = groupBy,
                maxTotalBytes = obj.optionalInt("maxTotalBytes") ?: (32 * 1024),
                timeoutMs = obj.optionalLong("timeoutMs") ?: 5_000L,
            )
        }.getOrElse { error ->
            throw DefinitionJsonException(path, error.message ?: "invalid reassembly configuration")
        }
    }

    private fun parseSequence(value: JsonValue, path: String): SequenceSpec {
        if (value is JsonValue.StringValue) {
            return sequenceSpec(value.value, SequenceStart.Fixed(0), path)
        }
        val obj = value as? JsonValue.Object
            ?: throw DefinitionJsonException(path, "must be a string or object")
        val known = setOf("function", "start")
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown sequence field")
        }
        val function = obj.optionalString("function") ?: "toggle"
        val start = when (val raw = obj.values["start"]) {
            null -> SequenceStart.Fixed(0)
            is JsonValue.NumberValue -> SequenceStart.Fixed(
                fixedSequenceStart(raw.raw, "$path.start"),
            )
            is JsonValue.StringValue -> when (raw.value.trim().lowercase()) {
                "random" -> SequenceStart.Random
                else -> SequenceStart.Fixed(fixedSequenceStart(raw.value, "$path.start"))
            }
            else -> throw DefinitionJsonException("$path.start", "must be an integer or 'random'")
        }
        return sequenceSpec(function, start, path)
    }

    private fun fixedSequenceStart(raw: String, path: String): Int =
        raw.trim().toIntOrNull()?.takeIf { it in 0..0xff }
            ?: throw DefinitionJsonException(path, "must be 0..255 or 'random'")

    private fun sequenceSpec(rawFunction: String, start: SequenceStart, path: String): SequenceSpec {
        val function = when (rawFunction.trim().lowercase()) {
            "toggle", "toggling" -> SequenceFunction.TOGGLE
            "increment", "incrementing" -> SequenceFunction.INCREMENT
            else -> throw DefinitionJsonException(
                "$path.function",
                "must be 'toggle' or 'increment'",
            )
        }
        return try {
            SequenceSpec(function, start)
        } catch (error: IllegalArgumentException) {
            throw DefinitionJsonException("$path.start", error.message ?: "invalid sequence start")
        }
    }

    private fun parseFrameLayout(value: JsonValue, path: String, schemaVersion: Int): FrameLayoutSpec {
        val array = value as? JsonValue.Array
            ?: throw DefinitionJsonException(path, "must be an array of frame segments")
        if (array.values.isEmpty()) throw DefinitionJsonException(path, "must contain at least one segment")
        return FrameLayoutSpec(
            array.values.mapIndexed { index, segment ->
                parseFrameSegment(segment.obj("$path[$index]"), "$path[$index]", schemaVersion)
            },
        )
    }

    private fun parseFrameSegment(obj: JsonValue.Object, path: String, schemaVersion: Int): FrameSegmentSpec {
        val known = setOf(
            "role",
            "width",
            "order",
            "name",
            "hex",
            "hexAlternatives",
            "value",
            "includeInLength",
            "inLength",
            "includeInChecksum",
            "inChecksum",
            "capture",
        )
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown frame segment field")
        }
        val rawRole = obj.requiredString("role").trim().lowercase()
        val role = when (rawRole) {
            "magic" -> FrameSegmentRole.MAGIC
            "constant", "const" -> FrameSegmentRole.CONSTANT
            "command" -> FrameSegmentRole.COMMAND
            "sequence", "seq" -> FrameSegmentRole.SEQUENCE
            "length" -> FrameSegmentRole.LENGTH
            "opaque" -> FrameSegmentRole.OPAQUE
            "status" -> if (schemaVersion >= DefinitionSchema.VERSION_V6) FrameSegmentRole.STATUS else FrameSegmentRole.OPAQUE
            "payload" -> FrameSegmentRole.PAYLOAD
            "checksum", "crc" -> FrameSegmentRole.CHECKSUM
            else -> throw DefinitionJsonException("$path.role", "unknown frame segment role '$rawRole'")
        }
        val explicitCapture = obj.optionalBoolean("capture")
        val capture = when {
            role == FrameSegmentRole.STATUS -> explicitCapture ?: true
            explicitCapture != null -> explicitCapture
            else -> false
        }
        val width = obj.optionalInt("width")
        val order = obj.optionalString("order")?.let { parseEndianness(it, "$path.order") } ?: Endianness.BIG
        if (obj.values.containsKey("hex") && obj.values.containsKey("value")) {
            throw DefinitionJsonException("$path", "cannot declare both 'hex' and 'value'")
        }
        val constant = obj.optionalString("hex")?.let { parseBytes(it, "$path.hex") }
            ?: obj.optionalIntegerToken("value")?.let { integer ->
                val byteWidth = width ?: throw DefinitionJsonException("$path.width", "is required with 'value'")
                if (byteWidth !in 1..4) throw DefinitionJsonException("$path.width", "must be 1..4 with 'value'")
                val maximum = if (byteWidth == 4) 0xffffffffL else (1L shl (byteWidth * 8)) - 1
                if (integer.toLong() !in 0..maximum) {
                    throw DefinitionJsonException("$path.value", "does not fit in $byteWidth bytes")
                }
                ByteArray(byteWidth) { index ->
                    val shift = if (order == Endianness.BIG) (byteWidth - 1 - index) * 8 else index * 8
                    (integer ushr shift).toByte()
                }
            }
        val constantAlternatives = obj.optionalArray("hexAlternatives")?.values?.mapIndexed { index, value ->
            val alternativePath = "$path.hexAlternatives[$index]"
            parseBytes(value.string(alternativePath), alternativePath)
        } ?: emptyList()
        fun inclusion(longName: String, shortName: String): Boolean {
            val long = obj.optionalBoolean(longName)
            val short = obj.optionalBoolean(shortName)
            if (long != null && short != null && long != short) {
                throw DefinitionJsonException("$path.$longName", "conflicts with '$shortName'")
            }
            return long ?: short ?: false
        }
        return FrameSegmentSpec(
            role = role,
            width = width,
            order = order,
            name = obj.optionalString("name"),
            constant = constant,
            constantAlternatives = constantAlternatives,
            includeInLength = inclusion("includeInLength", "inLength"),
            includeInChecksum = inclusion("includeInChecksum", "inChecksum"),
            capture = capture,
        )
    }

    private fun parseChecksum(
        obj: JsonValue.Object,
        path: String,
        defaultCoverage: ChecksumCoverage = ChecksumCoverage.BODY,
    ): ChecksumSpec {
        val known = setOf(
            "function",
            "width",
            "polynomial",
            "initial",
            "reflectIn",
            "reflectOut",
            "xorOut",
            "outputByteOrder",
            "coverage",
        )
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown checksum field")
        }
        val function = obj.requiredString("function").trim().lowercase()
        val width = obj.optionalIntegerToken("width") ?: when (function) {
            "none" -> 0
            "sum8", "xor8" -> 8
            else -> throw DefinitionJsonException("$path.width", "is required for checksum function '$function'")
        }
        val coverage = when (val raw = obj.optionalString("coverage")?.lowercase() ?: defaultCoverage.name.lowercase()) {
            "body" -> ChecksumCoverage.BODY
            "segments", "segment" -> ChecksumCoverage.SEGMENTS
            else -> throw DefinitionJsonException("$path.coverage", "must be 'body' or 'segments', not '$raw'")
        }
        return ChecksumSpec(
            function = function,
            width = width,
            polynomial = obj.optionalIntegerToken("polynomial"),
            initial = obj.optionalIntegerToken("initial") ?: 0,
            reflectIn = obj.optionalBoolean("reflectIn") ?: false,
            reflectOut = obj.optionalBoolean("reflectOut") ?: false,
            xorOut = obj.optionalIntegerToken("xorOut") ?: 0,
            outputByteOrder = obj.optionalString("outputByteOrder")
                ?.let { parseEndianness(it, "$path.outputByteOrder") }
                ?: Endianness.BIG,
            coverage = coverage,
        )
    }

    private fun parseSplitter(value: JsonValue, path: String): FrameSplitterSpec {
        val function: String
        val maxFrameBytes: Int
        when (value) {
            is JsonValue.StringValue -> {
                function = value.value
                maxFrameBytes = FrameSplitterSpec.DEFAULT_MAX_FRAME_BYTES
            }
            is JsonValue.Object -> {
                val known = setOf("function", "maxFrameBytes")
                value.values.keys.firstOrNull { it !in known }?.let { unknown ->
                    throw DefinitionJsonException("$path.$unknown", "unknown splitter field")
                }
                function = value.optionalString("function") ?: "delimited"
                maxFrameBytes = value.optionalInt("maxFrameBytes")
                    ?: FrameSplitterSpec.DEFAULT_MAX_FRAME_BYTES
            }
            else -> throw DefinitionJsonException(path, "must be a string or an object")
        }
        return runCatching { FrameSplitterSpec(function, maxFrameBytes) }.getOrElse {
            throw DefinitionJsonException("$path.maxFrameBytes", it.message ?: "invalid splitter configuration")
        }
    }

    private fun parseState(
        key: String,
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
        pathPrefix: String = "states.$key",
    ): StateDefinition {
        collectUnknownKeys(obj, pathPrefix, STATE_KEYS, unknownOut)
        return StateDefinition(
            key = key,
            type = parseDefinitionType(obj.requiredString("type"), "states.$key.type"),
            defaultValue = obj.values["default"]?.let { parseStateValue(it, "states.$key.default") },
            displayName = obj.optionalString("displayName") ?: obj.optionalString("label"),
            description = obj.optionalString("description"),
            unit = obj.optionalString("unit"),
            enumValues = parseStringMap(obj.optionalObj("enumValues"), "states.$key.enumValues"),
            enumRef = obj.optionalString("enumRef"),
            min = obj.optionalDouble("min"), max = obj.optionalDouble("max"), step = obj.optionalDouble("step"),
            notify = obj.optionalObj("notify")?.let { parseNotify(key, it, unknownOut, "$pathPrefix.notify") },
        )
    }

    private fun parseNotify(
        stateKey: String,
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
        pathPrefix: String = "states.$stateKey.notify",
    ): NotifyDefinition {
        collectUnknownKeys(obj, pathPrefix, NOTIFY_KEYS, unknownOut)
        return NotifyDefinition(
            service = obj.optionalString("service"),
            characteristic = obj.optionalString("characteristic"),
            decode = obj.values["decode"]?.let { ScriptCodec.parseExpression(it, "states.$stateKey.notify.decode") },
            payloadTypes = buildSet {
                obj.optionalInt("payloadType")?.let(::add)
                obj.optionalArray("payloadTypes")?.values?.forEachIndexed { index, value ->
                    add(value.number("states.$stateKey.notify.payloadTypes[$index]").raw.toIntOrNull()
                        ?: throw DefinitionJsonException("states.$stateKey.notify.payloadTypes[$index]", "must be an integer"))
                }
            },
            condition = obj.values["if"]?.let { ScriptCodec.parseExpression(it, "states.$stateKey.notify.if") },
            matcher = obj.values["matcher"]?.let {
                parsePacketMatcher(it.obj("states.$stateKey.notify.matcher"), "states.$stateKey.notify.matcher")
            },
            channel = obj.optionalString("channel") ?: DEFAULT_TRANSPORT_CHANNEL,
            tlv = obj.optionalObj("tlv")?.let { parseTlvExtractSpec(it, "states.$stateKey.notify.tlv") },
            message = obj.optionalString("message"),
        )
    }

    private fun parseStates(
        value: JsonValue,
        unknownOut: MutableList<String> = mutableListOf(),
    ): Map<String, StateDefinition> = when (value) {
        is JsonValue.Object -> value.values.mapValues { (key, item) ->
            parseState(key, item.obj("states.$key"), unknownOut, "states.$key")
        }
        is JsonValue.Array -> value.values.mapIndexed { index, item ->
            val obj = item.obj("states[$index]")
            val key = obj.optionalString("key") ?: obj.optionalString("id") ?: throw DefinitionJsonException("states[$index]", "requires key")
            key to parseState(key, obj, unknownOut, "states[$index]")
        }.toMap()
        else -> throw DefinitionJsonException("states", "must be an object or array")
    }

    private fun parseAction(
        id: String,
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
        pathPrefix: String = "actions.$id",
    ): ActionDefinition {
        collectUnknownKeys(obj, pathPrefix, ACTION_KEYS, unknownOut)
        return ActionDefinition(
            id = id,
            displayName = obj.optionalString("displayName") ?: obj.optionalString("label") ?: id,
            description = obj.optionalString("description"),
            parameters = obj.optionalArray("parameters")?.values?.mapIndexed { index, value ->
                val paramPath = "$pathPrefix.parameters[$index]"
                val parameter = value.obj("actions.$id.parameters[$index]")
                collectUnknownKeys(parameter, paramPath, PARAMETER_KEYS, unknownOut)
                ActionParameterDefinition(
                    name = parameter.requiredString("name"),
                    type = parseDefinitionType(parameter.requiredString("type"), "actions.$id.parameters[$index].type"),
                    required = parameter.optionalBoolean("required") ?: true,
                    displayName = parameter.optionalString("displayName") ?: parameter.optionalString("label"),
                    enumValues = parseStringMap(parameter.optionalObj("enumValues"), "actions.$id.parameters[$index].enumValues"),
                    enumRef = parameter.optionalString("enumRef"),
                    min = parameter.optionalDouble("min"), max = parameter.optionalDouble("max"), step = parameter.optionalDouble("step"),
                )
            } ?: emptyList(),
            resultState = obj.optionalString("resultState"),
            script = obj.values["script"]?.let { ScriptCodec.parse(it, "actions.$id.script") },
            transaction = obj.optionalString("transaction"),
            arguments = obj.optionalObj("arguments")?.values?.mapValues { (field, value) ->
                ScriptCodec.parseExpression(value, "actions.$id.arguments.$field")
            } ?: emptyMap(),
            defaults = obj.optionalObj("defaults")?.values?.mapValues { (field, value) ->
                ScriptCodec.parseExpression(value, "actions.$id.defaults.$field")
            } ?: emptyMap(),
            result = obj.values["result"]?.let { ScriptCodec.parseExpression(it, "actions.$id.result") },
            refresh = parseTransactionNames(obj.values["refresh"], "actions.$id.refresh"),
        )
    }

    /** `refresh` accepts one transaction name or an ordered list of names. */
    private fun parseTransactionNames(value: JsonValue?, path: String): List<String> = when (value) {
        null -> emptyList()
        is JsonValue.StringValue -> listOf(value.value)
        is JsonValue.Array -> value.values.mapIndexed { index, item -> item.string("$path[$index]") }
        else -> throw DefinitionJsonException(path, "must be a string or an array of strings")
    }

    private fun parseActions(
        value: JsonValue,
        unknownOut: MutableList<String> = mutableListOf(),
    ): Map<String, ActionDefinition> = when (value) {
        is JsonValue.Object -> value.values.mapValues { (id, item) ->
            parseAction(id, item.obj("actions.$id"), unknownOut, "actions.$id")
        }
        is JsonValue.Array -> value.values.mapIndexed { index, item ->
            val obj = item.obj("actions[$index]")
            val id = obj.optionalString("id") ?: throw DefinitionJsonException("actions[$index]", "requires id")
            id to parseAction(id, obj, unknownOut, "actions[$index]")
        }.toMap()
        else -> throw DefinitionJsonException("actions", "must be an object or array")
    }

    private fun parseTriggers(value: JsonValue): Map<String, TriggerDefinition> = when (value) {
        is JsonValue.Object -> value.values.mapValues { (id, item) ->
            parseTrigger(id, item.obj("triggers.$id"), "triggers.$id")
        }
        is JsonValue.Array -> buildMap {
            value.values.forEachIndexed { index, item ->
                val obj = item.obj("triggers[$index]")
                val id = obj.optionalString("id")
                    ?: throw DefinitionJsonException("triggers[$index]", "requires id")
                if (id in this) {
                    throw DefinitionJsonException("triggers[$index].id", "duplicate trigger '$id'")
                }
                put(id, parseTrigger(id, obj, "triggers[$index]"))
            }
        }
        else -> throw DefinitionJsonException("triggers", "must be an object or array")
    }

    private fun parseTrigger(id: String, obj: JsonValue.Object, path: String): TriggerDefinition {
        if (id.isBlank()) throw DefinitionJsonException("$path.id", "must not be blank")
        val known = setOf("id", "matcher", "program", "script", "action", "channel")
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown trigger field")
        }
        if (obj.values["program"] != null && obj.values["script"] != null) {
            throw DefinitionJsonException("$path.script", "cannot be combined with 'program'")
        }
        val matcherValue = obj.values["matcher"]
            ?: throw DefinitionJsonException("$path.matcher", "is required")
        val programValue = obj.values["program"] ?: obj.values["script"]
        val program = programValue?.let { ScriptCodec.parse(it, "$path.program") }
        val action = obj.optionalString("action")
        if ((program == null) == (action == null)) {
            throw DefinitionJsonException(
                path,
                "requires exactly one of program or action",
            )
        }
        return TriggerDefinition(
            id = id,
            matcher = parsePacketMatcher(matcherValue.obj("$path.matcher"), "$path.matcher"),
            program = program,
            action = action,
            channel = obj.optionalString("channel") ?: DEFAULT_TRANSPORT_CHANNEL,
        )
    }

    private fun parseUi(
        obj: JsonValue.Object,
        unknownOut: MutableList<String> = mutableListOf(),
    ): UiSchema {
        collectUnknownKeys(obj, "ui", UI_KEYS, unknownOut)
        return UiSchema(
            mode = obj.optionalString("mode")?.let { raw ->
                UiLayoutMode.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                    ?: throw DefinitionJsonException("ui.mode", "expected explicit, auto or merge")
            },
            title = obj.optionalString("title"),
            children = obj.optionalArray("children")?.values?.mapIndexed { index, value ->
                parseUiNode(value.obj("ui.children[$index]"), "ui.children[$index]", unknownOut)
            } ?: emptyList(),
        )
    }

    private fun parseUiNode(
        obj: JsonValue.Object,
        path: String,
        unknownOut: MutableList<String> = mutableListOf(),
    ): UiNode {
        val type = obj.requiredString("type").lowercase()
        val allowed = when (type) {
            "column", "layout" -> setOf("type", "id", "children", "visibleWhen", "enabledWhen")
            "section" -> setOf("type", "id", "title", "children", "melodyPresentation", "linkTarget", "visibleWhen", "enabledWhen")
            "text" -> setOf("type", "id", "text", "state", "visibleWhen", "enabledWhen")
            "value", "progress" -> setOf("type", "id", "state", "visibleWhen", "enabledWhen")
            "equalizer" -> setOf("type", "id", "bands", "showCurve", "resetAction", "visibleWhen", "enabledWhen")
            "switch", "slider" -> setOf("type", "id", "state", "action", "visibleWhen", "enabledWhen")
            "button" -> setOf("type", "id", "label", "text", "action", "args", "visibleWhen", "enabledWhen")
            "segmented" -> setOf("type", "id", "state", "action", "options", "optionFilter", "visibleWhen", "enabledWhen")
            "link" -> setOf("type", "id", "title", "subtitleState", "target", "visibleWhen", "enabledWhen")
            else -> emptySet()
        }
        if (allowed.isNotEmpty()) collectUnknownKeys(obj, path, allowed, unknownOut)
        val id = obj.optionalString("id")
        val visibleWhen = obj.values["visibleWhen"]?.let { ScriptCodec.parseExpression(it, "$path.visibleWhen") }
        val enabledWhen = obj.values["enabledWhen"]?.let { ScriptCodec.parseExpression(it, "$path.enabledWhen") }
        fun state() = obj.requiredString("state")
        fun action() = obj.requiredString("action")
        fun children() = obj.optionalArray("children")?.values?.mapIndexed { index, value ->
            parseUiNode(value.obj("$path.children[$index]"), "$path.children[$index]", unknownOut)
        } ?: emptyList()
        return when (type) {
            "column", "layout" -> UiNode.Column(id, children(), visibleWhen, enabledWhen)
            "section" -> {
                val presentation = when (val raw = obj.optionalString("melodyPresentation")?.trim()?.lowercase()) {
                    null, "inline" -> MelodySectionPresentation.INLINE
                    "link" -> MelodySectionPresentation.LINK
                    "hidden" -> MelodySectionPresentation.HIDDEN
                    else -> throw DefinitionJsonException(
                        "$path.melodyPresentation",
                        "must be 'inline', 'link', or 'hidden', not '$raw'",
                    )
                }
                UiNode.Section(
                    title = obj.requiredString("title"),
                    id = id,
                    children = children(),
                    melodyPresentation = presentation,
                    linkTarget = obj.optionalString("linkTarget"),
                    visibleWhen = visibleWhen,
                    enabledWhen = enabledWhen,
                )
            }
            "text" -> UiNode.Text(obj.optionalString("text"), obj.optionalString("state"), id, visibleWhen, enabledWhen)
            "value" -> UiNode.Value(state(), id, visibleWhen, enabledWhen)
            "switch" -> UiNode.Switch(state(), action(), id, visibleWhen, enabledWhen)
            "equalizer" -> UiNode.Equalizer(
                bands = obj.optionalArray("bands")?.values.orEmpty().mapIndexed { i, raw ->
                    val bandPath = "$path.bands[$i]"
                    val band = raw.obj(bandPath)
                    collectUnknownKeys(band, bandPath, setOf("state", "action", "label"), unknownOut)
                    com.Fusion.Btremix.definition.api.EqBandNode(
                        band.requiredString("state"), band.requiredString("action"), band.optionalString("label"),
                    )
                },
                showCurve = obj.optionalBoolean("showCurve") ?: true,
                resetAction = obj.optionalString("resetAction"),
                id = id, visibleWhen = visibleWhen, enabledWhen = enabledWhen,
            )
            "slider" -> UiNode.Slider(state(), action(), id, visibleWhen, enabledWhen)
            "button" -> UiNode.Button(obj.optionalString("label") ?: obj.optionalString("text") ?: action(), action(), parseArgs(obj.values["args"], "$path.args"), id, visibleWhen, enabledWhen)
            "segmented" -> UiNode.Segmented(
                state = state(),
                action = action(),
                options = obj.optionalArray("options")?.values?.mapIndexed { index, value ->
                    value.string("$path.options[$index]")
                } ?: emptyList(),
                id = id,
                optionGates = obj.optionalObj("optionFilter")?.values?.mapValues { (optKey, expr) ->
                    ScriptCodec.parseExpression(expr, "$path.optionFilter.$optKey")
                } ?: emptyMap(),
                visibleWhen = visibleWhen,
                enabledWhen = enabledWhen,
            )
            "progress" -> UiNode.Progress(state(), id, visibleWhen, enabledWhen)
            "link" -> UiNode.Link(
                title = obj.requiredString("title"),
                subtitleState = obj.optionalString("subtitleState"),
                target = obj.requiredString("target"),
                id = id,
                visibleWhen = visibleWhen,
                enabledWhen = enabledWhen,
            )
            else -> throw DefinitionJsonException("$path.type", "unknown UI node type")
        }
    }

    /**
     * Parses the optional `melody` section. Structural errors (a missing `support`, a non-string
     * field) fail here; semantic rules such as the schema gate, `mode`, `uuid` and the
     * `melody_bridge_*` namespace guard are reported by [DefinitionValidator] so the UI can list
     * them together with every other definition error.
     */
    private fun parseMelody(
        obj: JsonValue.Object,
        unknownOut: MutableList<String> = mutableListOf(),
    ): MelodySectionDefinition {
        collectUnknownKeys(obj, "melody", MELODY_KEYS, unknownOut)
        val support = obj.optionalObj("support")
            ?: throw DefinitionJsonException("melody.support", "is required when 'melody' is present")
        collectUnknownKeys(support, "melody.support", MELODY_SUPPORT_KEYS, unknownOut)
        return MelodySectionDefinition(
            support = MelodySupportDefinition(
                name = support.optionalString("name")
                    ?: throw DefinitionJsonException("melody.support.name", "is required"),
                mode = support.optionalString("mode")?.trim()?.lowercase() ?: MelodySupportDefinition.MODE_BRIDGE,
                brand = support.optionalString("brand"),
                productId = support.optionalMelodyProductId("productId"),
                productType = support.optionalInt("productType") ?: MelodySupportDefinition.DEFAULT_PRODUCT_TYPE,
                uuid = support.optionalString("uuid"),
                supportSpp = support.optionalBoolean("supportSpp") ?: false,
                suppressMelodyTransport = support.optionalBoolean("suppressMelodyTransport") ?: true,
                templateWhitelist = support.optionalString("templateWhitelist"),
                hostVersions = support.optionalString("hostVersions")?.trim()?.ifEmpty { null },
            ),
            panel = obj.optionalObj("panel")?.let { parseMelodyPanel(it, unknownOut) } ?: MelodyPanelDefinition(),
            anc = obj.optionalObj("anc")?.let { parseMelodyAnc(it, unknownOut) } ?: MelodyAncDefinition(),
            bindings = obj.optionalObj("bindings")?.let { parseMelodyBindings(it, unknownOut) },
        )
    }

    private fun parseMelodyBindings(
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
    ): MelodyBindingsDefinition {
        collectUnknownKeys(obj, "melody.bindings", MELODY_BINDINGS_KEYS, unknownOut)
        val battery = obj.optionalObj("battery")?.let { b ->
            collectUnknownKeys(b, "melody.bindings.battery", MELODY_BATTERY_BINDING_KEYS, unknownOut)
            MelodyBatteryBinding(
                left = b.optionalString("left"),
                right = b.optionalString("right"),
                caseState = b.optionalString("case"),
                leftCharging = b.optionalString("leftCharging"),
                rightCharging = b.optionalString("rightCharging"),
                caseCharging = b.optionalString("caseCharging"),
            )
        }
        val anc = obj.optionalObj("anc")?.let { a ->
            collectUnknownKeys(a, "melody.bindings.anc", MELODY_ANC_BINDING_KEYS, unknownOut)
            MelodyAncBinding(
                modeState = a.optionalString("modeState"),
                modeAction = a.optionalString("modeAction"),
                modeParam = a.optionalString("modeParam"),
                levelState = a.optionalString("levelState"),
                levelAction = a.optionalString("levelAction"),
                levelParam = a.optionalString("levelParam"),
            )
        }
        val wear = obj.optionalObj("wear")?.let { w ->
            collectUnknownKeys(w, "melody.bindings.wear", MELODY_WEAR_BINDING_KEYS, unknownOut)
            MelodyWearBinding(
                bothInEar = w.optionalString("bothInEar"),
                leftInEar = w.optionalString("leftInEar"),
                rightInEar = w.optionalString("rightInEar"),
            )
        }
        return MelodyBindingsDefinition(
            battery = battery,
            anc = anc,
            wear = wear,
            nativeRoutedStates = parseStringList(obj.values["nativeRoutedStates"], "melody.bindings.nativeRoutedStates").toSet(),
            nativeRoutedActions = parseStringList(obj.values["nativeRoutedActions"], "melody.bindings.nativeRoutedActions").toSet(),
        )
    }

    private fun parseMelodyPanel(
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
    ): MelodyPanelDefinition {
        collectUnknownKeys(obj, "melody.panel", MELODY_PANEL_KEYS, unknownOut)
        return MelodyPanelDefinition(
            sectionTitle = obj.optionalString("sectionTitle"),
            hasExplicitHideSections = "hideSections" in obj.values,
            hideSections = parseStringList(obj.values["hideSections"], "melody.panel.hideSections"),
            hideKeys = parseStringList(obj.values["hideKeys"], "melody.panel.hideKeys"),
            greyKeys = parseStringList(obj.values["greyKeys"], "melody.panel.greyKeys"),
        )
    }

    /**
     * Parses the optional `melody.anc` node (M4.3b). An empty `modes` array is legal and means
     * "derive from the Definition's ANC enum state"; [DefinitionValidator] checks the semantic rules
     * (ui version range, per-mode ranges, duplicate `modeType`) so the UI can list them with every
     * other definition error.
     */
    private fun parseMelodyAnc(
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
    ): MelodyAncDefinition {
        collectUnknownKeys(obj, "melody.anc", MELODY_ANC_KEYS, unknownOut)
        return MelodyAncDefinition(
            uiVersion = obj.optionalInt("uiVersion") ?: MelodyAncDefinition.DEFAULT_UI_VERSION,
            modes = when (val modes = obj.values["modes"]) {
                null -> emptyList()
                is JsonValue.Array -> modes.values.mapIndexed { index, value ->
                    parseMelodyAncMode(value.obj("melody.anc.modes[$index]"), "melody.anc.modes[$index]", unknownOut)
                }
                else -> throw DefinitionJsonException("melody.anc.modes", "must be an array")
            },
            strength = obj.optionalObj("strength")?.let { parseMelodyAncStrength(it, unknownOut) },
        )
    }

    private fun parseMelodyAncMode(
        obj: JsonValue.Object,
        path: String,
        unknownOut: MutableList<String>,
    ): MelodyAncMode {
        collectUnknownKeys(obj, path, MELODY_ANC_MODE_KEYS, unknownOut)
        return MelodyAncMode(
            modeType = obj.optionalInt("modeType")
                ?: throw DefinitionJsonException("$path.modeType", "is required"),
            protocolIndex = obj.optionalInt("protocolIndex")
                ?: throw DefinitionJsonException("$path.protocolIndex", "is required"),
            state = obj.optionalString("state")?.takeIf(String::isNotBlank)
                ?: throw DefinitionJsonException("$path.state", "is required"),
            label = obj.optionalString("label"),
            visibleWhen = obj.values["visibleWhen"]?.let { ScriptCodec.parseExpression(it, "$path.visibleWhen") },
        )
    }

    private fun parseMelodyAncStrength(
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
    ): MelodyAncStrengthDefinition {
        collectUnknownKeys(obj, "melody.anc.strength", MELODY_ANC_STRENGTH_KEYS, unknownOut)
        return MelodyAncStrengthDefinition(
            state = obj.optionalString("state")?.takeIf(String::isNotBlank)
                ?: throw DefinitionJsonException("melody.anc.strength.state", "is required"),
            action = obj.optionalString("action")?.takeIf(String::isNotBlank)
                ?: throw DefinitionJsonException("melody.anc.strength.action", "is required"),
            levels = when (val node = obj.values["levels"]) {
                is JsonValue.Array -> node.values.mapIndexed { index, item ->
                    val path = "melody.anc.strength.levels[$index]"
                    parseMelodyAncStrengthLevel(item.obj(path), path, unknownOut)
                }
                else -> throw DefinitionJsonException("melody.anc.strength.levels", "is required")
            },
        )
    }

    private fun parseMelodyAncStrengthLevel(
        obj: JsonValue.Object,
        path: String,
        unknownOut: MutableList<String>,
    ): MelodyAncStrengthLevel {
        collectUnknownKeys(obj, path, MELODY_ANC_LEVEL_KEYS, unknownOut)
        return MelodyAncStrengthLevel(
            modeType = obj.optionalInt("modeType")
                ?: throw DefinitionJsonException("$path.modeType", "is required"),
            protocolIndex = obj.optionalInt("protocolIndex")
                ?: throw DefinitionJsonException("$path.protocolIndex", "is required"),
            level = obj.optionalInt("level")
                ?: throw DefinitionJsonException("$path.level", "is required"),
        )
    }

    private fun parseStringList(value: JsonValue?, path: String): List<String> = when (value) {
        null -> emptyList()
        is JsonValue.Array -> value.values.mapIndexed { index, item -> item.string("$path[$index]") }
        else -> throw DefinitionJsonException(path, "must be an array of strings")
    }

    /**
     * Accepts a decimal string/integer or a `0x`-prefixed hexadecimal string and stores the decimal
     * form. A token that cannot be normalized is kept verbatim so [DefinitionValidator] reports it
     * as a structured definition error instead of an encoding error.
     */
    private fun JsonValue.Object.optionalMelodyProductId(name: String): String? {
        val value = values[name] ?: return null
        val raw = when (value) {
            is JsonValue.StringValue -> value.value
            is JsonValue.NumberValue -> value.raw
            else -> throw DefinitionJsonException("melody.support.$name", "must be a string or an integer")
        }
        return MelodyProductId.normalizeOrNull(raw) ?: raw.trim()
    }

    private fun parseArgs(value: JsonValue?, path: String): Map<String, StateValue> {
        if (value == null) return emptyMap()
        return value.obj(path).values.mapValues { (key, item) -> parseStateValue(item, "$path.$key") }
    }

    private fun parseDefinitionType(value: String, path: String): StateDefinitionType = when (value.lowercase().replace("_", "").replace("-", "")) {
        "boolean", "bool" -> StateDefinitionType.BOOLEAN
        "integer", "int", "long" -> StateDefinitionType.INTEGER
        "number", "float", "double" -> StateDefinitionType.NUMBER
        "string" -> StateDefinitionType.STRING
        "enum" -> StateDefinitionType.ENUM
        "bytes", "bytearray" -> StateDefinitionType.BYTES
        else -> throw DefinitionJsonException(path, "unknown definition type")
    }

    private fun parseStateValue(value: JsonValue, path: String): StateValue = when (value) {
        is JsonValue.BooleanValue -> StateValue.BooleanValue(value.value)
        is JsonValue.StringValue -> StateValue.StringValue(value.value)
        is JsonValue.NumberValue -> value.raw.toIntOrNull()?.let(StateValue::IntValue) ?: value.raw.toDoubleOrNull()?.let(StateValue::DoubleValue) ?: throw DefinitionJsonException(path, "invalid number")
        is JsonValue.Array -> StateValue.ListValue(value.values.mapIndexed { index, item -> parseStateValue(item, "$path[$index]") })
        else -> throw DefinitionJsonException(path, "must be a scalar or array value")
    }

    private fun parseStringMap(obj: JsonValue.Object?, path: String): Map<String, String> = obj?.values?.mapValues { (key, value) -> value.string("$path.$key") } ?: emptyMap()

    private fun parseMessage(
        name: String,
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
    ): MessageDefinition {
        collectUnknownKeys(obj, "protocol.messages.$name", MESSAGE_KEYS, unknownOut)
        val fields = obj.requiredArray("fields").values.mapIndexed { index, value ->
            parseField(
                value.obj("protocol.messages.$name.fields[$index]"),
                "protocol.messages.$name.fields[$index]",
                unknownOut,
            )
        }
        val endianness = obj.optionalString("endianness")?.let { parseEndianness(it, "protocol.messages.$name.endianness") }
        return MessageDefinition(
            name = name,
            fields = fields,
            endianness = endianness,
            allowTrailingBytes = obj.optionalBoolean("allowTrailingBytes"),
        )
    }

    private fun parseField(
        obj: JsonValue.Object,
        path: String,
        unknownOut: MutableList<String>,
    ): ProtocolFieldDefinition {
        collectUnknownKeys(obj, path, FIELD_KEYS, unknownOut)
        val typeName = obj.requiredString("type").lowercase().replace("_", "").replace("-", "")
        val type = when (typeName) {
            "uint8" -> ProtocolFieldType.UINT8
            "int8" -> ProtocolFieldType.INT8
            "uint16" -> ProtocolFieldType.UINT16
            "int16" -> ProtocolFieldType.INT16
            "uint32" -> ProtocolFieldType.UINT32
            "int32" -> ProtocolFieldType.INT32
            "float32", "float" -> ProtocolFieldType.FLOAT32
            "bytes" -> ProtocolFieldType.BYTES
            "string" -> ProtocolFieldType.STRING
            "enum" -> ProtocolFieldType.ENUM
            "bitfield" -> ProtocolFieldType.BIT_FIELD
            "slice" -> ProtocolFieldType.SLICE
            "concat" -> ProtocolFieldType.CONCAT
            "tlvmap" -> ProtocolFieldType.TLV_MAP
            else -> throw DefinitionJsonException("$path.type", "unknown field type")
        }
        val parts = obj.optionalArray("parts")?.values?.mapIndexed { index, value ->
            parseField(value.obj("$path.parts[$index]"), "$path.parts[$index]", unknownOut)
        } ?: emptyList()
        val enums = obj.optionalObj("enumValues")?.values?.mapKeys { (key, _) -> key.toIntOrNull() ?: throw DefinitionJsonException("$path.enumValues", "keys must be integers") }
            ?.mapValues { (key, value) -> value.string("$path.enumValues.$key") } ?: emptyMap()
        val tagSchemas = obj.optionalObj("tagSchemas")?.values?.entries?.associate { (rawTag, schemaValue) ->
            val tag = parseIntTokenString(rawTag, "$path.tagSchemas.$rawTag")
            val schemaName = schemaValue.string("$path.tagSchemas.$rawTag")
            tag to schemaName
        } ?: emptyMap()
        return ProtocolFieldDefinition(
            name = obj.requiredString("name"),
            type = type,
            length = obj.optionalInt("length"),
            offset = obj.optionalInt("offset") ?: 0,
            charset = obj.optionalString("charset") ?: "UTF-8",
            enumValues = enums,
            enumRef = obj.optionalString("enumRef"),
            mask = obj.optionalInt("mask"),
            shift = obj.optionalInt("shift"),
            parts = parts,
            defaultValue = obj.values["default"]?.let { ScriptCodec.parseExpression(it, "$path.default") },
            tlvLayout = obj.optionalString("tlvLayout"),
            tagSchemas = tagSchemas,
        )
    }

    private fun parseTransaction(
        name: String,
        obj: JsonValue.Object,
        unknownOut: MutableList<String>,
    ): TransactionDefinition {
        collectUnknownKeys(obj, "protocol.transactions.$name", TRANSACTION_KEYS, unknownOut)
        return TransactionDefinition(
            name = name,
            requestCommand = obj.requiredInt("requestCommand"),
            requestMessage = obj.optionalString("requestMessage"),
            expectedCommand = obj.optionalInt("expectedCommand"),
            responseMessage = obj.optionalString("responseMessage"),
            timeout = obj.optionalLong("timeoutMs")?.milliseconds,
            retries = obj.optionalInt("retries") ?: 0,
            expectedPayloadTypes = buildSet {
                obj.optionalInt("expectedPayloadType")?.let(::add)
                obj.optionalArray("expectedPayloadTypes")?.values?.forEachIndexed { index, value ->
                    add(value.number("protocol.transactions.$name.expectedPayloadTypes[$index]").raw.toIntOrNull()
                        ?: throw DefinitionJsonException("protocol.transactions.$name.expectedPayloadTypes[$index]", "must be an integer"))
                }
            },
            expectsResponse = obj.optionalBoolean("expectsResponse") ?: true,
            requestPayload = obj.optionalString("requestPayload")?.let { parseBytes(it, "protocol.transactions.$name.requestPayload") },
            matcher = obj.values["matcher"]?.let {
                parsePacketMatcher(it.obj("protocol.transactions.$name.matcher"), "protocol.transactions.$name.matcher")
            },
            channel = obj.optionalString("channel") ?: DEFAULT_TRANSPORT_CHANNEL,
            statusRule = obj.optionalObj("statusRule")?.let {
                parseStatusRule(it, "protocol.transactions.$name.statusRule")
            },
            defaultArguments = obj.optionalObj("defaultArguments")?.values?.mapValues { (field, value) ->
                ScriptCodec.parseExpression(value, "protocol.transactions.$name.defaultArguments.$field")
            } ?: emptyMap(),
        )
    }

    private fun parsePacketMatcher(obj: JsonValue.Object, path: String): PacketMatcherSpec {
        val known = setOf("command", "commands", "sequence", "payloadPrefix", "payloadType", "payloadTypes", "layoutId", "headers")
        obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
            throw DefinitionJsonException("$path.$unknown", "unknown matcher field")
        }
        var matchRequestSequence = false
        var literalSequence: Int? = null
        when (val sequence = obj.values["sequence"]) {
            null -> Unit
            is JsonValue.BooleanValue -> matchRequestSequence = sequence.value
            is JsonValue.NumberValue -> literalSequence = sequence.raw.toIntOrNull()
                ?: throw DefinitionJsonException("$path.sequence", "must be an integer or boolean")
            is JsonValue.StringValue -> when (sequence.value.trim().lowercase()) {
                "request" -> matchRequestSequence = true
                else -> throw DefinitionJsonException(
                    "$path.sequence",
                    "must be 'request', a boolean or an integer",
                )
            }
            else -> throw DefinitionJsonException("$path.sequence", "must be 'request', a boolean or an integer")
        }
        val payloadTypes = buildSet {
            obj.optionalInt("payloadType")?.let(::add)
            obj.optionalArray("payloadTypes")?.values?.forEachIndexed { index, value ->
                add(
                    value.number("$path.payloadTypes[$index]").raw.toIntOrNull()
                        ?: throw DefinitionJsonException("$path.payloadTypes[$index]", "must be an integer"),
                )
            }
        }
        val command = obj.optionalInt("command")
        if (command != null && command !in 0..com.Fusion.Btremix.protocol.api.MAX_COMMAND) {
            throw DefinitionJsonException("$path.command", "must fit UInt24")
        }
        val commands = obj.optionalArray("commands")?.values?.mapIndexed { index, value ->
            value.number("$path.commands[$index]").raw.toIntOrNull()
                ?: throw DefinitionJsonException("$path.commands[$index]", "must be an integer")
        }?.toSet() ?: emptySet()
        if (commands.any { it !in 0..com.Fusion.Btremix.protocol.api.MAX_COMMAND }) {
            throw DefinitionJsonException("$path.commands", "every command must fit UInt24")
        }
        if (literalSequence != null && literalSequence !in 0..0xffff) {
            throw DefinitionJsonException("$path.sequence", "must fit UInt16")
        }
        if (payloadTypes.any { it !in 0..0xff }) {
            throw DefinitionJsonException("$path.payloadTypes", "every payload type must fit UInt8")
        }
        val headers = obj.optionalObj("headers")?.values?.mapValues { (key, _) ->
            obj.optionalObj("headers")?.optionalIntegerToken(key)
                ?: throw DefinitionJsonException("$path.headers.$key", "must be an integer")
        } ?: emptyMap()
        return PacketMatcherSpec(
            command = command,
            commands = commands,
            matchRequestSequence = matchRequestSequence,
            sequence = literalSequence,
            payloadPrefix = obj.optionalString("payloadPrefix")?.let { parseBytes(it, "$path.payloadPrefix") }
                ?: ByteArray(0),
            payloadTypes = payloadTypes,
            layoutId = obj.optionalString("layoutId"),
            headers = headers,
        )
    }

    private fun parseEndianness(value: String, path: String) = when (value.lowercase()) {
        "little", "little_endian", "le" -> com.Fusion.Btremix.protocol.api.Endianness.LITTLE
        "big", "big_endian", "be" -> com.Fusion.Btremix.protocol.api.Endianness.BIG
        else -> throw DefinitionJsonException(path, "must be 'little' or 'big'")
    }

    private fun parseUuid(value: String, path: String): UUID = runCatching { UUID.fromString(value) }
        .getOrElse { throw DefinitionJsonException(path, "must be a UUID") }

    private fun parseIntTokenString(raw: String, path: String): Int {
        val trimmed = raw.trim()
        val parsed = if (trimmed.startsWith("0x", ignoreCase = true)) {
            trimmed.substring(2).toIntOrNull(16)
        } else {
            trimmed.toIntOrNull()
        }
        return parsed ?: throw DefinitionJsonException(path, "must be an integer or 0x-prefixed hexadecimal string")
    }

    private fun parseIntTokenValue(value: JsonValue, path: String): Int = when (value) {
        is JsonValue.NumberValue -> value.raw.toIntOrNull()
            ?: throw DefinitionJsonException(path, "must be an integer")
        is JsonValue.StringValue -> parseIntTokenString(value.value, path)
        else -> throw DefinitionJsonException(path, "must be an integer or 0x-prefixed hexadecimal string")
    }

    private fun parseBytes(value: String, path: String): ByteArray {
        val normalized = value.replace(" ", "").replace(":", "")
        if (normalized.length % 2 != 0 || normalized.any { it.digitToIntOrNull(16) == null }) throw DefinitionJsonException(path, "must be an even-length hexadecimal string")
        return ByteArray(normalized.length / 2) { index -> normalized.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    private val ROOT_KEYS = setOf("manifest", "protocol", "states", "actions", "triggers", "ui", "melody", "enums", "driverRef")
    private val DRIVER_REF_KEYS = setOf("id", "config", "overrideActions")
    private val MANIFEST_KEYS = setOf(
        "id", "displayName", "version", "schemaVersion", "runtimeApi", "requires", "extensions",
        "runtime", "author", "description", "homepage", "deviceType", "minRuntime", "capabilities", "matchers",
    )
    private val PROTOCOL_KEYS = setOf(
        "endianness", "packet", "transport", "framing", "messages", "transactions",
        "initialize", "initialization", "tlvLayouts", "inboundDecoders",
    )
    private val PACKET_KEYS = setOf("includesSequence")
    private val TRANSPORT_KEYS = setOf(
        "service", "characteristic", "withResponse", "type", "bonded", "fallbackServices",
        "fallbackChannels", "psm", "l2capMode", "secure", "mode", "bootstrapChannel", "primaryChannel",
        "closeBootstrapOnHandoff", "requiredChannels", "writeCharacteristic", "notifyCharacteristic",
        "mtu", "maxWriteChunkBytes", "channels",
    )
    private val MESSAGE_KEYS = setOf("fields", "endianness", "allowTrailingBytes")
    private val FIELD_KEYS = setOf(
        "name", "type", "length", "offset", "charset", "enumValues", "enumRef",
        "mask", "shift", "parts", "default", "tlvLayout", "tagSchemas",
    )
    private val TRANSACTION_KEYS = setOf(
        "requestCommand", "requestMessage", "expectedCommand", "responseMessage", "timeoutMs", "retries",
        "expectedPayloadType", "expectedPayloadTypes", "expectsResponse", "requestPayload", "matcher",
        "channel", "statusRule", "defaultArguments",
    )
    private val STATE_KEYS = setOf(
        "key", "id", "type", "default", "displayName", "label", "description", "unit",
        "enumValues", "enumRef", "min", "max", "step", "notify",
    )
    private val NOTIFY_KEYS = setOf(
        "service", "characteristic", "decode", "payloadType", "payloadTypes",
        "if", "matcher", "channel", "tlv", "message",
    )
    private val ACTION_KEYS = setOf(
        "id", "displayName", "label", "description", "parameters", "resultState",
        "script", "transaction", "arguments", "defaults", "result", "refresh",
    )
    private val PARAMETER_KEYS = setOf(
        "name", "type", "required", "displayName", "label", "enumValues", "enumRef", "min", "max", "step",
    )
    private val UI_KEYS = setOf("title", "children", "mode")
    private val MELODY_KEYS = setOf("support", "panel", "anc", "bindings")
    private val MELODY_BINDINGS_KEYS = setOf("battery", "anc", "wear", "nativeRoutedStates", "nativeRoutedActions")
    private val MELODY_BATTERY_BINDING_KEYS = setOf("left", "right", "case", "leftCharging", "rightCharging", "caseCharging")
    private val MELODY_ANC_BINDING_KEYS = setOf("modeState", "modeAction", "modeParam", "levelState", "levelAction", "levelParam")
    private val MELODY_WEAR_BINDING_KEYS = setOf("bothInEar", "leftInEar", "rightInEar")
    private val MELODY_SUPPORT_KEYS = setOf(
        "name", "mode", "brand", "productId", "productType", "uuid",
        "supportSpp", "suppressMelodyTransport", "templateWhitelist", "hostVersions",
    )
    private val MELODY_PANEL_KEYS = setOf("sectionTitle", "hideSections", "hideKeys", "greyKeys")
    private val MELODY_ANC_KEYS = setOf("uiVersion", "modes", "strength")
    private val MELODY_ANC_MODE_KEYS = setOf("modeType", "protocolIndex", "state", "label", "visibleWhen")
    private val MELODY_ANC_STRENGTH_KEYS = setOf("state", "action", "levels")
    private val MELODY_ANC_LEVEL_KEYS = setOf("modeType", "protocolIndex", "level")
}

private fun JsonValue.obj(path: String): JsonValue.Object = this as? JsonValue.Object ?: throw DefinitionJsonException(path, "must be an object")
private fun JsonValue.string(path: String): String = (this as? JsonValue.StringValue)?.value ?: throw DefinitionJsonException(path, "must be a string")
private fun JsonValue.number(path: String): JsonValue.NumberValue = this as? JsonValue.NumberValue ?: throw DefinitionJsonException(path, "must be a number")
private fun JsonValue.Object.required(name: String): JsonValue = values[name] ?: throw DefinitionJsonException("$name", "is required")
private fun JsonValue.Object.requiredString(name: String): String = required(name).string(name)
private fun JsonValue.Object.requiredArray(name: String): JsonValue.Array = required(name) as? JsonValue.Array ?: throw DefinitionJsonException(name, "must be an array")
private fun JsonValue.Object.optionalObj(name: String): JsonValue.Object? = values[name]?.obj(name)
private fun JsonValue.Object.optionalArray(name: String): JsonValue.Array? = values[name]?.let { it as? JsonValue.Array ?: throw DefinitionJsonException(name, "must be an array") }
private fun JsonValue.Object.optionalString(name: String): String? = values[name]?.string(name)
private fun JsonValue.Object.optionalBoolean(name: String): Boolean? = values[name]?.let { (it as? JsonValue.BooleanValue)?.value ?: throw DefinitionJsonException(name, "must be a boolean") }
private fun JsonValue.Object.optionalInt(name: String): Int? = values[name]?.number(name)?.raw?.toIntOrNull() ?: values[name]?.let { throw DefinitionJsonException(name, "must be an integer") }
private fun JsonValue.Object.optionalNullableInt(name: String): Int? = when (val value = values[name]) {
    null, JsonValue.NullValue -> null
    is JsonValue.NumberValue -> value.raw.toIntOrNull()
        ?: throw DefinitionJsonException(name, "must be an integer or null")
    else -> throw DefinitionJsonException(name, "must be an integer or null")
}
private fun JsonValue.Object.optionalIntegerToken(name: String): Int? = values[name]?.let { value ->
    when (value) {
        is JsonValue.NumberValue -> value.raw.toIntOrNull()
            ?: throw DefinitionJsonException(name, "must be an integer")
        is JsonValue.StringValue -> {
            val raw = value.value.trim()
            val parsed = if (raw.startsWith("0x", ignoreCase = true)) {
                raw.substring(2).toIntOrNull(16)
            } else {
                raw.toIntOrNull()
            }
            parsed ?: throw DefinitionJsonException(name, "must be an integer or 0x-prefixed hexadecimal string")
        }
        else -> throw DefinitionJsonException(name, "must be an integer or 0x-prefixed hexadecimal string")
    }
}
private fun JsonValue.Object.requiredInt(name: String): Int = optionalInt(name) ?: throw DefinitionJsonException(name, "is required")
private fun JsonValue.Object.optionalLong(name: String): Long? = values[name]?.number(name)?.raw?.toLongOrNull() ?: values[name]?.let { throw DefinitionJsonException(name, "must be an integer") }
private fun JsonValue.Object.optionalDouble(name: String): Double? = values[name]?.number(name)?.raw?.toDoubleOrNull() ?: values[name]?.let { throw DefinitionJsonException(name, "must be a number") }
