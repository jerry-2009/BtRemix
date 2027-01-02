package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleException
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.json.JsonWriter.quote
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.device.runtime.RuntimeError
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.driver.DriverBinaryEvent
import com.Fusion.Btremix.driver.DriverCommand
import com.Fusion.Btremix.driver.DriverEventKind
import com.Fusion.Btremix.driver.DriverEventWire
import com.Fusion.Btremix.driver.DriverFailure
import com.Fusion.Btremix.driver.DriverFailureSeverity
import com.Fusion.Btremix.driver.DriverHostApi
import com.Fusion.Btremix.driver.DriverLimits
import com.Fusion.Btremix.driver.DriverLoadBundle
import com.Fusion.Btremix.driver.DriverTrustDomain
import com.Fusion.Btremix.driver.DriverVm
import com.Fusion.Btremix.driver.DriverVmFactory
import com.Fusion.Btremix.driver.DriverWireValue
import com.Fusion.Btremix.driver.Operation
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One serial event loop per session. Never hold the VM lock while waiting for a device reply. */
internal class ScriptDriverSessionBinder(
    private val session: ProtocolSession,
    private val definition: LoadedDeviceDefinition,
    private val io: DefinitionSessionIo,
    private val factory: DriverVmFactory,
    dispatcher: CoroutineDispatcher,
    private val trustDomain: DriverTrustDomain = DriverTrustDomain.Isolated(definition.id),
) : DriverHostApi {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val serial = Mutex()
    private val ready = CompletableDeferred<Unit>()
    private val stopped = AtomicBoolean()
    private val timers = mutableMapOf<Int, Job>()
    private val sequence = AtomicLong()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<ActionResult>>()
    private var vm: DriverVm? = null

    suspend fun start(source: ByteArray, timeoutMs: Long) =
        start(DriverLoadBundle(baseSource = source), timeoutMs)

    suspend fun start(bundle: DriverLoadBundle, timeoutMs: Long) {
        try {
            withTimeoutOrNull(timeoutMs) {
                serial.withLock {
                    check(!stopped.get())
                    val engine = factory.open(trustDomain)
                    vm = engine
                    scope.launch { engine.failures.collect { fail(it) } }
                    apply(engine.loadBundle(bundle))
                    apply(engine.dispatch(binaryEvent(DriverEventKind.CONNECT, text = session.device.name.orEmpty())))
                }
                scope.launch {
                    io.driverFrames.collect { (channel, bytes) ->
                        dispatchBinary(DriverEventKind.BYTES, channel = channel, payload = bytes)
                    }
                }
                ready.await()
                check(!stopped.get())
            } ?: throw DriverFailure("driver.timeout", "Driver did not become ready")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            val error = e.asDriverFailure()
            fail(error)
            throw error
        }
    }

    private fun binaryEvent(
        kind: DriverEventKind,
        channel: String = "",
        id: String = "",
        token: String = "",
        text: String = "",
        timerId: Int = 0,
        params: Map<String, StateValue> = emptyMap(),
        payload: ByteArray = ByteArray(0),
    ): ByteArray {
        val snapshot = session.state.entries.value.filterKeys { it in definition.states }.mapValues { it.value.value }
        return DriverEventWire.encode(
            DriverBinaryEvent(
                kind = kind,
                channel = channel,
                id = id,
                token = token,
                text = text,
                timerId = timerId,
                states = toDriverWireMap(snapshot),
                params = toDriverWireMap(params),
                payload = payload,
            ),
        )
    }

    private fun toDriverWireMap(entries: Map<String, StateValue>): Map<String, DriverWireValue> {
        if (entries.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, DriverWireValue>(entries.size)
        for ((k, v) in entries) {
            when (v) {
                is StateValue.BooleanValue -> out[k] = DriverWireValue.Bool(v.value)
                is StateValue.IntValue -> out[k] = DriverWireValue.Int32(v.value)
                is StateValue.LongValue -> out[k] = DriverWireValue.Int64(v.value)
                is StateValue.DoubleValue -> out[k] = DriverWireValue.Float64(v.value)
                is StateValue.FloatValue -> out[k] = DriverWireValue.Float64(v.value.toDouble())
                is StateValue.StringValue -> out[k] = DriverWireValue.Text(v.value)
                is StateValue.BytesValue -> out[k] = DriverWireValue.Bytes(v.value)
                else -> Unit
            }
        }
        return out
    }

    private suspend fun dispatchBinary(
        kind: DriverEventKind,
        channel: String = "",
        id: String = "",
        token: String = "",
        text: String = "",
        timerId: Int = 0,
        params: Map<String, StateValue> = emptyMap(),
        payload: ByteArray = ByteArray(0),
    ) {
        try {
            serial.withLock {
                if (stopped.get()) return
                val bytes = binaryEvent(kind, channel, id, token, text, timerId, params, payload)
                apply(checkNotNull(vm).dispatch(bytes))
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: DriverFailure) {
            if (error.severity == DriverFailureSeverity.RECOVERABLE) {
                session.emitDecodeDiagnostic("driver", error.code, error.message ?: error.code, byteArrayOf())
            } else {
                fail(error)
            }
        } catch (error: Exception) {
            fail(error.asDriverFailure())
        }
    }

    private suspend fun execute(action: DeviceAction): ActionResult {
        val token = sequence.incrementAndGet().toString()
        val result = CompletableDeferred<ActionResult>()
        pending[token] = result
        return try {
            if (stopped.get()) return ActionResult.Failure(RuntimeError.InvalidState("Driver is closed"))
            dispatchBinary(DriverEventKind.ACTION, id = action.id, token = token, params = action.args)
            withTimeoutOrNull(10_000) { result.await() }
                ?: ActionResult.Failure(RuntimeError.ActionFailed(action.id, "Driver action did not settle"))
        } finally {
            pending.remove(token)
        }
    }

    override suspend fun apply(commands: List<DriverCommand>) {
        require(commands.count { it.op == Operation.SEND } <= DriverLimits.SEND_COUNT)
        val updates = linkedMapOf<String, StateValue>()
        for (command in commands) {
            val (op, key, value, type) = command
            when (op) {
                Operation.SEND -> {
                    val raw = command.payloadBytes()
                    require(raw.size <= DriverLimits.SEND_BYTES)
                    try {
                        io.send(raw, key)
                    } catch (failure: BleException) {
                        val channel = definition.protocol.transport?.channels?.get(key)
                        val waitForReply = awaitGattNotification(
                            failure.error, definition.manifest.requires, channel?.type, channel?.withResponse,
                            definition.driverRef?.config, key, command.value,
                        )
                        if (!waitForReply) throw failure
                        // This is not an acknowledgement. The driver's reply timer still applies.
                        session.emitScriptEvent("driver.gattWriteError", StateValue.StringValue(failure.error.message.take(512)))
                    }
                }
                Operation.SET -> {
                    if (command.key !in definition.states) {
                        // Optional state from shared driver not declared by trimmed device pack: ignore.
                    } else {
                        val parsed = runCatching { stateValue(command) }.getOrNull()
                        if (parsed == null) {
                            session.emitDecodeDiagnostic("driver", key.take(128), "Invalid driver state", byteArrayOf())
                        } else {
                            updates[key] = parsed
                        }
                    }
                }
                Operation.REGISTER -> {
                    // Declarative actions were bound first. Skip undeclared or declaratively-overridden actions.
                    val overridden = key in definition.driverRef?.overrideActions.orEmpty()
                    if (key in definition.actions && !overridden) {
                        session.registerAction(key, ::execute)
                    }
                }
                Operation.FAIL -> throw DriverFailure("driver.fault", "${key.take(80)}: ${value.take(256)}")
                Operation.TIMER -> {
                    val id = key.toInt()
                    val ms = value.toLong()
                    require(ms >= 0 && timers.size < DriverLimits.TIMERS && id !in timers)
                    timers[id] = scope.launch {
                        delay(ms)
                        if (serial.withLock { timers.remove(id) != null }) {
                            dispatchBinary(DriverEventKind.TIMER, timerId = id)
                        }
                    }
                }
                Operation.CANCEL -> timers.remove(key.toInt())?.cancel()
                Operation.LOG -> {
                    require(key in setOf("info", "warn", "debug"))
                    session.emitScriptEvent("driver.$key", StateValue.StringValue(value.take(512)))
                }
                Operation.READY, Operation.RESULT -> Unit
            }
        }
        if (updates.isNotEmpty()) session.stateStore.setBatch(updates)
        // Make state changes visible before waking an action caller or publishing Ready.
        commands.forEach { command ->
            if (command.op == Operation.READY) ready.complete(Unit)
            if (command.op == Operation.RESULT) {
                pending[command.key]?.complete(
                    if (command.type == "ok") ActionResult.Success()
                    else ActionResult.Failure(RuntimeError.ActionFailed("driver", command.value.take(256))),
                )
            }
        }
    }

    private fun stateValue(command: DriverCommand): StateValue {
        val state = definition.states.getValue(command.key)
        val value = command.value
        return when (state.type) {
            StateDefinitionType.BOOLEAN -> {
                require(command.type == "boolean")
                StateValue.BooleanValue(value.toBooleanStrict())
            }
            StateDefinitionType.INTEGER, StateDefinitionType.NUMBER -> {
                require(command.type == "number")
                val n = value.toDouble()
                require(n.isFinite() && n >= (state.min ?: -Double.MAX_VALUE) && n <= (state.max ?: Double.MAX_VALUE))
                if (state.type == StateDefinitionType.INTEGER) StateValue.IntValue(value.toInt())
                else StateValue.DoubleValue(n)
            }
            StateDefinitionType.STRING, StateDefinitionType.ENUM -> {
                require(command.type == "string")
                if (state.type == StateDefinitionType.ENUM) require(value in state.effectiveEnumValues(definition.enums))
                StateValue.StringValue(value)
            }
            StateDefinitionType.BYTES -> {
                require(command.type == "bytes")
                StateValue.BytesValue(command.payloadBytes())
            }
        }
    }

    private fun Exception.asDriverFailure() = this as? DriverFailure
        ?: DriverFailure("driver.fault", "Driver host rejected ${javaClass.simpleName}").also { it.initCause(this) }

    private suspend fun fail(error: DriverFailure) {
        val failure = RuntimeError.DriverFailed(error.code, error.message ?: error.code)
        if (!stopped.compareAndSet(false, true)) return
        withContext(NonCancellable) {
            ready.completeExceptionally(error)
            pending.values.forEach { it.complete(ActionResult.Failure(failure)) }
            scope.cancel()
            vm?.close()
            session.reportError(failure)
            session.failInitialization(failure)
        }
    }

    suspend fun close() {
        if (!stopped.compareAndSet(false, true)) return
        withContext(NonCancellable) {
            scope.cancel()
            ready.completeExceptionally(DriverFailure("driver.fault", "Session closed"))
            pending.values.forEach { it.complete(ActionResult.Failure(RuntimeError.InvalidState("Session closed"))) }
            serial.withLock {
                vm?.let { engine ->
                    runCatching { engine.dispatch(binaryEvent(DriverEventKind.DISCONNECT)) }
                    engine.close()
                }
            }
        }
    }
}
