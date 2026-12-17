package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.PacketMatcherSpec
import com.Fusion.Btremix.protocol.api.SessionIo
import com.Fusion.Btremix.protocol.api.SessionRequest
import com.Fusion.Btremix.protocol.api.TransactionResult
import com.Fusion.Btremix.protocol.extension.ControlledProtocolIo
import com.Fusion.Btremix.protocol.extension.ExtensionFrame
import com.Fusion.Btremix.protocol.extension.ExtensionFrameMatcher
import com.Fusion.Btremix.protocol.extension.ExtensionRequest
import com.Fusion.Btremix.protocol.extension.ExtensionResponse
import com.Fusion.Btremix.protocol.extension.ExtensionResult
import com.Fusion.Btremix.protocol.extension.ExtensionRuntime
import com.Fusion.Btremix.protocol.extension.ExtensionValue
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionException
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionInstance
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.protocol.extension.SessionFrameTransform
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * Session-scoped owner of declared first-party extension instances.
 *
 * Definitions can only select an explicitly registered implementation and entry. Instances receive
 * this class's narrow [ControlledProtocolIo] facade, never the owning Definition session, transport
 * or Android objects.
 */
class ProtocolExtensionSession internal constructor(
    private val definition: LoadedDeviceDefinition,
    registry: ProtocolExtensionRegistry,
    private val sessionIo: SessionIo,
    deviceHints: Map<String, ExtensionValue> = emptyMap(),
    private val onFrameTransform: ((SessionFrameTransform) -> Unit)? = null,
) : AutoCloseable {
    private val instances = linkedMapOf<String, ProtocolExtensionInstance>()
    private val transforms = Collections.synchronizedList(mutableListOf<SessionFrameTransform>())
    private val closed = AtomicBoolean(false)

    init {
        try {
            definition.manifest.extensions.forEach { declaration ->
                val extension = registry.find(declaration.id)
                    ?: throw ExtensionInvocationException(
                        "Extension '${declaration.id}' is not registered",
                    )
                if (declaration.apiVersion !in extension.supportedApiVersions) {
                    throw ExtensionInvocationException(
                        "Extension '${declaration.id}' supports API ${extension.supportedApiVersions.sorted()}, " +
                            "definition declares ${declaration.apiVersion}",
                    )
                }
                if (declaration.entry !in extension.entries) {
                    throw ExtensionInvocationException(
                        "Extension '${declaration.id}' does not provide entry '${declaration.entry}'",
                    )
                }
                instances[declaration.id] = extension.create(
                    ExtensionRuntime(
                        apiVersion = declaration.apiVersion,
                        config = declaration.config,
                        deviceHints = deviceHints,
                    ),
                )
            }
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    internal suspend fun execute(
        extensionId: String,
        entry: String,
        input: ByteArray,
        timeout: Duration,
    ): ByteArray = executeWithValues(extensionId, entry, input, timeout).first

    internal suspend fun executeWithValues(
        extensionId: String,
        entry: String,
        input: ByteArray,
        timeout: Duration,
    ): Pair<ByteArray, Map<String, StateValue>> {
        check(!closed.get()) { "Protocol extension session is closed" }
        val declaration = definition.manifest.extensions.firstOrNull { it.id == extensionId }
            ?: throw ExtensionInvocationException("Extension '$extensionId' is not declared by this definition")
        if (entry != declaration.entry) {
            throw ExtensionInvocationException(
                "Extension '$extensionId' entry '$entry' does not match declared entry '${declaration.entry}'",
            )
        }
        require(input.size <= MAX_BYTES) {
            "Extension input is ${input.size} bytes; hard limit is $MAX_BYTES"
        }
        val instance = instances[extensionId]
            ?: throw ExtensionInvocationException("Extension '$extensionId' has no live instance")
        try {
            val result = withTimeout(timeout) {
                instance.execute(entry, input.clone(), ControlledIo())
            }
            return when (result) {
                is ExtensionResult.Success -> {
                    val output = result.output.clone().also {
                        require(it.size <= MAX_BYTES) {
                            "Extension output is ${it.size} bytes; hard limit is $MAX_BYTES"
                        }
                    }
                    result.frameTransform?.let { transform ->
                        transforms += transform
                        onFrameTransform?.invoke(transform)
                    }
                    val mappedValues = result.values.mapValues { (_, value) -> value.toStateValue() }
                    output to mappedValues
                }
                is ExtensionResult.Failure -> throw ExtensionInvocationException(
                    "Extension '$extensionId' failed (${result.code}): ${result.message}",
                    result.cause,
                )
            }
        } catch (cancelled: CancellationException) {
            if (cancelled is TimeoutCancellationException) {
                throw ExtensionInvocationException(
                    "Extension '$extensionId' timed out after ${timeout.inWholeMilliseconds} ms",
                    cancelled,
                )
            }
            throw cancelled
        } catch (error: ExtensionInvocationException) {
            throw error
        } catch (error: Throwable) {
            throw ExtensionInvocationException(
                "Extension '$extensionId' threw ${error::class.simpleName}: ${error.message ?: "no message"}",
                error,
            )
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(transforms) {
            transforms.toList().asReversed().forEach { transform ->
                runCatching(transform::close)
            }
            transforms.clear()
        }
        instances.values.toList().asReversed().forEach { instance ->
            runCatching(instance::close)
        }
        instances.clear()
    }

    private inner class ControlledIo : ControlledProtocolIo {
        override val endpoints: Set<String> get() = sessionIo.endpoints

        override suspend fun send(bytes: ByteArray) {
            checkPayload(bytes)
            sessionIo.send(bytes.clone())
        }

        override suspend fun send(endpoint: String, payload: ByteArray?) {
            checkOpen()
            val transaction = transaction(endpoint)
            val packet = payload?.let {
                checkPayload(it)
                Packet(command = transaction.requestCommand, payload = it.clone())
            }
            sessionIo.send(SessionRequest(endpoint = endpoint, packet = packet))
        }

        override suspend fun request(request: ExtensionRequest): ExtensionResponse {
            checkOpen()
            val transaction = transaction(request.endpoint)
            val packet = request.payload?.let {
                checkPayload(it)
                Packet(command = transaction.requestCommand, payload = it.clone())
            }
            val result = sessionIo.request(
                SessionRequest(
                    endpoint = request.endpoint,
                    packet = packet,
                    timeout = request.timeout,
                    retries = request.retries,
                ),
            )
            return when (result) {
                is TransactionResult.Success -> ExtensionResponse(
                    command = result.response.command,
                    sequence = result.response.sequence,
                    payload = result.response.payload.clone(),
                )
                is TransactionResult.Failure -> throw ExtensionInvocationException(
                    "Controlled request '${request.endpoint}' failed: ${result.error.message}",
                    result.errorException(),
                )
            }
        }

        override suspend fun waitFor(
            matcher: ExtensionFrameMatcher,
            timeout: Duration,
        ): ExtensionFrame {
            checkOpen()
            val packet = sessionIo.waitFor(
                matcher = PacketMatcherSpec(
                    command = matcher.command,
                    sequence = matcher.sequence,
                    payloadPrefix = matcher.payloadPrefix.clone(),
                    payloadTypes = matcher.payloadTypes,
                ),
                timeout = timeout,
            )
            return ExtensionFrame(
                command = packet.command,
                sequence = packet.sequence,
                payload = packet.payload.clone(),
            )
        }

        private fun transaction(endpoint: String) =
            definition.protocol.transactions[endpoint]
                ?: throw ExtensionInvocationException(
                    "Controlled endpoint '$endpoint' is not declared; available: ${endpoints.sorted()}",
                )

        private fun checkPayload(payload: ByteArray) {
            require(payload.size <= MAX_BYTES) {
                "Controlled payload is ${payload.size} bytes; hard limit is $MAX_BYTES"
            }
        }

        private fun checkOpen() {
            check(!closed.get()) { "Protocol extension session is closed" }
        }
    }

    private companion object {
        const val MAX_BYTES = 4096
    }
}

internal class ExtensionInvocationException(
    message: String,
    cause: Throwable? = null,
) : ProtocolExtensionException(message, cause)

private fun TransactionResult.Failure.errorException(): Throwable {
    val err = error
    val cause = when (err) {
        is com.Fusion.Btremix.protocol.api.TransactionError.InvalidPacket -> err.cause
        is com.Fusion.Btremix.protocol.api.TransactionError.WriteFailed -> err.cause
        is com.Fusion.Btremix.protocol.api.TransactionError.RetryExhausted ->
            (err.last as? com.Fusion.Btremix.protocol.api.TransactionError.InvalidPacket)?.cause
                ?: (err.last as? com.Fusion.Btremix.protocol.api.TransactionError.WriteFailed)?.cause
        else -> null
    }
    return IllegalStateException(err.message, cause)
}

internal fun ExtensionValue.toStateValue(): StateValue = when (this) {
    is ExtensionValue.Bool -> StateValue.BooleanValue(value)
    is ExtensionValue.Int64 -> StateValue.LongValue(value)
    is ExtensionValue.Float64 -> StateValue.DoubleValue(value)
    is ExtensionValue.Text -> StateValue.StringValue(value)
    is ExtensionValue.Bytes -> StateValue.BytesValue(value.clone())
    is ExtensionValue.ListVal -> StateValue.ListValue(value.map { it.toStateValue() })
    is ExtensionValue.MapVal -> StateValue.MapValue(value.mapValues { (_, item) -> item.toStateValue() })
}
