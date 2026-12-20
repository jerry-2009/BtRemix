package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleManager
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.classic.api.RfcommConnection
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.core.l2cap.api.L2capConnection
import com.Fusion.Btremix.core.l2cap.api.L2capException
import com.Fusion.Btremix.core.l2cap.api.L2capManager
import com.Fusion.Btremix.core.l2cap.api.L2capTarget
import com.Fusion.Btremix.core.l2cap.api.L2capTransportMode
import com.Fusion.Btremix.core.l2cap.api.UnsupportedL2capManager
import com.Fusion.Btremix.definition.api.l2capTarget
import com.Fusion.Btremix.core.logging.InMemoryLogger
import com.Fusion.Btremix.core.transport.api.TransportState
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.device.session.DeviceSessionOpener
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.StreamCodec
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class L2capSessionTest {
    @Test
    fun classicTarget_preservesPsmAndServiceWithoutChangingLeCoc() {
        val uuid = java.util.UUID.randomUUID()
        val transport = com.Fusion.Btremix.definition.api.TransportDefinition(
            type = com.Fusion.Btremix.definition.api.TransportType.L2CAP,
            service = uuid.toString(),
            psm = 0x1003,
            l2capMode = L2capTransportMode.CLASSIC_L2CAP,
        )
        assertEquals(L2capTarget(0x1003, L2capTransportMode.CLASSIC_L2CAP, true, uuid), transport.l2capTarget())
        assertEquals(null, transport.copy(l2capMode = L2capTransportMode.LE_COC).l2capTarget().serviceUuid)
    }

    @Test
    fun l2capTarget_validatesPsmBoundsAndUnsupportedManagerThrows() = runBlocking {
        assertEquals(0x0081, L2capTarget(psm = 0x0081).psm)
        listOf(0, -1, 0x10000).forEach { invalid ->
            val err = runCatching { L2capTarget(psm = invalid) }.exceptionOrNull()
            assertTrue(err is IllegalArgumentException)
        }
        val unsupported = runCatching {
            UnsupportedL2capManager.connect("AA:BB:CC:DD:EE:FF", L2capTarget(0x0081))
        }.exceptionOrNull()
        assertTrue(unsupported is L2capException)
    }

    @Test
    fun deviceSessionOpener_opensL2capStreamHandlesTransactionsNotificationsAndDisconnect() = runBlocking {
        val definition = DefinitionJsonCodec.decode(v6L2capJson)
        val codec = definition.protocolFactory().packetCodec as StreamCodec
        val connection = FakeL2capConnection(address = "AA:BB:CC:DD:EE:FF", psm = 0x0081)
        connection.onWrite = { frame ->
            val req = codec.decode(frame)
            if (req.command == 0x01) {
                connection.emit(codec.encode(Packet(0x81, req.sequence, byteArrayOf(0x42))))
            }
        }
        val recordedTargets = mutableListOf<L2capTarget>()
        val l2cap = object : L2capManager {
            override suspend fun connect(address: String, target: L2capTarget): L2capConnection {
                recordedTargets += target
                return connection
            }
            override suspend fun close() = Unit
        }
        val opener = DeviceSessionOpener(
            ble = BleRepository(NoOpBleManager(), InMemoryLogger()),
            rfcomm = NoOpRfcommManager(),
            runtime = DefaultDeviceRuntime(),
            sessionFactory = DefinitionSessionFactory(dispatcher = Dispatchers.Unconfined),
            packages = DevicePackageRegistry(),
            l2cap = l2cap,
        )

        assertTrue(opener.isStreaming(definition))
        val session = opener.openSession("AA:BB:CC:DD:EE:FF", "L2CAP Buds", definition)
        assertEquals(
            listOf(L2capTarget(psm = 0x0081, mode = L2capTransportMode.LE_COC, secure = false)),
            recordedTargets,
        )
        assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)

        val result = session.execute(DeviceAction("setLevel", mapOf("value" to StateValue.IntValue(7))))
        assertTrue(result is ActionResult.Success)
        assertEquals(StateValue.IntValue(7), session.state.value("level"))

        connection.emit(codec.encode(Packet(0x0E, 0, byteArrayOf(0x55, 0x09))))
        val updated = withTimeout(2_000) {
            session.state.entries.first { it["level"]?.value == StateValue.IntValue(9) }["level"]!!
        }
        assertEquals(StateValue.IntValue(9), updated.value)

        connection.disconnectFromPeer()
        val lifecycle = withTimeout(2_000) {
            session.lifecycle.first { it == DeviceLifecycleState.Disconnected }
        }
        assertEquals(DeviceLifecycleState.Disconnected, lifecycle)
        assertTrue(connection.closed)
    }

    private class FakeL2capConnection(
        override val address: String,
        override val psm: Int,
    ) : L2capConnection {
        private val input = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
        private val mutableState = MutableStateFlow<TransportState>(TransportState.Connected)
        var onWrite: suspend (ByteArray) -> Unit = {}
        var closed = false
            private set

        override val state: StateFlow<TransportState> = mutableState.asStateFlow()
        override fun incoming(): Flow<ByteArray> = input.asSharedFlow()

        override suspend fun write(bytes: ByteArray) {
            onWrite(bytes.clone())
        }

        override suspend fun close() {
            closed = true
            mutableState.value = TransportState.Disconnected
        }

        suspend fun emit(chunk: ByteArray) {
            input.emit(chunk.clone())
        }

        fun disconnectFromPeer() {
            mutableState.value = TransportState.Disconnected
        }
    }

    private class NoOpBleManager : BleManager {
        override fun scan(): Flow<BleScanResult> = emptyFlow()
        override suspend fun stopScan() = Unit
        override suspend fun connect(device: BleDevice) = error("BLE not used")
    }

    private class NoOpRfcommManager : RfcommManager {
        override suspend fun bondedDevices(): List<ClassicDevice> = emptyList()
        override suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection = error("RFCOMM not used")
        override suspend fun close() = Unit
    }

    private val v6L2capJson = """
        {
          "manifest": {
            "id": "test.l2cap.coc",
            "displayName": "L2CAP Device",
            "version": "1.0.0",
            "schemaVersion": 6,
            "requires": ["transport.l2cap"],
            "matchers": [{ "type": "namePrefix", "value": "L2CAP" }]
          },
          "protocol": {
            "transport": {
              "type": "l2cap",
              "psm": "0x0081",
              "l2capMode": "le_coc",
              "secure": false
            },
            "framing": {
              "codec": "framed",
              "header": 250,
              "trailer": 251,
              "checksum": "none",
              "splitter": { "function": "delimited", "maxFrameBytes": 256 }
            },
            "messages": {
              "setLevel": { "fields": [{ "name": "level", "type": "uint8" }] }
            },
            "transactions": {
              "level.set": { "requestCommand": 1, "requestMessage": "setLevel", "expectedCommand": 129 }
            }
          },
          "states": {
            "level": {
              "type": "integer",
              "default": 0,
              "notify": {
                "matcher": { "command": 14, "payloadPrefix": "55" },
                "decode": { "at": [{ "var": "raw" }, 1] }
              }
            }
          },
          "actions": {
            "setLevel": {
              "displayName": "Set Level",
              "parameters": [{ "name": "value", "type": "integer" }],
              "transaction": "level.set",
              "arguments": { "level": { "arg": "value" } },
              "resultState": "level",
              "result": { "arg": "value" }
            }
          }
        }
    """.trimIndent()
}
