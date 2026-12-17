package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.definition.api.ActionDefinition
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.NotifyDefinition
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.DeviceSession
import com.Fusion.Btremix.device.runtime.RuntimeError
import com.Fusion.Btremix.device.runtime.StateSource
import com.Fusion.Btremix.protocol.api.SessionIo
import com.Fusion.Btremix.protocol.api.SessionRequest
import com.Fusion.Btremix.protocol.api.TransactionResult
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Bridges a Definition's declarative section onto a live session.
 *
 * Version 2 definitions can describe two bindings without a script:
 *
 * - `states.*.notify` keeps a **continuous** notification subscription that feeds the state store
 *   with [StateSource.NOTIFICATION];
 * - `actions.*.transaction` encodes the action arguments into a protocol message, runs the
 *   request/response transaction and stores the result expression into `resultState`.
 *
 * Scripted actions from the original schema keep working unchanged; the two paths live side by side.
 */
class DefinitionBindings(
    private val session: DeviceSession,
    private val definition: LoadedDeviceDefinition,
    private val sessionIo: SessionIo?,
    dispatcher: CoroutineDispatcher,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val jobs = mutableListOf<Job>()
    private val support = DeclarativeProtocolSupport(definition) { key -> session.state.value(key) }
    private var closed = false

    val decodeDiagnostics: DecodeDiagnosticsRecorder
        get() = support.diagnostics

    fun start() {
        try {
            bindActions()
            bindNotifications()
            bindInboundDecoders()
            jobs += scope.launch {
                session.lifecycle.collect { lifecycle ->
                    when (lifecycle) {
                        DeviceLifecycleState.Disconnected,
                        DeviceLifecycleState.Disconnecting,
                        is DeviceLifecycleState.Error,
                        -> close()
                        else -> Unit
                    }
                }
            }
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    fun close() {
        if (closed) return
        closed = true
        jobs.forEach(Job::cancel)
        jobs.clear()
        scope.cancel()
    }

    private fun bindActions() {
        val declarative = definition.actions.values.filter { it.transaction != null }
        if (declarative.isEmpty()) return
        requireNotNull(definition.protocol.transport) {
            "Definition '${definition.id}' declares declarative actions but no protocol.transport"
        }
        declarative.forEach { action ->
            session.registerAction(action.id) { input -> executeTransaction(action, input) }
        }
    }

    private fun bindNotifications() {
        definition.states.values.forEach { state ->
            val notify = state.notify ?: return@forEach
            if (notify.matcher != null || notify.payloadTypes.isNotEmpty()) {
                val io = sessionIo as? DefinitionSessionIo ?: return@forEach
                val packetFlow = io.packets(notify.channel)
                jobs += scope.launch {
                    packetFlow.collect { packet ->
                        if (!support.matchesNotification(packet, notify)) return@collect
                        support.processNotification(session, state, notify, packet.payload)
                    }
                }
                return@forEach
            }
            val characteristic = characteristic(notify)
            jobs += scope.launch {
                session.notifications(characteristic).collect { bytes ->
                    support.processNotification(session, state, notify, bytes)
                }
            }
        }
    }

    private fun bindInboundDecoders() {
        val io = sessionIo as? DefinitionSessionIo ?: return
        definition.protocol.inboundDecoders.values.forEach { decoder ->
            val packetFlow = io.packets(decoder.channel)
            jobs += scope.launch {
                packetFlow.collect { packet ->
                    if (!support.matchesInboundDecoder(packet, decoder)) return@collect
                    support.processInboundDecoder(session, decoder, packet.payload)
                }
            }
        }
    }

    private fun characteristic(notify: NotifyDefinition): BleCharacteristic = characteristic(
        requireNotNull(notify.service) { "GATT notify requires 'service'" },
        requireNotNull(notify.characteristic) { "GATT notify requires 'characteristic'" },
    )

    private fun characteristic(service: String, characteristic: String): BleCharacteristic {
        val serviceId = UUID.fromString(service)
        val characteristicId = UUID.fromString(characteristic)
        return session.services.value
            .firstOrNull { it.uuid == serviceId }
            ?.characteristics
            ?.firstOrNull { it.uuid == characteristicId }
            ?: throw IllegalArgumentException("Characteristic $characteristic is not available in service $service")
    }

    /** Legacy v1-v4 best-effort initialization, deliberately run only after Ready. */
    fun startLegacyInitialization() {
        val names = definition.protocol.initialize
        if (names.isEmpty()) return
        val io = sessionIo ?: return
        jobs += scope.launch {
            names.forEach { name ->
                runCatching { io.request(SessionRequest(name)) }
            }
        }
    }

    private suspend fun executeTransaction(
        action: ActionDefinition,
        input: DeviceAction,
    ): ActionResult {
        val transactionName = requireNotNull(action.transaction)
        val transaction = definition.protocol.transactions[transactionName]
            ?: return ActionResult.Failure(RuntimeError.ActionNotFound("${action.id}:$transactionName"))
        val message = transaction.requestMessage?.let { name ->
            support.buildMessage(action, transaction, name, input)
        }
        val io = requireNotNull(sessionIo) {
            "Definition '${definition.id}' has no controlled protocol I/O"
        }
        if (!transaction.expectsResponse) {
            io.send(
                SessionRequest(
                    endpoint = transactionName,
                    packet = support.factory.encodePacket(transactionName, message),
                ),
            )
            val value = support.resultValue(action, input)
            val targetState = action.resultState
            if (targetState != null && value != null) {
                session.state.set(targetState, value, StateSource.ACTION)
            }
            refresh(action, io)
            return ActionResult.Success(value)
        }
        val result = io.request(
            SessionRequest(
                endpoint = transactionName,
                packet = support.factory.encodePacket(transactionName, message),
                timeout = transaction.timeout,
            ),
        )
        return when (result) {
            is TransactionResult.Success -> {
                val extraVariables = try {
                    support.buildResponseVariables(transaction, result.response.payload)
                } catch (error: Throwable) {
                    return ActionResult.Failure(
                        RuntimeError.ActionFailed(
                            action.id,
                            "Failed to decode responseMessage '${transaction.responseMessage}': ${error.message}",
                            error,
                        ),
                    )
                }
                val value = support.resultValue(action, input, extraVariables)
                val targetState = action.resultState
                if (targetState != null && value != null) {
                    session.state.set(targetState, value, StateSource.ACTION)
                }
                refresh(action, io)
                ActionResult.Success(value)
            }
            is TransactionResult.Failure -> ActionResult.Failure(
                RuntimeError.ActionFailed(
                    action.id,
                    "Transaction '$transactionName' failed: ${result.error.message}",
                ),
            )
        }
    }

    private suspend fun refresh(action: ActionDefinition, io: SessionIo) {
        action.refresh.forEach { name ->
            runCatching { io.request(SessionRequest(name)) }
        }
    }
}
