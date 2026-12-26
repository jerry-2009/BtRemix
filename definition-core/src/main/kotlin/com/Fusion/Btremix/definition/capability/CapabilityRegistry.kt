package com.Fusion.Btremix.definition.capability

import com.Fusion.Btremix.definition.api.DefinitionRuntimeApi
import com.Fusion.Btremix.definition.api.DefinitionManifest

/** Declarative contract for one capability name a device Definition may require. */
data class CapabilityDescriptor(
    val id: String,
    val minRuntimeApi: Int,
    val parameterRule: String,
)

data class CapabilityValidationError(
    val index: Int,
    val message: String,
)

/**
 * Registry of runtime capabilities exposed to device Definitions.
 *
 * This is a load-time contract, not a dependency resolver. A package names capabilities in
 * `manifest.requires`; the validator checks each name and the minimum runtime API. Entries are
 * registered only after the corresponding generic primitive exists in the runtime.
 */
object CapabilityRegistry {
    private val capabilities = linkedMapOf(
        DefinitionManifest.DRIVER_CAPABILITY to CapabilityDescriptor(
            DefinitionManifest.DRIVER_CAPABILITY, DefinitionRuntimeApi.V3, "verified sandboxed package driver",
        ),
        DefinitionManifest.COMPANION_PEER_CAPABILITY to CapabilityDescriptor(
            id = DefinitionManifest.COMPANION_PEER_CAPABILITY,
            minRuntimeApi = DefinitionRuntimeApi.V3,
            parameterRule = "sandboxed driver may register btremix.transport.setCompanionResolver to resolve a companion BLE GATT endpoint before connecting",
        ),
        "checksum.none" to CapabilityDescriptor(
            id = "checksum.none",
            minRuntimeApi = 1,
            parameterRule = "checksum.width must be 0",
        ),
        "checksum.sum8" to CapabilityDescriptor(
            id = "checksum.sum8",
            minRuntimeApi = 1,
            parameterRule = "checksum.width must be 8",
        ),
        "checksum.xor8" to CapabilityDescriptor(
            id = "checksum.xor8",
            minRuntimeApi = 1,
            parameterRule = "checksum.width must be 8",
        ),
        "checksum.crc" to CapabilityDescriptor(
            id = "checksum.crc",
            minRuntimeApi = 1,
            parameterRule = "width is 8 or 16; CRC parameters fit width; outputByteOrder is big or little",
        ),
        "splitter.delimited" to CapabilityDescriptor(
            id = "splitter.delimited",
            minRuntimeApi = 1,
            parameterRule = "header and trailer fit UInt8; maxFrameBytes is positive",
        ),
        "splitter.lengthPrefixed" to CapabilityDescriptor(
            id = "splitter.lengthPrefixed",
            minRuntimeApi = 1,
            parameterRule = "response layout declares magic and a 1..4-byte length; maxFrameBytes is positive",
        ),
        "framing.segmented" to CapabilityDescriptor(
            id = "framing.segmented",
            minRuntimeApi = 1,
            parameterRule = "request/response segment tables are ordered, contiguous and checksum-covered",
        ),
        "framing.command24" to CapabilityDescriptor(
            id = "framing.command24",
            minRuntimeApi = 1,
            parameterRule = "command segment width is 1..3 bytes",
        ),
        "sequence.toggle" to CapabilityDescriptor(
            id = "sequence.toggle",
            minRuntimeApi = 1,
            parameterRule = "request sequence toggles between 0 and 1",
        ),
        "sequence.increment" to CapabilityDescriptor(
            id = "sequence.increment",
            minRuntimeApi = 1,
            parameterRule = "request sequence increments and wraps at UInt8",
        ),
        "session.send" to CapabilityDescriptor(
            id = "session.send",
            minRuntimeApi = 1,
            parameterRule = "bytes are bounded by the script byte limit",
        ),
        "session.request" to CapabilityDescriptor(
            id = "session.request",
            minRuntimeApi = 1,
            parameterRule = "endpoint names a declared protocol transaction",
        ),
        "session.waitFor" to CapabilityDescriptor(
            id = "session.waitFor",
            minRuntimeApi = 1,
            parameterRule = "matcher is data-only and timeout is 1..60000 ms",
        ),
        "session.onFrame" to CapabilityDescriptor(
            id = "session.onFrame",
            minRuntimeApi = 1,
            parameterRule = "matcher is data-only and handler is a bounded JSON program",
        ),
        "session.triggers" to CapabilityDescriptor(
            id = "session.triggers",
            minRuntimeApi = 1,
            parameterRule = "explicit triggers use disjoint matchers",
        ),
        "session.initializationPolicy" to CapabilityDescriptor(
            id = "session.initializationPolicy",
            minRuntimeApi = 1,
            parameterRule = "ordered required/optional steps finish before Ready",
        ),
        "session.extension" to CapabilityDescriptor(
            id = "session.extension",
            minRuntimeApi = 1,
            parameterRule = "extension.execute references a registered manifest extension and declared entry",
        ),
        "transport.gattNotificationAfterInvalidHandle" to CapabilityDescriptor(
            id = "transport.gattNotificationAfterInvalidHandle",
            minRuntimeApi = 3,
            parameterRule = "Only listed GATT writes may await a protocol notification after ATT Invalid Handle",
        ),
        "transport.gattStream" to CapabilityDescriptor(
            id = "transport.gattStream",
            minRuntimeApi = 1,
            parameterRule = "GATT transport with protocol.framing reassembles split ATT packets via GattByteStream",
        ),
        "transport.gattSplitCharacteristics" to CapabilityDescriptor(
            id = "transport.gattSplitCharacteristics",
            minRuntimeApi = 1,
            parameterRule = "GATT transport or channel declares separate writeCharacteristic and notifyCharacteristic",
        ),
        "transport.rfcommFixedChannel" to CapabilityDescriptor(
            id = "transport.rfcommFixedChannel",
            minRuntimeApi = 3,
            parameterRule = "A bonded RFCOMM endpoint with a fixed channel, explicit security and no SDP fallback",
        ),
        "transport.rfcommChannelFallback" to CapabilityDescriptor(
            id = "transport.rfcommChannelFallback",
            minRuntimeApi = 1,
            parameterRule = "RFCOMM transport or channel declares fixed fallbackChannels (1..30)",
        ),
        "transport.classicL2cap" to CapabilityDescriptor(
            id = "transport.classicL2cap",
            minRuntimeApi = 3,
            parameterRule = "Classic L2CAP with a fixed PSM and SDP service UUID on supported Android stacks",
        ),
        "transport.l2cap" to CapabilityDescriptor(
            id = "transport.l2cap",
            minRuntimeApi = 1,
            parameterRule = "L2CAP transport or channel declares a valid PSM (1..65535) and framing",
        ),
        "transport.dual" to CapabilityDescriptor(
            id = "transport.dual",
            minRuntimeApi = 1,
            parameterRule = "DUAL transport coordinates concurrent or handoff channels across BLE, RFCOMM, or L2CAP",
        ),
        "matcher.bondedServiceUuid" to CapabilityDescriptor(
            id = "matcher.bondedServiceUuid",
            minRuntimeApi = 1,
            parameterRule = "matches bonded classic SDP/cached service UUID",
        ),
        "matcher.deviceId" to CapabilityDescriptor(
            id = "matcher.deviceId",
            minRuntimeApi = 1,
            parameterRule = "matches PnP/Device ID vendorId and optional productId",
        ),
        "matcher.macOui" to CapabilityDescriptor(
            id = "matcher.macOui",
            minRuntimeApi = 1,
            parameterRule = "matches 3-byte MAC OUI prefixes",
        ),
        "matcher.allOf" to CapabilityDescriptor(
            id = "matcher.allOf",
            minRuntimeApi = 1,
            parameterRule = "requires all nested match rules to match",
        ),
        "framing.inboundLayouts" to CapabilityDescriptor(
            id = "framing.inboundLayouts",
            minRuntimeApi = 1,
            parameterRule = "segmented framing declares named inbound frame layouts",
        ),
        "framing.statusRule" to CapabilityDescriptor(
            id = "framing.statusRule",
            minRuntimeApi = 1,
            parameterRule = "STATUS frame segments populate packet headers checked by transaction statusRule",
        ),
        "framing.reassembly" to CapabilityDescriptor(
            id = "framing.reassembly",
            minRuntimeApi = 1,
            parameterRule = "multi-frame payloads are reassembled by indicator bit or count/index",
        ),
        "tlv.scanner" to CapabilityDescriptor(
            id = "tlv.scanner",
            minRuntimeApi = 1,
            parameterRule = "generic TLV/LTV scanner extracts tagged payloads without vendor code",
        ),
        "protocol.inboundDecoders" to CapabilityDescriptor(
            id = "protocol.inboundDecoders",
            minRuntimeApi = 1,
            parameterRule = "inboundDecoders atomically update multiple states per incoming packet",
        ),
        "expressions.v2" to CapabilityDescriptor(
            id = "expressions.v2",
            minRuntimeApi = 2,
            parameterRule = "ScriptExpressions v2 operators, typed Mapping, TLV and enum helpers",
        ),
        "extension.frameTransform" to CapabilityDescriptor(
            id = "extension.frameTransform",
            minRuntimeApi = 2,
            parameterRule = "v2 protocol extension installs a session-scoped SessionFrameTransform",
        ),
    )

    val names: Set<String> get() = capabilities.keys.toSet()

    fun find(name: String): CapabilityDescriptor? = capabilities[name.trim()]

    /**
     * Validates the ordered `requires` values so duplicate and unsupported entries report their
     * original array index. Runtime API compatibility is validated separately.
     */
    fun validateRequires(requires: List<String>, runtimeApi: Int): List<CapabilityValidationError> {
        val errors = mutableListOf<CapabilityValidationError>()
        val seen = mutableSetOf<String>()
        requires.forEachIndexed { index, raw ->
            val name = raw.trim()
            when {
                name.isEmpty() ->
                    errors += CapabilityValidationError(index, "capability name must not be blank")
                !seen.add(name) ->
                    errors += CapabilityValidationError(index, "duplicate capability '$name'")
                else -> {
                    val descriptor = capabilities[name]
                    when {
                        descriptor == null ->
                            errors += CapabilityValidationError(
                                index,
                                "unsupported capability '$name'; available: ${names.sorted()}",
                            )
                        runtimeApi < descriptor.minRuntimeApi ->
                            errors += CapabilityValidationError(
                                index,
                                "capability '$name' requires runtimeApi ${descriptor.minRuntimeApi} " +
                                    "or newer, declared $runtimeApi",
                            )
                    }
                }
            }
        }
        return errors
    }

    fun validateRuntimeApi(runtimeApi: Int): String? =
        if (runtimeApi !in DefinitionRuntimeApi.SUPPORTED) {
            "unsupported runtime API $runtimeApi, supported ${DefinitionRuntimeApi.SUPPORTED}"
        } else {
            null
        }
}
