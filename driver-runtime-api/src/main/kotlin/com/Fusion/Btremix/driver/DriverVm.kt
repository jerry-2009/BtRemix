package com.Fusion.Btremix.driver

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

object DriverLimits {
    const val HEAP = 4 * 1024 * 1024
    const val TIME_MS = 100
    const val SEND_BYTES = 4096
    const val SEND_COUNT = 32
    const val TIMERS = 16
    const val RANDOM_BYTES = 1024
    const val SCRIPT_BYTES = 256 * 1024
    const val CONFIG_BYTES = 32 * 1024
    const val OVERLAY_BYTES = 64 * 1024
    const val LOAD_BUNDLE_BYTES = 352 * 1024
    const val MESSAGE_BYTES = 384 * 1024
    const val OPERATIONS = 256
}

data class DriverLoadBundle(
    val baseSource: ByteArray,
    val configJson: ByteArray = "{}".encodeToByteArray(),
    val overlaySource: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DriverLoadBundle) return false
        if (!baseSource.contentEquals(other.baseSource)) return false
        if (!configJson.contentEquals(other.configJson)) return false
        if (overlaySource == null && other.overlaySource == null) return true
        if (overlaySource == null || other.overlaySource == null) return false
        return overlaySource.contentEquals(other.overlaySource)
    }

    override fun hashCode(): Int {
        var result = baseSource.contentHashCode()
        result = 31 * result + configJson.contentHashCode()
        result = 31 * result + (overlaySource?.contentHashCode() ?: 0)
        return result
    }
}

/** Severity classification separating transient business/crypto errors from fatal VM/quota faults. */
enum class DriverFailureSeverity { RECOVERABLE, FATAL }

class DriverFailure(
    val code: String,
    message: String = code,
    val severity: DriverFailureSeverity = DriverFailureSeverity.FATAL,
) : Exception(message)

/** Trust-domain routing key for isolated sandbox process pooling. */
sealed interface DriverTrustDomain {
    /** Built-in or verified shared driver: concurrent sessions may share one isolated process (separate JSRuntime per session). */
    data class BuiltInOrShared(val driverId: String) : DriverTrustDomain

    /** Unknown/third-party driver or unverified overlay: always gets a dedicated isolated process. */
    data class Isolated(val sessionKey: String) : DriverTrustDomain
}

/** Commands have no references to framework objects and are revalidated in the host process. */
enum class Operation { SEND, SET, READY, FAIL, TIMER, CANCEL, LOG, REGISTER, RESULT }

class DriverCommand(
    val op: Operation,
    val key: String = "",
    textValue: String = "",
    val type: String = "",
    val rawBytes: ByteArray? = null,
) {
    private val storedText: String = textValue

    /** Lazily hex-encodes [rawBytes] only when a legacy caller or test inspects `.value`. */
    val value: String
        get() = if (storedText.isEmpty() && rawBytes != null) rawBytes.toHexString() else storedText

    /** Zero-hex hot path for `Operation.SEND` and binary `Operation.SET`. */
    fun payloadBytes(): ByteArray = rawBytes ?: storedText.hexToByteArray()

    operator fun component1(): Operation = op
    operator fun component2(): String = key
    operator fun component3(): String = value
    operator fun component4(): String = type

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DriverCommand) return false
        if (op != other.op || key != other.key || type != other.type) return false
        if (rawBytes != null || other.rawBytes != null) {
            return payloadBytes().contentEquals(other.payloadBytes())
        }
        return storedText == other.storedText
    }

    override fun hashCode(): Int {
        var result = op.hashCode()
        result = 31 * result + key.hashCode()
        result = 31 * result + type.hashCode()
        result = 31 * result + (rawBytes?.contentHashCode() ?: storedText.hashCode())
        return result
    }

    override fun toString(): String = "DriverCommand(op=$op, key=$key, value=$value, type=$type)"
}

fun interface DriverHostApi {
    suspend fun apply(commands: List<DriverCommand>)
}

/** Each instance is session-scoped. Only load/loadBundle accept source. Events may be binary `BTEV` or UTF-8 JSON. */
interface DriverVm : AutoCloseable {
    val failures: Flow<DriverFailure> get() = emptyFlow()
    suspend fun load(source: ByteArray): List<DriverCommand>
    suspend fun loadBundle(bundle: DriverLoadBundle): List<DriverCommand> {
        val defaultConfig = bundle.configJson.isEmpty() || bundle.configJson.decodeToString().trim() == "{}"
        if (bundle.overlaySource == null && defaultConfig) {
            return load(bundle.baseSource)
        }
        throw UnsupportedOperationException("DriverVm does not support DriverLoadBundle")
    }
    suspend fun dispatch(event: ByteArray): List<DriverCommand>
}

fun interface DriverVmFactory {
    suspend fun open(): DriverVm
    suspend fun open(trustDomain: DriverTrustDomain): DriverVm = open()
}
