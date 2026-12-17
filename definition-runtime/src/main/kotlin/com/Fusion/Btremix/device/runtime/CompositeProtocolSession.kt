package com.Fusion.Btremix.device.runtime

import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.transport.api.TransportState
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Multi-transport [ProtocolSession] aggregating one or more physical legs (GATT, RFCOMM, L2CAP)
 * behind a single [StateStore], [EventBus], lifecycle, and action registry.
 *
 * Used by `TransportType.DUAL` in both `CONCURRENT` (multiple required/optional legs active
 * simultaneously) and `HANDOFF` (bootstrap leg initializes and yields to primary leg) modes.
 */
class CompositeProtocolSession(
    override val device: BleDevice,
    private val clock: Clock = Clock.systemUTC(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ProtocolSession {
    private data class ManagedLeg(
        val name: String,
        val required: Boolean,
        val monitorJob: Job?,
        val eventJob: Job?,
        val closeLeg: suspend () -> Unit,
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val eventBus = EventBus(clock)
    private val stateImpl = InMemoryStateStore(clock)
    private val lifecycleImpl = MutableStateFlow<DeviceLifecycleState>(DeviceLifecycleState.Created)
    private val handlers = ConcurrentHashMap<String, DeviceActionHandler>()
    private val legs = ConcurrentHashMap<String, ManagedLeg>()
    private val actionMutex = Mutex()
    private val diagnostics = CopyOnWriteArrayList<InitializationDiagnostic>()
    @Volatile private var closed = false

    override val lifecycle: StateFlow<DeviceLifecycleState> = lifecycleImpl.asStateFlow()
    override val state: StateStore = stateImpl
    override val stateStore: StateStore = stateImpl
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

    /** Attaches a GATT [DeviceSession] leg; when [ownsSession] is true its GATT events are forwarded. */
    fun attachGattLeg(
        name: String,
        required: Boolean,
        session: DeviceSession,
        ownsSession: Boolean = true,
    ) {
        if (closed) return
        val monitorJob = scope.launch {
            session.lifecycle
                .filter { it is DeviceLifecycleState.Disconnected || it is DeviceLifecycleState.Error }
                .collectLatest { state ->
                    val errorMessage = (state as? DeviceLifecycleState.Error)?.error?.message
                    handleLegTerminated(name, required, errorMessage)
                }
        }
        val eventJob = if (ownsSession) {
            scope.launch {
                session.events.collect { event ->
                    when (event) {
                        is DeviceEvent.GattRead,
                        is DeviceEvent.GattWritten,
                        is DeviceEvent.NotificationReceived,
                        -> eventBus.emit(event)
                        else -> Unit
                    }
                }
            }
        } else {
            null
        }
        legs.put(
            name,
            ManagedLeg(
                name = name,
                required = required,
                monitorJob = monitorJob,
                eventJob = eventJob,
                closeLeg = { if (ownsSession) session.close() },
            ),
        )?.let { previous ->
            previous.monitorJob?.cancel()
            previous.eventJob?.cancel()
        }
    }

    /** Attaches a byte-stream leg (RFCOMM or L2CAP) monitored via [state]. */
    fun attachStreamLeg(
        name: String,
        required: Boolean,
        state: StateFlow<TransportState>,
        closeLeg: suspend () -> Unit,
    ) {
        if (closed) return
        val monitorJob = scope.launch {
            state
                .filter { it is TransportState.Disconnected || it is TransportState.Error }
                .collectLatest { transportState ->
                    val errorMessage = (transportState as? TransportState.Error)?.message
                    handleLegTerminated(name, required, errorMessage)
                }
        }
        legs.put(
            name,
            ManagedLeg(
                name = name,
                required = required,
                monitorJob = monitorJob,
                eventJob = null,
                closeLeg = closeLeg,
            ),
        )?.let { previous ->
            previous.monitorJob?.cancel()
            previous.eventJob?.cancel()
        }
    }

    /**
     * Detaches [name] from lifecycle supervision before closing it so intentional handoff teardown
     * does not trigger a composite-session disconnect.
     */
    suspend fun detachLeg(name: String, close: Boolean = true) {
        val removed = legs.remove(name) ?: return
        removed.monitorJob?.cancel()
        removed.eventJob?.cancel()
        if (close) {
            runCatching { removed.closeLeg() }
        }
    }

    suspend fun initializeForBinding() {
        transition(DeviceLifecycleState.Connected)
        transition(DeviceLifecycleState.Initializing)
    }

    override suspend fun beginInitialization() {
        if (closed || lifecycle.value == DeviceLifecycleState.Ready || lifecycle.value is DeviceLifecycleState.Error) return
        if (lifecycle.value == DeviceLifecycleState.Created) transition(DeviceLifecycleState.Connected)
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
        val snapshot = drainLegs()
        snapshot.forEach { leg ->
            leg.monitorJob?.cancel()
            leg.eventJob?.cancel()
        }
        snapshot.forEach { leg -> runCatching { leg.closeLeg() } }
        scope.cancel()
    }

    override fun recordInitializationFailure(diagnostic: InitializationDiagnostic) {
        diagnostics += diagnostic
    }

    override suspend fun reportError(error: RuntimeError) {
        eventBus.emit(DeviceEvent.Error(device.id, now(), error))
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

    override suspend fun close() {
        if (closed) return
        closed = true
        transition(DeviceLifecycleState.Disconnecting)
        val snapshot = drainLegs()
        snapshot.forEach { leg ->
            leg.monitorJob?.cancel()
            leg.eventJob?.cancel()
        }
        try {
            snapshot.forEach { leg -> runCatching { leg.closeLeg() } }
        } finally {
            transition(DeviceLifecycleState.Disconnected)
            scope.cancel()
        }
    }

    override suspend fun emitScriptEvent(name: String, value: StateValue) {
        require(name.isNotBlank())
        eventBus.emit(DeviceEvent.ScriptEmitted(device.id, now(), name, value))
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

    private suspend fun handleLegTerminated(
        name: String,
        required: Boolean,
        errorMessage: String?,
    ) {
        val removed = legs.remove(name) ?: return
        removed.eventJob?.cancel()
        if (!required) {
            runCatching { removed.closeLeg() }
            if (!closed) {
                reportError(
                    RuntimeError.ConnectionFailed(
                        errorMessage ?: "Optional transport channel '$name' disconnected",
                    ),
                )
            }
            return
        }
        if (closed) return
        closed = true
        val remaining = drainLegs()
        remaining.forEach { leg ->
            leg.monitorJob?.cancel()
            leg.eventJob?.cancel()
        }
        runCatching { removed.closeLeg() }
        remaining.forEach { leg -> runCatching { leg.closeLeg() } }
        if (errorMessage != null) {
            transition(DeviceLifecycleState.Error(RuntimeError.ConnectionFailed(errorMessage)))
        } else {
            transition(DeviceLifecycleState.Disconnected)
        }
        scope.cancel()
    }

    private fun drainLegs(): List<ManagedLeg> {
        val keys = legs.keys.toList()
        return keys.mapNotNull { legs.remove(it) }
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
