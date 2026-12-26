package com.Fusion.Btremix.device.session

import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleManager
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.classic.api.RfcommConnection
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.core.logging.InMemoryLogger
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.FakeBleConnection
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GattCompanionResolverTest {

    @Test
    fun parseQcyManufacturerAddresses_decodesCapturedPayload() {
        val payload = hex("4D 5B 38 02 6E 64 64 00 00 00 00 33 C4 96 AB C3 14 C6 33 C4 96 AB C3 14")
        assertEquals(
            listOf("C4:33:96:14:C3:AB"),
            GattCompanionMatcher.parseQcyManufacturerAddresses(payload),
        )
    }

    @Test
    fun matches_acceptsAddressLinkedAndExactAppNameAndRejectsUnrelatedOrSameMac() {
        val classicMac = "C4:33:96:14:C3:AB"
        val companionMac = "C4:33:96:14:C3:FE"
        val payload = hex("4D 5B 38 02 6E 64 64 00 00 00 00 33 C4 96 AB C3 14 C6 33 C4 96 AB C3 14")

        assertTrue(
            GattCompanionMatcher.matches(
                sessionMac = classicMac,
                sessionName = "QCY Crossky C50S",
                candidateMac = companionMac,
                candidateName = "QCY Crossky C50S-APP",
                manufacturerData = mapOf(GattCompanionMatcher.QCY_MANUFACTURER_ID to payload),
            ),
        )
        assertTrue(
            GattCompanionMatcher.matches(
                sessionMac = classicMac,
                sessionName = "QCY Crossky C50S",
                candidateMac = companionMac,
                candidateName = null,
                manufacturerData = mapOf(GattCompanionMatcher.QCY_MANUFACTURER_ID to payload),
            ),
        )
        assertTrue(
            GattCompanionMatcher.matches(
                sessionMac = classicMac,
                sessionName = "QCY Crossky C50S",
                candidateMac = companionMac,
                candidateName = "QCY Crossky C50S-APP",
            ),
        )
        assertFalse(
            GattCompanionMatcher.matches(
                sessionMac = "10:20:30:40:50:60",
                sessionName = "QCY Crossky C50S",
                candidateMac = companionMac,
                candidateName = "Other",
                manufacturerData = mapOf(GattCompanionMatcher.QCY_MANUFACTURER_ID to payload),
            ),
        )
        assertFalse(
            GattCompanionMatcher.matches(
                sessionMac = classicMac,
                sessionName = "QCY Crossky C50S",
                candidateMac = classicMac,
                candidateName = "QCY Crossky C50S-APP",
                manufacturerData = mapOf(GattCompanionMatcher.QCY_MANUFACTURER_ID to payload),
            ),
        )
    }

    @Test
    fun deviceSessionOpener_resolvesCompanionKeepsClassicMacAndCachesResult() = runBlocking {
        val classicMac = "C4:33:96:14:C3:AB"
        val companionMac = "C4:33:96:14:C3:FE"
        val payload = hex("4D 5B 38 02 6E 64 64 00 00 00 00 33 C4 96 AB C3 14 C6 33 C4 96 AB C3 14")
        val serviceUuid = UUID.fromString(GattCompanionMatcher.QCY_SERVICE_UUID)
        val writeChar = BleCharacteristic(serviceUuid, UUID.fromString("00001001-0000-1000-8000-00805f9b34fb"))
        val notifyChar = BleCharacteristic(serviceUuid, UUID.fromString("00001002-0000-1000-8000-00805f9b34fb"))
        val service = BleService(serviceUuid, characteristics = listOf(writeChar, notifyChar))

        var scanCalls = 0
        val connectedMacs = mutableListOf<String>()
        val bleManager = object : BleManager {
            override fun scan(): Flow<BleScanResult> = emptyFlow()
            override fun scanCompanion(manufacturerId: Int?): Flow<BleScanResult> {
                scanCalls++
                return flowOf(
                    BleScanResult(
                        device = BleDevice(companionMac, "QCY Crossky C50S-APP", companionMac),
                        rssi = -52,
                        manufacturerData = mapOf(GattCompanionMatcher.QCY_MANUFACTURER_ID to payload),
                    ),
                )
            }
            override suspend fun stopScan() = Unit
            override suspend fun connect(device: BleDevice): BleConnection {
                connectedMacs += device.address
                return FakeBleConnection(listOf(service))
            }
        }
        val rfcomm = object : RfcommManager {
            override suspend fun bondedDevices(): List<ClassicDevice> = emptyList()
            override suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection = error("unused")
            override suspend fun close() = Unit
        }
        val logger = InMemoryLogger()
        val ble = BleRepository(bleManager, logger)
        val resolver = GattCompanionResolver(ble, rfcomm, scanTimeoutMs = 1_000L)
        val definition = DefinitionJsonCodec.decode(qcyDefinitionJson)
        val opener = DeviceSessionOpener(
            ble = ble,
            rfcomm = rfcomm,
            runtime = DefaultDeviceRuntime(),
            sessionFactory = DefinitionSessionFactory(dispatcher = Dispatchers.Unconfined),
            packages = DevicePackageRegistry(),
            companionResolver = resolver,
        )

        val first = opener.openSession(classicMac, "QCY Crossky C50S", definition)
        assertEquals(classicMac, first.device.address)
        assertEquals(1, scanCalls)
        assertEquals(listOf(companionMac), connectedMacs)
        first.close()

        val second = opener.openSession(classicMac, "QCY Crossky C50S", definition)
        assertEquals(classicMac, second.device.address)
        assertEquals(1, scanCalls)
        assertEquals(listOf(companionMac, companionMac), connectedMacs)
        second.close()
    }

    private fun hex(value: String): ByteArray =
        value.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    private val qcyDefinitionJson = """
        {
          "manifest": {
            "id": "qcy.c50s",
            "displayName": "QCY Crossky C50S",
            "version": "1.0.0",
            "schemaVersion": 6,
            "matchers": [{ "type": "nameRegex", "value": "(?i)^QCY[ _-]*Crossky[ _-]*C50S(?:-APP)?$" }]
          },
          "protocol": {
            "transport": {
              "type": "gatt",
              "service": "0000a001-0000-1000-8000-00805f9b34fb",
              "writeCharacteristic": "00001001-0000-1000-8000-00805f9b34fb",
              "notifyCharacteristic": "00001002-0000-1000-8000-00805f9b34fb",
              "withResponse": true
            }
          }
        }
    """.trimIndent()
}
