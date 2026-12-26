package com.Fusion.Btremix.definition.api

import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.classic.api.RfcommTarget
import com.Fusion.Btremix.core.l2cap.api.L2capTarget
import com.Fusion.Btremix.core.l2cap.api.L2capTransportMode
import com.Fusion.Btremix.protocol.api.Endianness
import com.Fusion.Btremix.protocol.api.ChecksumSpec
import com.Fusion.Btremix.protocol.api.FrameSplitterSpec
import com.Fusion.Btremix.protocol.api.Message
import com.Fusion.Btremix.protocol.api.MessageCodec
import com.Fusion.Btremix.protocol.api.MessageSchema
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.PacketMatcherSpec
import com.Fusion.Btremix.protocol.api.ReassemblySpec
import com.Fusion.Btremix.protocol.api.SegmentedFramingSpec
import com.Fusion.Btremix.protocol.api.SequenceSpec
import com.Fusion.Btremix.protocol.api.SimplePacketCodec
import com.Fusion.Btremix.protocol.api.StatusRuleSpec
import com.Fusion.Btremix.protocol.api.TlvLayoutSpec
import com.Fusion.Btremix.protocol.api.TransactionRequest
import com.Fusion.Btremix.protocol.api.ValueCodec
import com.Fusion.Btremix.protocol.extension.ExtensionValue
import com.Fusion.Btremix.protocol.extension.ProtocolExtension
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateSource
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.ui.AutoMelodyDeriver
import com.Fusion.Btremix.definition.ui.AutoUiDeriver
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.scripting.api.ExpressionLookupContext
import com.Fusion.Btremix.scripting.api.ScriptExpression
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration
import com.Fusion.Btremix.scripting.api.ScriptProgram

enum class StateDefinitionType { BOOLEAN, INTEGER, NUMBER, STRING, ENUM, BYTES }

/**
 * Definition Schema versions. Version 1 covers the original script-only schema; version 2 adds the
 * declarative bindings (`states.*.notify`, `actions.*.transaction`, `protocol.transport`); version 3
 * adds classic-Bluetooth byte-stream transports (`protocol.transport.type = rfcomm`,
 * `protocol.framing`, `protocol.initialize`, `states.*.notify.payloadType`,
 * `protocol.transactions.*.expectedPayloadType`).
 * Version 4 adds the optional `melody` section ([MelodySectionDefinition]) that advertises a
 * device to the ColorOS Melody panel; it is independent of the transport versions above.
 * Version 5 adds direction-specific segmented frame layouts and data-only packet matchers. Both
 * remain optional; v1-v4 definitions retain their frozen legacy semantics.
 *
 * A definition that omits `manifest.schemaVersion` is treated as version 1 so every package written
 * before the declarative bindings keep working unchanged.
 */
object DefinitionSchema {
    const val VERSION_SCRIPT_ONLY: Int = 1
    const val VERSION_DECLARATIVE: Int = 2
    const val VERSION_STREAM: Int = 3
    const val VERSION_MELODY: Int = 4
    const val VERSION_SEGMENTED: Int = 5
    const val VERSION_V6: Int = 6
    const val VERSION_V7: Int = 7
    const val CURRENT: Int = VERSION_SEGMENTED
    val SUPPORTED: IntRange = VERSION_SCRIPT_ONLY..VERSION_V7
}

/** Version of the host-side capability contract declared by `manifest.runtimeApi`. */
object DefinitionRuntimeApi {
    const val V1: Int = 1
    const val V2: Int = 2
    const val V3: Int = 3
    const val CURRENT: Int = V2
    val SUPPORTED: IntRange = V1..V3
}

/** Selects one named TLV layout and a non-empty set of acceptable integer tags. */
data class TlvExtractSpec(
    val layout: String,
    val tags: Set<Int>,
)

/** Declares one multi-state inbound packet decoder that atomically updates states (v6+). */
data class InboundDecoderDefinition(
    val id: String,
    val channel: String = DEFAULT_TRANSPORT_CHANNEL,
    val matcher: PacketMatcherSpec,
    val tlv: TlvExtractSpec? = null,
    val message: String? = null,
    val condition: ScriptExpression? = null,
    val writes: Map<String, ScriptExpression>,
    val skipWhen: Map<String, ScriptExpression> = emptyMap(),
)

/** One bidirectional enum entry shared across messages, states, actions, and UI. */
data class EnumEntryDefinition(
    val key: String,
    val code: Int,
    val label: String,
)

/** Top-level reusable enum table declared in `enums` (v6+). */
data class EnumDefinition(
    val id: String,
    val entries: List<EnumEntryDefinition>,
)

/**
 * Declares that a state is driven by an inbound notification.
 *
 * GATT definitions subscribe to a characteristic (`service` + `characteristic`). Byte-stream
 * definitions (schema version 3) subscribe by payload type instead: every inbound protocol payload
 * whose first byte equals [payloadType] is offered to the state, and [condition] can further restrict
 * which of those payloads apply.
 *
 * [decode] is a Script expression evaluated with the incoming bytes bound to the variable `raw`;
 * omitting it stores the raw bytes (only valid for `bytes` states). The runtime keeps a continuous
 * subscription for as long as the session is ready.
 */
data class NotifyDefinition(
    val service: String? = null,
    val characteristic: String? = null,
    val decode: ScriptExpression? = null,
    /**
     * Byte-stream only: matches `payload[0]` of an inbound frame. Several types may share one
     * decode, for example a response type and its unsolicited notification counterpart.
     */
    val payloadTypes: Set<Int> = emptySet(),
    /** Byte-stream only: when present, the notification is ignored unless this expression is `true`. */
    val condition: ScriptExpression? = null,
    /** P2 byte-stream matcher; when present it replaces the legacy payload-type discriminator. */
    val matcher: PacketMatcherSpec? = null,
    /** Transport channel name; defaults to `"default"`. */
    val channel: String = DEFAULT_TRANSPORT_CHANNEL,
    /** v6+: optional TLV extraction applied before evaluating [condition]/[decode]. */
    val tlv: TlvExtractSpec? = null,
    /** v6+: optional message schema decoded into `var "msg"` before evaluating [condition]/[decode]. */
    val message: String? = null,
)

data class StateDefinition(
    val key: String,
    val type: StateDefinitionType,
    val defaultValue: com.Fusion.Btremix.device.runtime.StateValue? = null,
    val displayName: String? = null,
    val description: String? = null,
    val unit: String? = null,
    val enumValues: Map<String, String> = emptyMap(),
    /** v6+: reference to a root-level `enums` entry used when [enumValues] is omitted. */
    val enumRef: String? = null,
    val min: Double? = null,
    val max: Double? = null,
    val step: Double? = null,
    val notify: NotifyDefinition? = null,
)

fun StateDefinition.effectiveEnumValues(enums: Map<String, EnumDefinition>): Map<String, String> =
    if (enumValues.isNotEmpty()) {
        enumValues
    } else {
        enumRef?.let { enums[it]?.entries?.associate { entry -> entry.key to entry.label } }.orEmpty()
    }

data class ActionParameterDefinition(
    val name: String,
    val type: StateDefinitionType,
    val required: Boolean = true,
    val displayName: String? = null,
    val enumValues: Map<String, String> = emptyMap(),
    /** v6+: reference to a root-level `enums` entry used when [enumValues] is omitted. */
    val enumRef: String? = null,
    val min: Double? = null,
    val max: Double? = null,
    val step: Double? = null,
)

fun ActionParameterDefinition.effectiveEnumValues(enums: Map<String, EnumDefinition>): Map<String, String> =
    if (enumValues.isNotEmpty()) {
        enumValues
    } else {
        enumRef?.let { enums[it]?.entries?.associate { entry -> entry.key to entry.label } }.orEmpty()
    }

data class ActionDefinition(
    val id: String,
    val displayName: String,
    val description: String? = null,
    val parameters: List<ActionParameterDefinition> = emptyList(),
    val resultState: String? = null,
    val script: ScriptProgram? = null,
    /** Declarative path: name of a `protocol.transactions` entry. Mutually exclusive with [script]. */
    val transaction: String? = null,
    /** Message field name -> expression evaluated against the action arguments. */
    val arguments: Map<String, ScriptExpression> = emptyMap(),
    /** v6+: default field expressions merged below [arguments]. */
    val defaults: Map<String, ScriptExpression> = emptyMap(),
    /** Expression stored into [resultState] after a successful transaction. */
    val result: ScriptExpression? = null,
    /**
     * Byte-stream only: transactions to run, in order and best effort, right after this action's
     * write completes. Some peers acknowledge a SET at the framing layer but never publish the
     * resulting state, so state only becomes visible through a follow-up read; the read-back
     * responses travel the normal `states.*.notify` path.
     */
    val refresh: List<String> = emptyList(),
)

enum class MelodySectionPresentation {
    INLINE,
    LINK,
    HIDDEN,
}

data class EqBandNode(val state: String, val action: String, val label: String? = null)

sealed interface UiNode {
    data class Equalizer(
        val bands: List<EqBandNode>,
        val showCurve: Boolean = true,
        val resetAction: String? = null,
        override val id: String? = null,
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode

    val id: String?
    val visibleWhen: ScriptExpression?
    val enabledWhen: ScriptExpression?

    data class Column(
        override val id: String? = null,
        val children: List<UiNode> = emptyList(),
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode

    data class Section(
        val title: String,
        override val id: String? = null,
        val children: List<UiNode> = emptyList(),
        val melodyPresentation: MelodySectionPresentation = MelodySectionPresentation.INLINE,
        val linkTarget: String? = null,
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode

    data class Text(
        val text: String? = null,
        val state: String? = null,
        override val id: String? = null,
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode

    data class Value(
        val state: String,
        override val id: String? = null,
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode

    data class Switch(
        val state: String,
        val action: String,
        override val id: String? = null,
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode

    data class Slider(
        val state: String,
        val action: String,
        override val id: String? = null,
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode

    data class Button(
        val label: String,
        val action: String,
        val args: Map<String, com.Fusion.Btremix.device.runtime.StateValue> = emptyMap(),
        override val id: String? = null,
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode

    data class Segmented(
        val state: String,
        val action: String,
        val options: List<String> = emptyList(),
        override val id: String? = null,
        val optionGates: Map<String, ScriptExpression> = emptyMap(),
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode

    data class Progress(
        val state: String,
        override val id: String? = null,
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
        /** Optional companion status for automatically derived battery meters. */
        val chargingState: String? = null,
    ) : UiNode

    data class Link(
        val title: String,
        val subtitleState: String? = null,
        val target: String,
        override val id: String? = null,
        override val visibleWhen: ScriptExpression? = null,
        override val enabledWhen: ScriptExpression? = null,
    ) : UiNode {
        companion object {
            val ALLOWED_TARGETS: Set<String> = setOf("overview", "eq", "gestures", "multipoint", "device")
        }
    }
}

enum class UiLayoutMode { EXPLICIT, AUTO, MERGE }

data class UiSchema(
    val title: String? = null,
    val children: List<UiNode> = emptyList(),
    /** Null preserves omission, distinct from an intentionally empty EXPLICIT layout. */
    val mode: UiLayoutMode? = null,
)

/** A stable contract shared by built-in and loaded definitions. */
interface DeviceDefinition {
    val id: String
    val displayName: String
}

data class DefinitionManifest(
    override val id: String,
    override val displayName: String,
    val version: String,
    val schemaVersion: Int = DefinitionSchema.VERSION_SCRIPT_ONLY,
    val matchers: List<DeviceMatchRule> = emptyList(),
    val capabilities: Set<String> = emptySet(),
    val runtime: String? = null,
    /**
     * Optional product metadata (DEVICE_CENTER_UI_PLAN §3.5A).
     *
     * These keys are additive and optional: the JSON codec already ignores unknown keys, so no
     * `schemaVersion` bump is needed and packages written before them keep loading unchanged. The
     * package index and asset conventions determine artwork independently of this manifest.
     */
    val author: String? = null,
    val description: String? = null,
    val homepage: String? = null,
    val deviceType: String? = null,
    val minRuntime: String? = null,
    /** Host runtime capability contract; defaults to the P1 API so old packages load unchanged. */
    val runtimeApi: Int = DefinitionRuntimeApi.V1,
    /** Stable capability names such as `checksum.crc` or `splitter.delimited`. */
    val requires: List<String> = emptyList(),
    /**
     * First-party executable extensions required by this definition.
     *
     * Packages carry declarations only. Implementations are compiled into the app, registered
     * explicitly by the composition root and matched against [ProtocolExtension.CURRENT_API_VERSION]
     * before the definition is accepted.
     */
    val extensions: List<ProtocolExtensionDeclaration> = emptyList(),
) : DeviceDefinition {
    val requiresDriver: Boolean get() = requires.any { it.trim() == DRIVER_CAPABILITY }
    val requiresCompanionPeer: Boolean get() = requires.any { it.trim() == COMPANION_PEER_CAPABILITY }

    companion object {
        const val DRIVER_CAPABILITY = "driver.sandbox.v1"
        const val COMPANION_PEER_CAPABILITY = "driver.companionPeer"
    }
}

/** One non-executable reference from a device package to a compiled first-party extension. */
data class ProtocolExtensionDeclaration(
    val id: String,
    val apiVersion: Int,
    val entry: String,
    val config: Map<String, ExtensionValue> = emptyMap(),
)

sealed interface DeviceMatchRule {
    val priority: Int

    /**
     * Neutral match (MELODY_BRIDGE_SPEC §11.3): name and address rules apply to every input kind,
     * while [ServiceUuid] / [ManufacturerData] only apply to [DeviceMatchInput.Advertisement].
     */
    fun matches(input: DeviceMatchInput): Boolean

    /** Scan-time convenience used by the BLE Explorer and existing tests. */
    fun matches(scan: BleScanResult): Boolean = matches(DeviceMatchInput.Advertisement(scan))

    data class NameExact(val value: String, override val priority: Int = 100) : DeviceMatchRule {
        override fun matches(input: DeviceMatchInput): Boolean = input.name == value
    }

    data class NamePrefix(val value: String, override val priority: Int = 50) : DeviceMatchRule {
        override fun matches(input: DeviceMatchInput): Boolean = input.name?.startsWith(value) == true
    }

    data class NameRegex(val pattern: String, override val priority: Int = 25) : DeviceMatchRule {
        private val regex = Regex(pattern)
        override fun matches(input: DeviceMatchInput): Boolean = input.name?.let(regex::matches) == true
    }

    data class ServiceUuid(val uuid: UUID, override val priority: Int = 200) : DeviceMatchRule {
        override fun matches(input: DeviceMatchInput): Boolean {
            val scan = (input as? DeviceMatchInput.Advertisement)?.scan ?: return false
            return uuid in scan.serviceUuids
        }
    }

    data class AddressRegex(val pattern: String, override val priority: Int = 150) : DeviceMatchRule {
        private val regex = Regex(pattern)
        override fun matches(input: DeviceMatchInput): Boolean = regex.matches(input.address)
    }

    data class ManufacturerData(
        val companyId: Int,
        val prefix: ByteArray = byteArrayOf(),
        override val priority: Int = 300,
    ) : DeviceMatchRule {
        init {
            require(companyId in 0..0xffff) { "Manufacturer company id must fit UInt16" }
        }

        override fun matches(input: DeviceMatchInput): Boolean {
            val scan = (input as? DeviceMatchInput.Advertisement)?.scan ?: return false
            val data = scan.manufacturerData[companyId] ?: return false
            return data.size >= prefix.size && data.copyOf(prefix.size).contentEquals(prefix)
        }

        override fun equals(other: Any?): Boolean = other is ManufacturerData &&
            companyId == other.companyId && prefix.contentEquals(other.prefix) && priority == other.priority

        override fun hashCode(): Int = 31 * (31 * companyId + prefix.contentHashCode()) + priority
    }

    /** Matches bonded classic service UUIDs exposed via SDP / cached `BluetoothDevice.uuids` (v6+). */
    data class BondedServiceUuid(
        val uuid: UUID,
        override val priority: Int = 180,
    ) : DeviceMatchRule {
        override fun matches(input: DeviceMatchInput): Boolean {
            val classic = (input as? DeviceMatchInput.Classic)?.device ?: return false
            return uuid in classic.serviceUuids
        }
    }

    /** Matches PnP / Device ID identity (`vendorId`, optional `productId` / `vendorIdSource`) (v6+). */
    data class DeviceId(
        val vendorId: Int,
        val productId: Int? = null,
        val vendorIdSource: Int? = null,
        override val priority: Int = 250,
    ) : DeviceMatchRule {
        init {
            require(vendorId in 0..0xffff) { "vendorId must fit UInt16" }
            require(productId == null || productId in 0..0xffff) { "productId must fit UInt16" }
            require(vendorIdSource == null || vendorIdSource in 0..0xff) { "vendorIdSource must fit UInt8" }
        }

        override fun matches(input: DeviceMatchInput): Boolean {
            val id = input.deviceId ?: return false
            if (id.vendorId != vendorId) return false
            if (productId != null && id.productId != productId) return false
            if (vendorIdSource != null && id.vendorIdSource != vendorIdSource) return false
            return true
        }
    }

    /** Matches the 3-byte MAC OUI prefix across Advertisement, Classic, and Melody inputs (v6+). */
    data class MacOui(
        val prefixes: List<String>,
        override val priority: Int = 80,
    ) : DeviceMatchRule {
        private val normalizedPrefixes = prefixes.map(::normalizeOui)

        override fun matches(input: DeviceMatchInput): Boolean {
            val normalizedMac = input.address.replace(":", "").replace("-", "").uppercase()
            if (normalizedMac.length < 6) return false
            return normalizedPrefixes.any { prefix -> prefix.length == 6 && normalizedMac.startsWith(prefix) }
        }

        companion object {
            fun normalizeOui(raw: String): String =
                raw.trim().replace(":", "").replace("-", "").uppercase()
        }
    }

    /** Logical AND composition of two or more matchers (v6+). */
    data class AllOf(
        val rules: List<DeviceMatchRule>,
        override val priority: Int = 220,
    ) : DeviceMatchRule {
        override fun matches(input: DeviceMatchInput): Boolean =
            rules.isNotEmpty() && rules.all { it.matches(input) }
    }
}

enum class ProtocolFieldType {
    UINT8, INT8, UINT16, INT16, UINT32, INT32, FLOAT32, BYTES, STRING, ENUM, BIT_FIELD, SLICE, CONCAT, TLV_MAP,
}

data class ProtocolFieldDefinition(
    val name: String,
    val type: ProtocolFieldType,
    val length: Int? = null,
    val offset: Int = 0,
    val charset: String = "UTF-8",
    val enumValues: Map<Int, String> = emptyMap(),
    val enumRef: String? = null,
    val mask: Int? = null,
    val shift: Int? = null,
    val parts: List<ProtocolFieldDefinition> = emptyList(),
    /** v6+: default outbound field expression used when an action omits an explicit argument. */
    val defaultValue: ScriptExpression? = null,
    /** v6+: TLV layout name for [ProtocolFieldType.TLV_MAP]. */
    val tlvLayout: String? = null,
    /** v6+: optional message schemas mapped by integer TLV tag for [ProtocolFieldType.TLV_MAP]. */
    val tagSchemas: Map<Int, String> = emptyMap(),
)

data class MessageDefinition(
    val name: String,
    val fields: List<ProtocolFieldDefinition>,
    val endianness: Endianness? = null,
    val allowTrailingBytes: Boolean? = null,
)

data class PacketDefinition(val includesSequence: Boolean = true)

/** Default logical channel name used when `channel` is omitted. */
const val DEFAULT_TRANSPORT_CHANNEL: String = "default"

/** How a definition's protocol packets travel. */
enum class TransportType { GATT, RFCOMM, L2CAP, DUAL }

/** Coordination policy when [TransportType.DUAL] is used (v6+). */
enum class DualLifecycleMode { CONCURRENT, HANDOFF }

/** Initialization step phase for [DualLifecycleMode.HANDOFF] (v6+). */
enum class InitializationPhase { BOOTSTRAP, PRIMARY }

/** Per-channel transport endpoint configuration (v6+). */
data class TransportChannelDefinition(
    val type: TransportType? = null,
    val service: String? = null,
    val characteristic: String? = null,
    val writeCharacteristic: String? = null,
    val notifyCharacteristic: String? = null,
    val withResponse: Boolean? = null,
    val mtu: Int? = null,
    val maxWriteChunkBytes: Int? = null,
    val bonded: Boolean? = null,
    val fallbackServices: List<String> = emptyList(),
    val fallbackChannels: List<Int> = emptyList(),
    val psm: Int? = null,
    val l2capMode: L2capTransportMode = L2capTransportMode.LE_COC,
    val secure: Boolean? = null,
    val framing: FramingDefinition? = null,
    val dynamicServiceState: String? = null,
    val dynamicChannelState: String? = null,
    val dynamicPsmState: String? = null,
)

/** Where a definition's protocol packets are written to and read from. */
data class TransportDefinition(
    val service: String = "",
    /** GATT only. `null` for [TransportType.RFCOMM], where [service] is the SPP service UUID. */
    val characteristic: String? = null,
    val withResponse: Boolean = true,
    val type: TransportType = TransportType.GATT,
    /** RFCOMM only: refuse to connect when the device is not bonded. */
    val bonded: Boolean = true,
    /** RFCOMM only: ordered alternative service UUIDs attempted after [service]. */
    val fallbackServices: List<String> = emptyList(),
    /** RFCOMM v6+: ordered fixed RFCOMM channels (`1..30`) tried after UUID candidates. */
    val fallbackChannels: List<Int> = emptyList(),
    /** L2CAP v6+: PSM (`1..0xFFFF`) to connect to. */
    val psm: Int? = null,
    /** L2CAP v6+: socket transport mode (`LE_COC` default). */
    val l2capMode: L2capTransportMode = L2capTransportMode.LE_COC,
    /** Security for L2CAP and fixed RFCOMM channels without service discovery. */
    val secure: Boolean = true,
    /** DUAL v6+: coordination mode (`CONCURRENT` or `HANDOFF`). */
    val dualMode: DualLifecycleMode? = null,
    /** DUAL HANDOFF v6+: channel name connected first for bootstrap/authentication. */
    val bootstrapChannel: String? = null,
    /** DUAL HANDOFF v6+: primary channel name handed off to after bootstrap. */
    val primaryChannel: String? = null,
    /** DUAL HANDOFF v6+: whether the bootstrap leg is closed once primary connects. */
    val closeBootstrapOnHandoff: Boolean = true,
    /** DUAL CONCURRENT v6+: subset of channels whose disconnect terminates the session. */
    val requiredChannels: Set<String> = emptySet(),
    /** GATT v6+: separate write characteristic when split from notify characteristic. */
    val writeCharacteristic: String? = null,
    /** GATT v6+: separate notify characteristic when split from write characteristic. */
    val notifyCharacteristic: String? = null,
    /** GATT v6+: optional ATT MTU target (`23..517`) requested before binding framed streams. */
    val mtu: Int? = null,
    /** GATT v6+: optional hard cap on per-write GATT payload bytes. */
    val maxWriteChunkBytes: Int? = null,
    /** v6+: additional logical channels keyed by non-blank name (excluding `"default"`). */
    val channels: Map<String, TransportChannelDefinition> = emptyMap(),
)

/** Ordered, de-duplicated RFCOMM service candidates declared by a Definition. */
fun TransportDefinition.rfcommServiceCandidates(): List<UUID> =
    (listOf(service).filter { it.isNotBlank() } + fallbackServices).map(UUID::fromString).distinct()

/** Ordered, de-duplicated RFCOMM targets (service UUIDs first, then fixed channel fallbacks). */
fun TransportDefinition.rfcommTargets(): List<RfcommTarget> = buildList {
    rfcommServiceCandidates().forEach { add(RfcommTarget.ServiceUuid(it)) }
    val fixedSecurity = if (service.isBlank() && fallbackServices.isEmpty()) secure else null
    fallbackChannels.distinct().forEach { add(RfcommTarget.Channel(it, fixedSecurity)) }
}

/** Ordered, de-duplicated RFCOMM targets for a channel, honoring optional runtime overrides. */
fun TransportChannelDefinition.rfcommTargets(
    parentService: String? = null,
    dynamicServiceUuid: UUID? = null,
    dynamicChannel: Int? = null,
): List<RfcommTarget> = buildList {
    if (dynamicServiceUuid != null) add(RfcommTarget.ServiceUuid(dynamicServiceUuid))
    if (dynamicChannel != null) add(RfcommTarget.Channel(dynamicChannel))
    val baseService = service?.takeIf { it.isNotBlank() } ?: parentService?.takeIf { it.isNotBlank() }
    val uuids = (listOfNotNull(baseService) + fallbackServices).map(UUID::fromString)
    uuids.forEach { add(RfcommTarget.ServiceUuid(it)) }
    fallbackChannels.forEach { add(RfcommTarget.Channel(it)) }
}.distinct()

/** Builds the [L2capTarget] for a top-level [TransportType.L2CAP] transport. */
fun TransportDefinition.l2capTarget(): L2capTarget {
    val resolvedPsm = requireNotNull(psm) { "L2CAP transport requires 'psm'" }
    return L2capTarget(
        psm = resolvedPsm,
        mode = l2capMode,
        secure = secure,
        serviceUuid = service.takeIf { l2capMode == L2capTransportMode.CLASSIC_L2CAP && it.isNotBlank() }
            ?.let(UUID::fromString),
    )
}

/** Builds the [L2capTarget] for a channel, honoring an optional runtime PSM override. */
fun TransportChannelDefinition.l2capTarget(dynamicPsm: Int? = null): L2capTarget {
    val resolvedPsm = dynamicPsm ?: requireNotNull(psm) { "L2CAP channel requires 'psm'" }
    return L2capTarget(psm = resolvedPsm, mode = l2capMode, secure = secure ?: true)
}

/**
 * Declares the framing of a byte-stream transport.
 *
 * [codec] names a generic implementation registered in
 * [com.Fusion.Btremix.protocol.api.StreamCodecRegistry]; every protocol-specific detail (delimiter
 * bytes, escaping, checksum, field layout, link acknowledgement) is data here. Definitions can never
 * carry executable framing logic, and no vendor name appears in the runtime.
 */
data class FramingDefinition(
    val codec: String,
    val header: Int? = null,
    val trailer: Int? = null,
    val escape: Int? = null,
    val escapeMask: Int = 0xEF,
    /** Legacy `sum8`, `xor8` or `none`; superseded by [checksumSpec] when the JSON is an object. */
    val checksum: String? = null,
    val messageTypeOffset: Int = 0,
    val sequenceOffset: Int? = 1,
    val lengthOffset: Int = 2,
    val lengthBytes: Int = 4,
    val lengthByteOrder: Endianness = Endianness.BIG,
    val acknowledgeMessageTypes: List<Int> = emptyList(),
    val acknowledgeReplyMessageType: Int? = null,
    /** `copy`, `complement`, `zero` or `one`. */
    val acknowledgeSequence: String = "complement",
    /** Parameterized checksum parsed from a JSON object. */
    val checksumSpec: ChecksumSpec? = null,
    /** Selects the stream splitter and its resource limits. */
    val splitter: FrameSplitterSpec = FrameSplitterSpec(),
    /** P2 direction-specific byte layouts used by the `segmented` codec. */
    val segmented: SegmentedFramingSpec? = null,
    /** Optional request sequence policy; absent keeps the frozen toggling stream behavior. */
    val sequence: SequenceSpec? = null,
    /** v6+: allow 1..2 byte SEQUENCE segments in segmented layouts. */
    val allowSequence16: Boolean = false,
    /** v6+: allow single-packet channels to omit MAGIC when false. */
    val requireMagic: Boolean = true,
    /** v6+: default status check rule applied to transactions unless overridden. */
    val defaultStatusRule: StatusRuleSpec? = null,
    /** v6+: optional cross-frame payload reassembly specification. */
    val reassembly: ReassemblySpec? = null,
) {
    /** Validated by the Definition validator; a malformed config fails here instead of on connect. */
    fun toSpec(): com.Fusion.Btremix.protocol.api.FramingSpec {
        val normalizedChecksum = checksumSpec ?: checksum?.let(ChecksumSpec::legacy)
        val acknowledgement = acknowledgeReplyMessageType?.let { replyType ->
            com.Fusion.Btremix.protocol.api.AcknowledgementSpec(
                messageTypes = acknowledgeMessageTypes.toSet(),
                replyMessageType = replyType,
                sequence = when (acknowledgeSequence.lowercase()) {
                    "copy" -> com.Fusion.Btremix.protocol.api.AcknowledgementSequence.COPY
                    "complement" -> com.Fusion.Btremix.protocol.api.AcknowledgementSequence.COMPLEMENT
                    "zero" -> com.Fusion.Btremix.protocol.api.AcknowledgementSequence.ZERO
                    "one" -> com.Fusion.Btremix.protocol.api.AcknowledgementSequence.ONE
                    else -> error("Unknown acknowledgement sequence '$acknowledgeSequence'")
                },
            )
        }
        return com.Fusion.Btremix.protocol.api.FramingSpec(
            header = header,
            trailer = trailer,
            escape = escape,
            escapeMask = escapeMask,
            checksum = normalizedChecksum,
            layout = com.Fusion.Btremix.protocol.api.FramingLayout(
                messageTypeOffset = messageTypeOffset,
                sequenceOffset = sequenceOffset,
                lengthOffset = lengthOffset,
                lengthBytes = lengthBytes,
                lengthByteOrder = lengthByteOrder,
            ),
            splitter = splitter.normalized(),
            acknowledgement = acknowledgement,
            segmented = segmented,
            allowSequence16 = allowSequence16,
            requireMagic = requireMagic,
            reassembly = reassembly,
        )
    }
}

data class TransactionDefinition(
    val name: String,
    val requestCommand: Int,
    val requestMessage: String? = null,
    val expectedCommand: Int? = null,
    val responseMessage: String? = null,
    val timeout: Duration? = null,
    val retries: Int = 0,
    /**
     * Byte-stream only: the response is matched by `payload[0]`, because such protocols number their
     * responses independently of the request sequence. Several types may be accepted, for example a
     * response type and its unsolicited notification counterpart.
     */
    val expectedPayloadTypes: Set<Int> = emptySet(),
    /** Literal request payload (hex) used when [requestMessage] is absent. */
    val requestPayload: ByteArray? = null,
    /**
     * `false` for commands a peer only acknowledges at the framing layer (typical for SET
     * commands): the action writes the frame once and reports success without waiting for a
     * response payload.
     */
    val expectsResponse: Boolean = true,
    /** P2 matcher declaration. Absent keeps the legacy command + request-sequence default. */
    val matcher: PacketMatcherSpec? = null,
    /** Transport channel name; defaults to `"default"`. */
    val channel: String = DEFAULT_TRANSPORT_CHANNEL,
    /** v6+: optional status header rule triggering fail-fast [TransactionError.ProtocolStatusError]. */
    val statusRule: StatusRuleSpec? = null,
    /** v6+: default outbound arguments merged above field defaults and below action arguments. */
    val defaultArguments: Map<String, ScriptExpression> = emptyMap(),
)

/**
 * One P3 initialization step. Exactly one execution source is selected. A required failure closes
 * the session before `Ready`; an optional failure is recorded and the next step still runs.
 */
data class InitializationStepDefinition(
    val transaction: String? = null,
    val action: String? = null,
    val program: ScriptProgram? = null,
    val required: Boolean = true,
    val phase: InitializationPhase = InitializationPhase.PRIMARY,
) {
    init {
        require(listOf(transaction != null, action != null, program != null).count { it } == 1) {
            "Initialization step requires exactly one of transaction, action or program"
        }
    }
}

/** Data-only inbound-frame trigger; it cannot alter lifecycle or access the transport. */
data class TriggerDefinition(
    val id: String,
    val matcher: PacketMatcherSpec,
    val program: ScriptProgram? = null,
    val action: String? = null,
    /** Transport channel name; defaults to `"default"`. */
    val channel: String = DEFAULT_TRANSPORT_CHANNEL,
) {
    init {
        require(id.isNotBlank()) { "Trigger id must not be blank" }
        require((program == null) != (action == null)) {
            "Trigger requires exactly one of program or action"
        }
    }
}

data class ProtocolDefinition(
    val endianness: Endianness = Endianness.LITTLE,
    val packet: PacketDefinition = PacketDefinition(),
    val transport: TransportDefinition? = null,
    val framing: FramingDefinition? = null,
    val messages: Map<String, MessageDefinition> = emptyMap(),
    val transactions: Map<String, TransactionDefinition> = emptyMap(),
    /** Transaction names run, in order, after the session becomes ready. Failures are non-fatal. */
    val initialize: List<String> = emptyList(),
    /** P3 ordered initialization policy executed before the session becomes ready. */
    val initialization: List<InitializationStepDefinition> = emptyList(),
    /** v6+: named TLV/LTV frame layouts referenced by fields, decoders, and expressions. */
    val tlvLayouts: Map<String, TlvLayoutSpec> = emptyMap(),
    /** v6+: multi-state inbound decoders committing atomic state batches. */
    val inboundDecoders: Map<String, InboundDecoderDefinition> = emptyMap(),
)

/**
 * Reference to an external standalone `.drpkg` protocol driver (v7+).
 *
 * Allows device packs to reuse a shared protocol driver while injecting device-specific
 * configuration (`config`) or reclaiming specific actions for declarative handling (`overrideActions`).
 */
data class DriverReferenceDefinition(
    val id: String,
    val config: JsonValue.Object? = null,
    val overrideActions: Set<String> = emptySet(),
) {
    companion object {
        const val MAX_CONFIG_BYTES: Int = 32 * 1024
    }
}

data class LoadedDeviceDefinition(
    val manifest: DefinitionManifest,
    val protocol: ProtocolDefinition = ProtocolDefinition(),
    val states: Map<String, StateDefinition> = emptyMap(),
    val actions: Map<String, ActionDefinition> = emptyMap(),
    /** Explicit matcher-to-program/action bindings, independent of state notifications. */
    val triggers: Map<String, TriggerDefinition> = emptyMap(),
    val ui: UiSchema = UiSchema(),
    /** Optional ColorOS Melody advertisement; `null` keeps the definition out of Melody entirely. */
    val melody: MelodySectionDefinition? = null,
    /** v6+: shared bidirectional enums referenced by `enumRef` and expressions. */
    val enums: Map<String, EnumDefinition> = emptyMap(),
    /** v7+: optional reference to an external standalone `.drpkg` protocol driver. */
    val driverRef: DriverReferenceDefinition? = null,
) : DeviceDefinition by manifest {
    // Keep the source tree intact for diagnostics. A copy gets its own derived views.
    val effectiveUi: UiSchema by lazy { AutoUiDeriver.resolve(this) }
    val effectiveMelody: MelodySectionDefinition? by lazy { AutoMelodyDeriver.resolve(this) }

    fun protocolFactory(): DefinitionProtocolFactory = DefinitionProtocolFactory(this)
}

/** Exposes [LoadedDeviceDefinition]'s TLV layouts and enums to `scripting.api` without reverse imports. */
fun LoadedDeviceDefinition.expressionLookupContext(): ExpressionLookupContext {
    val layouts = protocol.tlvLayouts
    val enumTables = enums
    val codeToKey = enumTables.mapValues { (_, enumDef) ->
        enumDef.entries.associate { it.code to it.key }
    }
    val keyToCode = enumTables.mapValues { (_, enumDef) ->
        enumDef.entries.associate { it.key to it.code }
    }
    return object : ExpressionLookupContext {
        override fun tlvLayout(name: String): TlvLayoutSpec? = layouts[name]
        override fun decodeEnum(enumName: String, code: Int): String? = codeToKey[enumName]?.get(code)
        override fun encodeEnum(enumName: String, key: String): Int? = keyToCode[enumName]?.get(key)
    }
}

/** Converts a decoded protocol [Message] into a script-accessible [StateValue.MapValue]. */
fun Message.toStateValueMap(): StateValue.MapValue = StateValue.MapValue(
    asMap().mapValues { (_, value) -> toScriptStateValue(value) },
)

private fun toScriptStateValue(value: Any): StateValue = when (value) {
    is StateValue -> value
    is Boolean -> StateValue.BooleanValue(value)
    is Int -> StateValue.IntValue(value)
    is Long -> StateValue.LongValue(value)
    is Float -> StateValue.FloatValue(value)
    is Double -> StateValue.DoubleValue(value)
    is String -> StateValue.StringValue(value)
    is ByteArray -> StateValue.BytesValue(value.clone())
    is com.Fusion.Btremix.protocol.api.EnumValue ->
        value.name?.let(StateValue::StringValue) ?: StateValue.IntValue(value.raw)
    is Message -> value.toStateValueMap()
    is Map<*, *> -> StateValue.MapValue(
        value.entries.associate { (k, v) ->
            k.toString() to toScriptStateValue(requireNotNull(v) { "Message map values cannot be null" })
        },
    )
    else -> error("Unsupported decoded message value type: ${value::class.qualifiedName}")
}

/**
 * Every declared state's default value as a runtime entry, sourced as [StateSource.INITIAL].
 *
 * This is the same seeding the Definition session factory performs on connect; it lets UI surfaces
 * (such as the developer-tools preview) render a definition without a connected device.
 */
fun LoadedDeviceDefinition.initialState(timestamp: Instant = Instant.now()): Map<String, StateEntry> =
    states.mapNotNull { (key, model) ->
        model.defaultValue?.let { default -> key to StateEntry(default, timestamp, StateSource.INITIAL) }
    }.toMap()

/** Turns a validated protocol section into the generic Phase 3 codec objects. */
class DefinitionProtocolFactory(private val definition: LoadedDeviceDefinition) {
    /**
     * GATT definitions use the simple `[command][sequence][payload]` framing; byte-stream
     * definitions use the codec named by `protocol.framing.codec`.
     */
    val packetCodec: com.Fusion.Btremix.protocol.api.PacketCodec =
        definition.protocol.framing
            ?.let { framing ->
                com.Fusion.Btremix.protocol.api.StreamCodecRegistry.create(framing.codec, framing.toSpec())
                    ?: error("Unknown framing codec '${framing.codec}'")
            }
            ?: SimplePacketCodec(definition.protocol.packet.includesSequence)

    fun schema(name: String, inbound: Boolean = false): MessageSchema {
        val message = definition.protocol.messages[name] ?: error("Unknown message '$name'")
        val endianness = message.endianness ?: definition.protocol.endianness
        val allowTrailing = message.allowTrailingBytes
            ?: (inbound && definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6)
        return MessageSchema(
            fields = message.fields.map { it.toField(endianness) },
            endianness = endianness,
            allowTrailingBytes = allowTrailing,
        )
    }

    fun codec(name: String, inbound: Boolean = false): MessageCodec = MessageCodec(schema(name, inbound))

    fun encodePacket(transactionName: String, message: Message? = null): Packet {
        val transaction = definition.protocol.transactions[transactionName]
            ?: error("Unknown transaction '$transactionName'")
        val payload = when {
            transaction.requestMessage != null ->
                codec(transaction.requestMessage).encode(requireNotNull(message) { "Message is required" })
            transaction.requestPayload != null -> transaction.requestPayload.clone()
            else -> byteArrayOf()
        }
        return Packet(transaction.requestCommand, payload = payload)
    }

    fun transaction(transactionName: String, message: Message? = null): TransactionRequest {
        return transactionForPacket(
            transactionName,
            encodePacket(transactionName, message),
        )
    }

    /** Builds a transaction around a request packet already encoded by a Definition binding. */
    fun transactionForPacket(transactionName: String, request: Packet): TransactionRequest {
        val transaction = definition.protocol.transactions[transactionName]
            ?: error("Unknown transaction '$transactionName'")
        val expectedPayloadTypes = transaction.expectedPayloadTypes
        val matcher = transaction.matcher?.let { declared ->
            if (declared.command == null && declared.commands.isEmpty() && transaction.expectedCommand != null) {
                declared.copy(command = transaction.expectedCommand)
            } else {
                declared
            }
        }
        val channelDefaultStatusRule = definition.protocol.transport?.channels?.get(transaction.channel)?.framing?.defaultStatusRule
        return TransactionRequest(
            request = request,
            expectedCommand = transaction.expectedCommand,
            timeout = transaction.timeout,
            retries = transaction.retries,
            matcherSpec = matcher ?: legacyMatcher(transaction, expectedPayloadTypes),
            statusRule = transaction.statusRule ?: channelDefaultStatusRule ?: definition.protocol.framing?.defaultStatusRule,
        )
    }

    private fun legacyMatcher(
        transaction: TransactionDefinition,
        expectedPayloadTypes: Set<Int>,
    ): PacketMatcherSpec? {
        // Payload-type matching intentionally ignores sequence, matching the frozen v3 stream
        // contract. A command-only transaction keeps the normal command + sequence default.
        if (expectedPayloadTypes.isEmpty()) return null
        return PacketMatcherSpec(
            command = transaction.expectedCommand,
            payloadTypes = expectedPayloadTypes,
        )
    }

    private fun ProtocolFieldDefinition.toField(endianness: Endianness) =
        com.Fusion.Btremix.protocol.api.Field(name, toCodec(endianness))

    @Suppress("UNCHECKED_CAST")
    private fun ProtocolFieldDefinition.toCodec(endianness: Endianness): ValueCodec<Any> = when (type) {
        ProtocolFieldType.UINT8 -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.uint8
        ProtocolFieldType.INT8 -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.int8
        ProtocolFieldType.UINT16 -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.uint16
        ProtocolFieldType.INT16 -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.int16
        ProtocolFieldType.UINT32 -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.uint32
        ProtocolFieldType.INT32 -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.int32
        ProtocolFieldType.FLOAT32 -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.float32
        ProtocolFieldType.BYTES -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.bytes(length)
        ProtocolFieldType.STRING -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.string(
            requireNotNull(length) { "String field '$name' needs length" },
            charset = resolveCharset(charset),
        )
        ProtocolFieldType.ENUM -> {
            val resolved = enumValues.ifEmpty {
                enumRef?.let { ref ->
                    definition.enums[ref]?.entries?.associate { entry -> entry.code to entry.key }
                }.orEmpty()
            }
            com.Fusion.Btremix.protocol.api.ProtocolPrimitives.enum(resolved)
        }
        ProtocolFieldType.BIT_FIELD -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.bitField(
            requireNotNull(mask) { "Bit field '$name' needs mask" }, shift ?: Integer.numberOfTrailingZeros(mask),
        )
        ProtocolFieldType.SLICE -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.slice(offset, requireNotNull(length))
        ProtocolFieldType.CONCAT -> com.Fusion.Btremix.protocol.api.ProtocolPrimitives.concat(
            *parts.map { it.toCodec(endianness) as ValueCodec<ByteArray> }.toTypedArray(),
        )
        ProtocolFieldType.TLV_MAP -> {
            val layoutName = requireNotNull(tlvLayout) { "TLV map field '$name' needs tlvLayout" }
            val layoutSpec = definition.protocol.tlvLayouts[layoutName]
                ?: error("Unknown TLV layout '$layoutName'")
            val decodedSchemas = tagSchemas.mapValues { (_, msgName) -> schema(msgName, inbound = true) }
            com.Fusion.Btremix.protocol.api.ProtocolPrimitives.tlvMap(layoutSpec, decodedSchemas)
        }
    } as ValueCodec<Any>
}

private fun resolveCharset(name: String): java.nio.charset.Charset = runCatching {
    java.nio.charset.Charset.forName(name)
}.getOrElse { error("Unsupported charset '$name'") }

