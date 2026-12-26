package com.Fusion.Btremix.device.runtime

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleConnectionPriority
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.core.bluetooth.api.ConnectionState
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Creates runtime sessions for already connected BLE devices. */
interface DeviceRuntime {
    suspend fun open(device: BleDevice, connection: BleConnection): DeviceSession

    /**
     * Opens only through service discovery. Definition wiring completes initialization and calls
     * [ProtocolSession.markReady], which keeps `Ready` from being observable before required steps.
     */
    suspend fun openForDefinitionBinding(device: BleDevice, connection: BleConnection): DeviceSession =
        open(device, connection)
}

/** Non-fatal initialization diagnostic retained on the live session. */
data class InitializationDiagnostic(
    val step: String,
    val required: Boolean,
    val error: RuntimeError,
)

/**
 * Transport-neutral view of a live device session.
 *
 * GATT sessions ([DeviceSession]) and classic-Bluetooth byte-stream sessions ([StreamDeviceSession])
 * both expose lifecycle, state, events and executable actions; only the transport below them
 * differs. Definition binding, the state store and the UI all build on this interface.
 */
interface ProtocolSession {
    val device: BleDevice
    val lifecycle: StateFlow<DeviceLifecycleState>
    val lifecycleState: StateFlow<DeviceLifecycleState>
        get() = lifecycle
    val state: StateStore
    val stateStore: StateStore
    val events: SharedFlow<DeviceEvent>
    val initializationDiagnostics: List<InitializationDiagnostic>
        get() = emptyList()

    suspend fun execute(action: DeviceAction): ActionResult

    suspend fun executeAction(action: DeviceAction): ActionResult = execute(action)

    /** Registers the handler used when [DeviceAction.id] matches [id]. */
    fun registerAction(id: String, handler: DeviceActionHandler)

    /** Starts the connected -> initializing transition for Definition-controlled startup. */
    suspend fun beginInitialization() = Unit

    /** Completes Definition startup; implementations ignore this while disconnected. */
    suspend fun markReady() = Unit

    /** Publishes a required initialization failure and tears down without overwriting `Error`. */
    suspend fun failInitialization(error: RuntimeError) = Unit

    fun recordInitializationFailure(diagnostic: InitializationDiagnostic) = Unit

    suspend fun emitScriptEvent(name: String, value: StateValue) = Unit

    suspend fun reportError(error: RuntimeError) = Unit

    suspend fun emitDecodeDiagnostic(
        decoderId: String,
        stateKey: String?,
        error: String,
        payloadPreview: ByteArray,
        failureCount: Long = 1,
    ) = Unit

    suspend fun close()
}

/** Runtime view of a BLE device after the BLE layer has established a connection. */
interface DeviceSession : ProtocolSession {
    val services: StateFlow<List<BleService>>
    val mtu: StateFlow<Int>
        get() = MutableStateFlow(BleConnection.DEFAULT_ATT_MTU)

    /** Generic BLE explorer operations kept behind the runtime session boundary. */
    suspend fun read(characteristic: BleCharacteristic): ByteArray

    suspend fun write(characteristic: BleCharacteristic, data: ByteArray, withResponse: Boolean = true)

    /** Bridges BLE notifications into the session event bus. */
    fun notifications(characteristic: BleCharacteristic): Flow<ByteArray>

    /** Bridges BLE notifications and invokes [onSubscribed] once the underlying subscription is ready. */
    fun notifications(
        characteristic: BleCharacteristic,
        onSubscribed: () -> Unit,
    ): Flow<ByteArray> = notifications(characteristic).onStart { onSubscribed() }

    suspend fun requestMtu(mtu: Int): Int = BleConnection.DEFAULT_ATT_MTU

    suspend fun readRssi(): Int? = null

    suspend fun readDescriptor(characteristic: BleCharacteristic, descriptorUuid: UUID): ByteArray? = null

    fun requestConnectionPriority(priority: BleConnectionPriority): Boolean = false

    override suspend fun emitScriptEvent(name: String, value: StateValue)
}

/** Default Phase 2 runtime implementation. */
class DefaultDeviceRuntime(
    private val clock: Clock = Clock.systemUTC(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val actionHandlers: Map<String, DeviceActionHandler> = emptyMap(),
) : DeviceRuntime {
    override suspend fun open(device: BleDevice, connection: BleConnection): DeviceSession {
        val session = DeviceSessionImpl(device, connection, clock, dispatcher)
        actionHandlers.forEach { (id, handler) -> session.registerAction(id, handler) }
        session.initialize()
        return session
    }

    override suspend fun openForDefinitionBinding(device: BleDevice, connection: BleConnection): DeviceSession {
        val session = DeviceSessionImpl(device, connection, clock, dispatcher)
        actionHandlers.forEach { (id, handler) -> session.registerAction(id, handler) }
        session.initializeForBinding()
        return session
    }
}

/** Alias retained as a concise production-facing name. */
typealias DeviceRuntimeImpl = DefaultDeviceRuntime

private class DeviceSessionImpl(
    override val device: BleDevice,
    private val connection: BleConnection,
    private val clock: Clock,
    dispatcher: CoroutineDispatcher,
) : DeviceSession {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val eventBus = EventBus(clock)
    private val stateImpl = InMemoryStateStore(clock)
    private val lifecycleImpl = MutableStateFlow<DeviceLifecycleState>(DeviceLifecycleState.Created)
    private val servicesImpl = MutableStateFlow<List<BleService>>(emptyList())
    private val handlers = ConcurrentHashMap<String, DeviceActionHandler>()
    private val actionMutex = Mutex()
    private val diagnostics = CopyOnWriteArrayList<InitializationDiagnostic>()
    private var connectionMonitor: Job? = null
    @Volatile private var closed = false

    override val lifecycle: StateFlow<DeviceLifecycleState> = lifecycleImpl.asStateFlow()
    override val state: StateStore = stateImpl
    override val stateStore: StateStore = stateImpl
    override val services: StateFlow<List<BleService>> = servicesImpl.asStateFlow()
    override val mtu: StateFlow<Int> get() = connection.mtu
    override val events: SharedFlow<DeviceEvent> = eventBus.events
    override val initializationDiagnostics: List<InitializationDiagnostic>
        get() = diagnostics.toList()

    init {
        scope.launch {
            stateImpl.changes.collect { change ->
                eventBus.emit(
                    DeviceEvent.StateChanged(
                        deviceId = device.id,
                        timestamp = change.entry.timestamp,
                        key = change.key,
                        oldValue = change.previous?.value,
                        newValue = change.entry.value,
                        entry = change.entry,
                    ),
                )
            }
        }
    }

    suspend fun initialize() {
        initializeForBinding()
        markReady()
    }

    suspend fun initializeForBinding() {
        transition(DeviceLifecycleState.Connected)
        transition(DeviceLifecycleState.Initializing)
        connectionMonitor = scope.launch {
            connection.state
                .filter { it is ConnectionState.Disconnected || it is ConnectionState.Error }
                .collectLatest { state ->
                    if (!closed) {
                        when (state) {
                            is ConnectionState.Error -> {
                                transition(DeviceLifecycleState.Error(RuntimeError.ConnectionFailed(state.error.message)))
                                closeAfterFailure(preserveLifecycle = true)
                            }
                            else -> {
                                transition(DeviceLifecycleState.Disconnected)
                                closeAfterFailure()
                            }
                        }
                    }
                }
        }

        try {
            servicesImpl.value = connection.discoverServices()
            if (closed) throw IllegalStateException("Device disconnected during initialization")
        } catch (cancelled: CancellationException) {
            closeAfterFailure(preserveLifecycle = true)
            throw cancelled
        } catch (error: Throwable) {
            transition(DeviceLifecycleState.Error(RuntimeError.InitializationFailed(error.message ?: "Device initialization failed")))
            closeAfterFailure(preserveLifecycle = true)
            throw error
        }
    }

    override suspend fun beginInitialization() {
        if (closed || lifecycle.value == DeviceLifecycleState.Ready || lifecycle.value is DeviceLifecycleState.Error) return
        if (lifecycle.value == DeviceLifecycleState.Created) {
            transition(DeviceLifecycleState.Connected)
        }
        transition(DeviceLifecycleState.Initializing)
    }

    override suspend fun markReady() {
        if (closed || lifecycle.value is DeviceLifecycleState.Error) return
        transition(DeviceLifecycleState.Ready)
        eventBus.emit(DeviceEvent.DeviceReady(device.id, now()))
    }

    override suspend fun failInitialization(error: RuntimeError) {
        if (closed) return
        closed = true
        transition(DeviceLifecycleState.Error(error))
        connectionMonitor?.cancel()
        runCatching { connection.disconnect() }
        scope.cancel()
    }

    override fun recordInitializationFailure(diagnostic: InitializationDiagnostic) {
        diagnostics += diagnostic
    }

    override suspend fun reportError(error: RuntimeError) {
        eventBus.emit(DeviceEvent.Error(device.id, now(), error))
    }

    override suspend fun emitDecodeDiagnostic(
        decoderId: String,
        stateKey: String?,
        error: String,
        payloadPreview: ByteArray,
        failureCount: Long,
    ) {
        eventBus.emit(
            DeviceEvent.DecodeDiagnostic(
                deviceId = device.id,
                timestamp = now(),
                decoderId = decoderId,
                stateKey = stateKey,
                error = error,
                payloadPreview = payloadPreview.clone(),
                failureCount = failureCount,
            ),
        )
    }

    override fun registerAction(id: String, handler: DeviceActionHandler) {
        require(id.isNotBlank()) { "Action id cannot be blank" }
        handlers[id] = handler
    }

    override suspend fun execute(action: DeviceAction): ActionResult = actionMutex.withLock {
        if (closed || lifecycle.value != DeviceLifecycleState.Ready) {
            val result = ActionResult.Failure(RuntimeError.InvalidState("Device is not ready"))
            eventBus.emit(DeviceEvent.ActionFailed(device.id, now(), action, result.error))
            return@withLock result
        }
        eventBus.emit(DeviceEvent.ActionStarted(device.id, now(), action))
        val handler = handlers[action.id]
        if (handler == null) {
            val result = ActionResult.Failure(RuntimeError.ActionNotFound(action.id))
            eventBus.emit(DeviceEvent.ActionFailed(device.id, now(), action, result.error))
            return@withLock result
        }
        try {
            val result = handler.handle(action)
            when (result) {
                is ActionResult.Success -> eventBus.emit(DeviceEvent.ActionCompleted(device.id, now(), action, result))
                is ActionResult.Failure -> eventBus.emit(DeviceEvent.ActionFailed(device.id, now(), action, result.error))
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val result = ActionResult.Failure(RuntimeError.ActionFailed(action.id, error.message ?: "Action failed", error))
            eventBus.emit(DeviceEvent.ActionFailed(device.id, now(), action, result.error))
            result
        }
    }

    override suspend fun read(characteristic: BleCharacteristic): ByteArray {
        val data = connection.read(characteristic)
        eventBus.emit(DeviceEvent.GattRead(device.id, now(), characteristic, data.clone()))
        return data
    }

    override suspend fun write(characteristic: BleCharacteristic, data: ByteArray, withResponse: Boolean) {
        connection.write(characteristic, data, withResponse)
        eventBus.emit(DeviceEvent.GattWritten(device.id, now(), characteristic, data.clone(), withResponse))
    }

    override fun notifications(characteristic: BleCharacteristic): Flow<ByteArray> =
        notifications(characteristic) {}

    override fun notifications(
        characteristic: BleCharacteristic,
        onSubscribed: () -> Unit,
    ): Flow<ByteArray> = flow {
        connection.notifications(characteristic, onSubscribed).collect { data ->
            val snapshot = data.clone()
            eventBus.emit(DeviceEvent.NotificationReceived(device.id, now(), characteristic, snapshot))
            emit(snapshot)
        }
    }

    override suspend fun requestMtu(mtu: Int): Int = connection.requestMtu(mtu)

    override suspend fun readRssi(): Int? = connection.readRssi()

    override suspend fun readDescriptor(characteristic: BleCharacteristic, descriptorUuid: UUID): ByteArray? =
        connection.readDescriptor(characteristic, descriptorUuid)

    override fun requestConnectionPriority(priority: BleConnectionPriority): Boolean =
        connection.requestConnectionPriority(priority)

    override suspend fun emitScriptEvent(name: String, value: StateValue) {
        require(name.isNotBlank())
        eventBus.emit(DeviceEvent.ScriptEmitted(device.id, now(), name, value))
    }

    override suspend fun close() {
        if (closed) return
        closed = true
        transition(DeviceLifecycleState.Disconnecting)
        connectionMonitor?.cancel()
        try {
            connection.disconnect()
        } finally {
            transition(DeviceLifecycleState.Disconnected)
            scope.cancel()
        }
    }

    private suspend fun closeAfterFailure(preserveLifecycle: Boolean = false) {
        if (closed) return
        closed = true
        connectionMonitor?.cancel()
        runCatching { connection.disconnect() }
        if (!preserveLifecycle) transition(DeviceLifecycleState.Disconnected)
        scope.cancel()
    }

    private suspend fun transition(next: DeviceLifecycleState) {
        val previous = lifecycleImpl.value
        if (previous == next) return
        lifecycleImpl.value = next
        eventBus.emit(DeviceEvent.LifecycleChanged(device.id, now(), previous, next))
        when (next) {
            DeviceLifecycleState.Connected -> eventBus.emit(DeviceEvent.DeviceConnected(device.id, now()))
            DeviceLifecycleState.Disconnected -> eventBus.emit(DeviceEvent.DeviceDisconnected(device.id, now()))
            is DeviceLifecycleState.Error -> eventBus.emit(DeviceEvent.Error(device.id, now(), next.error))
            else -> Unit
        }
    }

    private fun now(): Instant = clock.instant()
}
