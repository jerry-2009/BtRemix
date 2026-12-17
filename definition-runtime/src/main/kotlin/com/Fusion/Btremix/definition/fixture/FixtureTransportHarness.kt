package com.Fusion.Btremix.definition.fixture

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleConnectionPriority
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.core.bluetooth.api.ConnectionState
import com.Fusion.Btremix.core.classic.api.RfcommConnection
import com.Fusion.Btremix.core.l2cap.api.L2capConnection
import com.Fusion.Btremix.core.transport.api.ByteStream
import com.Fusion.Btremix.core.transport.api.TransportState
import com.Fusion.Btremix.definition.api.DEFAULT_TRANSPORT_CHANNEL
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.definition.session.OpenedChannelTransport
import com.Fusion.Btremix.definition.session.buildGattTopology
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.ProtocolSession
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Virtual transport harness supporting GATT, RFCOMM, L2CAP, and DUAL channels in memory.
 */
class FixtureTransportHarness(
    private val definition: LoadedDeviceDefinition,
    private val runtime: DefaultDeviceRuntime,
    private val deviceName: String,
    transportOverride: FixtureTransport? = null,
) {
    val transportType: FixtureTransport = transportOverride ?: when (definition.protocol.transport?.type) {
        TransportType.GATT, null -> FixtureTransport.GATT
        TransportType.RFCOMM -> FixtureTransport.RFCOMM
        TransportType.L2CAP -> FixtureTransport.L2CAP
        TransportType.DUAL -> FixtureTransport.DUAL
    }

    private val txQueues = ConcurrentHashMap<String, ArrayDeque<ByteArray>>()
    private val streamRxFlows = ConcurrentHashMap<String, MutableSharedFlow<ByteArray>>()
    private val gattServices = buildGattTopology(definition)
    private val gattWriteChannelByChar = buildWriteChannelMap(definition)
    private val gattNotifyCharsByChannel = buildNotifyCharsMap(definition, gattServices)
    private val gattNotifyFlows = ConcurrentHashMap<Pair<UUID, UUID>, MutableSharedFlow<ByteArray>>()

    private val activeConnections = mutableListOf<suspend () -> Unit>()

    suspend fun openSession(factory: DefinitionSessionFactory): ProtocolSession {
        val device = BleDevice(DEFAULT_ADDRESS, deviceName)
        return when (transportType) {
            FixtureTransport.GATT -> {
                val connection = HarnessBleConnection(
                    services = gattServices,
                    defaultChannel = DEFAULT_TRANSPORT_CHANNEL,
                )
                activeConnections += { connection.disconnect() }
                factory.open(device, connection, definition)
            }
            FixtureTransport.RFCOMM -> {
                val connection = HarnessRfcommConnection(DEFAULT_TRANSPORT_CHANNEL, deviceName)
                activeConnections += { connection.close() }
                factory.openStream(device, connection, definition)
            }
            FixtureTransport.L2CAP -> {
                val psm = definition.protocol.transport?.psm ?: 0x81
                val connection = HarnessL2capConnection(DEFAULT_TRANSPORT_CHANNEL, psm)
                activeConnections += { connection.close() }
                factory.openStream(device, connection, definition)
            }
            FixtureTransport.DUAL -> {
                factory.openDual(device, definition) { channelName, channelDef, overrides ->
                    val legType = channelDef.type ?: TransportType.GATT
                    when (legType) {
                        TransportType.GATT -> {
                            val connection = HarnessBleConnection(
                                services = gattServices,
                                defaultChannel = channelName,
                            )
                            activeConnections += { connection.disconnect() }
                            OpenedChannelTransport.Gatt(runtime.openForDefinitionBinding(device, connection))
                        }
                        TransportType.RFCOMM -> {
                            val stream = HarnessRfcommConnection(channelName, deviceName)
                            activeConnections += { stream.close() }
                            OpenedChannelTransport.Stream(stream, stream.state)
                        }
                        TransportType.L2CAP, TransportType.DUAL -> {
                            val psm = overrides.l2capPsm ?: channelDef.psm ?: 0x81
                            val stream = HarnessL2capConnection(channelName, psm)
                            activeConnections += { stream.close() }
                            OpenedChannelTransport.Stream(stream, stream.state)
                        }
                    }
                }
            }
        }
    }

    fun popTx(channel: String): ByteArray? {
        val queue = txQueues[channel] ?: return null
        return synchronized(queue) {
            if (queue.isEmpty()) null else queue.removeFirst()
        }
    }

    fun peekTxCount(channel: String): Int {
        val queue = txQueues[channel] ?: return 0
        return synchronized(queue) { queue.size }
    }

    suspend fun emitRx(channel: String, bytes: ByteArray) {
        when (transportType) {
            FixtureTransport.GATT -> emitGattRx(channel, bytes)
            FixtureTransport.RFCOMM, FixtureTransport.L2CAP -> {
                streamFlow(channel).emit(bytes.clone())
            }
            FixtureTransport.DUAL -> {
                val channelDef = definition.protocol.transport?.channels?.get(channel)
                if (channelDef?.type == TransportType.GATT) {
                    emitGattRx(channel, bytes)
                } else {
                    streamFlow(channel).emit(bytes.clone())
                }
            }
        }
    }

    suspend fun closeAll() {
        activeConnections.forEach { closeFn ->
            runCatching { closeFn() }
        }
        activeConnections.clear()
    }

    private suspend fun emitGattRx(channel: String, bytes: ByteArray) {
        val targets = gattNotifyCharsByChannel[channel]
            ?: gattNotifyCharsByChannel[DEFAULT_TRANSPORT_CHANNEL]
            ?: gattServices.flatMap { svc ->
                svc.characteristics
                    .filter { BleCharacteristicProperty.NOTIFY in it.properties || BleCharacteristicProperty.INDICATE in it.properties }
                    .map { it.serviceUuid to it.uuid }
            }.distinct()
        require(targets.isNotEmpty()) {
            "No GATT notify characteristic available for channel '$channel'"
        }
        targets.forEach { key ->
            gattFlow(key).emit(bytes.clone())
        }
    }

    private fun recordTx(channel: String, bytes: ByteArray) {
        val queue = txQueues.computeIfAbsent(channel) { ArrayDeque() }
        synchronized(queue) {
            queue.addLast(bytes.clone())
        }
    }

    private fun streamFlow(channel: String): MutableSharedFlow<ByteArray> =
        streamRxFlows.computeIfAbsent(channel) {
            MutableSharedFlow(replay = 0, extraBufferCapacity = 128)
        }

    private fun gattFlow(key: Pair<UUID, UUID>): MutableSharedFlow<ByteArray> =
        gattNotifyFlows.computeIfAbsent(key) {
            MutableSharedFlow(replay = 0, extraBufferCapacity = 128)
        }

    private inner class HarnessBleConnection(
        private val services: List<BleService>,
        private val defaultChannel: String,
    ) : BleConnection {
        private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        private val mutableMtu = MutableStateFlow(BleConnection.DEFAULT_ATT_MTU)

        override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()
        override val mtu: StateFlow<Int> = mutableMtu.asStateFlow()

        override suspend fun discoverServices(): List<BleService> = services

        override suspend fun read(characteristic: BleCharacteristic): ByteArray = byteArrayOf()

        override suspend fun write(characteristic: BleCharacteristic, data: ByteArray, withResponse: Boolean) {
            val channel = gattWriteChannelByChar[characteristic.serviceUuid to characteristic.uuid]
                ?: defaultChannel
            recordTx(channel, data)
        }

        override fun notifications(characteristic: BleCharacteristic): Flow<ByteArray> =
            gattFlow(characteristic.serviceUuid to characteristic.uuid).asSharedFlow()

        override suspend fun requestMtu(mtu: Int): Int {
            val negotiated = mtu.coerceIn(BleConnection.DEFAULT_ATT_MTU, BleConnection.MAX_ATT_MTU)
            mutableMtu.value = negotiated
            return negotiated
        }

        override suspend fun disconnect() {
            mutableMtu.value = BleConnection.DEFAULT_ATT_MTU
            mutableState.value = ConnectionState.Disconnected
        }
    }

    private inner class HarnessRfcommConnection(
        private val channelName: String,
        override val name: String?,
    ) : RfcommConnection {
        override val address: String = DEFAULT_ADDRESS
        private val mutableState = MutableStateFlow<TransportState>(TransportState.Connected)
        override val state: StateFlow<TransportState> = mutableState.asStateFlow()

        override fun incoming(): Flow<ByteArray> = streamFlow(channelName).asSharedFlow()

        override suspend fun write(bytes: ByteArray) {
            recordTx(channelName, bytes)
        }

        override suspend fun close() {
            mutableState.value = TransportState.Disconnected
        }
    }

    private inner class HarnessL2capConnection(
        private val channelName: String,
        override val psm: Int,
    ) : L2capConnection {
        override val address: String = DEFAULT_ADDRESS
        private val mutableState = MutableStateFlow<TransportState>(TransportState.Connected)
        override val state: StateFlow<TransportState> = mutableState.asStateFlow()

        override fun incoming(): Flow<ByteArray> = streamFlow(channelName).asSharedFlow()

        override suspend fun write(bytes: ByteArray) {
            recordTx(channelName, bytes)
        }

        override suspend fun close() {
            mutableState.value = TransportState.Disconnected
        }
    }

    private companion object {
        const val DEFAULT_ADDRESS = "00:11:22:33:44:55"

        fun parseKey(service: String?, characteristic: String?): Pair<UUID, UUID>? {
            if (service.isNullOrBlank() || characteristic.isNullOrBlank()) return null
            val s = runCatching { UUID.fromString(service) }.getOrNull() ?: return null
            val c = runCatching { UUID.fromString(characteristic) }.getOrNull() ?: return null
            return s to c
        }

        fun buildWriteChannelMap(definition: LoadedDeviceDefinition): Map<Pair<UUID, UUID>, String> = buildMap {
            val transport = definition.protocol.transport ?: return@buildMap
            val defaultWrite = transport.writeCharacteristic ?: transport.characteristic
            parseKey(transport.service, defaultWrite)?.let { put(it, DEFAULT_TRANSPORT_CHANNEL) }
            transport.channels.forEach { (name, ch) ->
                val write = ch.writeCharacteristic ?: ch.characteristic
                parseKey(ch.service ?: transport.service, write)?.let { put(it, name) }
            }
        }

        fun buildNotifyCharsMap(
            definition: LoadedDeviceDefinition,
            services: List<BleService>,
        ): Map<String, List<Pair<UUID, UUID>>> {
            val result = linkedMapOf<String, MutableList<Pair<UUID, UUID>>>()
            fun add(channel: String, key: Pair<UUID, UUID>?) {
                if (key == null) return
                val list = result.getOrPut(channel) { mutableListOf() }
                if (key !in list) list += key
            }

            val transport = definition.protocol.transport
            if (transport != null) {
                val defaultNotify = transport.notifyCharacteristic ?: transport.characteristic
                add(DEFAULT_TRANSPORT_CHANNEL, parseKey(transport.service, defaultNotify))
                transport.channels.forEach { (name, ch) ->
                    val notify = ch.notifyCharacteristic ?: ch.characteristic
                    add(name, parseKey(ch.service ?: transport.service, notify))
                }
            }
            definition.states.values.forEach { state ->
                val notify = state.notify ?: return@forEach
                val key = parseKey(notify.service, notify.characteristic)
                add(notify.channel, key)
            }
            services.forEach { svc ->
                svc.characteristics.forEach { ch ->
                    if (BleCharacteristicProperty.NOTIFY in ch.properties || BleCharacteristicProperty.INDICATE in ch.properties) {
                        add(ch.uuid.toString().lowercase(), svc.uuid to ch.uuid)
                    }
                }
            }
            return result
        }
    }
}
