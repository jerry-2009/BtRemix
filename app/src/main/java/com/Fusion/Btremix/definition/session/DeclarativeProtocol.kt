package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.definition.api.ActionDefinition
import com.Fusion.Btremix.definition.api.DefinitionProtocolFactory
import com.Fusion.Btremix.definition.api.InboundDecoderDefinition
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.MessageDefinition
import com.Fusion.Btremix.definition.api.NotifyDefinition
import com.Fusion.Btremix.definition.api.ProtocolFieldDefinition
import com.Fusion.Btremix.definition.api.ProtocolFieldType
import com.Fusion.Btremix.definition.api.StateDefinition
import com.Fusion.Btremix.definition.api.TlvExtractSpec
import com.Fusion.Btremix.definition.api.TransactionDefinition
import com.Fusion.Btremix.definition.api.expressionLookupContext
import com.Fusion.Btremix.definition.api.toStateValueMap
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.device.runtime.StateSource
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.api.EnumValue
import com.Fusion.Btremix.protocol.api.Field
import com.Fusion.Btremix.protocol.api.Message
import com.Fusion.Btremix.protocol.api.MessageSchema
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.PacketMatcherSpec
import com.Fusion.Btremix.protocol.api.TlvScanner
import com.Fusion.Btremix.scripting.api.ExpressionLookupContext
import com.Fusion.Btremix.scripting.api.ScriptExpression
import com.Fusion.Btremix.scripting.api.evaluateScriptExpression
import java.time.Clock

/**
 * Shared declarative-protocol plumbing used by both the GATT ([DefinitionBindings]) and the
 * byte-stream ([StreamDefinitionBindings]) binding paths.
 *
 * It owns the transport-independent parts: turning action arguments (with fallback defaults) into
 * a request message, decoding response messages and single/multi-state inbound frames (including TLV
 * extraction, structured message decoding, skip guards, and throttled decode diagnostics).
 */
internal class DeclarativeProtocolSupport(
    private val definition: LoadedDeviceDefinition,
    clock: Clock = Clock.systemUTC(),
    private val getState: suspend (String) -> StateValue?,
) {
    val factory: DefinitionProtocolFactory = definition.protocolFactory()
    val lookupContext: ExpressionLookupContext = definition.expressionLookupContext()
    val runtimeApi: Int = definition.manifest.runtimeApi
    val diagnostics: DecodeDiagnosticsRecorder = DecodeDiagnosticsRecorder(clock)

    fun schema(name: String, inbound: Boolean = false): MessageSchema = factory.schema(name, inbound)

    /** One matcher path for P2 notifications; legacy payload types become an equivalent descriptor. */
    fun matchesNotification(packet: Packet, notify: NotifyDefinition): Boolean {
        val matcher = notify.matcher ?: PacketMatcherSpec(payloadTypes = notify.payloadTypes)
        return matcher.matches(packet, requestSequence = null)
    }

    /** Matches an inbound multi-state decoder against an incoming [packet]. */
    fun matchesInboundDecoder(packet: Packet, decoder: InboundDecoderDefinition): Boolean =
        decoder.matcher.matches(packet, requestSequence = null)

    suspend fun buildMessage(action: ActionDefinition, messageName: String, input: DeviceAction): Message =
        buildMessage(
            action = action,
            transaction = action.transaction?.let { definition.protocol.transactions[it] },
            messageName = messageName,
            input = input,
        )

    suspend fun buildMessage(
        action: ActionDefinition,
        transaction: TransactionDefinition?,
        messageName: String,
        input: DeviceAction,
    ): Message {
        val schema = schema(messageName, inbound = false)
        val messageDefinition: MessageDefinition = definition.protocol.messages[messageName]
            ?: throw IllegalArgumentException("Unknown message '$messageName'")
        val values = messageDefinition.fields.associate { field ->
            val expression = action.arguments[field.name]
                ?: action.defaults[field.name]
                ?: transaction?.defaultArguments?.get(field.name)
                ?: field.defaultValue
                ?: throw IllegalArgumentException("Action '${action.id}' has no value for field '${field.name}'")
            val value = evaluateScriptExpression(
                expression = expression,
                args = input.args,
                variables = emptyMap(),
                getState = getState,
                lookupContext = lookupContext,
                runtimeApi = runtimeApi,
            )
            field.name to toFieldValue(field, value, action.id)
        }
        val builder = Message.builder()
        schema.fields.forEach { field ->
            @Suppress("UNCHECKED_CAST")
            builder.set(field as Field<Any>, values.getValue(field.name))
        }
        return builder.build()
    }

    fun decodeResponseMessage(transaction: TransactionDefinition, payload: ByteArray): StateValue.MapValue? {
        val messageName = transaction.responseMessage ?: return null
        return factory.codec(messageName, inbound = true).decode(payload).toStateValueMap()
    }

    /** Builds script variables for `action.result` on transaction success (`raw`, `response`, `msg`). */
    fun buildResponseVariables(
        transaction: TransactionDefinition,
        responsePayload: ByteArray,
    ): Map<String, StateValue> {
        val vars = linkedMapOf<String, StateValue>(
            RAW_VARIABLE to StateValue.BytesValue(responsePayload.clone()),
        )
        decodeResponseMessage(transaction, responsePayload)?.let { decoded ->
            vars[RESPONSE_VARIABLE] = decoded
            vars[MSG_VARIABLE] = decoded
        }
        return vars
    }

    /** Evaluates a single-state notification and commits/records diagnostics to [session]. */
    suspend fun processNotification(
        session: ProtocolSession,
        state: StateDefinition,
        notify: NotifyDefinition,
        bytes: ByteArray,
    ) {
        when (val outcome = decodeNotificationOutcome(state, notify, bytes)) {
            is DecodeOutcome.Decoded -> {
                outcome.values[state.key]?.let { value ->
                    session.state.set(state.key, value, StateSource.NOTIFICATION)
                }
            }
            is DecodeOutcome.Skipped -> Unit
            is DecodeOutcome.Failed -> publishFailure(session, outcome)
        }
    }

    /** Evaluates a multi-state inbound decoder and atomically commits batch state updates to [session]. */
    suspend fun processInboundDecoder(
        session: ProtocolSession,
        decoder: InboundDecoderDefinition,
        bytes: ByteArray,
    ) {
        when (val outcome = decodeInbound(decoder, bytes)) {
            is DecodeOutcome.Decoded -> {
                if (outcome.values.isNotEmpty()) {
                    session.state.setBatch(outcome.values, StateSource.NOTIFICATION)
                }
            }
            is DecodeOutcome.Skipped -> Unit
            is DecodeOutcome.Failed -> publishFailure(session, outcome)
        }
    }

    private suspend fun publishFailure(session: ProtocolSession, failed: DecodeOutcome.Failed) {
        val event = diagnostics.record(failed) ?: return
        session.emitDecodeDiagnostic(
            decoderId = event.decoderId,
            stateKey = event.stateKey,
            error = event.error,
            payloadPreview = event.payloadPreview,
            failureCount = event.totalFailureCount,
        )
    }

    suspend fun resultValue(
        action: ActionDefinition,
        input: DeviceAction,
        extraVariables: Map<String, StateValue> = emptyMap(),
    ): StateValue? {
        if (action.resultState == null) return null
        val expression = action.result
            ?: action.parameters.firstOrNull()?.let { ScriptExpression.Argument(it.name) }
            ?: return null
        return evaluateScriptExpression(
            expression = expression,
            args = input.args,
            variables = extraVariables,
            getState = getState,
            lookupContext = lookupContext,
            runtimeApi = runtimeApi,
        )
    }

    /**
     * Decodes a single-state notification payload and returns a [StateValue] on success, or `null`
     * when skipped or failed (recording failure diagnostics cleanly).
     */
    suspend fun decodeNotification(state: StateDefinition, notify: NotifyDefinition, bytes: ByteArray): StateValue? {
        return when (val outcome = decodeNotificationOutcome(state, notify, bytes)) {
            is DecodeOutcome.Decoded -> outcome.values[state.key]
            is DecodeOutcome.Skipped -> null
            is DecodeOutcome.Failed -> {
                diagnostics.record(outcome)
                null
            }
        }
    }

    /** Evaluates a single-state `notify` block and returns a structured [DecodeOutcome]. */
    suspend fun decodeNotificationOutcome(
        state: StateDefinition,
        notify: NotifyDefinition,
        bytes: ByteArray,
    ): DecodeOutcome = runDecodePipeline(
        decoderId = "notify:${state.key}",
        targetStateKey = state.key,
        bytes = bytes,
        tlv = notify.tlv,
        messageName = notify.message,
        condition = notify.condition,
        writes = mapOf(state.key to (notify.decode ?: ScriptExpression.Variable(RAW_VARIABLE))),
        skipWhen = emptyMap(),
    )

    /** Evaluates a multi-state [InboundDecoderDefinition] and returns a structured [DecodeOutcome]. */
    suspend fun decodeInbound(
        decoder: InboundDecoderDefinition,
        bytes: ByteArray,
    ): DecodeOutcome = runDecodePipeline(
        decoderId = decoder.id,
        targetStateKey = decoder.writes.keys.firstOrNull(),
        bytes = bytes,
        tlv = decoder.tlv,
        messageName = decoder.message,
        condition = decoder.condition,
        writes = decoder.writes,
        skipWhen = decoder.skipWhen,
    )

    private suspend fun runDecodePipeline(
        decoderId: String,
        targetStateKey: String?,
        bytes: ByteArray,
        tlv: TlvExtractSpec?,
        messageName: String?,
        condition: ScriptExpression?,
        writes: Map<String, ScriptExpression>,
        skipWhen: Map<String, ScriptExpression>,
    ): DecodeOutcome {
        var currentKey: String? = targetStateKey
        return try {
            val vars = linkedMapOf<String, StateValue>(
                RAW_VARIABLE to StateValue.BytesValue(bytes.clone()),
            )
            var messageInputBytes = bytes
            if (tlv != null) {
                val layoutSpec = definition.protocol.tlvLayouts[tlv.layout]
                    ?: throw IllegalArgumentException("Unknown TLV layout '${tlv.layout}'")
                val scanned = TlvScanner(layoutSpec).scan(bytes)
                val matchedEntry = tlv.tags.firstNotNullOfOrNull { tag ->
                    scanned[tag]?.let { value -> tag to value }
                } ?: return DecodeOutcome.Skipped(DecodeSkipReason.TAG_NOT_FOUND)
                vars[TLV_TAG_VARIABLE] = StateValue.IntValue(matchedEntry.first)
                vars[TLV_VALUE_VARIABLE] = StateValue.BytesValue(matchedEntry.second.clone())
                messageInputBytes = matchedEntry.second
            }
            if (messageName != null) {
                val decoded = factory.codec(messageName, inbound = true)
                    .decode(messageInputBytes)
                    .toStateValueMap()
                vars[MSG_VARIABLE] = decoded
            }
            if (condition != null) {
                val guard = evaluateScriptExpression(
                    expression = condition,
                    args = emptyMap(),
                    variables = vars,
                    getState = getState,
                    lookupContext = lookupContext,
                    runtimeApi = runtimeApi,
                )
                val matches = (guard as? StateValue.BooleanValue)?.value
                    ?: throw IllegalArgumentException("Decoder '$decoderId' guard must evaluate to a boolean")
                if (!matches) return DecodeOutcome.Skipped(DecodeSkipReason.GUARD_FALSE)
            }
            val output = LinkedHashMap<String, StateValue>(writes.size)
            for ((stateKey, writeExpr) in writes) {
                currentKey = stateKey
                val skipExpr = skipWhen[stateKey]
                if (skipExpr != null) {
                    val skipVal = evaluateScriptExpression(
                        expression = skipExpr,
                        args = emptyMap(),
                        variables = vars,
                        getState = getState,
                        lookupContext = lookupContext,
                        runtimeApi = runtimeApi,
                    )
                    val shouldSkip = (skipVal as? StateValue.BooleanValue)?.value
                        ?: throw IllegalArgumentException("Decoder '$decoderId' skipWhen for '$stateKey' must evaluate to a boolean")
                    if (shouldSkip) continue
                }
                output[stateKey] = evaluateScriptExpression(
                    expression = writeExpr,
                    args = emptyMap(),
                    variables = vars,
                    getState = getState,
                    lookupContext = lookupContext,
                    runtimeApi = runtimeApi,
                )
            }
            DecodeOutcome.Decoded(output)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            DecodeOutcome.Failed(
                decoderId = decoderId,
                stateKey = currentKey,
                error = error.message ?: error::class.simpleName ?: "Decode failed",
                payloadPreview = DecodeOutcome.preview(bytes),
            )
        }
    }

    private fun toFieldValue(field: ProtocolFieldDefinition, value: StateValue, actionId: String): Any = when (field.type) {
        ProtocolFieldType.UINT8,
        ProtocolFieldType.INT8,
        ProtocolFieldType.UINT16,
        ProtocolFieldType.INT16,
        ProtocolFieldType.INT32,
        ProtocolFieldType.BIT_FIELD,
        -> integer(value)
        ProtocolFieldType.UINT32 -> when (value) {
            is StateValue.IntValue -> value.value.toLong()
            is StateValue.LongValue -> value.value
            is StateValue.DoubleValue -> value.value.toLong()
            is StateValue.FloatValue -> value.value.toLong()
            else -> throw IllegalArgumentException("Action '$actionId' field '${field.name}' requires an integer")
        }
        ProtocolFieldType.FLOAT32 -> when (value) {
            is StateValue.IntValue -> value.value.toFloat()
            is StateValue.LongValue -> value.value.toFloat()
            is StateValue.FloatValue -> value.value
            is StateValue.DoubleValue -> value.value.toFloat()
            else -> throw IllegalArgumentException("Action '$actionId' field '${field.name}' requires a number")
        }
        ProtocolFieldType.BYTES,
        ProtocolFieldType.SLICE,
        ProtocolFieldType.CONCAT,
        -> (value as? StateValue.BytesValue)?.value
            ?: throw IllegalArgumentException("Action '$actionId' field '${field.name}' requires bytes")
        ProtocolFieldType.STRING -> (value as? StateValue.StringValue)?.value
            ?: throw IllegalArgumentException("Action '$actionId' field '${field.name}' requires a string")
        ProtocolFieldType.ENUM -> when (value) {
            is StateValue.StringValue -> enumValue(field, value.value, actionId)
            is StateValue.IntValue -> EnumValue(value.value, resolvedEnumMap(field)[value.value])
            is StateValue.LongValue -> EnumValue(value.value.toInt(), resolvedEnumMap(field)[value.value.toInt()])
            else -> throw IllegalArgumentException("Action '$actionId' field '${field.name}' requires an enum value")
        }
        ProtocolFieldType.TLV_MAP -> {
            val mapVal = (value as? StateValue.MapValue)?.value
                ?: throw IllegalArgumentException("Action '$actionId' field '${field.name}' requires a map for TLV_MAP")
            mapVal.entries.associate { (rawTag, item) ->
                val trimmed = rawTag.trim()
                val tag = if (trimmed.startsWith("0x", ignoreCase = true)) {
                    trimmed.substring(2).toIntOrNull(16)
                } else {
                    trimmed.toIntOrNull()
                } ?: throw IllegalArgumentException("Invalid TLV tag '$rawTag' for field '${field.name}'")
                val rawBytes = (item as? StateValue.BytesValue)?.value
                    ?: throw IllegalArgumentException("TLV entry '$rawTag' must be bytes")
                tag to rawBytes
            }
        }
    }

    private fun resolvedEnumMap(field: ProtocolFieldDefinition): Map<Int, String> =
        field.enumValues.ifEmpty {
            field.enumRef?.let { ref ->
                definition.enums[ref]?.entries?.associate { entry -> entry.code to entry.key }
            }.orEmpty()
        }

    private fun enumValue(field: ProtocolFieldDefinition, name: String, actionId: String): EnumValue {
        val table = resolvedEnumMap(field)
        val raw = table.entries.firstOrNull { it.value == name }?.key
            ?: name.toIntOrNull()
            ?: throw IllegalArgumentException(
                "Action '$actionId' field '${field.name}' value '$name' is not one of ${table.values}",
            )
        return EnumValue(raw, table[raw])
    }

    private fun integer(value: StateValue): Int = when (value) {
        is StateValue.IntValue -> value.value
        is StateValue.LongValue -> value.value.toInt()
        is StateValue.BooleanValue -> if (value.value) 1 else 0
        is StateValue.DoubleValue -> value.value.toInt()
        is StateValue.FloatValue -> value.value.toInt()
        is StateValue.StringValue -> value.value.toIntOrNull()
            ?: throw IllegalArgumentException("'${value.value}' is not an integer")
        else -> throw IllegalArgumentException("Value is not an integer")
    }

    companion object {
        const val RAW_VARIABLE = "raw"
        const val TLV_TAG_VARIABLE = "tlvTag"
        const val TLV_VALUE_VARIABLE = "tlvValue"
        const val MSG_VARIABLE = "msg"
        const val RESPONSE_VARIABLE = "response"
    }
}
