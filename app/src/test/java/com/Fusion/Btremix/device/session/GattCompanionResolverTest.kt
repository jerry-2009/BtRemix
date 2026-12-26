package com.Fusion.Btremix.device.session

import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleError
import com.Fusion.Btremix.core.bluetooth.api.BleException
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
import org.junit.Assert.assertTrue
import org.junit.Test

class GattCompanionResolverTest {

    @Test
    fun sameDefinitionScan_resolvesCompanionKeepsClassicMacAndCachesResult() = runBlocking {
        val classicMac = "C4:33:96:14:C3:AB"
        val companionMac = "C4:33:96:14:C3:FE"

        var scanCalls = 0
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                scanCalls++
                flowOf(
                    BleScanResult(
                        device = BleDevice(companionMac, "QCY Crossky C50S-APP", companionMac),
                        rssi = -52,
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                if (dev.address == classicMac) {
                    throw BleException(BleError.Timeout("Direct Classic MAC connect timed out"))
                }
                gattConnection(SERVICE_UUID, WRITE_UUID, NOTIFY_UUID)
            },
        )
        val definition = DefinitionJsonCodec.decode(qcyStyleDefinitionJson)
        val opener = buildOpener(bleManager)

        val first = opener.openSession(classicMac, "QCY Crossky C50S", definition)
        assertEquals(classicMac, first.device.address)
        assertEquals(1, scanCalls)
        assertEquals(listOf(classicMac, companionMac), connectedMacs)
        first.close()

        val second = opener.openSession(classicMac, "QCY Crossky C50S", definition)
        assertEquals(classicMac, second.device.address)
        assertEquals(1, scanCalls)
        assertEquals(listOf(classicMac, companionMac, companionMac), connectedMacs)
        second.close()
    }

    @Test
    fun sameDefinitionScan_ranksHigherMacAffinityAboveStrongerRssiUnrelatedDevice() = runBlocking {
        val myClassicMac = "C4:33:96:14:C3:AB"
        val otherCompanionMac = "AA:BB:CC:DD:EE:11"
        val myCompanionMac = "C4:33:96:14:C3:FE"

        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                flowOf(
                    BleScanResult(
                        device = BleDevice(otherCompanionMac, "QCY Crossky C50S-APP", otherCompanionMac),
                        rssi = -40,
                    ),
                    BleScanResult(
                        device = BleDevice(myCompanionMac, "QCY Crossky C50S-APP", myCompanionMac),
                        rssi = -52,
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                if (dev.address == myClassicMac) {
                    throw BleException(BleError.Timeout("Classic MAC rejected GATT"))
                }
                gattConnection(SERVICE_UUID, WRITE_UUID, NOTIFY_UUID)
            },
        )
        val definition = DefinitionJsonCodec.decode(qcyStyleDefinitionJson)
        val opener = buildOpener(bleManager)

        val session = opener.openSession(myClassicMac, "QCY Crossky C50S", definition)
        assertEquals(myClassicMac, session.device.address)
        assertEquals(listOf(myClassicMac, myCompanionMac), connectedMacs)
        session.close()
    }

    @Test
    fun sameDefinitionScan_handlesUlBitFlippedFirstByte() = runBlocking {
        val myClassicMac = "C4:33:96:14:C3:AB"
        val unrelatedMac = "AA:BB:CC:DD:EE:11"
        val ulFlippedMac = "C6:33:96:14:C3:AB"

        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                flowOf(
                    BleScanResult(
                        device = BleDevice(unrelatedMac, "QCY Crossky C50S-APP", unrelatedMac),
                        rssi = -38,
                    ),
                    BleScanResult(
                        device = BleDevice(ulFlippedMac, "QCY Crossky C50S-APP", ulFlippedMac),
                        rssi = -58,
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                if (dev.address == myClassicMac) {
                    throw BleException(BleError.Timeout("Classic MAC rejected GATT"))
                }
                gattConnection(SERVICE_UUID, WRITE_UUID, NOTIFY_UUID)
            },
        )
        val definition = DefinitionJsonCodec.decode(qcyStyleDefinitionJson)
        val opener = buildOpener(bleManager)

        val session = opener.openSession(myClassicMac, "QCY Crossky C50S", definition)
        assertEquals(myClassicMac, session.device.address)
        assertEquals(listOf(myClassicMac, ulFlippedMac), connectedMacs)
        session.close()
    }

    @Test
    fun manualOverride_connectsDirectlyWithoutDirectAttemptOrScanAndSupportsUnmatchedName() = runBlocking {
        val classicMac = "AA:BB:CC:DD:EE:01"
        val manualBleMac = "11:22:33:44:55:66"

        var scanCalls = 0
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                scanCalls++
                flowOf(
                    BleScanResult(
                        device = BleDevice(manualBleMac, "CeramicsX-BLE", manualBleMac),
                        rssi = -45,
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                gattConnection(ALT_SERVICE_UUID, ALT_WRITE_UUID, ALT_NOTIFY_UUID)
            },
        )
        val definition = DefinitionJsonCodec.decode(strictNameDefinitionJson)
        val opener = buildOpener(
            bleManager = bleManager,
            companionOverrideOf = { mac -> if (mac.equals(classicMac, ignoreCase = true)) manualBleMac else null },
        )

        val session = opener.openSession(classicMac, "ROSE Ceramics X", definition)
        assertEquals(classicMac, session.device.address)
        assertEquals(0, scanCalls)
        assertEquals(listOf(manualBleMac), connectedMacs)
        session.close()
    }

    @Test
    fun directBleTap_connectsDirectlyWithoutScanning() = runBlocking {
        val bleMac = "C4:33:96:14:C3:FE"
        var scanCalls = 0
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                scanCalls++
                emptyFlow()
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                gattConnection(SERVICE_UUID, WRITE_UUID, NOTIFY_UUID)
            },
        )
        val definition = DefinitionJsonCodec.decode(qcyStyleDefinitionJson)
        val opener = buildOpener(bleManager)

        val session = opener.openSession(bleMac, "QCY Crossky C50S-APP", definition)
        assertEquals(bleMac, session.device.address)
        assertEquals(0, scanCalls)
        assertEquals(listOf(bleMac), connectedMacs)
        session.close()
    }

    @Test
    fun staleCache_invalidatesAndRecoversViaRescan() = runBlocking {
        val classicMac = "C4:33:96:14:C3:AB"
        val staleMac = "C4:33:96:14:C3:FE"
        val freshMac = "C4:33:96:14:C3:FD"

        var scanCalls = 0
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                scanCalls++
                flowOf(
                    BleScanResult(
                        device = BleDevice(staleMac, "QCY Crossky C50S-APP", staleMac),
                        rssi = -40,
                    ),
                    BleScanResult(
                        device = BleDevice(freshMac, "QCY Crossky C50S-APP", freshMac),
                        rssi = -50,
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                if (dev.address != freshMac) {
                    throw BleException(BleError.Timeout("Unavailable"))
                }
                gattConnection(SERVICE_UUID, WRITE_UUID, NOTIFY_UUID)
            },
        )
        val definition = DefinitionJsonCodec.decode(qcyStyleDefinitionJson)
        val opener = buildOpener(
            bleManager = bleManager,
            seedCache = { it.remember(classicMac, BleDevice(staleMac, "QCY Crossky C50S-APP", staleMac)) },
        )

        val session = opener.openSession(classicMac, "QCY Crossky C50S", definition)
        assertEquals(classicMac, session.device.address)
        assertEquals(1, scanCalls)
        assertEquals(listOf(staleMac, classicMac, freshMac), connectedMacs)
        session.close()
    }

    @Test
    fun directMissingService_disconnectsDirectAndFallsBackToCompanion() = runBlocking {
        val classicMac = "C4:33:96:14:C3:AB"
        val companionMac = "C4:33:96:14:C3:FE"

        var directDisconnected = false
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                flowOf(
                    BleScanResult(
                        device = BleDevice(companionMac, "QCY Crossky C50S-APP", companionMac),
                        rssi = -52,
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                if (dev.address == classicMac) {
                    val delegate = FakeBleConnection(emptyList())
                    object : BleConnection by delegate {
                        override suspend fun disconnect() {
                            directDisconnected = true
                            delegate.disconnect()
                        }
                    }
                } else {
                    gattConnection(SERVICE_UUID, WRITE_UUID, NOTIFY_UUID)
                }
            },
        )
        val definition = DefinitionJsonCodec.decode(qcyStyleDefinitionJson)
        val opener = buildOpener(bleManager)

        val session = opener.openSession(classicMac, "QCY Crossky C50S", definition)
        assertTrue("Direct GATT connection lacking required service must be disconnected", directDisconnected)
        assertEquals(classicMac, session.device.address)
        assertEquals(listOf(classicMac, companionMac), connectedMacs)
        session.close()
    }

    @Test
    fun bondedMatchingCandidate_triedBeforeScanAndFallsBackToScanIfBondedFails() = runBlocking {
        val classicMac = "C4:33:96:14:C3:AB"
        val bondedSiblingMac = "C4:33:96:14:C3:FC"
        val scannedSiblingMac = "C4:33:96:14:C3:FE"

        var scanCalls = 0
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                scanCalls++
                flowOf(
                    BleScanResult(
                        device = BleDevice(bondedSiblingMac, "QCY Crossky C50S-APP", bondedSiblingMac),
                        rssi = -40,
                    ),
                    BleScanResult(
                        device = BleDevice(scannedSiblingMac, "QCY Crossky C50S-APP", scannedSiblingMac),
                        rssi = -52,
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                if (dev.address != scannedSiblingMac) {
                    throw BleException(BleError.Timeout("Unavailable"))
                }
                gattConnection(SERVICE_UUID, WRITE_UUID, NOTIFY_UUID)
            },
        )
        val rfcomm = object : RfcommManager {
            override suspend fun bondedDevices(): List<ClassicDevice> = listOf(
                ClassicDevice(address = classicMac, name = "QCY Crossky C50S"),
                ClassicDevice(address = bondedSiblingMac, name = "QCY Crossky C50S-APP"),
            )

            override suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection = error("unused")
            override suspend fun close() = Unit
        }
        val definition = DefinitionJsonCodec.decode(qcyStyleDefinitionJson)
        val opener = buildOpener(bleManager = bleManager, rfcomm = rfcomm)

        val session = opener.openSession(classicMac, "QCY Crossky C50S", definition)
        assertEquals(classicMac, session.device.address)
        assertEquals(1, scanCalls)
        assertEquals(listOf(classicMac, bondedSiblingMac, scannedSiblingMac), connectedMacs)
        session.close()
    }

    private fun gattConnection(serviceUuid: UUID, writeUuid: UUID, notifyUuid: UUID): BleConnection {
        val writeChar = BleCharacteristic(serviceUuid, writeUuid)
        val notifyChar = BleCharacteristic(serviceUuid, notifyUuid)
        return FakeBleConnection(listOf(BleService(serviceUuid, characteristics = listOf(writeChar, notifyChar))))
    }

    private fun buildOpener(
        bleManager: BleManager,
        rfcomm: RfcommManager = emptyRfcomm(),
        companionOverrideOf: (String) -> String? = { null },
        seedCache: (GattCompanionResolver) -> Unit = {},
    ): DeviceSessionOpener {
        val ble = BleRepository(bleManager, InMemoryLogger())
        val resolver = GattCompanionResolver(
            ble = ble,
            rfcomm = rfcomm,
            companionOverrideOf = companionOverrideOf,
            scanTimeoutMs = 1_000L,
            settleWindowMs = 100L,
        ).also(seedCache)
        return DeviceSessionOpener(
            ble = ble,
            rfcomm = rfcomm,
            runtime = DefaultDeviceRuntime(),
            sessionFactory = DefinitionSessionFactory(dispatcher = Dispatchers.Unconfined),
            packages = DevicePackageRegistry(),
            companionResolver = resolver,
        )
    }

    private fun fakeBleManager(
        onScan: () -> Flow<BleScanResult>,
        onConnect: suspend (BleDevice) -> BleConnection,
    ) = object : BleManager {
        override fun scan(): Flow<BleScanResult> = emptyFlow()
        override fun scanCompanion(manufacturerId: Int?): Flow<BleScanResult> = onScan()
        override suspend fun stopScan() = Unit
        override suspend fun connect(device: BleDevice): BleConnection = onConnect(device)
    }

    private fun emptyRfcomm() = object : RfcommManager {
        override suspend fun bondedDevices(): List<ClassicDevice> = emptyList()
        override suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection = error("unused")
        override suspend fun close() = Unit
    }

    private companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000a001-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID: UUID = UUID.fromString("00001001-0000-1000-8000-00805f9b34fb")
        val NOTIFY_UUID: UUID = UUID.fromString("00001002-0000-1000-8000-00805f9b34fb")

        val ALT_SERVICE_UUID: UUID = UUID.fromString("0000fdb3-0000-1000-8000-00805f9b34fb")
        val ALT_WRITE_UUID: UUID = UUID.fromString("0000ff16-0000-1000-8000-00805f9b34fb")
        val ALT_NOTIFY_UUID: UUID = UUID.fromString("0000ff17-0000-1000-8000-00805f9b34fb")
    }

    private val qcyStyleDefinitionJson = """
        {
          "manifest": {
            "id": "qcy.c50s",
            "displayName": "QCY Crossky C50S",
            "version": "1.0.0",
            "schemaVersion": 6,
            "matchers": [{ "type": "nameRegex", "value": "(?i)^(?:QYCC50S|(?:QCY[ _-]*)?Crossky[ _-]*C50S)(?:-APP)?$" }]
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

    private val strictNameDefinitionJson = """
        {
          "manifest": {
            "id": "rose.ceramicsx",
            "displayName": "ROSE Ceramics X",
            "version": "1.0.0",
            "schemaVersion": 6,
            "matchers": [{ "type": "nameRegex", "value": "(?i)^ROSE[ _-]*Ceramics[ _-]*X$" }]
          },
          "protocol": {
            "transport": {
              "type": "gatt",
              "service": "0000fdb3-0000-1000-8000-00805f9b34fb",
              "writeCharacteristic": "0000ff16-0000-1000-8000-00805f9b34fb",
              "notifyCharacteristic": "0000ff17-0000-1000-8000-00805f9b34fb",
              "withResponse": false
            }
          }
        }
    """.trimIndent()
}
