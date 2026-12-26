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

class DriverFailure(val code: String, message: String = code) : Exception(message)

/** Commands have no references to framework objects and are revalidated in the host process. */
enum class Operation { SEND, SET, READY, FAIL, TIMER, CANCEL, LOG, REGISTER, RESULT, COMPANION }
data class DriverCommand(val op: Operation, val key: String = "", val value: String = "", val type: String = "")

fun interface DriverHostApi {
    suspend fun apply(commands: List<DriverCommand>)
}

/** Each instance is session-scoped. Only load/loadBundle accept source. Events are UTF-8 JSON data. */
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
}
