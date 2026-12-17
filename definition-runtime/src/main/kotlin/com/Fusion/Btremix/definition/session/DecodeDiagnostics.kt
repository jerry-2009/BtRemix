package com.Fusion.Btremix.definition.session

import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class DecodeSkipReason {
    GUARD_FALSE,
    TAG_NOT_FOUND,
}

/** Structured outcome of evaluating a notification or multi-state inbound decoder. */
sealed interface DecodeOutcome {
    data class Decoded(val values: Map<String, com.Fusion.Btremix.device.runtime.StateValue>) : DecodeOutcome
    data class Skipped(val reason: DecodeSkipReason) : DecodeOutcome
    data class Failed(
        val decoderId: String,
        val stateKey: String?,
        val error: String,
        val payloadPreview: ByteArray,
    ) : DecodeOutcome {
        init {
            require(payloadPreview.size <= MAX_PREVIEW_BYTES) {
                "Payload preview must be at most $MAX_PREVIEW_BYTES bytes"
            }
        }

        override fun equals(other: Any?): Boolean = other is Failed &&
            decoderId == other.decoderId &&
            stateKey == other.stateKey &&
            error == other.error &&
            payloadPreview.contentEquals(other.payloadPreview)

        override fun hashCode(): Int {
            var result = decoderId.hashCode()
            result = 31 * result + (stateKey?.hashCode() ?: 0)
            result = 31 * result + error.hashCode()
            result = 31 * result + payloadPreview.contentHashCode()
            return result
        }
    }

    companion object {
        const val MAX_PREVIEW_BYTES: Int = 64

        fun preview(bytes: ByteArray): ByteArray =
            if (bytes.size <= MAX_PREVIEW_BYTES) bytes.clone() else bytes.copyOf(MAX_PREVIEW_BYTES)
    }
}

/** Throttled decode diagnostic captured during notification or inbound decoder execution. */
data class DecodeDiagnosticEvent(
    val timestamp: Instant,
    val decoderId: String,
    val stateKey: String?,
    val error: String,
    val payloadPreview: ByteArray,
    val failureCountForDecoder: Long,
    val totalFailureCount: Long,
) {
    override fun equals(other: Any?): Boolean = other is DecodeDiagnosticEvent &&
        timestamp == other.timestamp &&
        decoderId == other.decoderId &&
        stateKey == other.stateKey &&
        error == other.error &&
        failureCountForDecoder == other.failureCountForDecoder &&
        totalFailureCount == other.totalFailureCount &&
        payloadPreview.contentEquals(other.payloadPreview)

    override fun hashCode(): Int {
        var result = timestamp.hashCode()
        result = 31 * result + decoderId.hashCode()
        result = 31 * result + (stateKey?.hashCode() ?: 0)
        result = 31 * result + error.hashCode()
        result = 31 * result + failureCountForDecoder.hashCode()
        result = 31 * result + totalFailureCount.hashCode()
        result = 31 * result + payloadPreview.contentHashCode()
        return result
    }
}

/**
 * Counts inbound decode failures, keeps a bounded 64-entry ring buffer, and emits throttled
 * diagnostics (first 5 failures per decoderId, then 1 in every 50).
 */
class DecodeDiagnosticsRecorder(
    private val clock: Clock = Clock.systemUTC(),
) {
    val decodeFailureCount: AtomicLong = AtomicLong(0L)
    private val perDecoderCount = ConcurrentHashMap<String, AtomicLong>()
    private val ringLock = Any()
    private val ring = ArrayDeque<DecodeDiagnosticEvent>(RING_CAPACITY)
    private val eventsImpl = MutableSharedFlow<DecodeDiagnosticEvent>(extraBufferCapacity = RING_CAPACITY)

    val events: SharedFlow<DecodeDiagnosticEvent> = eventsImpl.asSharedFlow()

    fun recentEvents(): List<DecodeDiagnosticEvent> = synchronized(ringLock) { ring.toList() }

    /**
     * Records one [DecodeOutcome.Failed] outcome and returns the emitted [DecodeDiagnosticEvent],
     * or `null` when throttled.
     */
    fun record(failed: DecodeOutcome.Failed): DecodeDiagnosticEvent? {
        val total = decodeFailureCount.incrementAndGet()
        val countForDecoder = perDecoderCount.computeIfAbsent(failed.decoderId) { AtomicLong(0L) }
            .incrementAndGet()
        val shouldEmit = countForDecoder <= ALWAYS_REPORT_LIMIT ||
            ((countForDecoder - ALWAYS_REPORT_LIMIT) % THROTTLE_INTERVAL == 0L)
        if (!shouldEmit) return null

        val event = DecodeDiagnosticEvent(
            timestamp = clock.instant(),
            decoderId = failed.decoderId,
            stateKey = failed.stateKey,
            error = failed.error,
            payloadPreview = failed.payloadPreview.clone(),
            failureCountForDecoder = countForDecoder,
            totalFailureCount = total,
        )
        synchronized(ringLock) {
            if (ring.size == RING_CAPACITY) {
                ring.removeFirst()
            }
            ring.addLast(event)
        }
        eventsImpl.tryEmit(event)
        return event
    }

    companion object {
        const val RING_CAPACITY: Int = 64
        const val ALWAYS_REPORT_LIMIT: Long = 5L
        const val THROTTLE_INTERVAL: Long = 50L
    }
}
