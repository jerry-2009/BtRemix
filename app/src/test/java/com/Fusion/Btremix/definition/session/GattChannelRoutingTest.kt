package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.simulator.DeviceSimulator
import com.Fusion.Btremix.definition.simulator.topologyOf
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.FakeBleConnection
import com.Fusion.Btremix.device.runtime.StateSource
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.StreamCodec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GattChannelRoutingTest {
    private val clock = Clock.fixed(Instant.parse("2026-10-03T00:00:00Z"), ZoneOffset.UTC)
    private val device = BleDevice("AA:BB:CC:DD", "SplitGatt")
    private val factory = DefinitionSessionFactory(DefaultDeviceRuntime(clock), Dispatchers.Unconfined)

    @Test
    fun splitCharacteristicFramedGatt_negotiatesMtuChunksWritesAndReassemblesNotifications() = runBlocking {
        val definition = DefinitionJsonCodec.decode(v6SplitGattJson)
        val codec = definition.protocolFactory().packetCodec as StreamCodec
        val connection = FakeBleConnection(SERVICES)
        connection.onRequestMtu = { 23 } // peer refuses larger MTU -> stay at 23 (20B chunk)
        val session = factory.open(device, connection, definition)

        assertEquals(listOf(247), connection.mtuRequests)

        // Execute bulk write on "bulk" channel with maxWriteChunkBytes = 12 -> chunks <= 12 bytes
        val bulkAction = session.execute(DeviceAction("bulk.push"))
        assertTrue(bulkAction is ActionResult.Success)
        assertTrue(connection.writes.isNotEmpty())
        assertTrue(connection.writes.all { it.characteristic.uuid == BULK_WRITE_UUID && it.withResponse && it.data.size <= 12 })

        // Inbound notification on default notify characteristic split into 2 chunks (20B + rest)
        val notifyWire = codec.encode(Packet(0x0E, 0, byteArrayOf(0x02, 0x04, 0x01) + ByteArray(20) { 0x09 }))
        connection.emitNotification(DEFAULT_NOTIFY_CHAR, notifyWire.copyOfRange(0, 20))
        connection.emitNotification(DEFAULT_NOTIFY_CHAR, notifyWire.copyOfRange(20, notifyWire.size))

        val ancMode = withTimeout(2_000) {
            session.state.entries.first { it["ancMode"]?.value == StateValue.StringValue("anc") }["ancMode"]!!
        }
        assertEquals(StateSource.NOTIFICATION, ancMode.source)

        // Inbound trigger on "bulk" channel only fires from bulk notify characteristic
        val bulkTriggerWire = codec.encode(Packet(0x55, 0, byteArrayOf(0x42)))
        connection.emitNotification(BULK_NOTIFY_CHAR, bulkTriggerWire)
        val bulkSeen = withTimeout(2_000) {
            session.state.entries.first { it["bulkSeen"]?.value == StateValue.BooleanValue(true) }["bulkSeen"]!!
        }
        assertEquals(StateValue.BooleanValue(true), bulkSeen.value)

        // Standard BLE notify (battery service) still works alongside framed GATT
        connection.emitNotification(BATTERY_CHAR, byteArrayOf(88))
        val battery = withTimeout(2_000) {
            session.state.entries.first { it["battery"]?.value == StateValue.IntValue(88) }["battery"]!!
        }
        assertEquals(StateSource.NOTIFICATION, battery.source)

        session.close()
    }

    @Test
    fun splitCharacteristicAction_writesToWriteCharAndReceivesAckOnNotifyCharPlusRefresh() = runBlocking {
        val definition = DefinitionJsonCodec.decode(v6SplitGattJson)
        val codec = definition.protocolFactory().packetCodec as StreamCodec
        val accumulator = codec.accumulator()
        val connection = FakeBleConnection(SERVICES)
        connection.onWrite = { write ->
            if (write.characteristic.uuid == DEFAULT_WRITE_UUID) {
                accumulator.feed(write.data).forEach { frame ->
                    val req = codec.decode(frame)
                    when (req.command) {
                        0x01 -> {
                            val ack = codec.encode(Packet(0x81, req.sequence, byteArrayOf(0x00)))
                            connection.emitNotification(DEFAULT_NOTIFY_CHAR, ack)
                        }
                        0x02 -> {
                            val status = codec.encode(Packet(0x0E, 0, byteArrayOf(0x02, 0x04, 0x02)))
                            connection.emitNotification(DEFAULT_NOTIFY_CHAR, status)
                        }
                    }
                }
            }
        }
        val session = factory.open(device, connection, definition)

        val result = session.execute(DeviceAction("anc.setMode", mapOf("value" to StateValue.IntValue(2))))
        assertTrue(result is ActionResult.Success)
        val refreshed = withTimeout(2_000) {
            session.state.entries.first { it["ancMode"]?.value == StateValue.StringValue("transparency") }["ancMode"]!!
        }
        assertEquals(StateValue.StringValue("transparency"), refreshed.value)
        assertTrue(connection.writes.any { it.characteristic.uuid == DEFAULT_WRITE_UUID && !it.withResponse })
        session.close()
    }

    @Test
    fun deviceSimulator_supportsSplitCharacteristicsAndFramedGatt() = runBlocking {
        val definition = DefinitionJsonCodec.decode(v6SplitGattJson)
        val topology = topologyOf(definition)
        val charUuids = topology.flatMap { it.characteristics.map { ch -> ch.uuid } }.toSet()
        assertTrue(DEFAULT_WRITE_UUID in charUuids)
        assertTrue(DEFAULT_NOTIFY_UUID in charUuids)
        assertTrue(BULK_WRITE_UUID in charUuids)
        assertTrue(BULK_NOTIFY_UUID in charUuids)

        val simulator = DeviceSimulator(definition, clock, Dispatchers.Unconfined)
        val session = simulator.start()

        val result = session.execute(DeviceAction("anc.setMode", mapOf("value" to StateValue.IntValue(1))))
        assertTrue(result is ActionResult.Success)
        assertTrue(simulator.writes.any { it.characteristicUuid == DEFAULT_WRITE_UUID })
        simulator.stop()
    }

    @Test
    fun openCancelledDuringRequestMtu_throwsCancellationExceptionAndCleansUp() = runBlocking {
        val definition = DefinitionJsonCodec.decode(v6SplitGattJson)
        val connection = FakeBleConnection(SERVICES)
        val mtuEntered = CompletableDeferred<Unit>()
        val mtuGate = CompletableDeferred<Int>()
        connection.onRequestMtu = {
            mtuEntered.complete(Unit)
            mtuGate.await()
        }

        var caught: Throwable? = null
        val job = launch {
            try {
                factory.open(device, connection, definition)
            } catch (error: Throwable) {
                caught = error
                throw error
            }
        }

        withTimeout(2_000) { mtuEntered.await() }
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertTrue(caught is CancellationException)
        assertTrue(connection.disconnected)
    }

    @Test
    fun bindNotifications_resolvesUnknownChannelSynchronouslyDuringOpen() = runBlocking {
        val valid = DefinitionJsonCodec.decode(v6SplitGattJson)
        val ancMode = valid.states.getValue("ancMode")
        val broken = valid.copy(
            states = valid.states + (
                "broken" to ancMode.copy(
                    key = "broken",
                    notify = ancMode.notify!!.copy(channel = "missing"),
                )
            ),
        )
        val connection = FakeBleConnection(SERVICES)
        val defaultFactory = DefinitionSessionFactory(DefaultDeviceRuntime(clock), Dispatchers.Default)

        val failure = runCatching { defaultFactory.open(device, connection, broken) }.exceptionOrNull()
        assertTrue(failure is DefinitionSessionException)
        assertTrue(failure?.message?.contains("Unknown transport channel 'missing'") == true)
        assertTrue(connection.disconnected)
    }

    @Test
    fun partialBindNotificationsFailure_cancelsEarlierNotificationCollectors() = runBlocking {
        val valid = DefinitionJsonCodec.decode(v6SplitGattJson)
        val battery = valid.states.getValue("battery")
        val ancMode = valid.states.getValue("ancMode")
        val broken = valid.copy(
            states = linkedMapOf(
                "battery" to battery,
                "zBroken" to ancMode.copy(
                    key = "zBroken",
                    notify = ancMode.notify!!.copy(channel = "missing"),
                ),
                "bulkSeen" to valid.states.getValue("bulkSeen"),
            ),
        )
        val fake = FakeBleConnection(SERVICES)
        val batteryStarted = AtomicInteger(0)
        val activeCollectors = AtomicInteger(0)
        val trackingConnection = object : BleConnection by fake {
            override fun notifications(characteristic: BleCharacteristic): Flow<ByteArray> =
                fake.notifications(characteristic)
                    .onStart {
                        if (characteristic.uuid == BATTERY_CHAR.uuid) {
                            batteryStarted.incrementAndGet()
                        }
                        activeCollectors.incrementAndGet()
                    }
                    .onCompletion {
                        activeCollectors.decrementAndGet()
                    }

            override fun notifications(
                characteristic: BleCharacteristic,
                onSubscribed: () -> Unit,
            ): Flow<ByteArray> = notifications(characteristic).onStart { onSubscribed() }
        }

        val failure = runCatching { factory.open(device, trackingConnection, broken) }.exceptionOrNull()
        assertTrue(failure is DefinitionSessionException)
        assertTrue(failure?.message?.contains("Unknown transport channel 'missing'") == true)
        assertEquals(1, batteryStarted.get())
        assertEquals(0, activeCollectors.get())
        assertTrue(fake.disconnected)
    }

    private companion object {
        const val DEFAULT_SERVICE = "0000fe2c-0000-1000-8000-00805f9b34fb"
        const val DEFAULT_WRITE = "0000fe2d-0000-1000-8000-00805f9b34fb"
        const val DEFAULT_NOTIFY = "0000fe2e-0000-1000-8000-00805f9b34fb"
        const val BULK_SERVICE = "0000fe30-0000-1000-8000-00805f9b34fb"
        const val BULK_WRITE = "0000fe31-0000-1000-8000-00805f9b34fb"
        const val BULK_NOTIFY = "0000fe32-0000-1000-8000-00805f9b34fb"
        const val BATTERY_SERVICE = "0000180f-0000-1000-8000-00805f9b34fb"
        const val BATTERY_CHAR_TEXT = "00002a19-0000-1000-8000-00805f9b34fb"

        val DEFAULT_WRITE_UUID: UUID = UUID.fromString(DEFAULT_WRITE)
        val DEFAULT_NOTIFY_UUID: UUID = UUID.fromString(DEFAULT_NOTIFY)
        val BULK_WRITE_UUID: UUID = UUID.fromString(BULK_WRITE)
        val BULK_NOTIFY_UUID: UUID = UUID.fromString(BULK_NOTIFY)

        val DEFAULT_WRITE_CHAR = BleCharacteristic(
            UUID.fromString(DEFAULT_SERVICE),
            DEFAULT_WRITE_UUID,
            setOf(BleCharacteristicProperty.WRITE, BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE),
        )
        val DEFAULT_NOTIFY_CHAR = BleCharacteristic(
            UUID.fromString(DEFAULT_SERVICE),
            DEFAULT_NOTIFY_UUID,
            setOf(BleCharacteristicProperty.NOTIFY),
        )
        val BULK_WRITE_CHAR = BleCharacteristic(
            UUID.fromString(BULK_SERVICE),
            BULK_WRITE_UUID,
            setOf(BleCharacteristicProperty.WRITE, BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE),
        )
        val BULK_NOTIFY_CHAR = BleCharacteristic(
            UUID.fromString(BULK_SERVICE),
            BULK_NOTIFY_UUID,
            setOf(BleCharacteristicProperty.NOTIFY),
        )
        val BATTERY_CHAR = BleCharacteristic(
            UUID.fromString(BATTERY_SERVICE),
            UUID.fromString(BATTERY_CHAR_TEXT),
            setOf(BleCharacteristicProperty.NOTIFY),
        )

        val SERVICES = listOf(
            BleService(UUID.fromString(DEFAULT_SERVICE), characteristics = listOf(DEFAULT_WRITE_CHAR, DEFAULT_NOTIFY_CHAR)),
            BleService(UUID.fromString(BULK_SERVICE), characteristics = listOf(BULK_WRITE_CHAR, BULK_NOTIFY_CHAR)),
            BleService(UUID.fromString(BATTERY_SERVICE), characteristics = listOf(BATTERY_CHAR)),
        )

        val v6SplitGattJson = """
            {
              "manifest": {
                "id": "test.gatt.v6.split",
                "displayName": "Split GATT v6",
                "version": "1.0.0",
                "schemaVersion": 6,
                "runtimeApi": 1,
                "requires": ["transport.gattStream", "transport.gattSplitCharacteristics", "framing.segmented"],
                "matchers": [{ "type": "namePrefix", "value": "Split" }]
              },
              "protocol": {
                "transport": {
                  "type": "gatt",
                  "service": "$DEFAULT_SERVICE",
                  "writeCharacteristic": "$DEFAULT_WRITE",
                  "notifyCharacteristic": "$DEFAULT_NOTIFY",
                  "withResponse": false,
                  "mtu": 247,
                  "channels": {
                    "bulk": {
                      "service": "$BULK_SERVICE",
                      "writeCharacteristic": "$BULK_WRITE",
                      "notifyCharacteristic": "$BULK_NOTIFY",
                      "withResponse": true,
                      "maxWriteChunkBytes": 12
                    }
                  }
                },
                "framing": {
                  "codec": "segmented",
                  "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 4096 },
                  "request": [
                    { "role": "magic", "width": 2, "hex": "AA 55" },
                    { "role": "command", "width": 1 },
                    { "role": "sequence", "width": 1 },
                    { "role": "length", "width": 2, "order": "little" },
                    { "role": "payload", "inLength": true }
                  ],
                  "response": [
                    { "role": "magic", "width": 2, "hex": "AA 55" },
                    { "role": "command", "width": 1 },
                    { "role": "sequence", "width": 1 },
                    { "role": "length", "width": 2, "order": "little" },
                    { "role": "payload", "inLength": true }
                  ]
                },
                "messages": {
                  "setAnc": { "fields": [{ "name": "mode", "type": "uint8" }] }
                },
                "transactions": {
                  "anc.set": { "requestCommand": 1, "requestMessage": "setAnc", "expectedCommand": 129, "timeoutMs": 300 },
                  "anc.get": { "requestCommand": 2, "requestPayload": "0204", "expectedCommand": 14, "matcher": { "command": 14 }, "timeoutMs": 300 },
                  "bulk.write": { "channel": "bulk", "requestCommand": 16, "requestPayload": "000102030405060708090A0B0C0D0E0F", "expectsResponse": false }
                }
              },
              "states": {
                "ancMode": {
                  "type": "enum",
                  "default": "off",
                  "enumValues": { "off": "Off", "anc": "ANC", "transparency": "Transparency" },
                  "notify": {
                    "matcher": { "command": 14, "payloadPrefix": "02 04" },
                    "decode": {
                      "map": {
                        "value": { "at": [{ "var": "raw" }, 2] },
                        "table": { "0": "off", "1": "anc", "2": "transparency" }
                      }
                    }
                  }
                },
                "battery": {
                  "type": "integer",
                  "default": 50,
                  "notify": {
                    "service": "$BATTERY_SERVICE",
                    "characteristic": "$BATTERY_CHAR_TEXT",
                    "decode": { "at": [{ "var": "raw" }, 0] }
                  }
                },
                "bulkSeen": { "type": "boolean", "default": false }
              },
              "actions": {
                "anc.setMode": {
                  "displayName": "Set ANC",
                  "parameters": [{ "name": "value", "type": "integer" }],
                  "transaction": "anc.set",
                  "arguments": { "mode": { "arg": "value" } },
                  "refresh": ["anc.get"]
                },
                "bulk.push": {
                  "displayName": "Bulk Push",
                  "transaction": "bulk.write"
                }
              },
              "triggers": {
                "bulkMarker": {
                  "channel": "bulk",
                  "matcher": { "command": 85 },
                  "program": [{ "op": "state.set", "key": "bulkSeen", "value": true }]
                }
              }
            }
        """.trimIndent()
    }
}
