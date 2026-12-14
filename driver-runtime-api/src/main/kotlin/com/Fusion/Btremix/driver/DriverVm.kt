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
    const val MESSAGE_BYTES = 384 * 1024
    const val OPERATIONS = 256
}

class DriverFailure(val code: String, message: String = code) : Exception(message)

/** Commands have no references to framework objects and are revalidated in the host process. */
enum class Operation { SEND, SET, READY, FAIL, TIMER, CANCEL, LOG, REGISTER, RESULT }
data class DriverCommand(val op: Operation, val key: String = "", val value: String = "", val type: String = "")

fun interface DriverHostApi {
    suspend fun apply(commands: List<DriverCommand>)
}

/** Each instance is session-scoped. Only load accepts source. Events are UTF-8 JSON data. */
interface DriverVm : AutoCloseable {
    val failures: Flow<DriverFailure> get() = emptyFlow()
    suspend fun load(source: ByteArray): List<DriverCommand>
    suspend fun dispatch(event: ByteArray): List<DriverCommand>
}

fun interface DriverVmFactory {
    suspend fun open(): DriverVm
}
