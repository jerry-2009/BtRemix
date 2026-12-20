package com.Fusion.Btremix.core.classic

import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleManager
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.classic.api.RfcommConnection
import com.Fusion.Btremix.core.classic.api.RfcommException
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.core.classic.api.RfcommTarget
import com.Fusion.Btremix.core.logging.InMemoryLogger
import com.Fusion.Btremix.definition.api.TransportDefinition
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.api.rfcommTargets
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.definition.session.FakeRfcommConnection
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.session.DeviceSessionOpener
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.StreamCodec
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RfcommTargetTest {
    @Test
    fun fixedChannel_preservesSecurityWithoutAddingServiceTargets() {
        val transport = TransportDefinition(type = TransportType.RFCOMM, fallbackChannels = listOf(9))
        assertEquals(listOf(RfcommTarget.Channel(9, true)), transport.rfcommTargets())
        assertEquals(listOf(RfcommTarget.Channel(9, false)), transport.copy(secure = false).rfcommTargets())
    }

    @Test
    fun channelTarget_rejectsOutOfRangeChannels() {
        val valid1 = RfcommTarget.Channel(1)
        val valid30 = RfcommTarget.Channel(30)
        assertEquals(1, valid1.channel)
        assertEquals(30, valid30.channel)

        listOf(0, -1, 31).forEach { invalid ->
            val thrown = runCatching { RfcommTarget.Channel(invalid) }.exceptionOrNull()
            assertTrue("Expected failure for channel $invalid", thrown is IllegalArgumentException)
        }
    }

    @Test
    fun transportRfcommTargets_ordersServiceUuidsBeforeDeduplicatedFallbackChannels() {
        val primary = "96cc203e-5068-46ad-b32d-e316f5e069ba"
        val fallback = "00001101-0000-1000-8000-00805f9b34fb"
        val transport = TransportDefinition(
            type = TransportType.RFCOMM,
            service = primary,
            fallbackServices = listOf(fallback, primary),
            fallbackChannels = listOf(12, 3, 12),
        )

        val targets = transport.rfcommTargets()
        assertEquals(
            listOf(
                RfcommTarget.ServiceUuid(UUID.fromString(primary)),
                RfcommTarget.ServiceUuid(UUID.fromString(fallback)),
                RfcommTarget.Channel(12),
                RfcommTarget.Channel(3),
            ),
            targets,
        )
    }

    @Test
    fun defaultConnectTargets_fallsBackToConnectWithUuidsOrThrowsWhenOnlyChannelsProvided() = runBlocking {
        val recordedUuids = mutableListOf<List<UUID>>()
        val legacyBackend = object : RfcommManager {
            override suspend fun bondedDevices(): List<ClassicDevice> = emptyList()
            override suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection = FakeRfcommConnection()
            override suspend fun connect(address: String, serviceUuids: List<UUID>): RfcommConnection {
                recordedUuids += serviceUuids
                return FakeRfcommConnection()
            }
            override suspend fun close() = Unit
        }

        val uuid = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
        legacyBackend.connectTargets("AA:BB:CC:DD:EE:FF", listOf(RfcommTarget.ServiceUuid(uuid), RfcommTarget.Channel(7)))
        assertEquals(listOf(listOf(uuid)), recordedUuids)

        val channelOnlyError = runCatching {
            legacyBackend.connectTargets("AA:BB:CC:DD:EE:FF", listOf(RfcommTarget.Channel(7)))
        }.exceptionOrNull()
        assertTrue(channelOnlyError is RfcommException)
    }

    @Test
    fun deviceSessionOpener_passesUuidAndChannelTargetsToRfcommManager() = runBlocking {
        val definition = DefinitionJsonCodec.decode(v6RfcommFallbackJson)
        val codec = definition.protocolFactory().packetCodec as StreamCodec
        val connection = FakeRfcommConnection(address = "AA:BB:CC:DD:EE:FF", name = "ChannelFallback")
        connection.onWrite = { frame ->
            val req = codec.decode(frame)
            if (req.command == 0x01) {
                connection.emit(codec.encode(Packet(0x81, req.sequence, byteArrayOf(0x01))))
            }
        }
        val receivedTargets = mutableListOf<List<RfcommTarget>>()
        val rfcomm = object : RfcommManager {
            override suspend fun bondedDevices(): List<ClassicDevice> = emptyList()
            override suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection =
                error("Expected connectTargets")
            override suspend fun connectTargets(address: String, targets: List<RfcommTarget>): RfcommConnection {
                receivedTargets += targets
                return connection
            }
            override suspend fun close() = Unit
        }
        val opener = DeviceSessionOpener(
            ble = BleRepository(NoOpBleManager(), InMemoryLogger()),
            rfcomm = rfcomm,
            runtime = DefaultDeviceRuntime(),
            sessionFactory = DefinitionSessionFactory(dispatcher = Dispatchers.Unconfined),
            packages = DevicePackageRegistry(),
        )

        val session = opener.openSession("AA:BB:CC:DD:EE:FF", "ChannelFallback", definition)
        assertEquals(
            listOf(
                listOf(
                    RfcommTarget.ServiceUuid(UUID.fromString("0000fd2d-0000-1000-8000-00805f9b34fb")),
                    RfcommTarget.ServiceUuid(UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")),
                    RfcommTarget.Channel(9),
                    RfcommTarget.Channel(14),
                ),
            ),
            receivedTargets,
        )
        val actionResult = session.execute(DeviceAction("ping"))
        assertTrue(actionResult is ActionResult.Success)
        session.close()
    }

    private class NoOpBleManager : BleManager {
        override fun scan(): Flow<BleScanResult> = emptyFlow()
        override suspend fun stopScan() = Unit
        override suspend fun connect(device: BleDevice) = error("BLE not used")
    }

    private val v6RfcommFallbackJson = """
        {
          "manifest": {
            "id": "test.rfcomm.fallback",
            "displayName": "RFCOMM Fallback",
            "version": "1.0.0",
            "schemaVersion": 6,
            "matchers": [{ "type": "namePrefix", "value": "Channel" }]
          },
          "protocol": {
            "transport": {
              "type": "rfcomm",
              "service": "0000fd2d-0000-1000-8000-00805f9b34fb",
              "fallbackServices": ["00001101-0000-1000-8000-00805f9b34fb"],
              "fallbackChannels": [9, 14]
            },
            "framing": {
              "codec": "framed",
              "header": 250,
              "trailer": 251,
              "checksum": "none",
              "splitter": { "function": "delimited", "maxFrameBytes": 256 }
            },
            "transactions": {
              "ping": { "requestCommand": 1, "expectedCommand": 129 }
            }
          },
          "actions": {
            "ping": { "displayName": "Ping", "transaction": "ping" }
          }
        }
    """.trimIndent()
}
