package com.Fusion.Btremix.definition.simulator

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.core.bluetooth.api.ConnectionState
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceSession
import com.Fusion.Btremix.protocol.api.FrameAccumulator
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.StreamCodec
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.scripting.api.ScriptStep
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One write the simulator observed, surfaced so a definition author can see what the UI sent. */
data class SimulatorWrite(
    val serviceUuid: UUID,
    val characteristicUuid: UUID,
    val data: ByteArray,
    val withResponse: Boolean,
) {
    override fun equals(other: Any?): Boolean = other is SimulatorWrite &&
        serviceUuid == other.serviceUuid && characteristicUuid == other.characteristicUuid &&
        withResponse == other.withResponse && data.contentEquals(other.data)

    override fun hashCode(): Int =
        31 * (31 * (31 * serviceUuid.hashCode() + characteristicUuid.hashCode()) + withResponse.hashCode()) + data.contentHashCode()
}

/** A characteristic the simulator can inject notifications into. */
data class SimulatorNotifyTarget(
    val serviceUuid: UUID,
    val characteristicUuid: UUID,
    val label: String,
)

/**
 * Runs a Definition against an in-memory fake device so an author can preview UI and protocol logic
 * without hardware. It reuses the production session factory, binding layer and script runtime, so a
 * simulation exercises the same code path as a real connection.
 *
 * Writes are recorded; a write whose command matches a declared transaction is auto-acknowledged
 * with the expected response command so declarative actions complete.
 */
class DeviceSimulator(
    private val definition: LoadedDeviceDefinition,
    private val clock: Clock = Clock.systemUTC(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
) {
    private val connection = SimulatorBleConnection(topologyOf(definition), ::autoAcknowledge)
    private val factory = DefinitionSessionFactory(DefaultDeviceRuntime(clock), dispatcher, extensionRegistry = extensionRegistry)
    private val codec = definition.protocolFactory().packetCodec
    private val accumulators = mutableMapOf<Pair<UUID, UUID>, FrameAccumulator>()
    private val notifyTargetsByWriteKey = buildNotifyTargetsByWriteKey(definition)
    private val writesImpl = mutableListOf<SimulatorWrite>()

    var session: DeviceSession? = null
        private set

    val writes: List<SimulatorWrite> get() = writesImpl.toList()

    val notifyTargets: List<SimulatorNotifyTarget> = connection.services.flatMap { service ->
        service.characteristics
            .filter { BleCharacteristicProperty.NOTIFY in it.properties || BleCharacteristicProperty.INDICATE in it.properties }
            .map { characteristic ->
                SimulatorNotifyTarget(service.uuid, characteristic.uuid, "${service.uuid} / ${characteristic.uuid}")
            }
    }

    suspend fun start(): DeviceSession {
        stop()
        writesImpl.clear()
        synchronized(accumulators) { accumulators.clear() }
        val session = factory.open(SIMULATOR_DEVICE, connection, definition)
        this.session = session
        return session
    }

    suspend fun stop() {
        session?.let { runCatching { it.close() } }
        session = null
    }

    suspend fun injectNotification(target: SimulatorNotifyTarget, data: ByteArray) {
        connection.emit(BleCharacteristic(target.serviceUuid, target.characteristicUuid), data)
    }

    private suspend fun autoAcknowledge(write: SimulatorWrite) {
        writesImpl += write
        val notifyTarget = notifyTargetsByWriteKey[write.serviceUuid to write.characteristicUuid]
            ?: BleCharacteristic(write.serviceUuid, write.characteristicUuid)
        val frames = if (codec is StreamCodec) {
            val accumulator = synchronized(accumulators) {
                accumulators.getOrPut(write.serviceUuid to write.characteristicUuid) { codec.accumulator() }
            }
            accumulator.feed(write.data)
        } else {
            listOf(write.data)
        }
        frames.forEach { frame ->
            val request = runCatching { codec.decode(frame) }.getOrNull() ?: return@forEach
            val expected = definition.protocol.transactions.values
                .firstOrNull { it.requestCommand == request.command && it.expectedCommand != null }
                ?.expectedCommand
                ?: return@forEach
            connection.emit(
                notifyTarget,
                codec.encode(Packet(expected, request.sequence, request.payload)),
            )
        }
    }

    private companion object {
        val SIMULATOR_DEVICE = com.Fusion.Btremix.core.bluetooth.api.BleDevice("SIM:00", "Simulated device")
    }
}

/** Builds the fake GATT topology a definition needs, from transport, notify and script steps. */
internal fun topologyOf(definition: LoadedDeviceDefinition): List<BleService> {
    val characteristics = linkedMapOf<UUID, LinkedHashMap<UUID, MutableSet<BleCharacteristicProperty>>>()
    fun declare(service: String, characteristic: String, vararg properties: BleCharacteristicProperty) {
        if (service.isBlank() || characteristic.isBlank()) return
        val serviceUuid = runCatching { UUID.fromString(service) }.getOrNull() ?: return
        val characteristicUuid = runCatching { UUID.fromString(characteristic) }.getOrNull() ?: return
        val byUuid = characteristics.getOrPut(serviceUuid) { linkedMapOf() }
        val props = byUuid.getOrPut(characteristicUuid) { mutableSetOf() }
        props += properties
    }

    definition.protocol.transport?.let { transport ->
        if (transport.type == TransportType.GATT) {
            transport.characteristic?.let { characteristic ->
                declare(
                    transport.service,
                    characteristic,
                    BleCharacteristicProperty.WRITE,
                    BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE,
                    BleCharacteristicProperty.NOTIFY,
                )
            }
            transport.writeCharacteristic?.let { writeCharacteristic ->
                declare(
                    transport.service,
                    writeCharacteristic,
                    BleCharacteristicProperty.WRITE,
                    BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE,
                )
            }
            transport.notifyCharacteristic?.let { notifyCharacteristic ->
                declare(transport.service, notifyCharacteristic, BleCharacteristicProperty.NOTIFY)
            }
        }
        transport.channels.values.forEach { channel ->
            if ((channel.type ?: transport.type) != TransportType.GATT) return@forEach
            val service = channel.service ?: transport.service
            channel.characteristic?.let { characteristic ->
                declare(
                    service,
                    characteristic,
                    BleCharacteristicProperty.WRITE,
                    BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE,
                    BleCharacteristicProperty.NOTIFY,
                )
            }
            channel.writeCharacteristic?.let { writeCharacteristic ->
                declare(
                    service,
                    writeCharacteristic,
                    BleCharacteristicProperty.WRITE,
                    BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE,
                )
            }
            channel.notifyCharacteristic?.let { notifyCharacteristic ->
                declare(service, notifyCharacteristic, BleCharacteristicProperty.NOTIFY)
            }
        }
    }
    definition.states.values.forEach { state ->
        state.notify?.let { notify ->
            val service = notify.service
            val characteristic = notify.characteristic
            if (service != null && characteristic != null) {
                declare(service, characteristic, BleCharacteristicProperty.NOTIFY, BleCharacteristicProperty.READ)
            }
        }
    }
    definition.actions.values.forEach { action ->
        action.script?.let { program ->
            fun visit(steps: List<ScriptStep>) {
                steps.forEach { step ->
                    when (step) {
                        is ScriptStep.Read -> declare(step.service, step.characteristic, BleCharacteristicProperty.READ)
                        is ScriptStep.Write -> declare(
                            step.service,
                            step.characteristic,
                            BleCharacteristicProperty.WRITE,
                            BleCharacteristicProperty.NOTIFY,
                        )
                        is ScriptStep.Subscribe -> declare(step.service, step.characteristic, BleCharacteristicProperty.NOTIFY)
                        is ScriptStep.If -> { visit(step.thenSteps); visit(step.elseSteps) }
                        is ScriptStep.Repeat -> visit(step.steps)
                        else -> Unit
                    }
                }
            }
            visit(program.steps)
        }
    }
    return characteristics.map { (serviceUuid, byUuid) ->
        BleService(
            uuid = serviceUuid,
            characteristics = byUuid.map { (characteristicUuid, props) ->
                BleCharacteristic(serviceUuid, characteristicUuid, props.toSet())
            },
        )
    }
}

private fun buildNotifyTargetsByWriteKey(
    definition: LoadedDeviceDefinition,
): Map<Pair<UUID, UUID>, BleCharacteristic> = buildMap {
    val transport = definition.protocol.transport ?: return@buildMap
    fun register(service: String, write: String?, notify: String?) {
        if (write == null || notify == null) return
        val serviceUuid = runCatching { UUID.fromString(service) }.getOrNull() ?: return
        val writeUuid = runCatching { UUID.fromString(write) }.getOrNull() ?: return
        val notifyUuid = runCatching { UUID.fromString(notify) }.getOrNull() ?: return
        put(serviceUuid to writeUuid, BleCharacteristic(serviceUuid, notifyUuid))
    }
    register(
        transport.service,
        transport.writeCharacteristic ?: transport.characteristic,
        transport.notifyCharacteristic ?: transport.characteristic,
    )
    transport.channels.values.forEach { channel ->
        register(
            channel.service ?: transport.service,
            channel.writeCharacteristic ?: channel.characteristic,
            channel.notifyCharacteristic ?: channel.characteristic,
        )
    }
}

/** Minimal in-memory [BleConnection] used only by [DeviceSimulator]. */
private class SimulatorBleConnection(
    overrideServices: List<BleService>,
    private val onWrite: suspend (SimulatorWrite) -> Unit,
) : BleConnection {
    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
    private val mutableMtu = MutableStateFlow(BleConnection.DEFAULT_ATT_MTU)
    private val notificationFlows = mutableMapOf<String, MutableSharedFlow<ByteArray>>()

    val services: List<BleService> = overrideServices

    override val state = mutableState.asStateFlow()
    override val mtu = mutableMtu.asStateFlow()

    override suspend fun discoverServices(): List<BleService> = services

    override suspend fun read(characteristic: BleCharacteristic): ByteArray = byteArrayOf()

    override suspend fun write(characteristic: BleCharacteristic, data: ByteArray, withResponse: Boolean) {
        onWrite(SimulatorWrite(characteristic.serviceUuid, characteristic.uuid, data.clone(), withResponse))
    }

    override fun notifications(characteristic: BleCharacteristic): Flow<ByteArray> = flowFor(characteristic)

    override suspend fun requestMtu(mtu: Int): Int {
        val negotiated = mtu.coerceIn(BleConnection.DEFAULT_ATT_MTU, BleConnection.MAX_ATT_MTU)
        mutableMtu.value = negotiated
        return negotiated
    }

    override suspend fun disconnect() {
        mutableMtu.value = BleConnection.DEFAULT_ATT_MTU
        mutableState.value = ConnectionState.Disconnected
    }

    suspend fun emit(characteristic: BleCharacteristic, data: ByteArray) {
        flowFor(characteristic).emit(data.clone())
    }

    private fun flowFor(characteristic: BleCharacteristic): MutableSharedFlow<ByteArray> =
        synchronized(notificationFlows) {
            notificationFlows.getOrPut("${characteristic.serviceUuid}/${characteristic.uuid}") {
                MutableSharedFlow(replay = 1, extraBufferCapacity = 16)
            }
        }
}
