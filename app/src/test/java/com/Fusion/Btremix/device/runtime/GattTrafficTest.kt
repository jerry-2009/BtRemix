package com.Fusion.Btremix.device.runtime

import com.Fusion.Btremix.core.bluetooth.GattByteStream
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.protocol.api.ChecksumCoverage
import com.Fusion.Btremix.protocol.api.ChecksumSpec
import com.Fusion.Btremix.protocol.api.Endianness
import com.Fusion.Btremix.protocol.api.FrameSplitterSpec
import com.Fusion.Btremix.protocol.api.FramingLayout
import com.Fusion.Btremix.protocol.api.FramingSpec
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.codec.framed.FramedStreamCodec
import com.Fusion.Btremix.protocol.stream.StreamTransport
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Milestone 4: the session emits every GATT read/write/notification so the monitor can record it. */
class GattTrafficTest {
    private val clock = Clock.fixed(Instant.parse("2026-10-03T00:00:00Z"), ZoneOffset.UTC)
    private val device = BleDevice("AA:BB", "Fusion")

    @Test
    fun readAndWrite_arePublishedAsEvents() = runBlocking {
        val connection = FakeBleConnection(readValue = byteArrayOf(0x0A))
        val session = DefaultDeviceRuntime(clock).open(device, connection)
        val characteristic = connection.discoverServices().first().let { service ->
            BleCharacteristic(service.uuid, FakeBleConnection.DEFAULT_CHARACTERISTIC_UUID)
        }

        val read = async(start = CoroutineStart.UNDISPATCHED) { session.events.first { it is DeviceEvent.GattRead } }
        session.read(characteristic)
        val readEvent = read.await() as DeviceEvent.GattRead
        assertArrayEquals(byteArrayOf(0x0A), readEvent.data)
        assertEquals(characteristic, readEvent.characteristic)

        val write = async(start = CoroutineStart.UNDISPATCHED) { session.events.first { it is DeviceEvent.GattWritten } }
        session.write(characteristic, byteArrayOf(0x01, 0x02), withResponse = false)
        val writeEvent = write.await() as DeviceEvent.GattWritten
        assertArrayEquals(byteArrayOf(0x01, 0x02), writeEvent.data)
        assertTrue(!writeEvent.withResponse)

        session.close()
    }

    @Test
    fun notifications_areTaggedWithTheirCharacteristic() = runBlocking {
        val connection = FakeBleConnection()
        val session = DefaultDeviceRuntime(clock).open(device, connection)
        val service = connection.discoverServices().single()
        val characteristic = BleCharacteristic(service.uuid, FakeBleConnection.DEFAULT_CHARACTERISTIC_UUID)
        val received = async(start = CoroutineStart.UNDISPATCHED) { session.events.first { it is DeviceEvent.NotificationReceived } }

        launch(start = CoroutineStart.UNDISPATCHED) { session.notifications(characteristic).first() }
        connection.emitNotification(characteristic, byteArrayOf(0x2A))

        val event = received.await() as DeviceEvent.NotificationReceived
        assertArrayEquals(byteArrayOf(0x2A), event.data)
        session.close()
    }

    @Test
    fun requestMtu_delegatesToConnectionAndUpdatesStateFlow() = runBlocking {
        val connection = FakeBleConnection()
        val session = DefaultDeviceRuntime(clock).open(device, connection)

        assertEquals(23, session.mtu.value)
        val negotiated = session.requestMtu(247)

        assertEquals(247, negotiated)
        assertEquals(247, session.mtu.value)
        assertEquals(listOf(247), connection.mtuRequests)
        session.close()
    }

    @Test
    fun gattByteStreamOverSession_preservesGattWrittenAndNotificationReceivedEvents() = runBlocking {
        val connection = FakeBleConnection()
        val session = DefaultDeviceRuntime(clock).open(device, connection)
        val service = connection.discoverServices().single()
        val characteristic = BleCharacteristic(service.uuid, FakeBleConnection.DEFAULT_CHARACTERISTIC_UUID)
        val codec = FramedStreamCodec(
            FramingSpec(
                header = 0x3E,
                trailer = 0x3C,
                escape = 0x3D,
                escapeMask = 0xEF,
                checksum = ChecksumSpec.legacy("sum8").copy(coverage = ChecksumCoverage.BODY),
                layout = FramingLayout(
                    messageTypeOffset = 0,
                    sequenceOffset = 1,
                    lengthOffset = 2,
                    lengthBytes = 4,
                    lengthByteOrder = Endianness.BIG,
                ),
                splitter = FrameSplitterSpec("delimited", 4096),
            ),
        )
        val stream = GattByteStream(
            writeChunk = { chunk -> session.write(characteristic, chunk, withResponse = false) },
            incoming = { session.notifications(characteristic) },
            maxPayloadBytes = { (session.mtu.value - GattByteStream.ATT_HEADER_BYTES).coerceAtLeast(1) },
        )
        val transport = StreamTransport(stream, codec, Dispatchers.Unconfined)

        val writtenEvents = mutableListOf<DeviceEvent.GattWritten>()
        val writeCollector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            session.events.collect { event ->
                if (event is DeviceEvent.GattWritten) writtenEvents += event
            }
        }
        transport.write(codec.encode(Packet(0x0C, 0, ByteArray(25) { it.toByte() })))
        assertTrue(writtenEvents.size >= 2)
        assertTrue(writtenEvents.all { !it.withResponse && it.data.size <= 20 })
        writeCollector.cancel()

        val wire = codec.encode(Packet(0x0E, 1, ByteArray(22) { (it + 1).toByte() }))
        val notifyEvents = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            session.events.filterIsInstance<DeviceEvent.NotificationReceived>().take(2).toList()
        }
        val decodedPacket = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            transport.packets().first()
        }
        connection.emitNotification(characteristic, wire.copyOfRange(0, 20))
        connection.emitNotification(characteristic, wire.copyOfRange(20, wire.size))

        val packet = decodedPacket.await()
        assertEquals(0x0E, packet.command)
        assertEquals(22, packet.payload.size)
        assertEquals(2, notifyEvents.await().size)
        transport.close()
        session.close()
    }
}
