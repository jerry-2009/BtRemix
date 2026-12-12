package com.Fusion.Btremix.protocol.api

import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException

interface ProtocolTransport {
    suspend fun write(data: ByteArray)

    fun notifications(): Flow<ByteArray>
}

/** Optional extension of [ProtocolTransport] exposing already-decoded/reassembled [Packet]s. */
interface PacketProtocolTransport : ProtocolTransport {
    fun packets(): Flow<Packet>
}

interface SequenceGenerator {
    fun next(): Int
}

class IncrementingSequenceGenerator(start: Int = 0) : SequenceGenerator {
    private var value = (start - 1) and 0xff

    @Synchronized
    override fun next(): Int {
        value = (value + 1) and 0xff
        return value
    }
}

/**
 * Alternates between 0 and 1.
 *
 * Some byte-stream protocols expect the request sequence to toggle between two values rather than
 * increment; an incrementing counter would drift away from what the peer accepts.
 */
class TogglingSequenceGenerator(private var value: Int = 0) : SequenceGenerator {
    init {
        require(value in 0..1) { "Toggling sequence must start at 0 or 1" }
    }

    @Synchronized
    override fun next(): Int {
        val current = value
        value = 1 - value
        return current
    }
}

/** Rule determining whether a captured status header represents protocol success or error (v6+). */
data class StatusRuleSpec(
    val header: String = "status",
    val okValues: Set<Int> = setOf(0),
    val failFast: Boolean = true,
) {
    init {
        require(header.isNotBlank()) { "Status rule header must not be blank" }
        require(okValues.isNotEmpty()) { "Status rule okValues must not be empty" }
    }

    /** Returns the failing status code when [headers] contains a non-OK [header], or `null`. */
    fun failingCode(headers: Map<String, Int>): Int? {
        val code = headers[header] ?: return null
        return if (code in okValues) null else code
    }
}

data class TransactionRequest(
    val request: Packet,
    val expectedCommand: Int? = null,
    val timeout: Duration? = null,
    val retries: Int? = null,
    val matcher: ((Packet) -> Boolean)? = null,
    val matcherSpec: PacketMatcherSpec? = null,
    val statusRule: StatusRuleSpec? = null,
) {
    init {
        require(expectedCommand == null || expectedCommand in 0..MAX_COMMAND)
        require(timeout == null || timeout.isPositive()) { "Timeout must be positive" }
        require(retries == null || retries >= 0) { "Retries cannot be negative" }
    }
}

/**
 * Data-only response matcher shared by transactions and notifications.
 *
 * [command] requires one exact command while [commands] accepts any member of a set; when both are
 * declared, both predicates apply.
 * [matchRequestSequence] compares the response sequence with the sequence assigned to the current
 * request. [sequence] instead requires one literal value. [layoutId] and [headers] further
 * filter v6 segmented inbound frames. All declared predicates are ANDed.
 */
data class PacketMatcherSpec(
    val command: Int? = null,
    val commands: Set<Int> = emptySet(),
    val matchRequestSequence: Boolean = false,
    val sequence: Int? = null,
    val payloadPrefix: ByteArray = ByteArray(0),
    val payloadTypes: Set<Int> = emptySet(),
    val layoutId: String? = null,
    val headers: Map<String, Int> = emptyMap(),
) {
    init {
        require(command == null || command in 0..MAX_COMMAND) { "Matcher command must fit in 24 bits" }
        require(commands.all { it in 0..MAX_COMMAND }) { "Matcher commands must fit in 24 bits" }
        require(sequence == null || sequence in 0..0xffff) { "Matcher sequence must fit in UInt16" }
        require(!(matchRequestSequence && sequence != null)) {
            "Matcher cannot require both the request sequence and a literal sequence"
        }
        require(payloadTypes.all { it in 0..0xff }) { "Matcher payload types must fit in UInt8" }
    }

    fun matches(packet: Packet, requestSequence: Int?): Boolean =
        (command == null || packet.command == command) &&
            (commands.isEmpty() || packet.command in commands) &&
            (!matchRequestSequence || packet.sequence == requestSequence) &&
            (sequence == null || packet.sequence == sequence) &&
            (payloadPrefix.isEmpty() || packet.payload.startsWith(payloadPrefix)) &&
            (payloadTypes.isEmpty() || (packet.payload.firstOrNull()?.toInt()?.and(0xff) in payloadTypes)) &&
            (layoutId == null || packet.layoutId == layoutId) &&
            (headers.isEmpty() || headers.all { (k, v) -> packet.headers[k] == v })

    fun copyPayloadPrefix(): ByteArray = payloadPrefix.clone()

    override fun equals(other: Any?): Boolean = other is PacketMatcherSpec &&
        command == other.command &&
        commands == other.commands &&
        matchRequestSequence == other.matchRequestSequence &&
        sequence == other.sequence &&
        payloadPrefix.contentEquals(other.payloadPrefix) &&
        payloadTypes == other.payloadTypes &&
        layoutId == other.layoutId &&
        headers == other.headers

    override fun hashCode(): Int {
        var result = command ?: 0
        result = 31 * result + commands.hashCode()
        result = 31 * result + matchRequestSequence.hashCode()
        result = 31 * result + (sequence ?: 0)
        result = 31 * result + payloadPrefix.contentHashCode()
        result = 31 * result + payloadTypes.hashCode()
        result = 31 * result + (layoutId?.hashCode() ?: 0)
        result = 31 * result + headers.hashCode()
        return result
    }
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

sealed interface TransactionResult {
    data class Success(val response: Packet, val attempts: Int) : TransactionResult
    data class Failure(val error: TransactionError) : TransactionResult
}

sealed interface TransactionError {
    val message: String

    data class Timeout(val timeout: Duration, val attempts: Int) : TransactionError {
        override val message = "Timed out after $timeout"
    }

    data class InvalidPacket(val cause: Throwable) : TransactionError {
        override val message = "Invalid packet: ${cause.message ?: cause::class.simpleName}"
    }

    data class WriteFailed(val cause: Throwable) : TransactionError {
        override val message = "Packet write failed: ${cause.message ?: cause::class.simpleName}"
    }

    data object Disconnected : TransactionError {
        override val message = "Transport notification stream closed"
    }

    data class RetryExhausted(val last: TransactionError, val attempts: Int) : TransactionError {
        override val message = "Retries exhausted after $attempts attempts: ${last.message}"
    }

    data class ProtocolStatusError(
        val header: String,
        val statusCode: Int,
        val response: Packet,
    ) : TransactionError {
        override val message = "Protocol error status $header=0x${statusCode.toString(16)}"
    }
}

class TransactionRuntime(
    private val transport: ProtocolTransport,
    private val packetEncoder: PacketEncoder,
    private val packetDecoder: PacketDecoder,
    private val defaultTimeout: Duration = Duration.parse("2s"),
    private val defaultRetries: Int = 0,
    private val sequenceGenerator: SequenceGenerator = IncrementingSequenceGenerator(),
) {
    init {
        require(defaultTimeout.isPositive()) { "Default timeout must be positive" }
        require(defaultRetries >= 0) { "Default retries cannot be negative" }
    }

    suspend fun execute(request: TransactionRequest): TransactionResult {
        val sequence = request.request.sequence ?: sequenceGenerator.next()
        val packet = request.request.copy(sequence = sequence)
        val timeout = request.timeout ?: defaultTimeout
        val retries = request.retries ?: defaultRetries
        val matcher = request.matcher
            ?: request.matcherSpec?.let { spec -> { response: Packet -> spec.matches(response, packet.sequence) } }
            ?: { response ->
                (request.expectedCommand == null || response.command == request.expectedCommand) &&
                    (response.sequence == null || response.sequence == packet.sequence)
            }
        var lastError: TransactionError? = null

        repeat(retries + 1) { attemptIndex ->
            val attempt = attemptIndex + 1
            val result = runAttempt(packet, matcher, request.statusRule, timeout, attempt)
            if (result is TransactionResult.Success) return result
            val failure = (result as TransactionResult.Failure).error
            if (failure is TransactionError.ProtocolStatusError && request.statusRule?.failFast == true) {
                return result
            }
            lastError = failure
        }
        return TransactionResult.Failure(
            if (retries == 0) lastError!! else TransactionError.RetryExhausted(lastError!!, retries + 1),
        )
    }

    /** Writes [packet] once, assigning a sequence when the packet has none. */
    suspend fun send(packet: Packet) {
        val sequence = packet.sequence ?: sequenceGenerator.next()
        transport.write(packetEncoder.encode(packet.copy(sequence = sequence)))
    }

    private suspend fun runAttempt(
        packet: Packet,
        matcher: (Packet) -> Boolean,
        statusRule: StatusRuleSpec?,
        timeout: Duration,
        attempt: Int,
    ): TransactionResult = try {
        supervisorScope {
            val response = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(timeout) {
                    val incomingPackets = if (transport is PacketProtocolTransport) {
                        transport.packets()
                    } else {
                        transport.notifications().map { bytes ->
                            try {
                                packetDecoder.decode(bytes)
                            } catch (error: Exception) {
                                throw InvalidPacketException(error)
                            }
                        }
                    }
                    incomingPackets.first(matcher)
                }
            }
            try {
                transport.write(packetEncoder.encode(packet))
                val matched = response.await()
                val failingStatus = statusRule?.failingCode(matched.headers)
                if (failingStatus != null) {
                    TransactionResult.Failure(
                        TransactionError.ProtocolStatusError(
                            header = statusRule.header,
                            statusCode = failingStatus,
                            response = matched,
                        ),
                    )
                } else {
                    TransactionResult.Success(matched, attempt)
                }
            } catch (error: InvalidPacketException) {
                TransactionResult.Failure(TransactionError.InvalidPacket(error.cause ?: error))
            } catch (error: NoSuchElementException) {
                TransactionResult.Failure(TransactionError.Disconnected)
            } catch (error: TimeoutCancellationException) {
                TransactionResult.Failure(TransactionError.Timeout(timeout, attempt))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                TransactionResult.Failure(TransactionError.WriteFailed(error))
            } finally {
                response.cancel()
            }
        }
    } catch (error: TimeoutCancellationException) {
        TransactionResult.Failure(TransactionError.Timeout(timeout, attempt))
    }

    private class InvalidPacketException(cause: Throwable) : IllegalArgumentException(cause.message, cause)
}
