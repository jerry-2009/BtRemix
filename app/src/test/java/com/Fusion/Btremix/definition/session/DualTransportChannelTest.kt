package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleManager
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.classic.api.RfcommConnection
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.core.classic.api.RfcommTarget
import com.Fusion.Btremix.core.logging.InMemoryLogger
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceEvent
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.FakeBleConnection
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.device.session.DeviceSessionOpener
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.SimplePacketCodec
import com.Fusion.Btremix.protocol.codec.framed.FramedStreamCodec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualTransportChannelTest {
    private val clock = Clock.fixed(Instant.parse("2026-10-03T00:00:00Z"), ZoneOffset.UTC)

    @Test
    fun concurrentDual_routesActionsNotificationsAndDisconnectPolicyAcrossBleAndSpp(): Unit = runBlocking {
        withTimeout(5_000) {
            val definition = DefinitionJsonCodec.decode(concurrentDualJson)
            val bleCodec = SimplePacketCodec(includesSequence = true)
            val sppCodec = FramedStreamCodec(definition.protocol.transport!!.channels["spp"]!!.framing!!.toSpec())
            val bleConnection = FakeBleConnection(SERVICES)
            bleConnection.onWrite = { write ->
                val req = bleCodec.decode(write.data)
                if (req.command == 0x01) {
                    bleConnection.emitNotification(BLE_CHAR, bleCodec.encode(Packet(0x81, req.sequence, byteArrayOf(0x11))))
                }
            }
            val sppConnection = FakeRfcommConnection(address = "AA:BB:CC:DD:EE:FF", name = "DualBuds")
            sppConnection.onWrite = { raw ->
                val req = sppCodec.decode(raw)
                if (req.command == 0x02) {
                    sppConnection.emit(sppCodec.encode(Packet(0x82, req.sequence, byteArrayOf(0x22))))
                }
            }

            val opener = buildOpener(bleConnection, sppConnection)
            val session = opener.openSession("AA:BB:CC:DD:EE:FF", "DualBuds", definition)
            assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)

            // GATT event forwarding + BLE action
            val bleEvents = async(start = CoroutineStart.UNDISPATCHED) {
                session.events.first { it is DeviceEvent.GattWritten }
            }
            assertTrue(session.execute(DeviceAction("ble.ping")) is ActionResult.Success)
            assertTrue(bleEvents.await() is DeviceEvent.GattWritten)

            // SPP action
            assertTrue(session.execute(DeviceAction("spp.ping")) is ActionResult.Success)

            // Independent notifications from both channels update unified StateStore
            bleConnection.emitNotification(BLE_CHAR, bleCodec.encode(Packet(0x0E, 0, byteArrayOf(55))))
            sppConnection.emit(sppCodec.encode(Packet(0x0F, 0, byteArrayOf(77))))
            session.state.entries.first {
                it["bleVal"]?.value == StateValue.IntValue(55) &&
                    it["sppVal"]?.value == StateValue.IntValue(77)
            }

            // Trigger on SPP channel
            sppConnection.emit(sppCodec.encode(Packet(0x55, 0, byteArrayOf(0x01))))
            session.state.entries.first { it["sppTriggered"]?.value == StateValue.BooleanValue(true) }

            // Script step using channel="spp"
            assertTrue(session.execute(DeviceAction("script.sppSend")) is ActionResult.Success)
            assertTrue(sppConnection.writes.any { runCatching { sppCodec.decode(it).command == 0x33 }.getOrDefault(false) })

            // Optional leg ("spp") disconnects -> session remains Ready, emits error event
            val errorEvent = async(start = CoroutineStart.UNDISPATCHED) {
                session.events.first { it is DeviceEvent.Error }
            }
            sppConnection.close()
            assertTrue(errorEvent.await() is DeviceEvent.Error)
            assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)

            // Required leg ("ble") disconnects -> composite session closes cleanly
            bleConnection.disconnect()
            val finalState = session.lifecycle.first { it == DeviceLifecycleState.Disconnected }
            assertEquals(DeviceLifecycleState.Disconnected, finalState)
        }
    }

    @Test
    fun handoffDual_authenticatesOnBleResolvesDynamicChannelHandsOffToSppAndClosesBle(): Unit = runBlocking {
        val definition = DefinitionJsonCodec.decode(handoffDualJson)
        val bleCodec = SimplePacketCodec(includesSequence = true)
        val sppCodec = FramedStreamCodec(definition.protocol.transport!!.channels["spp"]!!.framing!!.toSpec())
        val bleConnection = FakeBleConnection(SERVICES)
        bleConnection.onWrite = { write ->
            val req = bleCodec.decode(write.data)
            if (req.command == 0x01) {
                // Bootstrap returns channel 12 in payload[0]
                bleConnection.emitNotification(BLE_CHAR, bleCodec.encode(Packet(0x81, req.sequence, byteArrayOf(12))))
            }
        }
        val sppConnection = FakeRfcommConnection(address = "AA:BB:CC:DD:EE:FF", name = "HandoffBuds")
        sppConnection.onWrite = { raw ->
            val req = sppCodec.decode(raw)
            if (req.command == 0x02) {
                sppConnection.emit(sppCodec.encode(Packet(0x82, req.sequence, byteArrayOf(0x01))))
            }
        }

        val recordedRfcommTargets = mutableListOf<List<RfcommTarget>>()
        val opener = buildOpener(bleConnection, sppConnection, recordedRfcommTargets)
        val session = opener.openSession("AA:BB:CC:DD:EE:FF", "HandoffBuds", definition)

        // Dynamic RFCOMM channel 12 was extracted from bootstrap state and prepended
        assertEquals(
            listOf(
                listOf(
                    RfcommTarget.Channel(12),
                    RfcommTarget.ServiceUuid(UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")),
                ),
            ),
            recordedRfcommTargets,
        )
        // Bootstrap BLE leg was closed on handoff, yet session is Ready
        assertTrue(bleConnection.disconnected)
        assertFalse(sppConnection.closed)
        assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)
        assertEquals(StateValue.IntValue(12), session.state.value("sppChannel"))
        assertEquals(StateValue.BooleanValue(true), session.state.value("sppReady"))

        // Bootstrap channel action is now inactive and fails cleanly
        val bleResult = session.execute(DeviceAction("ble.ping"))
        assertTrue(bleResult is ActionResult.Failure)

        // Primary SPP notifications & actions continue working seamlessly
        sppConnection.emit(sppCodec.encode(Packet(0x0F, 0, byteArrayOf(99))))
        withTimeout(2_000) {
            session.state.entries.first { it["sppVal"]?.value == StateValue.IntValue(99) }
        }
        assertTrue(session.execute(DeviceAction("spp.ping")) is ActionResult.Success)

        session.close()
        assertTrue(sppConnection.closed)
    }

    @Test
    fun handoffDual_bootstrapFailureCleansUpOpenedLegs() = runBlocking {
        val definition = DefinitionJsonCodec.decode(handoffDualJson)
        val bleConnection = FakeBleConnection(SERVICES) // never answers auth -> timeout/failure
        val sppConnection = FakeRfcommConnection()
        val opener = buildOpener(bleConnection, sppConnection)

        val err = runCatching {
            opener.openSession("AA:BB:CC:DD:EE:FF", "HandoffBuds", definition)
        }.exceptionOrNull()

        assertTrue(err is DefinitionSessionException)
        assertTrue(bleConnection.disconnected)
        assertFalse(sppConnection.closed) // never opened
    }

    private fun buildOpener(
        bleConnection: FakeBleConnection,
        sppConnection: FakeRfcommConnection,
        recordedRfcommTargets: MutableList<List<RfcommTarget>> = mutableListOf(),
    ): DeviceSessionOpener {
        val bleManager = object : BleManager {
            override fun scan(): Flow<BleScanResult> = emptyFlow()
            override suspend fun stopScan() = Unit
            override suspend fun connect(device: BleDevice): BleConnection = bleConnection
        }
        val rfcommManager = object : RfcommManager {
            override suspend fun bondedDevices(): List<ClassicDevice> = emptyList()
            override suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection = sppConnection
            override suspend fun connectTargets(address: String, targets: List<RfcommTarget>): RfcommConnection {
                recordedRfcommTargets += targets
                return sppConnection
            }
            override suspend fun close() = Unit
        }
        return DeviceSessionOpener(
            ble = BleRepository(bleManager, InMemoryLogger()),
            rfcomm = rfcommManager,
            runtime = DefaultDeviceRuntime(clock, Dispatchers.Unconfined),
            sessionFactory = DefinitionSessionFactory(DefaultDeviceRuntime(clock, Dispatchers.Unconfined), Dispatchers.Unconfined, clock),
            packages = DevicePackageRegistry(),
        )
    }

    private companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000fe2c-0000-1000-8000-00805f9b34fb")
        val CHAR_UUID: UUID = UUID.fromString("0000fe2d-0000-1000-8000-00805f9b34fb")
        val BLE_CHAR = BleCharacteristic(
            serviceUuid = SERVICE_UUID,
            uuid = CHAR_UUID,
            properties = setOf(
                BleCharacteristicProperty.WRITE,
                BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE,
                BleCharacteristicProperty.NOTIFY,
            ),
        )
        val SERVICES = listOf(BleService(uuid = SERVICE_UUID, characteristics = listOf(BLE_CHAR)))
    }

    private val concurrentDualJson = """
        {
          "manifest": {
            "id": "test.dual.concurrent",
            "displayName": "Dual Concurrent",
            "version": "1.0.0",
            "schemaVersion": 6,
            "matchers": [{ "type": "namePrefix", "value": "Dual" }]
          },
          "protocol": {
            "transport": {
              "type": "dual",
              "mode": "concurrent",
              "requiredChannels": ["ble"],
              "channels": {
                "ble": {
                  "type": "gatt",
                  "service": "0000fe2c-0000-1000-8000-00805f9b34fb",
                  "characteristic": "0000fe2d-0000-1000-8000-00805f9b34fb"
                },
                "spp": {
                  "type": "rfcomm",
                  "service": "00001101-0000-1000-8000-00805f9b34fb",
                  "framing": {
                    "codec": "framed",
                    "header": 250,
                    "trailer": 251,
                    "checksum": "none",
                    "splitter": { "function": "delimited", "maxFrameBytes": 256 }
                  }
                }
              }
            },
            "transactions": {
              "blePing": { "channel": "ble", "requestCommand": 1, "expectedCommand": 129, "timeoutMs": 500 },
              "sppPing": { "channel": "spp", "requestCommand": 2, "expectedCommand": 130, "timeoutMs": 500 }
            }
          },
          "states": {
            "bleVal": {
              "type": "integer",
              "notify": {
                "channel": "ble",
                "matcher": { "command": 14 },
                "decode": { "at": [{ "var": "raw" }, 0] }
              }
            },
            "sppVal": {
              "type": "integer",
              "notify": {
                "channel": "spp",
                "matcher": { "command": 15 },
                "decode": { "at": [{ "var": "raw" }, 0] }
              }
            },
            "sppTriggered": { "type": "boolean", "default": false }
          },
          "triggers": {
            "onSpp": {
              "channel": "spp",
              "matcher": { "command": 85 },
              "program": [
                { "op": "state.set", "key": "sppTriggered", "value": true }
              ]
            }
          },
          "actions": {
            "ble.ping": { "displayName": "BLE Ping", "transaction": "blePing" },
            "spp.ping": { "displayName": "SPP Ping", "transaction": "sppPing" },
            "script.sppSend": {
              "displayName": "Script Send SPP",
              "script": [
                { "op": "session.send", "channel": "spp", "bytes": "FA 33 00 00 00 00 00 FB" }
              ]
            }
          }
        }
    """.trimIndent()

    private val handoffDualJson = """
        {
          "manifest": {
            "id": "test.dual.handoff",
            "displayName": "Dual Handoff",
            "version": "1.0.0",
            "schemaVersion": 6,
            "matchers": [{ "type": "namePrefix", "value": "Handoff" }]
          },
          "protocol": {
            "transport": {
              "type": "dual",
              "mode": "handoff",
              "bootstrapChannel": "ble",
              "primaryChannel": "spp",
              "closeBootstrapOnHandoff": true,
              "channels": {
                "ble": {
                  "type": "gatt",
                  "service": "0000fe2c-0000-1000-8000-00805f9b34fb",
                  "characteristic": "0000fe2d-0000-1000-8000-00805f9b34fb"
                },
                "spp": {
                  "type": "rfcomm",
                  "service": "00001101-0000-1000-8000-00805f9b34fb",
                  "dynamicChannelState": "sppChannel",
                  "framing": {
                    "codec": "framed",
                    "header": 250,
                    "trailer": 251,
                    "checksum": "none",
                    "splitter": { "function": "delimited", "maxFrameBytes": 256 }
                  }
                }
              }
            },
            "transactions": {
              "blePing": { "channel": "ble", "requestCommand": 1, "expectedCommand": 129, "timeoutMs": 50 },
              "sppPing": { "channel": "spp", "requestCommand": 2, "expectedCommand": 130, "timeoutMs": 500 }
            },
            "initialize": [
              {
                "phase": "bootstrap",
                "program": [
                  { "op": "session.request", "request": "blePing", "into": "resp" },
                  { "op": "state.set", "key": "sppChannel", "value": { "at": [{ "var": "resp" }, 0] } }
                ]
              },
              {
                "phase": "primary",
                "program": [
                  { "op": "session.request", "request": "sppPing" },
                  { "op": "state.set", "key": "sppReady", "value": true }
                ]
              }
            ]
          },
          "states": {
            "sppChannel": { "type": "integer", "default": 1 },
            "sppReady": { "type": "boolean", "default": false },
            "sppVal": {
              "type": "integer",
              "notify": {
                "channel": "spp",
                "matcher": { "command": 15 },
                "decode": { "at": [{ "var": "raw" }, 0] }
              }
            }
          },
          "actions": {
            "ble.ping": { "displayName": "BLE Ping", "transaction": "blePing" },
            "spp.ping": { "displayName": "SPP Ping", "transaction": "sppPing" }
          }
        }
    """.trimIndent()
}
