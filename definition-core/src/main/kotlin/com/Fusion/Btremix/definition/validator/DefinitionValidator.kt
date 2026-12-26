package com.Fusion.Btremix.definition.validator

import com.Fusion.Btremix.core.classic.api.RfcommTarget
import com.Fusion.Btremix.core.l2cap.api.L2capTarget
import com.Fusion.Btremix.core.l2cap.api.L2capTransportMode
import com.Fusion.Btremix.definition.api.DeviceMatchRule
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.ProtocolFieldDefinition
import com.Fusion.Btremix.definition.api.ProtocolFieldType
import com.Fusion.Btremix.definition.api.ProtocolFieldType.*
import com.Fusion.Btremix.definition.api.*
import com.Fusion.Btremix.definition.capability.CapabilityRegistry
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.api.ChecksumRegistry
import com.Fusion.Btremix.protocol.api.ChecksumSpec
import com.Fusion.Btremix.protocol.api.ChecksumCoverage
import com.Fusion.Btremix.protocol.api.FrameSplitterRegistry
import com.Fusion.Btremix.protocol.api.FrameLayoutRules
import com.Fusion.Btremix.protocol.api.FrameLayoutSpec
import com.Fusion.Btremix.protocol.api.FrameSegmentRole
import com.Fusion.Btremix.protocol.api.MAX_COMMAND
import com.Fusion.Btremix.protocol.api.PacketMatcherSpec
import com.Fusion.Btremix.protocol.api.ReassemblyMode
import com.Fusion.Btremix.protocol.api.ReassemblySpec
import com.Fusion.Btremix.protocol.api.SegmentedFramingSpec
import com.Fusion.Btremix.protocol.api.StatusRuleSpec
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.scripting.api.ScriptExpression
import com.Fusion.Btremix.scripting.api.ScriptProgram
import com.Fusion.Btremix.scripting.api.ScriptStep
import com.Fusion.Btremix.scripting.api.collectStaticReferences
import com.Fusion.Btremix.scripting.api.usesRuntimeApiV2
import java.util.UUID

enum class ValidationSeverity {
    ERROR,
    WARNING,
}

data class DefinitionValidationFinding(
    val path: String,
    val message: String,
    val severity: ValidationSeverity = ValidationSeverity.ERROR,
)

data class DefinitionValidationError(val path: String, val message: String)

class DefinitionValidationException(
    val errors: List<DefinitionValidationError>,
) : IllegalArgumentException(errors.joinToString("; ") { "${it.path}: ${it.message}" })

object DefinitionValidator {
    fun lint(
        definitionJson: String,
        extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
    ): List<DefinitionValidationFinding> {
        val decoded = DefinitionJsonCodec.decodeWithDiagnostics(definitionJson)
        return lint(
            definition = decoded.definition,
            extensionRegistry = extensionRegistry,
            unknownKeyPaths = decoded.unknownKeyPaths,
            usedLegacyInitializationKey = decoded.usedLegacyInitializationKey,
        )
    }

    fun lint(
        definition: LoadedDeviceDefinition,
        extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
        unknownKeyPaths: List<String> = emptyList(),
        usedLegacyInitializationKey: Boolean = false,
    ): List<DefinitionValidationFinding> {
        val errors = mutableListOf<DefinitionValidationError>()
        val warnings = mutableListOf<DefinitionValidationError>()
        runValidation(
            definition = definition,
            extensionRegistry = extensionRegistry,
            unknownKeyPaths = unknownKeyPaths,
            usedLegacyInitializationKey = usedLegacyInitializationKey,
            errors = errors,
            warnings = warnings,
        )
        return buildList {
            errors.forEach { add(DefinitionValidationFinding(it.path, it.message, ValidationSeverity.ERROR)) }
            warnings.forEach { add(DefinitionValidationFinding(it.path, it.message, ValidationSeverity.WARNING)) }
        }
    }

    fun validate(
        definition: LoadedDeviceDefinition,
        extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
        unknownKeyPaths: List<String> = emptyList(),
        usedLegacyInitializationKey: Boolean = false,
    ): List<DefinitionValidationError> = lint(
        definition = definition,
        extensionRegistry = extensionRegistry,
        unknownKeyPaths = unknownKeyPaths,
        usedLegacyInitializationKey = usedLegacyInitializationKey,
    ).filter { it.severity == ValidationSeverity.ERROR }
        .map { DefinitionValidationError(it.path, it.message) }

    private fun runValidation(
        definition: LoadedDeviceDefinition,
        extensionRegistry: ProtocolExtensionRegistry,
        unknownKeyPaths: List<String>,
        usedLegacyInitializationKey: Boolean,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        val manifest = definition.manifest
        val isV6 = manifest.schemaVersion >= DefinitionSchema.VERSION_V6
        unknownKeyPaths.forEach { keyPath ->
            addStrict(isV6, keyPath, "unknown field", errors, warnings)
        }
        if (usedLegacyInitializationKey) {
            addStrict(
                isV6,
                "protocol.initialization",
                "legacy 'initialization' is deprecated; use 'initialize' object steps",
                errors,
                warnings,
            )
        }
        if (!Regex("[A-Za-z0-9][A-Za-z0-9._-]*").matches(manifest.id)) {
            errors += DefinitionValidationError("manifest.id", "must contain only letters, digits, '.', '_' or '-'")
        }
        if (manifest.displayName.isBlank()) errors += DefinitionValidationError("manifest.displayName", "must not be blank")
        if (manifest.version.isBlank()) errors += DefinitionValidationError("manifest.version", "must not be blank")
        if (manifest.schemaVersion !in DefinitionSchema.SUPPORTED) {
            errors += DefinitionValidationError(
                "manifest.schemaVersion",
                "unsupported schema version ${manifest.schemaVersion}, supported ${DefinitionSchema.SUPPORTED}",
            )
        }
        CapabilityRegistry.validateRuntimeApi(manifest.runtimeApi)?.let { message ->
            errors += DefinitionValidationError("manifest.runtimeApi", message)
        }
        CapabilityRegistry.validateRequires(manifest.requires, manifest.runtimeApi).forEach { error ->
            errors += DefinitionValidationError("manifest.requires[${error.index}]", error.message)
        }
        if (manifest.runtimeApi >= DefinitionRuntimeApi.V3 && manifest.schemaVersion < DefinitionSchema.VERSION_V7) {
            errors += DefinitionValidationError("manifest.runtimeApi", "runtime API 3 requires schema 7")
        }
        if (manifest.requiresDriver && definition.protocol.transport == null) {
            errors += DefinitionValidationError("protocol.transport", "a driver requires a transport")
        }
        if (manifest.requiresCompanionPeer) {
            if (!manifest.requiresDriver) {
                errors += DefinitionValidationError(
                    "manifest.requires",
                    "capability '${DefinitionManifest.COMPANION_PEER_CAPABILITY}' requires '${DefinitionManifest.DRIVER_CAPABILITY}'",
                )
            }
            if (definition.protocol.transport?.type != TransportType.GATT) {
                errors += DefinitionValidationError(
                    "protocol.transport",
                    "capability '${DefinitionManifest.COMPANION_PEER_CAPABILITY}' requires a GATT transport",
                )
            }
        }
        definition.driverRef?.let { driverRef ->
            if (manifest.schemaVersion < DefinitionSchema.VERSION_V7) {
                errors += DefinitionValidationError("driverRef", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V7}")
            }
            if (manifest.runtimeApi < DefinitionRuntimeApi.V3) {
                errors += DefinitionValidationError("driverRef", "requires manifest.runtimeApi ${DefinitionRuntimeApi.V3}")
            }
            if (!manifest.requiresDriver) {
                errors += DefinitionValidationError("manifest.requires", "driverRef requires '${DefinitionManifest.DRIVER_CAPABILITY}'")
            }
            if (driverRef.id.isBlank() || !Regex("[A-Za-z0-9][A-Za-z0-9._-]*").matches(driverRef.id)) {
                errors += DefinitionValidationError("driverRef.id", "must contain only letters, digits, '.', '_' or '-'")
            }
            driverRef.config?.let { config ->
                val serializedBytes = com.Fusion.Btremix.definition.json.JsonWriter.write(config).encodeToByteArray().size
                if (serializedBytes > com.Fusion.Btremix.definition.api.DriverReferenceDefinition.MAX_CONFIG_BYTES) {
                    errors += DefinitionValidationError(
                        "driverRef.config",
                        "exceeds ${com.Fusion.Btremix.definition.api.DriverReferenceDefinition.MAX_CONFIG_BYTES} byte limit",
                    )
                }
            }
            driverRef.overrideActions.forEach { actionId ->
                if (actionId !in definition.actions) {
                    errors += DefinitionValidationError("driverRef.overrideActions", "references unknown action '$actionId'")
                }
            }
        }
        validateProtocolExtensions(manifest, extensionRegistry, errors)
        if (manifest.matchers.isEmpty()) errors += DefinitionValidationError("manifest.matchers", "must contain at least one rule")
        manifest.matchers.forEachIndexed { index, matcher ->
            validateMatcher(matcher, "manifest.matchers[$index]", manifest.schemaVersion, errors)
        }
        definition.effectiveMelody?.let { melody -> validateMelody(melody, definition, errors, warnings) }

        validateEnums(definition, errors)
        if (definition.protocol.tlvLayouts.isNotEmpty()) {
            if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                errors += DefinitionValidationError(
                    "protocol.tlvLayouts",
                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                )
            }
            definition.protocol.tlvLayouts.keys.filter { it.isBlank() }.forEach {
                errors += DefinitionValidationError("protocol.tlvLayouts", "layout name must not be blank")
            }
        }

        definition.states.forEach { (key, state) ->
            if (key.isBlank() || state.key != key) errors += DefinitionValidationError("states.$key.key", "must match the state map key")
            if (state.displayName?.isBlank() == true) errors += DefinitionValidationError("states.$key.displayName", "must not be blank")
            validateRange(state.min, state.max, state.step, "states.$key", errors)
            state.enumRef?.let { enumRef ->
                if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                    errors += DefinitionValidationError("states.$key.enumRef", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (enumRef !in definition.enums) {
                    errors += DefinitionValidationError("states.$key.enumRef", "unknown enum '$enumRef'")
                }
            }
            if (state.type != StateDefinitionType.ENUM && (state.enumValues.isNotEmpty() || state.enumRef != null)) {
                errors += DefinitionValidationError("states.$key.enumValues", "is only valid for enum states")
            }
            if (state.type == StateDefinitionType.ENUM && state.effectiveEnumValues(definition.enums).isEmpty()) {
                errors += DefinitionValidationError("states.$key.enumValues", "must not be empty")
            }
            state.defaultValue?.let { defaultVal ->
                if (!matchesType(defaultVal, state.type)) {
                    errors += DefinitionValidationError("states.$key.default", "does not match ${state.type}")
                } else if (state.type == StateDefinitionType.ENUM && defaultVal is StateValue.StringValue) {
                    val enumKeys = state.effectiveEnumValues(definition.enums).keys
                    if (enumKeys.isNotEmpty() && defaultVal.value !in enumKeys) {
                        addStrict(
                            isV6,
                            "states.$key.default",
                            "unknown enum key '${defaultVal.value}'",
                            errors,
                            warnings,
                        )
                    }
                }
            }
            state.notify?.let { notify ->
                validateNotify(notify, state, definition, "states.$key", errors, warnings)
            }
        }
        definition.actions.forEach { (id, action) ->
            if (id.isBlank() || action.id != id) errors += DefinitionValidationError("actions.$id.id", "must match the action map key")
            if (action.displayName.isBlank()) errors += DefinitionValidationError("actions.$id.displayName", "must not be blank")
            val parameterNames = action.parameters.map { it.name }
            if (parameterNames.any(String::isBlank) || parameterNames.size != parameterNames.toSet().size) errors += DefinitionValidationError("actions.$id.parameters", "parameter names must be non-blank and unique")
            action.parameters.forEachIndexed { index, parameter ->
                validateRange(parameter.min, parameter.max, parameter.step, "actions.$id.parameters[$index]", errors)
                parameter.enumRef?.let { enumRef ->
                    if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                        errors += DefinitionValidationError("actions.$id.parameters[$index].enumRef", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                    }
                    if (enumRef !in definition.enums) {
                        errors += DefinitionValidationError("actions.$id.parameters[$index].enumRef", "unknown enum '$enumRef'")
                    }
                }
                if (parameter.type != StateDefinitionType.ENUM && (parameter.enumValues.isNotEmpty() || parameter.enumRef != null)) {
                    errors += DefinitionValidationError("actions.$id.parameters[$index].enumValues", "is only valid for enum parameters")
                }
                if (parameter.type == StateDefinitionType.ENUM && parameter.effectiveEnumValues(definition.enums).isEmpty()) {
                    errors += DefinitionValidationError("actions.$id.parameters[$index].enumValues", "must not be empty")
                }
            }
            action.resultState?.let { if (it !in definition.states) errors += DefinitionValidationError("actions.$id.resultState", "unknown state '$it'") }
            if (action.transaction != null && action.script != null) {
                errors += DefinitionValidationError(
                    "actions.$id.transaction",
                    "cannot be combined with 'script'; pick one execution path",
                )
            }
            if (action.defaults.isNotEmpty() && manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                errors += DefinitionValidationError("actions.$id.defaults", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
            }
            if (action.defaults.isNotEmpty() && action.transaction == null) {
                errors += DefinitionValidationError("actions.$id.defaults", "is only valid with a 'transaction'")
            }
            action.transaction?.let { transactionName ->
                if (manifest.schemaVersion < DefinitionSchema.VERSION_DECLARATIVE) {
                    errors += DefinitionValidationError("actions.$id.transaction", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_DECLARATIVE}")
                }
                val transaction = definition.protocol.transactions[transactionName]
                if (transaction == null) {
                    errors += DefinitionValidationError("actions.$id.transaction", "unknown transaction '$transactionName'")
                } else {
                    validateArguments(action, transaction, "actions.$id", definition, errors)
                }
            }
            action.arguments.forEach { (field, expr) ->
                validateExpression(expr, "actions.$id.arguments.$field", definition, errors, warnings)
            }
            action.defaults.forEach { (field, expr) ->
                validateExpression(expr, "actions.$id.defaults.$field", definition, errors, warnings)
            }
            action.result?.let { expr ->
                validateExpression(expr, "actions.$id.result", definition, errors, warnings)
            }
            if (action.arguments.isNotEmpty() && action.transaction == null) {
                errors += DefinitionValidationError("actions.$id.arguments", "is only valid with a 'transaction'")
            }
            if (action.result != null && action.resultState == null) {
                errors += DefinitionValidationError("actions.$id.result", "requires 'resultState'")
            }
            if (action.refresh.isNotEmpty()) {
                if (manifest.schemaVersion < DefinitionSchema.VERSION_STREAM) {
                    errors += DefinitionValidationError("actions.$id.refresh", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_STREAM}")
                }
                if (action.transaction == null) {
                    errors += DefinitionValidationError("actions.$id.refresh", "requires 'transaction'")
                }
                if (!supportsStreaming(definition)) {
                    errors += DefinitionValidationError(
                        "actions.$id.refresh",
                        "requires an rfcomm protocol.transport or a framed v6 gatt transport",
                    )
                }
                action.refresh.forEachIndexed { index, name ->
                    val target = definition.protocol.transactions[name]
                    when {
                        target == null ->
                            errors += DefinitionValidationError("actions.$id.refresh[$index]", "unknown transaction '$name'")
                        // A refreshed transaction carries no action arguments, so it must be a constant request.
                        target.requestPayload == null ->
                            errors += DefinitionValidationError(
                                "actions.$id.refresh[$index]",
                                "transaction '$name' must use 'requestPayload' to be used as a refresh",
                            )
                    }
                }
            }
            action.script?.let { program ->
                validateScriptProgram(
                    program,
                    "actions.$id.script",
                    definition,
                    errors,
                    warnings,
                )
            }
        }
        if (definition.ui.mode != null && !isV6) {
            errors += DefinitionValidationError("ui.mode", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
        }
        // AUTO may ignore manual rows, but must not mask invalid references.
        if (isV6 && definition.ui.mode == UiLayoutMode.AUTO) {
            validateUi(definition.ui.children, "ui.children", definition, errors, warnings)
        }
        validateUi(definition.effectiveUi.children, "ui.children", definition, errors, warnings)

        definition.protocol.transport?.let { transport ->
            if (manifest.schemaVersion < DefinitionSchema.VERSION_DECLARATIVE) {
                errors += DefinitionValidationError("protocol.transport", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_DECLARATIVE}")
            }
            if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                if (transport.writeCharacteristic != null) {
                    errors += DefinitionValidationError("protocol.transport.writeCharacteristic", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.notifyCharacteristic != null) {
                    errors += DefinitionValidationError("protocol.transport.notifyCharacteristic", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.mtu != null) {
                    errors += DefinitionValidationError("protocol.transport.mtu", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.maxWriteChunkBytes != null) {
                    errors += DefinitionValidationError("protocol.transport.maxWriteChunkBytes", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.channels.isNotEmpty()) {
                    errors += DefinitionValidationError("protocol.transport.channels", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.fallbackChannels.isNotEmpty()) {
                    errors += DefinitionValidationError("protocol.transport.fallbackChannels", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.psm != null) {
                    errors += DefinitionValidationError("protocol.transport.psm", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.dualMode != null) {
                    errors += DefinitionValidationError("protocol.transport.mode", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.bootstrapChannel != null) {
                    errors += DefinitionValidationError("protocol.transport.bootstrapChannel", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.primaryChannel != null) {
                    errors += DefinitionValidationError("protocol.transport.primaryChannel", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.requiredChannels.isNotEmpty()) {
                    errors += DefinitionValidationError("protocol.transport.requiredChannels", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (transport.type == TransportType.L2CAP || transport.type == TransportType.DUAL) {
                    errors += DefinitionValidationError(
                        "protocol.transport.type",
                        "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                    )
                }
            }
            when (transport.type) {
                TransportType.GATT -> {
                    validateUuid(transport.service, "protocol.transport.service", errors)
                    if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                        if (transport.characteristic == null) {
                            errors += DefinitionValidationError("protocol.transport.characteristic", "is required for a gatt transport")
                        } else {
                            validateUuid(transport.characteristic, "protocol.transport.characteristic", errors)
                        }
                    } else {
                        if (transport.characteristic != null && (transport.writeCharacteristic != null || transport.notifyCharacteristic != null)) {
                            errors += DefinitionValidationError(
                                "protocol.transport.characteristic",
                                "cannot be combined with 'writeCharacteristic' or 'notifyCharacteristic'",
                            )
                        }
                        transport.characteristic?.let { validateUuid(it, "protocol.transport.characteristic", errors) }
                        transport.writeCharacteristic?.let { validateUuid(it, "protocol.transport.writeCharacteristic", errors) }
                        transport.notifyCharacteristic?.let { validateUuid(it, "protocol.transport.notifyCharacteristic", errors) }
                        if (transport.characteristic == null &&
                            transport.writeCharacteristic == null &&
                            transport.notifyCharacteristic == null &&
                            transport.channels.isEmpty()
                        ) {
                            errors += DefinitionValidationError(
                                "protocol.transport.characteristic",
                                "is required unless split characteristics or channels are declared",
                            )
                        }
                    }
                }
                TransportType.RFCOMM -> {
                    if (manifest.schemaVersion < DefinitionSchema.VERSION_STREAM) {
                        errors += DefinitionValidationError(
                            "protocol.transport.type",
                            "requires manifest.schemaVersion ${DefinitionSchema.VERSION_STREAM}",
                        )
                    }
                    if ("transport.rfcommFixedChannel" in manifest.requires) {
                        if (!transport.bonded || transport.service.isNotBlank() ||
                            transport.fallbackServices.isNotEmpty() || transport.fallbackChannels.size != 1
                        ) {
                            errors += DefinitionValidationError(
                                "protocol.transport.fallbackChannels",
                                "fixed RFCOMM requires bonding, exactly one channel and no service UUIDs",
                            )
                        }
                    } else {
                        validateUuid(transport.service, "protocol.transport.service", errors)
                    }
                    if (transport.characteristic != null) {
                        errors += DefinitionValidationError(
                            "protocol.transport.characteristic",
                            "must be omitted for an rfcomm transport; 'service' is the SPP UUID",
                        )
                    }
                    if (transport.writeCharacteristic != null) {
                        errors += DefinitionValidationError("protocol.transport.writeCharacteristic", "is only valid for a gatt transport")
                    }
                    if (transport.notifyCharacteristic != null) {
                        errors += DefinitionValidationError("protocol.transport.notifyCharacteristic", "is only valid for a gatt transport")
                    }
                    if (transport.mtu != null) {
                        errors += DefinitionValidationError("protocol.transport.mtu", "is only valid for a gatt transport")
                    }
                    if (transport.maxWriteChunkBytes != null) {
                        errors += DefinitionValidationError("protocol.transport.maxWriteChunkBytes", "is only valid for a gatt transport")
                    }
                    if (transport.fallbackServices.isNotEmpty()) {
                        val candidates = buildList {
                            add(transport.service)
                            addAll(transport.fallbackServices)
                        }
                        transport.fallbackServices.forEachIndexed { index, service ->
                            validateUuid(service, "protocol.transport.fallbackServices[$index]", errors)
                        }
                        candidates.groupingBy(String::lowercase).eachCount()
                            .filterValues { it > 1 }
                            .keys
                            .forEach { duplicate ->
                                errors += DefinitionValidationError(
                                    "protocol.transport.fallbackServices",
                                    "contains duplicate service UUID '$duplicate'",
                                )
                            }
                    }
                    validateFallbackChannels(transport.fallbackChannels, "protocol.transport.fallbackChannels", errors)
                }
                TransportType.L2CAP -> {
                    if (transport.l2capMode == L2capTransportMode.CLASSIC_L2CAP &&
                        "transport.classicL2cap" in manifest.requires
                    ) {
                        validateUuid(transport.service, "protocol.transport.service", errors)
                    } else if (transport.service.isNotBlank()) {
                        errors += DefinitionValidationError(
                            "protocol.transport.service",
                            "must be omitted for an l2cap transport",
                        )
                    }
                    if (transport.characteristic != null || transport.writeCharacteristic != null || transport.notifyCharacteristic != null) {
                        errors += DefinitionValidationError(
                            "protocol.transport.characteristic",
                            "is only valid for a gatt transport",
                        )
                    }
                    if (transport.mtu != null || transport.maxWriteChunkBytes != null) {
                        errors += DefinitionValidationError(
                            "protocol.transport.mtu",
                            "is only valid for a gatt transport",
                        )
                    }
                    val psm = transport.psm
                    if (psm == null) {
                        errors += DefinitionValidationError("protocol.transport.psm", "is required for an l2cap transport")
                    } else if (psm !in L2capTarget.MIN_PSM..L2capTarget.MAX_PSM) {
                        errors += DefinitionValidationError(
                            "protocol.transport.psm",
                            "must be in ${L2capTarget.MIN_PSM}..${L2capTarget.MAX_PSM}",
                        )
                    }
                }
                TransportType.DUAL -> {
                    if (transport.service.isNotBlank()) {
                        validateUuid(transport.service, "protocol.transport.service", errors)
                    }
                    if (transport.characteristic != null || transport.writeCharacteristic != null || transport.notifyCharacteristic != null) {
                        errors += DefinitionValidationError(
                            "protocol.transport.characteristic",
                            "dual transport must declare endpoint details inside 'channels'",
                        )
                    }
                    if (transport.mtu != null || transport.maxWriteChunkBytes != null) {
                        errors += DefinitionValidationError(
                            "protocol.transport.mtu",
                            "dual transport must declare GATT MTU options inside 'channels'",
                        )
                    }
                    if (transport.psm != null) {
                        errors += DefinitionValidationError(
                            "protocol.transport.psm",
                            "dual transport must declare L2CAP PSM inside 'channels'",
                        )
                    }
                    if (transport.channels.size < 2) {
                        errors += DefinitionValidationError(
                            "protocol.transport.channels",
                            "dual transport requires at least two declared channels",
                        )
                    }
                    val effectiveDualMode = transport.dualMode ?: DualLifecycleMode.CONCURRENT
                    transport.requiredChannels.forEach { requiredName ->
                        if (requiredName !in transport.channels) {
                            errors += DefinitionValidationError(
                                "protocol.transport.requiredChannels",
                                "unknown channel '$requiredName'",
                            )
                        }
                    }
                    when (effectiveDualMode) {
                        DualLifecycleMode.HANDOFF -> {
                            val boot = transport.bootstrapChannel
                            val primary = transport.primaryChannel
                            if (boot.isNullOrBlank()) {
                                errors += DefinitionValidationError(
                                    "protocol.transport.bootstrapChannel",
                                    "is required for dual mode 'handoff'",
                                )
                            } else if (boot !in transport.channels) {
                                errors += DefinitionValidationError(
                                    "protocol.transport.bootstrapChannel",
                                    "unknown channel '$boot'",
                                )
                            }
                            if (primary.isNullOrBlank()) {
                                errors += DefinitionValidationError(
                                    "protocol.transport.primaryChannel",
                                    "is required for dual mode 'handoff'",
                                )
                            } else if (primary !in transport.channels) {
                                errors += DefinitionValidationError(
                                    "protocol.transport.primaryChannel",
                                    "unknown channel '$primary'",
                                )
                            }
                            if (!boot.isNullOrBlank() && boot == primary) {
                                errors += DefinitionValidationError(
                                    "protocol.transport.primaryChannel",
                                    "must differ from 'bootstrapChannel'",
                                )
                            }
                        }
                        DualLifecycleMode.CONCURRENT -> {
                            if (transport.bootstrapChannel != null) {
                                errors += DefinitionValidationError(
                                    "protocol.transport.bootstrapChannel",
                                    "is only valid when dual mode is 'handoff'",
                                )
                            }
                            transport.primaryChannel?.let { primary ->
                                if (primary !in transport.channels) {
                                    errors += DefinitionValidationError(
                                        "protocol.transport.primaryChannel",
                                        "unknown channel '$primary'",
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (transport.type != TransportType.RFCOMM && transport.fallbackServices.isNotEmpty()) {
                errors += DefinitionValidationError(
                    "protocol.transport.fallbackServices",
                    "is only valid for an rfcomm transport",
                )
            }
            if (transport.type != TransportType.RFCOMM && transport.fallbackChannels.isNotEmpty()) {
                errors += DefinitionValidationError(
                    "protocol.transport.fallbackChannels",
                    "is only valid for an rfcomm transport",
                )
            }
            if (transport.type != TransportType.L2CAP && transport.psm != null) {
                errors += DefinitionValidationError(
                    "protocol.transport.psm",
                    "is only valid for an l2cap transport",
                )
            }
            if (transport.type != TransportType.DUAL) {
                if (transport.dualMode != null) {
                    errors += DefinitionValidationError("protocol.transport.mode", "is only valid for a dual transport")
                }
                if (transport.bootstrapChannel != null) {
                    errors += DefinitionValidationError("protocol.transport.bootstrapChannel", "is only valid for a dual transport")
                }
                if (transport.primaryChannel != null) {
                    errors += DefinitionValidationError("protocol.transport.primaryChannel", "is only valid for a dual transport")
                }
                if (transport.requiredChannels.isNotEmpty()) {
                    errors += DefinitionValidationError("protocol.transport.requiredChannels", "is only valid for a dual transport")
                }
            }
            transport.mtu?.let { mtu ->
                if (mtu !in 23..517) {
                    errors += DefinitionValidationError("protocol.transport.mtu", "must be in 23..517")
                }
            }
            transport.maxWriteChunkBytes?.let { chunkBytes ->
                if (chunkBytes <= 0) {
                    errors += DefinitionValidationError("protocol.transport.maxWriteChunkBytes", "must be positive")
                }
            }
            transport.channels.forEach { (channelName, channel) ->
                validateTransportChannel(channelName, channel, transport, definition, errors)
            }
        }
        if (definition.actions.values.any { it.transaction != null } && definition.protocol.transport == null) {
            errors += DefinitionValidationError("protocol.transport", "is required when an action declares a transaction")
        }
        validateFraming(definition, errors)
        val segmented = definition.protocol.framing?.segmented
        if (segmented != null) {
            definition.states.forEach { (key, state) ->
                state.notify?.matcher?.let { matcher ->
                    validatePacketMatcher(
                        matcher = matcher,
                        path = "states.$key.notify.matcher",
                        requestLayout = segmented.request,
                        responseLayout = segmented.response,
                        segmented = segmented,
                        schemaVersion = manifest.schemaVersion,
                        errors = errors,
                    )
                }
            }
        }
        if (isV6 && definition.protocol.initialize.isNotEmpty()) {
            errors += DefinitionValidationError(
                "protocol.initialize",
                "string-list initialize is disallowed in v6; use structured initialize steps",
            )
        }
        definition.protocol.initialize.forEachIndexed { index, name ->
            if (manifest.schemaVersion < DefinitionSchema.VERSION_STREAM) {
                errors += DefinitionValidationError("protocol.initialize[$index]", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_STREAM}")
            }
            if (name !in definition.protocol.transactions) {
                errors += DefinitionValidationError("protocol.initialize[$index]", "unknown transaction '$name'")
            }
        }
        validateInitializationPolicy(definition, errors, warnings)
        validateTriggers(definition, errors, warnings)
        validateInboundDecoders(definition, errors, warnings)
        definition.protocol.messages.forEach { (name, message) ->
            if (name.isBlank()) errors += DefinitionValidationError("protocol.messages", "message name must not be blank")
            val names = message.fields.map { it.name }
            if (names.size != names.toSet().size) errors += DefinitionValidationError("protocol.messages.$name.fields", "field names must be unique")
            message.fields.forEachIndexed { index, field ->
                validateField(field, "protocol.messages.$name.fields[$index]", definition, errors, warnings)
                if (field.type == BYTES && field.length == null && index != message.fields.lastIndex) {
                    errors += DefinitionValidationError("protocol.messages.$name.fields[$index]", "variable-length bytes must be the last field")
                }
                if (field.type == TLV_MAP && index != message.fields.lastIndex) {
                    errors += DefinitionValidationError("protocol.messages.$name.fields[$index]", "tlvMap must be the last field")
                }
            }
        }
        definition.protocol.transactions.forEach { (name, transaction) ->
            if (name.isBlank()) errors += DefinitionValidationError("protocol.transactions", "transaction name must not be blank")
            if (transaction.defaultArguments.isNotEmpty()) {
                if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                    errors += DefinitionValidationError(
                        "protocol.transactions.$name.defaultArguments",
                        "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                    )
                }
                val requestMsg = transaction.requestMessage?.let { definition.protocol.messages[it] }
                if (requestMsg == null) {
                    errors += DefinitionValidationError(
                        "protocol.transactions.$name.defaultArguments",
                        "requires a valid requestMessage",
                    )
                } else {
                    val fields = requestMsg.fields.map { it.name }.toSet()
                    transaction.defaultArguments.forEach { (field, expr) ->
                        if (field !in fields) {
                            errors += DefinitionValidationError(
                                "protocol.transactions.$name.defaultArguments.$field",
                                "is not a field of message '${transaction.requestMessage}'",
                            )
                        }
                        validateExpression(expr, "protocol.transactions.$name.defaultArguments.$field", definition, errors, warnings)
                    }
                }
            }
            if (transaction.requestCommand !in 0..MAX_COMMAND) {
                errors += DefinitionValidationError("protocol.transactions.$name.requestCommand", "must fit UInt24")
            }
            if (transaction.expectedCommand != null && transaction.expectedCommand !in 0..MAX_COMMAND) {
                errors += DefinitionValidationError("protocol.transactions.$name.expectedCommand", "must fit UInt24")
            }
            val segmented = definition.protocol.framing?.segmented
            if (segmented == null && transaction.requestCommand > 0xff) {
                errors += DefinitionValidationError(
                    "protocol.transactions.$name.requestCommand",
                    "must fit UInt8 for a legacy one-byte command codec",
                )
            }
            if (segmented == null && transaction.expectedCommand != null && transaction.expectedCommand > 0xff) {
                errors += DefinitionValidationError(
                    "protocol.transactions.$name.expectedCommand",
                    "must fit UInt8 for a legacy one-byte command codec",
                )
            }
            if (segmented != null) {
                validateCommandWidth(
                    transaction.requestCommand,
                    segmented.request,
                    "protocol.transactions.$name.requestCommand",
                    errors,
                )
                transaction.expectedCommand?.let { command ->
                    validateCommandWidth(
                        command,
                        segmented.response,
                        "protocol.transactions.$name.expectedCommand",
                        errors,
                    )
                }
                transaction.matcher?.let { matcher ->
                    validatePacketMatcher(
                        matcher = matcher,
                        path = "protocol.transactions.$name.matcher",
                        requestLayout = segmented.request,
                        responseLayout = segmented.response,
                        segmented = segmented,
                        schemaVersion = manifest.schemaVersion,
                        errors = errors,
                    )
                }
            }
            if (transaction.statusRule != null && manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                errors += DefinitionValidationError(
                    "protocol.transactions.$name.statusRule",
                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                )
            }
            if (transaction.expectedPayloadTypes.isNotEmpty()) {
                if (manifest.schemaVersion < DefinitionSchema.VERSION_STREAM) {
                    errors += DefinitionValidationError("protocol.transactions.$name.expectedPayloadTypes", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_STREAM}")
                }
                if (isV6) {
                    errors += DefinitionValidationError(
                        "protocol.transactions.$name.expectedPayloadTypes",
                        "top-level expectedPayloadType(s) is disallowed in v6; use matcher.payloadTypes",
                    )
                }
                if (transaction.expectedPayloadTypes.any { it !in 0..0xff }) {
                    errors += DefinitionValidationError("protocol.transactions.$name.expectedPayloadTypes", "every payload type must fit UInt8")
                }
            }
            if (transaction.requestPayload != null) {
                if (manifest.schemaVersion < DefinitionSchema.VERSION_STREAM) {
                    errors += DefinitionValidationError("protocol.transactions.$name.requestPayload", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_STREAM}")
                }
                if (transaction.requestMessage != null) {
                    errors += DefinitionValidationError("protocol.transactions.$name.requestPayload", "cannot be combined with 'requestMessage'")
                }
            }
            if (transaction.requestMessage != null && transaction.requestMessage !in definition.protocol.messages) {
                errors += DefinitionValidationError("protocol.transactions.$name.requestMessage", "unknown message '${transaction.requestMessage}'")
            }
            if (transaction.responseMessage != null && transaction.responseMessage !in definition.protocol.messages) {
                errors += DefinitionValidationError("protocol.transactions.$name.responseMessage", "unknown message '${transaction.responseMessage}'")
            }
            if (transaction.channel.isBlank()) {
                errors += DefinitionValidationError("protocol.transactions.$name.channel", "must not be blank")
            } else if (transaction.channel != DEFAULT_TRANSPORT_CHANNEL) {
                if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                    errors += DefinitionValidationError(
                        "protocol.transactions.$name.channel",
                        "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                    )
                } else if (definition.protocol.transport?.channels?.containsKey(transaction.channel) != true) {
                    errors += DefinitionValidationError(
                        "protocol.transactions.$name.channel",
                        "unknown transport channel '${transaction.channel}'",
                    )
                }
            } else {
                defaultChannelUnavailableMessage(definition)?.let { message ->
                    errors += DefinitionValidationError("protocol.transactions.$name.channel", message)
                }
            }
            if (transaction.retries < 0) errors += DefinitionValidationError("protocol.transactions.$name.retries", "must not be negative")
            if (transaction.timeout != null && !transaction.timeout.isPositive()) errors += DefinitionValidationError("protocol.transactions.$name.timeout", "must be positive")
            if (transaction.matcher != null) {
                if (manifest.schemaVersion < DefinitionSchema.VERSION_SEGMENTED) {
                    errors += DefinitionValidationError(
                        "protocol.transactions.$name.matcher",
                        "requires manifest.schemaVersion ${DefinitionSchema.VERSION_SEGMENTED}",
                    )
                }
                if (transaction.expectedPayloadTypes.isNotEmpty()) {
                    errors += DefinitionValidationError(
                        "protocol.transactions.$name.matcher",
                        "cannot be combined with legacy 'expectedPayloadTypes'",
                    )
                }
                if (transaction.expectedCommand != null &&
                    transaction.matcher.command != null &&
                    transaction.expectedCommand != transaction.matcher.command
                ) {
                    errors += DefinitionValidationError(
                        "protocol.transactions.$name.matcher.command",
                        "conflicts with expectedCommand ${transaction.expectedCommand}",
                    )
                }
                if (transaction.expectedCommand != null &&
                    transaction.matcher.commands.isNotEmpty() &&
                    transaction.expectedCommand !in transaction.matcher.commands
                ) {
                    errors += DefinitionValidationError(
                        "protocol.transactions.$name.matcher.commands",
                        "does not contain expectedCommand ${transaction.expectedCommand}",
                    )
                }
            }
        }
    }

    private fun validateInitializationPolicy(
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        definition.protocol.initialization.forEachIndexed { index, step ->
            val path = "protocol.initialization[$index]"
            if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_SEGMENTED) {
                errors += DefinitionValidationError(
                    path,
                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_SEGMENTED}",
                )
            }
            if (step.phase == InitializationPhase.BOOTSTRAP) {
                if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                    errors += DefinitionValidationError(
                        "$path.phase",
                        "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                    )
                }
                val transport = definition.protocol.transport
                if (transport?.type != TransportType.DUAL ||
                    (transport.dualMode ?: DualLifecycleMode.CONCURRENT) != DualLifecycleMode.HANDOFF
                ) {
                    errors += DefinitionValidationError(
                        "$path.phase",
                        "'bootstrap' phase requires a dual transport with mode 'handoff'",
                    )
                }
            }
            step.transaction?.let { name ->
                if (name !in definition.protocol.transactions) {
                    errors += DefinitionValidationError("$path.transaction", "unknown transaction '$name'")
                }
            }
            step.action?.let { id ->
                val action = definition.actions[id]
                when {
                    action == null ->
                        errors += DefinitionValidationError("$path.action", "unknown action '$id'")
                    action.script == null ->
                        errors += DefinitionValidationError(
                            "$path.action",
                            "initialization action '$id' must use a JSON program",
                        )
                }
            }
            step.program?.let { program ->
                validateScriptProgram(program, "$path.program", definition, errors, warnings)
            }
        }
    }

    private fun validateTriggers(
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        val triggers = definition.triggers.values.toList()
        triggers.forEachIndexed { index, trigger ->
            val path = "triggers.${trigger.id}"
            if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_SEGMENTED) {
                errors += DefinitionValidationError(
                    path,
                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_SEGMENTED}",
                )
            }
            if (trigger.id != definition.triggers.keys.elementAtOrNull(index)) {
                errors += DefinitionValidationError("$path.id", "must match the trigger map key")
            }
            if (trigger.channel.isBlank()) {
                errors += DefinitionValidationError("$path.channel", "must not be blank")
            } else if (trigger.channel != DEFAULT_TRANSPORT_CHANNEL) {
                if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                    errors += DefinitionValidationError(
                        "$path.channel",
                        "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                    )
                } else if (definition.protocol.transport?.channels?.containsKey(trigger.channel) != true) {
                    errors += DefinitionValidationError(
                        "$path.channel",
                        "unknown transport channel '${trigger.channel}'",
                    )
                }
            } else {
                defaultChannelUnavailableMessage(definition)?.let { message ->
                    errors += DefinitionValidationError("$path.channel", message)
                }
            }
            validatePacketMatcherBasic(trigger.matcher, "$path.matcher", definition.manifest.schemaVersion, definition.protocol.framing?.segmented, errors)
            if (trigger.matcher.matchRequestSequence) {
                errors += DefinitionValidationError(
                    "$path.matcher.sequence",
                    "an inbound trigger cannot reference a request sequence",
                )
            }
            trigger.action?.let { action ->
                if (action !in definition.actions) {
                    errors += DefinitionValidationError("$path.action", "unknown action '$action'")
                }
            }
            trigger.program?.let { program ->
                validateScriptProgram(program, "$path.program", definition, errors, warnings)
            }
            triggers.take(index).forEach { previous ->
                if (previous.channel == trigger.channel && matchersPossiblyOverlap(previous.matcher, trigger.matcher)) {
                    errors += DefinitionValidationError(
                        "$path.matcher",
                        "overlaps trigger '${previous.id}'; one inbound frame may match at most one trigger",
                    )
                }
            }
        }
    }

    private fun validateScriptProgram(
        program: ScriptProgram,
        path: String,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
        depth: Int = 0,
    ) {
        if (depth > 8) {
            errors += DefinitionValidationError(path, "program nesting exceeds 8")
            return
        }
        fun checkSteps(steps: List<ScriptStep>, at: String) {
            steps.forEachIndexed { index, step ->
                val stepPath = "$at[$index]"
                when (step) {
                    is ScriptStep.GetState -> {
                        if (step.key !in definition.states) {
                            errors += DefinitionValidationError("$stepPath.key", "unknown state '${step.key}'")
                        }
                    }
                    is ScriptStep.SetState -> {
                        if (step.key !in definition.states) {
                            errors += DefinitionValidationError("$stepPath.key", "unknown state '${step.key}'")
                        }
                        validateExpression(step.value, "$stepPath.value", definition, errors, warnings)
                    }
                    is ScriptStep.Write -> {
                        val transportType = definition.protocol.transport?.type
                        if (transportType == TransportType.RFCOMM ||
                            transportType == TransportType.L2CAP ||
                            transportType == TransportType.DUAL
                        ) {
                            errors += DefinitionValidationError(
                                stepPath,
                                "legacy GATT script operations are not available over ${transportType.name.lowercase()} transport",
                            )
                        }
                        validateExpression(step.value, "$stepPath.value", definition, errors, warnings)
                    }
                    is ScriptStep.Emit -> {
                        if (step.name.isBlank()) {
                            errors += DefinitionValidationError("$stepPath.name", "must not be blank")
                        }
                        validateExpression(step.value, "$stepPath.value", definition, errors, warnings)
                    }
                    is ScriptStep.Assign -> {
                        if (step.name.isBlank()) {
                            errors += DefinitionValidationError("$stepPath.name", "must not be blank")
                        }
                        validateExpression(step.value, "$stepPath.value", definition, errors, warnings)
                    }
                    is ScriptStep.Return -> validateExpression(step.value, "$stepPath.value", definition, errors, warnings)
                    is ScriptStep.If -> {
                        validateExpression(step.condition, "$stepPath.condition", definition, errors, warnings)
                        checkSteps(step.thenSteps, "$stepPath.then")
                        checkSteps(step.elseSteps, "$stepPath.else")
                    }
                    is ScriptStep.Repeat -> {
                        if (step.count !in 0..32) {
                            errors += DefinitionValidationError("$stepPath.count", "must be 0..32")
                        }
                        checkSteps(step.steps, "$stepPath.steps")
                    }
                    is ScriptStep.Read,
                    is ScriptStep.Subscribe,
                    -> {
                        val transportType = definition.protocol.transport?.type
                        if (transportType == TransportType.RFCOMM ||
                            transportType == TransportType.L2CAP ||
                            transportType == TransportType.DUAL
                        ) {
                            errors += DefinitionValidationError(
                                stepPath,
                                "legacy GATT script operations are not available over ${transportType.name.lowercase()} transport",
                            )
                        }
                    }
                    is ScriptStep.SessionSend,
                    is ScriptStep.SessionRequest,
                    is ScriptStep.SessionWaitFor,
                    is ScriptStep.SessionOnFrame,
                    -> {
                        if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_SEGMENTED) {
                            errors += DefinitionValidationError(
                                stepPath,
                                "requires manifest.schemaVersion ${DefinitionSchema.VERSION_SEGMENTED}",
                            )
                        }
                        if (definition.protocol.transport == null) {
                            errors += DefinitionValidationError(
                                stepPath,
                                "requires protocol.transport",
                            )
                        }
                        val stepChannel = when (step) {
                            is ScriptStep.SessionSend -> step.channel
                            is ScriptStep.SessionWaitFor -> step.channel
                            is ScriptStep.SessionOnFrame -> step.channel
                            is ScriptStep.SessionRequest -> null
                        }
                        if (stepChannel != null) {
                            if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                                errors += DefinitionValidationError(
                                    "$stepPath.channel",
                                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                                )
                            } else if (stepChannel.isBlank()) {
                                errors += DefinitionValidationError("$stepPath.channel", "must not be blank")
                            } else if (stepChannel != DEFAULT_TRANSPORT_CHANNEL &&
                                definition.protocol.transport?.channels?.containsKey(stepChannel) != true
                            ) {
                                errors += DefinitionValidationError(
                                    "$stepPath.channel",
                                    "unknown transport channel '$stepChannel'",
                                )
                            } else if (stepChannel == DEFAULT_TRANSPORT_CHANNEL) {
                                defaultChannelUnavailableMessage(definition)?.let { message ->
                                    errors += DefinitionValidationError("$stepPath.channel", message)
                                }
                            }
                        } else if (step !is ScriptStep.SessionRequest) {
                            defaultChannelUnavailableMessage(definition)?.let { message ->
                                errors += DefinitionValidationError(stepPath, message)
                            }
                        }
                        when (step) {
                            is ScriptStep.SessionSend ->
                                validateExpression(step.value, "$stepPath.bytes", definition, errors, warnings)
                            is ScriptStep.SessionRequest -> {
                                if (step.endpoint !in definition.protocol.transactions) {
                                    errors += DefinitionValidationError(
                                        "$stepPath.request",
                                        "unknown endpoint '${step.endpoint}'",
                                    )
                                }
                                step.timeout?.let { timeout ->
                                    if (!timeout.isPositive() || timeout.inWholeMilliseconds > 60_000) {
                                        errors += DefinitionValidationError(
                                            "$stepPath.timeoutMs",
                                            "must be in 1..60000",
                                        )
                                    }
                                }
                                step.matcher?.let { matcher ->
                                    validatePacketMatcherBasic(matcher, "$stepPath.matcher", definition.manifest.schemaVersion, definition.protocol.framing?.segmented, errors)
                                    if (matcher.matchRequestSequence) {
                                        errors += DefinitionValidationError(
                                            "$stepPath.matcher.sequence",
                                            "cannot match a request sequence here",
                                        )
                                    }
                                }
                            }
                            is ScriptStep.SessionWaitFor -> {
                                if (!step.timeout.isPositive() || step.timeout.inWholeMilliseconds > 60_000) {
                                    errors += DefinitionValidationError(
                                        "$stepPath.timeoutMs",
                                        "must be in 1..60000",
                                    )
                                }
                                validatePacketMatcherBasic(step.matcher, "$stepPath.matcher", definition.manifest.schemaVersion, definition.protocol.framing?.segmented, errors)
                                if (step.matcher.matchRequestSequence) {
                                    errors += DefinitionValidationError(
                                        "$stepPath.matcher.sequence",
                                        "waitFor cannot match a request sequence",
                                    )
                                }
                            }
                            is ScriptStep.SessionOnFrame -> {
                                validatePacketMatcherBasic(step.matcher, "$stepPath.matcher", definition.manifest.schemaVersion, definition.protocol.framing?.segmented, errors)
                                if (step.matcher.matchRequestSequence) {
                                    errors += DefinitionValidationError(
                                        "$stepPath.matcher.sequence",
                                        "onFrame cannot match a request sequence",
                                    )
                                }
                                validateScriptProgram(step.program, "$stepPath.program", definition, errors, warnings, depth + 1)
                            }
                            else -> Unit
                        }
                    }
                    is ScriptStep.ExtensionExecute -> {
                        if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_SEGMENTED) {
                            errors += DefinitionValidationError(
                                stepPath,
                                "requires manifest.schemaVersion ${DefinitionSchema.VERSION_SEGMENTED}",
                            )
                        }
                        if (definition.protocol.transport == null) {
                            errors += DefinitionValidationError(
                                stepPath,
                                "requires protocol.transport",
                            )
                        }
                        val declaration = definition.manifest.extensions.firstOrNull { it.id == step.extensionId }
                        when {
                            declaration == null ->
                                errors += DefinitionValidationError(
                                    "$stepPath.extension",
                                    "unknown declared extension '${step.extensionId}'",
                                )
                            declaration.entry != step.entry ->
                                errors += DefinitionValidationError(
                                    "$stepPath.entry",
                                    "does not match manifest extension entry '${declaration.entry}'",
                                )
                        }
                        if (!step.timeout.isPositive() || step.timeout.inWholeMilliseconds > 60_000) {
                            errors += DefinitionValidationError(
                                "$stepPath.timeoutMs",
                                "must be in 1..60000",
                            )
                        }
                        validateExpression(step.input, "$stepPath.input", definition, errors, warnings)
                    }
                }
            }
        }
        checkSteps(program.steps, path)
    }

    private fun matchersPossiblyOverlap(left: PacketMatcherSpec, right: PacketMatcherSpec): Boolean {
        val leftCommands = left.commands + listOfNotNull(left.command)
        val rightCommands = right.commands + listOfNotNull(right.command)
        if (leftCommands.isNotEmpty() && rightCommands.isNotEmpty() &&
            leftCommands.intersect(rightCommands).isEmpty()
        ) {
            return false
        }
        if (left.sequence != null && right.sequence != null && left.sequence != right.sequence) return false
        if (left.payloadTypes.isNotEmpty() && right.payloadTypes.isNotEmpty() &&
            left.payloadTypes.intersect(right.payloadTypes).isEmpty()
        ) {
            return false
        }
        val leftPrefix = left.payloadPrefix
        val rightPrefix = right.payloadPrefix
        val shared = minOf(leftPrefix.size, rightPrefix.size)
        return leftPrefix.take(shared) == rightPrefix.take(shared)
    }

    private fun validateMelody(
        melody: MelodySectionDefinition,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        val manifest = definition.manifest
        val states = definition.states
        val isV6 = manifest.schemaVersion >= DefinitionSchema.VERSION_V6
        if (manifest.schemaVersion < DefinitionSchema.VERSION_MELODY) {
            errors += DefinitionValidationError(
                "melody",
                "requires manifest.schemaVersion ${DefinitionSchema.VERSION_MELODY}",
            )
        }
        val support = melody.support
        if (support.name.isBlank()) errors += DefinitionValidationError("melody.support.name", "must not be blank")
        if (support.brand?.isBlank() == true) errors += DefinitionValidationError("melody.support.brand", "must not be blank")
        if (support.mode != MelodySupportDefinition.MODE_BRIDGE) {
            errors += DefinitionValidationError(
                "melody.support.mode",
                "only '${MelodySupportDefinition.MODE_BRIDGE}' is supported, not '${support.mode}'",
            )
        }
        support.productId?.let { raw ->
            val normalized = MelodyProductId.normalizeOrNull(raw)
            when {
                normalized == null -> errors += DefinitionValidationError(
                    "melody.support.productId",
                    "must be a decimal integer or a 0x-prefixed hexadecimal string",
                )
                normalized != raw -> errors += DefinitionValidationError(
                    "melody.support.productId",
                    "must use the normalized decimal form '$normalized'",
                )
            }
        }
        if (support.productType < 0) errors += DefinitionValidationError("melody.support.productType", "must not be negative")
        support.uuid?.let { value ->
            runCatching { UUID.fromString(value) }
                .onFailure { errors += DefinitionValidationError("melody.support.uuid", "must be a UUID") }
        }
        if (support.templateWhitelist?.isBlank() == true) {
            errors += DefinitionValidationError("melody.support.templateWhitelist", "must not be blank")
        }
        // M5.4 (D-21/D-26): an optional host version range such as ">=17.6.3 <18". Absent means no
        // restriction; a declared range must parse, otherwise the runtime would silently ignore it.
        support.hostVersions?.let { spec ->
            if (MelodyHostVersions.parse(spec) == null) {
                errors += DefinitionValidationError(
                    MelodyHostVersions.FIELD,
                    "must be whitespace-separated version predicates such as '>=17.6.3 <18'",
                )
            }
        }
        // All three lists name official panel keys, so they share the blank / namespace guard
        // (HANDOFF_MELODY_M4_PLAN.md §3 M4.0 A-2).
        validateMelodyKeys(melody.panel.hideSections, "melody.panel.hideSections", errors)
        validateMelodyKeys(melody.panel.hideKeys, "melody.panel.hideKeys", errors)
        validateMelodyKeys(melody.panel.greyKeys, "melody.panel.greyKeys", errors)
        melody.bindings?.let { bindings ->
            if (!isV6) {
                errors += DefinitionValidationError(
                    "melody.bindings",
                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                )
            } else {
                validateMelodyBindings(bindings, definition, errors)
            }
        }
        validateMelodyAnc(melody.anc, melody.bindings, definition, errors, warnings)
        if (isV6 && (melody.anc.modes.isNotEmpty() || melody.anc.strength != null) && definition.melody?.bindings?.anc?.modeState.isNullOrBlank()) {
            warnings += DefinitionValidationError(
                "melody.bindings.anc",
                "v6 definitions with melody.anc should explicitly declare melody.bindings.anc.modeState",
            )
        }
    }

    private fun validateMelodyBindings(
        bindings: MelodyBindingsDefinition,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
    ) {
        fun checkStateType(stateKey: String?, path: String, allowedTypes: Set<StateDefinitionType>) {
            if (stateKey == null) return
            val state = definition.states[stateKey]
            if (state == null) {
                errors += DefinitionValidationError(path, "unknown state '$stateKey'")
            } else if (state.type !in allowedTypes) {
                errors += DefinitionValidationError(path, "state '$stateKey' must have type in ${allowedTypes.sorted()}")
            }
        }
        fun checkActionAndParam(actionId: String?, paramName: String?, actionPath: String, paramPath: String) {
            if (actionId == null && paramName == null) return
            if (actionId != null && actionId !in definition.actions) {
                errors += DefinitionValidationError(actionPath, "unknown action '$actionId'")
                return
            }
            if (paramName != null) {
                if (actionId == null) {
                    errors += DefinitionValidationError(paramPath, "requires matching action binding")
                } else {
                    val params = definition.actions.getValue(actionId).parameters
                    if (params.none { it.name == paramName }) {
                        errors += DefinitionValidationError(paramPath, "unknown parameter '$paramName' for action '$actionId'")
                    }
                }
            }
        }

        val numeric = setOf(StateDefinitionType.INTEGER, StateDefinitionType.NUMBER)
        bindings.battery?.let { b ->
            checkStateType(b.left, "melody.bindings.battery.left", numeric)
            checkStateType(b.right, "melody.bindings.battery.right", numeric)
            checkStateType(b.caseState, "melody.bindings.battery.case", numeric)
            checkStateType(b.leftCharging, "melody.bindings.battery.leftCharging", setOf(StateDefinitionType.BOOLEAN))
            checkStateType(b.rightCharging, "melody.bindings.battery.rightCharging", setOf(StateDefinitionType.BOOLEAN))
            checkStateType(b.caseCharging, "melody.bindings.battery.caseCharging", setOf(StateDefinitionType.BOOLEAN))
        }
        bindings.anc?.let { a ->
            checkStateType(a.modeState, "melody.bindings.anc.modeState", setOf(StateDefinitionType.ENUM))
            checkActionAndParam(a.modeAction, a.modeParam, "melody.bindings.anc.modeAction", "melody.bindings.anc.modeParam")
            checkStateType(a.levelState, "melody.bindings.anc.levelState", numeric + StateDefinitionType.ENUM)
            checkActionAndParam(a.levelAction, a.levelParam, "melody.bindings.anc.levelAction", "melody.bindings.anc.levelParam")
        }
        val wearTypes = setOf(StateDefinitionType.BOOLEAN, StateDefinitionType.INTEGER)
        bindings.wear?.let { w ->
            checkStateType(w.bothInEar, "melody.bindings.wear.bothInEar", wearTypes)
            checkStateType(w.leftInEar, "melody.bindings.wear.leftInEar", wearTypes)
            checkStateType(w.rightInEar, "melody.bindings.wear.rightInEar", wearTypes)
        }
        bindings.nativeRoutedStates.forEach { stateKey ->
            if (stateKey !in definition.states) {
                errors += DefinitionValidationError("melody.bindings.nativeRoutedStates", "unknown state '$stateKey'")
            }
        }
        bindings.nativeRoutedActions.forEach { actionId ->
            if (actionId !in definition.actions) {
                errors += DefinitionValidationError("melody.bindings.nativeRoutedActions", "unknown action '$actionId'")
            }
        }
    }

    /**
     * The `melody.anc` table (M4.3b D-11/D-12). An empty `modes` list is legal (the module derives
     * the table from the ANC enum state), but whatever is declared must be usable: a host render
     * version M4 knows, a positive `modeType`, a non-negative `protocolIndex`, a non-blank state and
     * no two rows claiming the same host `modeType`. [MelodyAncDefinition.strength] (D-15) becomes the
     * injected `childrenMode` list, so it must be non-empty, use host-renderable child `modeType`s,
     * have unique `protocolIndex`es that do not collide with the parent table, and be ordered by
     * increasing Definition `level`.
     */
    private fun validateMelodyAnc(
        anc: MelodyAncDefinition,
        bindings: MelodyBindingsDefinition?,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        val isV6 = definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6
        if (anc.uiVersion !in MelodyAncDefinition.UI_VERSIONS) {
            errors += DefinitionValidationError(
                "melody.anc.uiVersion",
                "must be one of ${MelodyAncDefinition.UI_VERSIONS.first}..${MelodyAncDefinition.UI_VERSIONS.last}",
            )
        }
        val boundModeKey = bindings?.anc?.modeState ?: "ancMode"
        val resolvedAncState = definition.states[boundModeKey]?.takeIf { it.type == StateDefinitionType.ENUM }
            ?: definition.states.values.firstOrNull { state ->
                state.type == StateDefinitionType.ENUM &&
                    state.effectiveEnumValues(definition.enums).keys.any {
                        it.lowercase() in setOf("off", "anc", "ambient", "wind")
                    }
            }
        val validAncEnumKeys = resolvedAncState?.effectiveEnumValues(definition.enums)?.keys.orEmpty()
        val seen = HashSet<Int>()
        anc.modes.forEachIndexed { index, mode ->
            val path = "melody.anc.modes[$index]"
            if (mode.modeType <= 0) errors += DefinitionValidationError("$path.modeType", "must be positive")
            if (mode.protocolIndex < 0) errors += DefinitionValidationError("$path.protocolIndex", "must not be negative")
            if (mode.state.isBlank()) errors += DefinitionValidationError("$path.state", "must not be blank")
            if (mode.label?.isBlank() == true) errors += DefinitionValidationError("$path.label", "must not be blank")
            if (!seen.add(mode.modeType)) {
                errors += DefinitionValidationError("$path.modeType", "duplicates an earlier modeType ${mode.modeType}")
            }
            if (mode.state.isNotBlank() && validAncEnumKeys.isNotEmpty() && mode.state !in validAncEnumKeys) {
                addStrict(
                    isV6,
                    "$path.state",
                    "unknown ANC enum value '${mode.state}'",
                    errors,
                    warnings,
                )
            }
            mode.visibleWhen?.let { expr ->
                if (!isV6) {
                    errors += DefinitionValidationError(
                        "$path.visibleWhen",
                        "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                    )
                }
                validateExpression(expr, "$path.visibleWhen", definition, errors, warnings)
            }
        }
        anc.strength?.let { strength -> validateMelodyAncStrength(strength, anc.modes, definition, errors, warnings) }
    }

    private fun validateMelodyAncStrength(
        strength: MelodyAncStrengthDefinition,
        modes: List<MelodyAncMode>,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        val states = definition.states
        val isV6 = definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6
        val path = "melody.anc.strength"
        val parentProtocolIndexes = modes.map { it.protocolIndex }.toSet()
        if (strength.state.isBlank()) {
            errors += DefinitionValidationError("$path.state", "must not be blank")
        } else {
            val stateDef = states[strength.state]
            if (stateDef == null) {
                addStrict(isV6, "$path.state", "unknown state '${strength.state}'", errors, warnings)
            } else if (stateDef.type != StateDefinitionType.INTEGER && stateDef.type != StateDefinitionType.NUMBER) {
                addStrict(isV6, "$path.state", "must reference an INTEGER or NUMBER state", errors, warnings)
            }
        }
        if (strength.action.isBlank()) {
            errors += DefinitionValidationError("$path.action", "must not be blank")
        } else if (strength.action !in definition.actions) {
            addStrict(isV6, "$path.action", "unknown action '${strength.action}'", errors, warnings)
        }
        if (strength.levels.isEmpty()) {
            errors += DefinitionValidationError("$path.levels", "must contain at least one position")
        }
        strength.levels.forEachIndexed { index, level ->
            val levelPath = "$path.levels[$index]"
            if (level.modeType !in MelodyAncStrengthLevel.HOST_MODE_TYPES) {
                errors += DefinitionValidationError(
                    "$levelPath.modeType",
                    "must be one of ${MelodyAncStrengthLevel.HOST_MODE_TYPES.sorted()} (Low/High/Auto/Moderate)",
                )
            }
            if (level.protocolIndex < 0) {
                errors += DefinitionValidationError("$levelPath.protocolIndex", "must not be negative")
            }
            if (index > 0 && level.level <= strength.levels[index - 1].level) {
                errors += DefinitionValidationError("$levelPath.level", "must be larger than the previous level")
            }
        }
        // The host writes/reads the child `protocolIndex`, so the parent and child tables share one
        // namespace; a collision would highlight or write the wrong row.
        val seenChildModeTypes = HashSet<Int>()
        val seenProtocolIndexes = HashSet<Int>()
        strength.levels.forEachIndexed { index, level ->
            val levelPath = "$path.levels[$index]"
            if (!seenChildModeTypes.add(level.modeType)) {
                errors += DefinitionValidationError("$levelPath.modeType", "duplicates an earlier position")
            }
            if (!seenProtocolIndexes.add(level.protocolIndex)) {
                errors += DefinitionValidationError("$levelPath.protocolIndex", "duplicates an earlier position")
            }
            if (parentProtocolIndexes.contains(level.protocolIndex)) {
                errors += DefinitionValidationError(
                    "$levelPath.protocolIndex",
                    "collides with a top-level mode protocolIndex",
                )
            }
        }
        // A level outside the referenced state's own range could never be matched by a live value, so
        // the projection would be dead on the device without any visible error.
        val state = states[strength.state]
        state?.min?.let { min ->
            if (strength.levels.any { it.level < min }) {
                errors += DefinitionValidationError("$path.levels", "must not be smaller than ${strength.state}.min ($min)")
            }
        }
        state?.max?.let { max ->
            if (strength.levels.any { it.level > max }) {
                errors += DefinitionValidationError("$path.levels", "must not be larger than ${strength.state}.max ($max)")
            }
        }
    }

    private fun validateMelodyKeys(
        keys: List<String>,
        path: String,
        errors: MutableList<DefinitionValidationError>,
    ) {
        keys.forEachIndexed { index, key ->
            when {
                key.isBlank() -> errors += DefinitionValidationError("$path[$index]", "must not be blank")
                key.startsWith(MelodyPanelDefinition.CUSTOM_KEY_PREFIX) -> errors += DefinitionValidationError(
                    "$path[$index]",
                    "must not target the '${MelodyPanelDefinition.CUSTOM_KEY_PREFIX}' namespace used by BtRemix rows",
                )
            }
        }
    }

    private fun validateArguments(
        action: ActionDefinition,
        transaction: TransactionDefinition,
        path: String,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
    ) {
        val message = transaction.requestMessage?.let { definition.protocol.messages[it] } ?: return
        val fields = message.fields.associateBy { it.name }
        action.arguments.keys.forEach { field ->
            if (field !in fields) {
                errors += DefinitionValidationError("$path.arguments.$field", "is not a field of message '${transaction.requestMessage}'")
            }
        }
        action.defaults.keys.forEach { field ->
            if (field !in fields) {
                errors += DefinitionValidationError("$path.defaults.$field", "is not a field of message '${transaction.requestMessage}'")
            }
        }
        fields.forEach { (fieldName, fieldDef) ->
            val covered = fieldName in action.arguments ||
                fieldName in action.defaults ||
                fieldName in transaction.defaultArguments ||
                fieldDef.defaultValue != null
            if (!covered) {
                errors += DefinitionValidationError("$path.arguments", "missing value for message field '$fieldName'")
            }
        }
    }

    private fun validateUuid(value: String?, path: String, errors: MutableList<DefinitionValidationError>) {
        if (value == null) {
            errors += DefinitionValidationError(path, "is required")
            return
        }
        runCatching { UUID.fromString(value) }
            .onFailure { errors += DefinitionValidationError(path, "must be a UUID") }
    }

    private fun validateFallbackChannels(
        channels: List<Int>,
        path: String,
        errors: MutableList<DefinitionValidationError>,
    ) {
        channels.forEachIndexed { index, channel ->
            if (channel !in RfcommTarget.MIN_CHANNEL..RfcommTarget.MAX_CHANNEL) {
                errors += DefinitionValidationError(
                    "$path[$index]",
                    "must be in ${RfcommTarget.MIN_CHANNEL}..${RfcommTarget.MAX_CHANNEL}",
                )
            }
        }
        channels.groupingBy { it }.eachCount()
            .filterValues { it > 1 }
            .keys
            .forEach { duplicate ->
                errors += DefinitionValidationError(path, "contains duplicate channel $duplicate")
            }
    }

    private fun defaultChannelUnavailableMessage(definition: LoadedDeviceDefinition): String? {
        val transport = definition.protocol.transport ?: return null
        if (transport.type == TransportType.DUAL) {
            return "default channel is not available; specify a declared channel"
        }
        if (transport.type == TransportType.GATT &&
            definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6 &&
            transport.characteristic == null &&
            transport.writeCharacteristic == null &&
            transport.notifyCharacteristic == null
        ) {
            return "default channel has no declared GATT characteristic"
        }
        return null
    }

    private fun supportsStreaming(definition: LoadedDeviceDefinition): Boolean =
        when (definition.protocol.transport?.type) {
            TransportType.RFCOMM,
            TransportType.L2CAP,
            TransportType.DUAL,
            -> true
            TransportType.GATT ->
                definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6 &&
                    definition.protocol.framing != null
            null -> false
        }

    private fun validateTransportChannel(
        channelName: String,
        channel: TransportChannelDefinition,
        parent: TransportDefinition,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
    ) {
        val path = "protocol.transport.channels.$channelName"
        if (channelName.isBlank()) {
            errors += DefinitionValidationError(path, "channel name must not be blank")
        }
        if (channelName == DEFAULT_TRANSPORT_CHANNEL) {
            errors += DefinitionValidationError(path, "channel name 'default' is reserved")
        }
        val effectiveType = when {
            parent.type == TransportType.DUAL -> {
                if (channel.type == null) {
                    errors += DefinitionValidationError("$path.type", "is required for channels of a dual transport")
                    return
                }
                if (channel.type == TransportType.DUAL) {
                    errors += DefinitionValidationError("$path.type", "channel type cannot be 'dual'")
                    return
                }
                channel.type
            }
            else -> {
                if (channel.type != null && channel.type != parent.type) {
                    errors += DefinitionValidationError("$path.type", "must match protocol.transport.type '${parent.type.name.lowercase()}'")
                }
                channel.type ?: parent.type
            }
        }
        val isHandoffPrimary = parent.type == TransportType.DUAL &&
            parent.dualMode == DualLifecycleMode.HANDOFF &&
            parent.primaryChannel == channelName
        when (effectiveType) {
            TransportType.GATT -> {
                if (parent.type == TransportType.DUAL && channel.service == null && parent.service.isBlank()) {
                    errors += DefinitionValidationError("$path.service", "is required for a dual gatt channel")
                } else {
                    channel.service?.let { validateUuid(it, "$path.service", errors) }
                }
                if (channel.characteristic != null && (channel.writeCharacteristic != null || channel.notifyCharacteristic != null)) {
                    errors += DefinitionValidationError(
                        "$path.characteristic",
                        "cannot be combined with 'writeCharacteristic' or 'notifyCharacteristic'",
                    )
                }
                channel.characteristic?.let { validateUuid(it, "$path.characteristic", errors) }
                channel.writeCharacteristic?.let { validateUuid(it, "$path.writeCharacteristic", errors) }
                channel.notifyCharacteristic?.let { validateUuid(it, "$path.notifyCharacteristic", errors) }
                if (channel.characteristic == null && channel.writeCharacteristic == null && channel.notifyCharacteristic == null) {
                    errors += DefinitionValidationError(
                        "$path.characteristic",
                        "channel requires 'characteristic' or 'writeCharacteristic'/'notifyCharacteristic'",
                    )
                }
                if (channel.fallbackChannels.isNotEmpty() || channel.psm != null) {
                    errors += DefinitionValidationError(path, "fallbackChannels/psm are not valid on a gatt channel")
                }
            }
            TransportType.RFCOMM -> {
                val hasDynamicRfcomm = isHandoffPrimary &&
                    (channel.dynamicServiceState != null || channel.dynamicChannelState != null)
                if (parent.type == TransportType.DUAL &&
                    channel.service == null &&
                    parent.service.isBlank() &&
                    channel.fallbackChannels.isEmpty() &&
                    !hasDynamicRfcomm
                ) {
                    errors += DefinitionValidationError("$path.service", "rfcomm channel requires 'service' or 'fallbackChannels'")
                } else {
                    channel.service?.let { validateUuid(it, "$path.service", errors) }
                }
                if (channel.characteristic != null || channel.writeCharacteristic != null || channel.notifyCharacteristic != null) {
                    errors += DefinitionValidationError("$path.characteristic", "is only valid for a gatt channel")
                }
                if (channel.psm != null) {
                    errors += DefinitionValidationError("$path.psm", "is only valid for an l2cap channel")
                }
                channel.fallbackServices.forEachIndexed { index, service ->
                    validateUuid(service, "$path.fallbackServices[$index]", errors)
                }
                validateFallbackChannels(channel.fallbackChannels, "$path.fallbackChannels", errors)
                if (!definition.manifest.requiresDriver && (channel.framing ?: definition.protocol.framing) == null) {
                    errors += DefinitionValidationError("$path.framing", "rfcomm channel requires channel or protocol framing")
                }
            }
            TransportType.L2CAP -> {
                if (channel.service != null) {
                    errors += DefinitionValidationError("$path.service", "must be omitted for an l2cap channel")
                }
                if (channel.characteristic != null || channel.writeCharacteristic != null || channel.notifyCharacteristic != null) {
                    errors += DefinitionValidationError("$path.characteristic", "is only valid for a gatt channel")
                }
                if (channel.fallbackChannels.isNotEmpty() || channel.fallbackServices.isNotEmpty()) {
                    errors += DefinitionValidationError(path, "fallbackServices/fallbackChannels are only valid for an rfcomm channel")
                }
                val hasDynamicPsm = isHandoffPrimary && channel.dynamicPsmState != null
                val psm = channel.psm
                if (psm == null && !hasDynamicPsm) {
                    errors += DefinitionValidationError("$path.psm", "is required for an l2cap channel")
                } else if (psm != null && psm !in L2capTarget.MIN_PSM..L2capTarget.MAX_PSM) {
                    errors += DefinitionValidationError(
                        "$path.psm",
                        "must be in ${L2capTarget.MIN_PSM}..${L2capTarget.MAX_PSM}",
                    )
                }
                if (!definition.manifest.requiresDriver && (channel.framing ?: definition.protocol.framing) == null) {
                    errors += DefinitionValidationError("$path.framing", "l2cap channel requires channel or protocol framing")
                }
            }
            TransportType.DUAL -> Unit
        }
        channel.framing?.let { channelFraming ->
            validateFramingConfig(channelFraming, definition, "$path.framing", errors)
        }
        channel.dynamicServiceState?.let { stateKey ->
            if (!isHandoffPrimary || effectiveType != TransportType.RFCOMM) {
                errors += DefinitionValidationError(
                    "$path.dynamicServiceState",
                    "is only valid on the primary rfcomm channel of a dual handoff transport",
                )
            } else {
                val state = definition.states[stateKey]
                if (state == null) {
                    errors += DefinitionValidationError("$path.dynamicServiceState", "unknown state '$stateKey'")
                } else if (state.type != StateDefinitionType.STRING) {
                    errors += DefinitionValidationError("$path.dynamicServiceState", "state '$stateKey' must have type 'string'")
                }
            }
        }
        channel.dynamicChannelState?.let { stateKey ->
            if (!isHandoffPrimary || effectiveType != TransportType.RFCOMM) {
                errors += DefinitionValidationError(
                    "$path.dynamicChannelState",
                    "is only valid on the primary rfcomm channel of a dual handoff transport",
                )
            } else {
                val state = definition.states[stateKey]
                if (state == null) {
                    errors += DefinitionValidationError("$path.dynamicChannelState", "unknown state '$stateKey'")
                } else if (state.type != StateDefinitionType.INTEGER) {
                    errors += DefinitionValidationError("$path.dynamicChannelState", "state '$stateKey' must have type 'integer'")
                }
            }
        }
        channel.dynamicPsmState?.let { stateKey ->
            if (!isHandoffPrimary || effectiveType != TransportType.L2CAP) {
                errors += DefinitionValidationError(
                    "$path.dynamicPsmState",
                    "is only valid on the primary l2cap channel of a dual handoff transport",
                )
            } else {
                val state = definition.states[stateKey]
                if (state == null) {
                    errors += DefinitionValidationError("$path.dynamicPsmState", "unknown state '$stateKey'")
                } else if (state.type != StateDefinitionType.INTEGER) {
                    errors += DefinitionValidationError("$path.dynamicPsmState", "state '$stateKey' must have type 'integer'")
                }
            }
        }
        channel.mtu?.let { mtu ->
            if (mtu !in 23..517) {
                errors += DefinitionValidationError("$path.mtu", "must be in 23..517")
            }
        }
        channel.maxWriteChunkBytes?.let { chunkBytes ->
            if (chunkBytes <= 0) {
                errors += DefinitionValidationError("$path.maxWriteChunkBytes", "must be positive")
            }
        }
    }

    private fun validateNotify(
        notify: NotifyDefinition,
        state: StateDefinition,
        definition: LoadedDeviceDefinition,
        path: String,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        val manifest = definition.manifest
        val transportType = definition.protocol.transport?.type
        val stream = supportsStreaming(definition)
        if (manifest.schemaVersion < DefinitionSchema.VERSION_DECLARATIVE) {
            errors += DefinitionValidationError("$path.notify", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_DECLARATIVE}")
        }
        if (notify.channel.isBlank()) {
            errors += DefinitionValidationError("$path.notify.channel", "must not be blank")
        } else if (notify.channel != DEFAULT_TRANSPORT_CHANNEL) {
            if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                errors += DefinitionValidationError(
                    "$path.notify.channel",
                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                )
            } else if (definition.protocol.transport?.channels?.containsKey(notify.channel) != true) {
                errors += DefinitionValidationError(
                    "$path.notify.channel",
                    "unknown transport channel '${notify.channel}'",
                )
            }
            if (notify.service != null || notify.characteristic != null) {
                errors += DefinitionValidationError(
                    "$path.notify.channel",
                    "cannot specify a non-default channel alongside 'service'/'characteristic'",
                )
            }
            if (notify.matcher == null && notify.payloadTypes.isEmpty()) {
                errors += DefinitionValidationError(
                    "$path.notify.matcher",
                    "is required when 'channel' is specified",
                )
            }
        } else if (notify.matcher != null || notify.payloadTypes.isNotEmpty()) {
            defaultChannelUnavailableMessage(definition)?.let { message ->
                errors += DefinitionValidationError("$path.notify.channel", message)
            }
        }
        notify.matcher?.let { matcher ->
            if (manifest.schemaVersion < DefinitionSchema.VERSION_SEGMENTED) {
                errors += DefinitionValidationError(
                    "$path.notify.matcher",
                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_SEGMENTED}",
                )
            }
            if (!stream) {
                errors += DefinitionValidationError(
                    "$path.notify.matcher",
                    "requires a streaming transport (rfcomm, l2cap, dual, or framed v6 gatt)",
                )
            }
            if (notify.payloadTypes.isNotEmpty()) {
                errors += DefinitionValidationError(
                    "$path.notify.matcher",
                    "cannot be combined with legacy 'payloadTypes'",
                )
            }
            if (notify.service != null || notify.characteristic != null) {
                errors += DefinitionValidationError(
                    "$path.notify.matcher",
                    "cannot be combined with 'service'/'characteristic'",
                )
            }
            validatePacketMatcherBasic(matcher, "$path.notify.matcher", manifest.schemaVersion, definition.protocol.framing?.segmented, errors)
        }
        if (notify.payloadTypes.isNotEmpty()) {
            if (manifest.schemaVersion < DefinitionSchema.VERSION_STREAM) {
                errors += DefinitionValidationError("$path.notify.payloadTypes", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_STREAM}")
            }
            if (manifest.schemaVersion >= DefinitionSchema.VERSION_V6) {
                errors += DefinitionValidationError(
                    "$path.notify.payloadTypes",
                    "top-level payloadType(s) is disallowed in v6; use matcher.payloadTypes",
                )
            }
            if (!stream) {
                errors += DefinitionValidationError(
                    "$path.notify.payloadTypes",
                    "requires a streaming transport (rfcomm, l2cap, dual, or framed v6 gatt)",
                )
            }
            if (notify.payloadTypes.any { it !in 0..0xff }) {
                errors += DefinitionValidationError("$path.notify.payloadTypes", "every payload type must fit UInt8")
            }
            if (notify.service != null || notify.characteristic != null) {
                errors += DefinitionValidationError(
                    "$path.notify.payloadTypes",
                    "cannot be combined with 'service'/'characteristic'; a byte stream has no characteristics",
                )
            }
        } else {
            val streamOnlyTransport = transportType == TransportType.RFCOMM ||
                transportType == TransportType.L2CAP ||
                transportType == TransportType.DUAL
            if (streamOnlyTransport && notify.matcher == null) {
                errors += DefinitionValidationError(
                    "$path.notify",
                    "a ${transportType?.name?.lowercase()} transport requires 'matcher' or 'payloadType'",
                )
            }
            if (notify.matcher == null && !streamOnlyTransport && notify.channel == DEFAULT_TRANSPORT_CHANNEL) {
                validateUuid(notify.service, "$path.notify.service", errors)
                validateUuid(notify.characteristic, "$path.notify.characteristic", errors)
            }
            if (notify.condition != null && notify.matcher == null) {
                errors += DefinitionValidationError("$path.notify.if", "requires 'payloadType'")
            }
        }
        if (notify.decode == null && state.type != StateDefinitionType.BYTES) {
            errors += DefinitionValidationError("$path.notify.decode", "is required unless the state type is bytes")
        }
        notify.tlv?.let { tlv ->
            validateTlvExtract(tlv, "$path.notify.tlv", definition, errors)
        }
        notify.message?.let { messageName ->
            if (manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
                errors += DefinitionValidationError("$path.notify.message", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
            } else if (messageName !in definition.protocol.messages) {
                errors += DefinitionValidationError("$path.notify.message", "unknown message '$messageName'")
            }
        }
        notify.condition?.let { condition ->
            validateExpression(condition, "$path.notify.if", definition, errors, warnings)
        }
        notify.decode?.let { decode ->
            validateExpression(decode, "$path.notify.decode", definition, errors, warnings)
        }
    }

    private fun validateFraming(
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
    ) {
        val framing = definition.protocol.framing
        val transport = definition.protocol.transport
        if (framing == null) {
            if (definition.manifest.requiresDriver) return
            if (transport?.type == TransportType.RFCOMM || transport?.type == TransportType.L2CAP) {
                errors += DefinitionValidationError(
                    "protocol.framing",
                    "is required for ${transport.type.name.lowercase()} transport",
                )
            }
            return
        }
        validateFramingConfig(framing, definition, "protocol.framing", errors)
        val framingAllowed = transport?.type == TransportType.RFCOMM ||
            transport?.type == TransportType.L2CAP ||
            transport?.type == TransportType.DUAL ||
            (definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6 && transport?.type == TransportType.GATT)
        if (!framingAllowed) {
            errors += DefinitionValidationError(
                "protocol.framing",
                "is only valid for an rfcomm, l2cap, dual, or v6 gatt transport",
            )
        }
    }

    private fun validateFramingConfig(
        framing: FramingDefinition,
        definition: LoadedDeviceDefinition,
        pathPrefix: String,
        errors: MutableList<DefinitionValidationError>,
    ) {
        if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_STREAM) {
            errors += DefinitionValidationError(pathPrefix, "requires manifest.schemaVersion ${DefinitionSchema.VERSION_STREAM}")
        }
        if (framing.codec !in com.Fusion.Btremix.protocol.api.StreamCodecRegistry.names) {
            errors += DefinitionValidationError(
                "$pathPrefix.codec",
                "unknown codec '${framing.codec}', supported ${com.Fusion.Btremix.protocol.api.StreamCodecRegistry.names.sorted()}",
            )
        }
        validateChecksum(framing, pathPrefix, errors)
        if (framing.splitter.normalized().function !in FrameSplitterRegistry.names) {
            errors += DefinitionValidationError(
                "$pathPrefix.splitter.function",
                "unknown splitter '${framing.splitter.function}', supported ${FrameSplitterRegistry.names.sorted()}",
            )
        }
        if (framing.splitter.maxFrameBytes <= 0) {
            errors += DefinitionValidationError(
                "$pathPrefix.splitter.maxFrameBytes",
                "must be positive",
            )
        }
        val v6 = definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6
        if (!framing.requireMagic && !v6) {
            errors += DefinitionValidationError(
                "$pathPrefix.requireMagic",
                "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
            )
        }
        if (framing.defaultStatusRule != null && !v6) {
            errors += DefinitionValidationError(
                "$pathPrefix.defaultStatusRule",
                "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
            )
        }
        framing.reassembly?.let { reassembly ->
            if (!v6) {
                errors += DefinitionValidationError(
                    "$pathPrefix.reassembly",
                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                )
            }
            validateReassemblySpec(reassembly, "$pathPrefix.reassembly", errors)
        }
        val segmented = framing.segmented
        if (segmented != null) {
            if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_SEGMENTED) {
                errors += DefinitionValidationError(
                    "$pathPrefix.request",
                    "segmented layouts require manifest.schemaVersion ${DefinitionSchema.VERSION_SEGMENTED}",
                )
            }
            if (framing.codec != "segmented") {
                errors += DefinitionValidationError(
                    "$pathPrefix.codec",
                    "must be 'segmented' when request/response layouts are declared",
                )
            }
            if (framing.splitter.normalized().function != FrameSplitterRegistry.LENGTH_PREFIXED) {
                errors += DefinitionValidationError(
                    "$pathPrefix.splitter.function",
                    "must be '${FrameSplitterRegistry.LENGTH_PREFIXED}' for segmented length-prefixed frames",
                )
            }
            val checksum = normalizedChecksum(framing)
            if (checksum != null && checksum.coverage != ChecksumCoverage.SEGMENTS) {
                errors += DefinitionValidationError(
                    "$pathPrefix.checksum.coverage",
                    "must be 'segments' for a segmented codec",
                )
            }
            if (segmented.inboundLayouts.isNotEmpty() && !v6) {
                errors += DefinitionValidationError(
                    "$pathPrefix.inbound",
                    "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                )
            }
            val checksumWidth = (checksum?.width ?: 0) / 8
            validateFrameLayout(
                layout = segmented.request,
                path = "$pathPrefix.request",
                checksumWidth = checksumWidth,
                maxFrameBytes = framing.splitter.maxFrameBytes,
                errors = errors,
                checksumOrder = checksum?.outputByteOrder,
                allowSequence16 = framing.allowSequence16,
                requireMagic = framing.requireMagic,
                schemaVersion = definition.manifest.schemaVersion,
            )
            if (segmented.inboundLayouts.isEmpty()) {
                validateFrameLayout(
                    layout = segmented.response,
                    path = "$pathPrefix.response",
                    checksumWidth = checksumWidth,
                    maxFrameBytes = framing.splitter.maxFrameBytes,
                    errors = errors,
                    checksumOrder = checksum?.outputByteOrder,
                    allowSequence16 = framing.allowSequence16,
                    requireMagic = framing.requireMagic,
                    schemaVersion = definition.manifest.schemaVersion,
                )
            } else {
                segmented.inboundLayouts.forEach { (layoutId, layout) ->
                    validateFrameLayout(
                        layout = layout,
                        path = "$pathPrefix.inbound.$layoutId",
                        checksumWidth = checksumWidth,
                        maxFrameBytes = framing.splitter.maxFrameBytes,
                        errors = errors,
                        checksumOrder = checksum?.outputByteOrder,
                        allowSequence16 = framing.allowSequence16,
                        requireMagic = framing.requireMagic,
                        schemaVersion = definition.manifest.schemaVersion,
                    )
                }
            }
        } else if (framing.codec == "segmented") {
            errors += DefinitionValidationError(
                "$pathPrefix.request",
                "is required for the segmented codec",
            )
        } else {
            if (framing.header == null || framing.header !in 0..0xff) {
                errors += DefinitionValidationError("$pathPrefix.header", "must fit UInt8")
            }
            if (framing.trailer == null || framing.trailer !in 0..0xff) {
                errors += DefinitionValidationError("$pathPrefix.trailer", "must fit UInt8")
            }
            normalizedChecksum(framing)?.let { checksum ->
                if (checksum.coverage != ChecksumCoverage.BODY) {
                    errors += DefinitionValidationError(
                        "$pathPrefix.checksum.coverage",
                        "must be 'body' for the legacy framed codec",
                    )
                }
            }
        }
        // The codec owns the shape of its own configuration: build the runtime spec here so a
        // malformed layout is rejected at validation time instead of at connection time.
        runCatching { framing.toSpec() }.onFailure { error ->
            errors += DefinitionValidationError(pathPrefix, error.message ?: "invalid framing configuration")
        }
    }

    private fun validateChecksum(
        framing: FramingDefinition,
        pathPrefix: String,
        errors: MutableList<DefinitionValidationError>,
    ) {
        val checksum = normalizedChecksum(framing, pathPrefix, errors) ?: return
        ChecksumRegistry.validate(checksum).forEach { error ->
            errors += DefinitionValidationError(
                "$pathPrefix.checksum.${error.parameter}",
                "checksum '${checksum.function}' ${error.message}",
            )
        }
    }

    private fun normalizedChecksum(
        framing: FramingDefinition,
        pathPrefix: String = "protocol.framing",
        errors: MutableList<DefinitionValidationError>? = null,
    ): ChecksumSpec? {
        framing.checksumSpec?.let { return it }
        val legacy = framing.checksum ?: return null
        return runCatching { ChecksumSpec.legacy(legacy) }.getOrElse { error ->
            errors?.add(
                DefinitionValidationError(
                    "$pathPrefix.checksum",
                    error.message ?: "invalid legacy checksum",
                ),
            )
            null
        }
    }

    private fun validateReassemblySpec(
        reassembly: ReassemblySpec,
        path: String,
        errors: MutableList<DefinitionValidationError>,
    ) {
        when (reassembly.mode) {
            ReassemblyMode.INDICATOR_BIT -> {
                if (reassembly.indicatorHeader.isNullOrBlank()) {
                    errors += DefinitionValidationError("$path.indicatorHeader", "is required for indicatorBit reassembly")
                }
            }
            ReassemblyMode.COUNT_AND_INDEX -> {
                if (reassembly.totalCountOffset == null || reassembly.totalCountOffset < 0) {
                    errors += DefinitionValidationError("$path.totalCountOffset", "must be a non-negative byte offset")
                }
                if (reassembly.indexOffset == null || reassembly.indexOffset < 0) {
                    errors += DefinitionValidationError("$path.indexOffset", "must be a non-negative byte offset")
                }
            }
        }
        if (reassembly.groupBy.isEmpty()) {
            errors += DefinitionValidationError("$path.groupBy", "must contain at least one field")
        }
    }

    private fun validateFrameLayout(
        layout: FrameLayoutSpec,
        path: String,
        checksumWidth: Int,
        maxFrameBytes: Int,
        errors: MutableList<DefinitionValidationError>,
        checksumOrder: com.Fusion.Btremix.protocol.api.Endianness? = null,
        allowSequence16: Boolean = false,
        requireMagic: Boolean = true,
        schemaVersion: Int = DefinitionSchema.VERSION_SEGMENTED,
    ) {
        if (schemaVersion < DefinitionSchema.VERSION_V6) {
            layout.segments.forEachIndexed { index, segment ->
                if (segment.role == FrameSegmentRole.STATUS || segment.capture) {
                    errors += DefinitionValidationError(
                        "$path.segments[$index]",
                        "status/capture segments require manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                    )
                }
            }
        }
        FrameLayoutRules.validate(
            layout = layout,
            checksumWidth = checksumWidth,
            checksumOrder = checksumOrder,
            allowSequence16 = allowSequence16,
            requireMagic = requireMagic,
        ).forEach { issue ->
            errors += DefinitionValidationError("$path.${issue.parameter}", issue.message)
        }
        val minimum = runCatching { layout.minimalBytes(checksumWidth) }.getOrNull()
        if (minimum == null) {
            errors += DefinitionValidationError(path, "layout cannot be resolved")
        } else if (minimum > maxFrameBytes) {
            errors += DefinitionValidationError(
                path,
                "minimum frame size $minimum exceeds maxFrameBytes $maxFrameBytes",
            )
        }
    }

    private fun validateCommandWidth(
        command: Int,
        layout: FrameLayoutSpec,
        path: String,
        errors: MutableList<DefinitionValidationError>,
    ) {
        val width = layout.commandWidthBytes ?: return
        val maximum = (1 shl (width * 8)) - 1
        if (command !in 0..maximum) {
            errors += DefinitionValidationError(path, "does not fit the ${width}-byte command segment")
        }
    }

    private fun validatePacketMatcher(
        matcher: PacketMatcherSpec,
        path: String,
        requestLayout: FrameLayoutSpec,
        responseLayout: FrameLayoutSpec,
        segmented: SegmentedFramingSpec? = null,
        schemaVersion: Int = DefinitionSchema.VERSION_V6,
        errors: MutableList<DefinitionValidationError>,
    ) {
        validatePacketMatcherBasic(matcher, path, schemaVersion, segmented, errors)
        val targetInbound = matcher.layoutId?.let { segmented?.inboundLayouts?.get(it) } ?: responseLayout
        if (matcher.matchRequestSequence && requestLayout.segment(FrameSegmentRole.SEQUENCE) == null) {
            errors += DefinitionValidationError("$path.sequence", "request layout has no sequence segment")
        }
        if ((matcher.matchRequestSequence || matcher.sequence != null) &&
            targetInbound.segment(FrameSegmentRole.SEQUENCE) == null
        ) {
            errors += DefinitionValidationError("$path.sequence", "response layout has no sequence segment")
        }
        matcher.command?.let { validateCommandWidth(it, targetInbound, "$path.command", errors) }
        matcher.commands.forEachIndexed { index, command ->
            validateCommandWidth(command, targetInbound, "$path.commands[$index]", errors)
        }
        if ((matcher.payloadPrefix.isNotEmpty() || matcher.payloadTypes.isNotEmpty()) &&
            targetInbound.segment(FrameSegmentRole.PAYLOAD) == null
        ) {
            errors += DefinitionValidationError("$path", "response layout has no payload segment")
        }
    }

    private fun validatePacketMatcherBasic(
        matcher: PacketMatcherSpec,
        path: String,
        schemaVersion: Int = DefinitionSchema.VERSION_V6,
        segmented: SegmentedFramingSpec? = null,
        errors: MutableList<DefinitionValidationError>,
    ) {
        if (matcher.command != null && matcher.command !in 0..MAX_COMMAND) {
            errors += DefinitionValidationError("$path.command", "must fit UInt24")
        }
        if (matcher.commands.any { it !in 0..MAX_COMMAND }) {
            errors += DefinitionValidationError("$path.commands", "every command must fit UInt24")
        }
        val maxSequence = if (schemaVersion >= DefinitionSchema.VERSION_V6) 0xffff else 0xff
        if (matcher.sequence != null && matcher.sequence !in 0..maxSequence) {
            errors += DefinitionValidationError(
                "$path.sequence",
                if (schemaVersion >= DefinitionSchema.VERSION_V6) "must fit UInt16" else "must fit UInt8",
            )
        }
        if (matcher.payloadTypes.any { it !in 0..0xff }) {
            errors += DefinitionValidationError("$path.payloadTypes", "every payload type must fit UInt8")
        }
        matcher.layoutId?.let { layoutId ->
            if (schemaVersion < DefinitionSchema.VERSION_V6) {
                errors += DefinitionValidationError("$path.layoutId", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
            } else if (layoutId.isBlank()) {
                errors += DefinitionValidationError("$path.layoutId", "must not be blank")
            } else if (segmented != null && segmented.inboundLayouts.isNotEmpty() && layoutId !in segmented.inboundLayouts) {
                errors += DefinitionValidationError(
                    "$path.layoutId",
                    "unknown inbound layout '$layoutId'; declared ${segmented.inboundLayouts.keys.sorted()}",
                )
            }
        }
        if (matcher.headers.isNotEmpty() && schemaVersion < DefinitionSchema.VERSION_V6) {
            errors += DefinitionValidationError("$path.headers", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
        }
    }

    fun requireValid(
        definition: LoadedDeviceDefinition,
        extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
        unknownKeyPaths: List<String> = emptyList(),
        usedLegacyInitializationKey: Boolean = false,
    ): LoadedDeviceDefinition {
        val errors = validate(
            definition = definition,
            extensionRegistry = extensionRegistry,
            unknownKeyPaths = unknownKeyPaths,
            usedLegacyInitializationKey = usedLegacyInitializationKey,
        )
        if (errors.isNotEmpty()) throw DefinitionValidationException(errors)
        return definition
    }

    private fun validateProtocolExtensions(
        manifest: DefinitionManifest,
        registry: ProtocolExtensionRegistry,
        errors: MutableList<DefinitionValidationError>,
    ) {
        if (manifest.extensions.isNotEmpty() && manifest.schemaVersion < DefinitionSchema.VERSION_SEGMENTED) {
            errors += DefinitionValidationError(
                "manifest.extensions",
                "requires manifest.schemaVersion ${DefinitionSchema.VERSION_SEGMENTED}",
            )
        }
        val seen = mutableSetOf<String>()
        manifest.extensions.forEachIndexed { index, declaration ->
            val path = "manifest.extensions[$index]"
            if (!Regex("[A-Za-z0-9][A-Za-z0-9._-]*").matches(declaration.id)) {
                errors += DefinitionValidationError(
                    "$path.id",
                    "must contain only letters, digits, '.', '_' or '-'",
                )
            }
            if (!seen.add(declaration.id)) {
                errors += DefinitionValidationError("$path.id", "duplicate extension '${declaration.id}'")
            }
            if (declaration.apiVersion <= 0) {
                errors += DefinitionValidationError("$path.apiVersion", "must be positive")
            }
            if (declaration.entry.isBlank()) {
                errors += DefinitionValidationError("$path.entry", "must not be blank")
            }
            if (declaration.config.isNotEmpty() &&
                manifest.schemaVersion < DefinitionSchema.VERSION_V6 &&
                declaration.apiVersion < 2
            ) {
                errors += DefinitionValidationError(
                    "$path.config",
                    "requires apiVersion 2 or manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
                )
            }
            val extension = registry.find(declaration.id)
            when {
                extension == null -> {
                    errors += DefinitionValidationError(
                        "$path.id",
                        "unsupported extension '${declaration.id}'; registered: " +
                            registry.all().map { it.id }.sorted(),
                    )
                    return@forEachIndexed
                }
                declaration.apiVersion !in extension.supportedApiVersions -> {
                    errors += DefinitionValidationError(
                        "$path.apiVersion",
                        "extension '${declaration.id}' supports API ${extension.supportedApiVersions.sorted()}, " +
                            "package declares ${declaration.apiVersion}",
                    )
                }
                declaration.entry !in extension.entries -> {
                    errors += DefinitionValidationError(
                        "$path.entry",
                        "extension '${declaration.id}' does not provide entry '${declaration.entry}'; " +
                            "available: ${extension.entries.sorted()}",
                    )
                }
            }
        }
    }

    private fun validateMatcher(
        matcher: DeviceMatchRule,
        path: String,
        schemaVersion: Int,
        errors: MutableList<DefinitionValidationError>,
        depth: Int = 0,
    ) {
        if (matcher.priority < 0) errors += DefinitionValidationError("$path.priority", "must not be negative")
        when (matcher) {
            is DeviceMatchRule.NameExact -> if (matcher.value.isBlank()) errors += DefinitionValidationError("$path.value", "must not be blank")
            is DeviceMatchRule.NamePrefix -> if (matcher.value.isBlank()) errors += DefinitionValidationError("$path.value", "must not be blank")
            is DeviceMatchRule.NameRegex -> runCatching { Regex(matcher.pattern) }
                .onFailure { errors += DefinitionValidationError("$path.value", "invalid regular expression") }
            is DeviceMatchRule.AddressRegex -> runCatching { Regex(matcher.pattern) }
                .onFailure { errors += DefinitionValidationError("$path.value", "invalid regular expression") }
            is DeviceMatchRule.ServiceUuid -> Unit
            is DeviceMatchRule.ManufacturerData -> Unit
            is DeviceMatchRule.BondedServiceUuid -> {
                if (schemaVersion < DefinitionSchema.VERSION_V6) {
                    errors += DefinitionValidationError(path, "bondedServiceUuid matcher requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
            }
            is DeviceMatchRule.DeviceId -> {
                if (schemaVersion < DefinitionSchema.VERSION_V6) {
                    errors += DefinitionValidationError(path, "deviceId matcher requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
            }
            is DeviceMatchRule.MacOui -> {
                if (schemaVersion < DefinitionSchema.VERSION_V6) {
                    errors += DefinitionValidationError(path, "macOui matcher requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (matcher.prefixes.isEmpty()) {
                    errors += DefinitionValidationError("$path.values", "must not be empty")
                } else {
                    matcher.prefixes.forEachIndexed { index, raw ->
                        val normalized = DeviceMatchRule.MacOui.normalizeOui(raw)
                        if (!OUI_HEX_REGEX.matches(normalized)) {
                            errors += DefinitionValidationError(
                                "$path.values[$index]",
                                "must be a 3-byte MAC OUI (6 hex digits, e.g. '88:C9:E8')",
                            )
                        }
                    }
                }
            }
            is DeviceMatchRule.AllOf -> {
                if (schemaVersion < DefinitionSchema.VERSION_V6) {
                    errors += DefinitionValidationError(path, "allOf matcher requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                if (depth > 4) {
                    errors += DefinitionValidationError("$path.rules", "allOf nesting exceeds 4")
                }
                if (matcher.rules.size < 2) {
                    errors += DefinitionValidationError("$path.rules", "allOf requires at least two rules")
                }
                matcher.rules.forEachIndexed { index, child ->
                    validateMatcher(child, "$path.rules[$index]", schemaVersion, errors, depth + 1)
                }
            }
        }
    }

    private val OUI_HEX_REGEX = Regex("[0-9A-F]{6}")

    private fun validateField(
        field: ProtocolFieldDefinition,
        path: String,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        val v6 = definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6
        if (field.name.isBlank()) errors += DefinitionValidationError("$path.name", "must not be blank")
        if (field.length != null && field.length < 0) errors += DefinitionValidationError("$path.length", "must not be negative")
        if (field.offset < 0) errors += DefinitionValidationError("$path.offset", "must not be negative")
        field.enumRef?.let { enumRef ->
            if (!v6) {
                errors += DefinitionValidationError("$path.enumRef", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
            } else if (enumRef !in definition.enums) {
                errors += DefinitionValidationError("$path.enumRef", "unknown enum '$enumRef'")
            }
        }
        field.defaultValue?.let { defaultExpr ->
            if (!v6) {
                errors += DefinitionValidationError("$path.default", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
            }
            validateExpression(defaultExpr, "$path.default", definition, errors, warnings)
        }
        when (field.type) {
            STRING, BYTES, SLICE -> if (field.length == null) errors += DefinitionValidationError("$path.length", "is required for ${field.type}")
            ENUM -> {
                val resolvedKeys = field.enumValues.keys.ifEmpty {
                    field.enumRef?.let { ref ->
                        definition.enums[ref]?.entries?.map { it.code }
                    }.orEmpty()
                }
                if (resolvedKeys.isEmpty()) {
                    errors += DefinitionValidationError("$path.enumValues", "must not be empty")
                }
                resolvedKeys.filterNot { it in 0..0xff }.forEach {
                    errors += DefinitionValidationError("$path.enumValues", "key $it must fit UInt8")
                }
            }
            BIT_FIELD -> if (field.mask == null || field.mask !in 1..0xff) errors += DefinitionValidationError("$path.mask", "must fit a non-zero UInt8 mask")
            CONCAT -> if (field.parts.isEmpty()) errors += DefinitionValidationError("$path.parts", "must not be empty")
            TLV_MAP -> {
                if (!v6) {
                    errors += DefinitionValidationError("$path.type", "tlvMap requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                val layoutName = field.tlvLayout
                if (layoutName.isNullOrBlank()) {
                    errors += DefinitionValidationError("$path.tlvLayout", "is required for TLV_MAP")
                } else if (layoutName !in definition.protocol.tlvLayouts) {
                    errors += DefinitionValidationError("$path.tlvLayout", "unknown TLV layout '$layoutName'")
                }
                field.tagSchemas.forEach { (tag, msgName) ->
                    if (msgName !in definition.protocol.messages) {
                        errors += DefinitionValidationError("$path.tagSchemas.$tag", "unknown message '$msgName'")
                    }
                }
            }
            else -> Unit
        }
        field.parts.forEachIndexed { index, part -> validateField(part, "$path.parts[$index]", definition, errors, warnings) }
    }

    private fun validateRange(min: Double?, max: Double?, step: Double?, path: String, errors: MutableList<DefinitionValidationError>) {
        if (min != null && max != null && min > max) errors += DefinitionValidationError(path, "min must not exceed max")
        if (step != null && step <= 0.0) errors += DefinitionValidationError("$path.step", "must be positive")
    }

    private fun matchesType(value: StateValue, type: StateDefinitionType): Boolean = when (type) {
        StateDefinitionType.BOOLEAN -> value is StateValue.BooleanValue
        StateDefinitionType.INTEGER -> value is StateValue.IntValue || value is StateValue.LongValue
        StateDefinitionType.NUMBER -> value is StateValue.IntValue || value is StateValue.LongValue || value is StateValue.FloatValue || value is StateValue.DoubleValue
        StateDefinitionType.STRING, StateDefinitionType.ENUM -> value is StateValue.StringValue
        StateDefinitionType.BYTES -> value is StateValue.BytesValue
    }

    private fun validateUi(
        nodes: List<UiNode>,
        path: String,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        val isV6 = definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6
        nodes.forEachIndexed { index, node ->
            val nodePath = "$path[$index]"
            fun checkState(key: String) { if (key !in definition.states) errors += DefinitionValidationError("$nodePath.state", "unknown state '$key'") }
            fun checkAction(id: String) { if (id !in definition.actions) errors += DefinitionValidationError("$nodePath.action", "unknown action '$id'") }
            node.visibleWhen?.let { expr ->
                if (!isV6) {
                    errors += DefinitionValidationError("$nodePath.visibleWhen", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                validateExpression(expr, "$nodePath.visibleWhen", definition, errors, warnings)
            }
            node.enabledWhen?.let { expr ->
                if (!isV6) {
                    errors += DefinitionValidationError("$nodePath.enabledWhen", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                }
                validateExpression(expr, "$nodePath.enabledWhen", definition, errors, warnings)
            }
            when (node) {
                is UiNode.Column -> validateUi(node.children, "$nodePath.children", definition, errors, warnings)
                is UiNode.Section -> {
                    if ((node.melodyPresentation != MelodySectionPresentation.INLINE || node.linkTarget != null) && !isV6) {
                        errors += DefinitionValidationError(nodePath, "melodyPresentation/linkTarget requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                    }
                    node.linkTarget?.let { target ->
                        if (target !in UiNode.Link.ALLOWED_TARGETS) {
                            errors += DefinitionValidationError("$nodePath.linkTarget", "must be one of ${UiNode.Link.ALLOWED_TARGETS.sorted()}")
                        }
                    }
                    validateUi(node.children, "$nodePath.children", definition, errors, warnings)
                }
                is UiNode.Text -> node.state?.let(::checkState)
                is UiNode.Value -> checkState(node.state)
                is UiNode.Switch -> { checkState(node.state); checkAction(node.action) }
                is UiNode.Equalizer -> {
                    if (node.bands.size !in 2..32 || node.bands.distinctBy { it.state }.size != node.bands.size) {
                        errors += DefinitionValidationError("$nodePath.bands", "expected 2 to 32 distinct bands")
                    }
                    val numeric = setOf(StateDefinitionType.INTEGER, StateDefinitionType.NUMBER)
                    node.bands.forEachIndexed { i, band ->
                        checkState(band.state)
                        checkAction(band.action)
                        val state = definition.states[band.state]
                        val param = definition.actions[band.action]?.parameters?.singleOrNull()
                        if (state?.type !in numeric || param?.type !in numeric ||
                            (state?.min ?: 0.0) >= (state?.max ?: 0.0) || state?.min == null || state.max == null) {
                            errors += DefinitionValidationError("$nodePath.bands[$i]", "expected numeric range and one numeric argument")
                        }
                    }
                    node.resetAction?.let { action ->
                        checkAction(action)
                        if (!definition.actions[action]?.parameters.isNullOrEmpty()) {
                            errors += DefinitionValidationError("$nodePath.resetAction", "reset action must take no arguments")
                        }
                    }
                }
                is UiNode.Slider -> { checkState(node.state); checkAction(node.action) }
                is UiNode.Button -> {
                    checkAction(node.action)
                    val actionDef = definition.actions[node.action]
                    if (actionDef != null && node.args.isNotEmpty()) {
                        node.args.forEach { (argName, argVal) ->
                            val param = actionDef.parameters.firstOrNull { it.name == argName }
                            if (param == null) {
                                addStrict(
                                    isV6,
                                    "$nodePath.args.$argName",
                                    "unknown parameter '$argName' for action '${node.action}'",
                                    errors,
                                    warnings,
                                )
                            } else if (!matchesType(argVal, param.type)) {
                                addStrict(
                                    isV6,
                                    "$nodePath.args.$argName",
                                    "value does not match ${param.type}",
                                    errors,
                                    warnings,
                                )
                            } else if (param.type == StateDefinitionType.ENUM && argVal is StateValue.StringValue) {
                                val keys = param.effectiveEnumValues(definition.enums).keys
                                if (keys.isNotEmpty() && argVal.value !in keys) {
                                    addStrict(
                                        isV6,
                                        "$nodePath.args.$argName",
                                        "unknown enum value '${argVal.value}'",
                                        errors,
                                        warnings,
                                    )
                                }
                            }
                        }
                    }
                }
                is UiNode.Segmented -> {
                    checkState(node.state)
                    checkAction(node.action)
                    val stateEnumKeys = definition.states[node.state]
                        ?.effectiveEnumValues(definition.enums)
                        ?.keys
                        .orEmpty()
                    if (node.options.isEmpty()) {
                        if (!isV6) {
                            errors += DefinitionValidationError("$nodePath.options", "must not be empty before schemaVersion ${DefinitionSchema.VERSION_V6}")
                        } else if (stateEnumKeys.isEmpty()) {
                            errors += DefinitionValidationError("$nodePath.options", "cannot be empty unless state '${node.state}' defines enum values or enumRef")
                        }
                    } else if (stateEnumKeys.isNotEmpty()) {
                        node.options.forEach { option ->
                            if (option !in stateEnumKeys) {
                                addStrict(
                                    isV6,
                                    "$nodePath.options",
                                    "unknown enum option '$option' for state '${node.state}'",
                                    errors,
                                    warnings,
                                )
                            }
                        }
                    }
                    if (node.optionGates.isNotEmpty()) {
                        if (!isV6) {
                            errors += DefinitionValidationError("$nodePath.optionFilter", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                        }
                        val validOptionKeys = node.options.ifEmpty { stateEnumKeys.toList() }.toSet()
                        node.optionGates.forEach { (optKey, expr) ->
                            if (validOptionKeys.isNotEmpty() && optKey !in validOptionKeys) {
                                errors += DefinitionValidationError("$nodePath.optionFilter.$optKey", "unknown option '$optKey'")
                            }
                            validateExpression(expr, "$nodePath.optionFilter.$optKey", definition, errors, warnings)
                        }
                    }
                }
                is UiNode.Progress -> {
                    checkState(node.state)
                    node.chargingState?.let { checkState(it) }
                }
                is UiNode.Link -> {
                    if (!isV6) {
                        errors += DefinitionValidationError(nodePath, "link UI node requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
                    }
                    if (node.title.isBlank()) {
                        errors += DefinitionValidationError("$nodePath.title", "must not be blank")
                    }
                    if (node.target !in UiNode.Link.ALLOWED_TARGETS) {
                        errors += DefinitionValidationError("$nodePath.target", "must be one of ${UiNode.Link.ALLOWED_TARGETS.sorted()}")
                    }
                    node.subtitleState?.let { stateKey ->
                        if (stateKey !in definition.states) {
                            errors += DefinitionValidationError("$nodePath.subtitleState", "unknown state '$stateKey'")
                        }
                    }
                }
            }
        }
    }

    private fun validateEnums(
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
    ) {
        if (definition.enums.isEmpty()) return
        if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
            errors += DefinitionValidationError("enums", "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
        }
        definition.enums.forEach { (id, enumDef) ->
            val path = "enums.$id"
            if (id.isBlank() || enumDef.id != id) {
                errors += DefinitionValidationError("$path.id", "must match enum map key")
            }
            if (enumDef.entries.isEmpty()) {
                errors += DefinitionValidationError(path, "must contain at least one entry")
                return@forEach
            }
            val keys = mutableSetOf<String>()
            val codes = mutableSetOf<Int>()
            enumDef.entries.forEachIndexed { index, entry ->
                val entryPath = "$path[$index]"
                if (entry.key.isBlank()) {
                    errors += DefinitionValidationError("$entryPath.key", "must not be blank")
                } else if (!keys.add(entry.key)) {
                    errors += DefinitionValidationError("$entryPath.key", "duplicate enum key '${entry.key}'")
                }
                if (!codes.add(entry.code)) {
                    errors += DefinitionValidationError("$entryPath.code", "duplicate enum code ${entry.code}")
                }
            }
        }
    }

    private fun validateTlvExtract(
        tlv: TlvExtractSpec,
        path: String,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
    ) {
        if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_V6) {
            errors += DefinitionValidationError(path, "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}")
        }
        if (tlv.layout.isBlank()) {
            errors += DefinitionValidationError("$path.layout", "must not be blank")
        } else if (tlv.layout !in definition.protocol.tlvLayouts) {
            errors += DefinitionValidationError("$path.layout", "unknown TLV layout '${tlv.layout}'")
        }
        if (tlv.tags.isEmpty()) {
            errors += DefinitionValidationError("$path.tags", "must not be empty")
        }
    }

    private fun validateInboundDecoders(
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        if (definition.protocol.inboundDecoders.isEmpty()) return
        val v6 = definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6
        if (!v6) {
            errors += DefinitionValidationError(
                "protocol.inboundDecoders",
                "requires manifest.schemaVersion ${DefinitionSchema.VERSION_V6}",
            )
        }
        definition.protocol.inboundDecoders.forEach { (key, decoder) ->
            val path = "protocol.inboundDecoders.$key"
            if (key.isBlank() || decoder.id != key) {
                errors += DefinitionValidationError("$path.id", "must match inboundDecoders map key")
            }
            if (!supportsStreaming(definition)) {
                errors += DefinitionValidationError(
                    path,
                    "requires a streaming transport (rfcomm, l2cap, dual, or framed v6 gatt)",
                )
            }
            if (decoder.channel.isBlank()) {
                errors += DefinitionValidationError("$path.channel", "must not be blank")
            } else if (decoder.channel != DEFAULT_TRANSPORT_CHANNEL) {
                if (definition.protocol.transport?.channels?.containsKey(decoder.channel) != true) {
                    errors += DefinitionValidationError("$path.channel", "unknown transport channel '${decoder.channel}'")
                }
            } else {
                defaultChannelUnavailableMessage(definition)?.let { message ->
                    errors += DefinitionValidationError("$path.channel", message)
                }
            }
            validatePacketMatcherBasic(
                matcher = decoder.matcher,
                path = "$path.matcher",
                schemaVersion = definition.manifest.schemaVersion,
                segmented = definition.protocol.framing?.segmented,
                errors = errors,
            )
            if (decoder.matcher.matchRequestSequence) {
                errors += DefinitionValidationError(
                    "$path.matcher.sequence",
                    "an inbound decoder cannot reference a request sequence",
                )
            }
            decoder.tlv?.let { tlv -> validateTlvExtract(tlv, "$path.tlv", definition, errors) }
            decoder.message?.let { messageName ->
                if (messageName !in definition.protocol.messages) {
                    errors += DefinitionValidationError("$path.message", "unknown message '$messageName'")
                }
            }
            decoder.condition?.let { condition ->
                validateExpression(condition, "$path.if", definition, errors, warnings)
            }
            if (decoder.writes.isEmpty()) {
                errors += DefinitionValidationError("$path.writes", "must declare at least one state write")
            } else {
                decoder.writes.forEach { (stateKey, expr) ->
                    if (stateKey !in definition.states) {
                        errors += DefinitionValidationError("$path.writes.$stateKey", "unknown state '$stateKey'")
                    }
                    validateExpression(expr, "$path.writes.$stateKey", definition, errors, warnings)
                }
            }
            decoder.skipWhen.forEach { (stateKey, expr) ->
                if (stateKey !in decoder.writes) {
                    errors += DefinitionValidationError(
                        "$path.skipWhen.$stateKey",
                        "skipWhen target '$stateKey' must also appear in writes",
                    )
                }
                validateExpression(expr, "$path.skipWhen.$stateKey", definition, errors, warnings)
            }
        }
    }

    private fun validateExpression(
        expression: ScriptExpression,
        path: String,
        definition: LoadedDeviceDefinition,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        if (expression.usesRuntimeApiV2() && definition.manifest.runtimeApi < DefinitionRuntimeApi.V2) {
            errors += DefinitionValidationError(
                path,
                "expression uses v2 features and requires manifest.runtimeApi ${DefinitionRuntimeApi.V2}",
            )
        }
        val refs = expression.collectStaticReferences()
        val isV6 = definition.manifest.schemaVersion >= DefinitionSchema.VERSION_V6
        refs.states.forEach { stateKey ->
            if (stateKey !in definition.states) {
                addStrict(isV6, path, "unknown state '$stateKey'", errors, warnings)
            }
        }
        refs.tlvLayouts.forEach { layout ->
            if (layout !in definition.protocol.tlvLayouts) {
                errors += DefinitionValidationError(path, "unknown TLV layout '$layout'")
            }
        }
        refs.enums.forEach { enumName ->
            if (enumName !in definition.enums) {
                errors += DefinitionValidationError(path, "unknown enum '$enumName'")
            }
        }
    }

    private fun addStrict(
        isV6: Boolean,
        path: String,
        message: String,
        errors: MutableList<DefinitionValidationError>,
        warnings: MutableList<DefinitionValidationError>,
    ) {
        val target = if (isV6) errors else warnings
        target += DefinitionValidationError(path, message)
    }
}
