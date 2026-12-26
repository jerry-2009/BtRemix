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
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.packages.PackageDriver
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.definition.session.ResolvedDriverBundle
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.FakeBleConnection
import com.Fusion.Btremix.driver.DriverVmFactory
import com.Fusion.Btremix.driver.QuickJsVm
import java.nio.file.Files
import java.nio.file.Path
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

    private val qcyDriverBytes: ByteArray by lazy {
        Files.readAllBytes(Path.of("../packs/drivers/qcy.c50s.driver/driver/driver.js"))
    }
    private val roseDriverBytes: ByteArray by lazy {
        Files.readAllBytes(Path.of("../packs/drivers/rose.ceramicsx.driver/driver/driver.js"))
    }

    @Test
    fun qcyDriver_resolvesCapturedPayloadKeepsClassicMacAndCachesResult() = runBlocking {
        val classicMac = "C4:33:96:14:C3:AB"
        val companionMac = "C4:33:96:14:C3:FE"
        val payload = hex("4D 5B 38 02 6E 64 64 00 00 00 00 33 C4 96 AB C3 14 C6 33 C4 96 AB C3 14")

        var scanCalls = 0
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                scanCalls++
                flowOf(
                    BleScanResult(
                        device = BleDevice(companionMac, "QCY Crossky C50S-APP", companionMac),
                        rssi = -52,
                        manufacturerData = mapOf(0x521C to payload),
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                qcyConnection()
            },
        )
        val definition = DefinitionJsonCodec.decode(qcyDefinitionJson)
        val bundle = ResolvedDriverBundle(PackageDriver.fromBytes(qcyDriverBytes))
        val opener = buildOpener(bleManager, bundle)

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

    @Test
    fun qcyDriver_rejectsSameModelWithDifferentManufacturerMac() = runBlocking {
        val myClassicMac = "C4:33:96:14:C3:AB"
        val otherCompanionMac = "AA:BB:CC:DD:EE:11"
        val myCompanionMac = "C4:33:96:14:C3:FE"
        val otherPayload = hex("4D 5B 38 02 6E 64 64 00 00 00 00 22 11 33 66 55 44 C6 22 11 33 66 55 44")
        val myPayload = hex("4D 5B 38 02 6E 64 64 00 00 00 00 33 C4 96 AB C3 14 C6 33 C4 96 AB C3 14")

        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                flowOf(
                    BleScanResult(
                        device = BleDevice(otherCompanionMac, "QCY Crossky C50S-APP", otherCompanionMac),
                        rssi = -40,
                        manufacturerData = mapOf(0x521C to otherPayload),
                    ),
                    BleScanResult(
                        device = BleDevice(myCompanionMac, "QCY Crossky C50S-APP", myCompanionMac),
                        rssi = -52,
                        manufacturerData = mapOf(0x521C to myPayload),
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                qcyConnection()
            },
        )
        val definition = DefinitionJsonCodec.decode(qcyDefinitionJson)
        val bundle = ResolvedDriverBundle(PackageDriver.fromBytes(qcyDriverBytes))
        val opener = buildOpener(bleManager, bundle)

        val session = opener.openSession(myClassicMac, "QCY Crossky C50S", definition)
        assertEquals(myClassicMac, session.device.address)
        assertEquals(listOf(myCompanionMac), connectedMacs)
        session.close()
    }

    @Test
    fun qcyDriver_directCompanionTapSkipsScan() = runBlocking {
        val companionMac = "C4:33:96:14:C3:FE"
        var scanCalls = 0
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                scanCalls++
                emptyFlow()
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                qcyConnection()
            },
        )
        val definition = DefinitionJsonCodec.decode(qcyDefinitionJson)
        val bundle = ResolvedDriverBundle(PackageDriver.fromBytes(qcyDriverBytes))
        val opener = buildOpener(bleManager, bundle)

        val session = opener.openSession(companionMac, "QCY Crossky C50S-APP", definition)
        assertEquals(companionMac, session.device.address)
        assertEquals(0, scanCalls)
        assertEquals(listOf(companionMac), connectedMacs)
        session.close()
    }

    @Test
    fun roseDriver_resolvesCeramicsXBleCompanion() = runBlocking {
        val classicMac = "10:20:30:40:50:60"
        val companionMac = "10:20:30:40:50:61"
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                flowOf(
                    BleScanResult(
                        device = BleDevice(companionMac, "CeramicsX-BLE", companionMac),
                        rssi = -48,
                    ),
                )
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                roseConnection()
            },
        )
        val definition = DefinitionJsonCodec.decode(roseDefinitionJson)
        val bundle = ResolvedDriverBundle(PackageDriver.fromBytes(roseDriverBytes))
        val opener = buildOpener(bleManager, bundle)

        val session = opener.openSession(classicMac, "ROSE Ceramics X", definition)
        assertEquals(classicMac, session.device.address)
        assertEquals(listOf(companionMac), connectedMacs)
        session.close()
    }

    @Test
    fun definitionWithoutCompanionCapability_neverScansOrOpensVm() = runBlocking {
        val mac = "00:11:22:33:44:55"
        val serviceUuid = UUID.fromString("0000abcd-0000-1000-8000-00805f9b34fb")
        val writeChar = BleCharacteristic(serviceUuid, UUID.fromString("0000ab01-0000-1000-8000-00805f9b34fb"))
        val notifyChar = BleCharacteristic(serviceUuid, UUID.fromString("0000ab02-0000-1000-8000-00805f9b34fb"))
        val service = BleService(serviceUuid, characteristics = listOf(writeChar, notifyChar))

        var scanCalls = 0
        var vmOpens = 0
        val connectedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                scanCalls++
                emptyFlow()
            },
            onConnect = { dev ->
                connectedMacs += dev.address
                FakeBleConnection(listOf(service))
            },
        )
        val rfcomm = emptyRfcomm()
        val ble = BleRepository(bleManager, InMemoryLogger())
        val vmFactory = DriverVmFactory {
            vmOpens++
            QuickJsVm()
        }
        val resolver = GattCompanionResolver(
            ble = ble,
            rfcomm = rfcomm,
            driverFactory = vmFactory,
            resolveDriverBundle = { ResolvedDriverBundle(PackageDriver.fromBytes(qcyDriverBytes)) },
        )
        val opener = DeviceSessionOpener(
            ble = ble,
            rfcomm = rfcomm,
            runtime = DefaultDeviceRuntime(),
            sessionFactory = DefinitionSessionFactory(dispatcher = Dispatchers.Unconfined),
            packages = DevicePackageRegistry(),
            companionResolver = resolver,
        )
        val plainDef = DefinitionJsonCodec.decode(plainGattDefinitionJson)
        val session = opener.openSession(mac, "Plain Earbuds", plainDef)
        assertEquals(0, scanCalls)
        assertEquals(0, vmOpens)
        assertEquals(listOf(mac), connectedMacs)
        assertFalse(plainDef.manifest.requiresCompanionPeer)
        session.close()
    }

    @Test
    fun staleCachedCompanion_isInvalidatedAndTriggersRescan() = runBlocking {
        val classicMac = "C4:33:96:14:C3:AB"
        val staleMac = "C4:33:96:14:C3:00"
        val freshMac = "C4:33:96:14:C3:FE"
        val payload = hex("4D 5B 38 02 6E 64 64 00 00 00 00 33 C4 96 AB C3 14 C6 33 C4 96 AB C3 14")
        var scanCalls = 0
        val attemptedMacs = mutableListOf<String>()
        val bleManager = fakeBleManager(
            onScan = {
                scanCalls++
                flowOf(
                    BleScanResult(
                        device = BleDevice(freshMac, "QCY Crossky C50S-APP", freshMac),
                        rssi = -52,
                        manufacturerData = mapOf(0x521C to payload),
                    ),
                )
            },
            onConnect = { dev ->
                attemptedMacs += dev.address
                if (dev.address == staleMac) throw BleException(BleError.Timeout("stale"))
                qcyConnection()
            },
        )
        val opener = buildOpener(
            bleManager = bleManager,
            bundle = ResolvedDriverBundle(PackageDriver.fromBytes(qcyDriverBytes)),
            seedCache = { it.remember(classicMac, BleDevice(staleMac, "QCY Crossky C50S-APP", staleMac)) },
        )
        val definition = DefinitionJsonCodec.decode(qcyDefinitionJson)
        val session = opener.openSession(classicMac, "QCY Crossky C50S", definition)
        assertEquals(classicMac, session.device.address)
        assertEquals(listOf(staleMac, freshMac), attemptedMacs)
        assertEquals(1, scanCalls)
        assertTrue(definition.manifest.requiresCompanionPeer)
        session.close()
    }

    private fun qcyConnection(): FakeBleConnection {
        val serviceUuid = UUID.fromString("0000a001-0000-1000-8000-00805f9b34fb")
        val writeChar = BleCharacteristic(serviceUuid, UUID.fromString("00001001-0000-1000-8000-00805f9b34fb"))
        val notifyChar = BleCharacteristic(serviceUuid, UUID.fromString("00001002-0000-1000-8000-00805f9b34fb"))
        return FakeBleConnection(listOf(BleService(serviceUuid, characteristics = listOf(writeChar, notifyChar)))).apply {
            onWrite = { write ->
                if (write.data.contentEquals(hex("ff 03 fe 01 2f"))) {
                    emitNotification(notifyChar, hex("ff 05 2f 03 50 c1 5f"))
                } else if (write.data.contentEquals(hex("ff 03 fe 01 0c"))) {
                    emitNotification(notifyChar, hex("ff 03 0c 01 00"))
                }
            }
        }
    }

    private fun roseConnection(): FakeBleConnection {
        val serviceUuid = UUID.fromString("0000fdb3-0000-1000-8000-00805f9b34fb")
        val writeChar = BleCharacteristic(serviceUuid, UUID.fromString("0000ff16-0000-1000-8000-00805f9b34fb"))
        val notifyChar = BleCharacteristic(serviceUuid, UUID.fromString("0000ff17-0000-1000-8000-00805f9b34fb"))
        return FakeBleConnection(listOf(BleService(serviceUuid, characteristics = listOf(writeChar, notifyChar)))).apply {
            onWrite = { write ->
                if (write.data.contentEquals(hex("00 27 01 00 01 0c"))) {
                    emitNotification(notifyChar, hex("00 27 02 00 03 0c 01 03"))
                }
            }
        }
    }

    private fun buildOpener(
        bleManager: BleManager,
        bundle: ResolvedDriverBundle,
        seedCache: (GattCompanionResolver) -> Unit = {},
    ): DeviceSessionOpener {
        val rfcomm = emptyRfcomm()
        val ble = BleRepository(bleManager, InMemoryLogger())
        val vmFactory = DriverVmFactory { QuickJsVm() }
        val resolver = GattCompanionResolver(
            ble = ble,
            rfcomm = rfcomm,
            driverFactory = vmFactory,
            resolveDriverBundle = { _: LoadedDeviceDefinition -> bundle },
            defaultScanTimeoutMs = 1_000L,
        ).also(seedCache)
        return DeviceSessionOpener(
            ble = ble,
            rfcomm = rfcomm,
            runtime = DefaultDeviceRuntime(),
            sessionFactory = DefinitionSessionFactory(
                dispatcher = Dispatchers.Unconfined,
                driverFactory = vmFactory,
                resolveDriverBundle = { bundle },
                driverInitTimeoutMs = 3_000L,
            ),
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

    private fun hex(value: String): ByteArray =
        value.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    private val qcyDefinitionJson = """
        {
          "manifest": {
            "id": "qcy.c50s",
            "displayName": "QCY Crossky C50S",
            "version": "1.0.1",
            "schemaVersion": 7,
            "runtimeApi": 3,
            "requires": ["driver.sandbox.v1", "driver.companionPeer"],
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
          },
          "driverRef": { "id": "qcy.c50s.driver" }
        }
    """.trimIndent()

    private val roseDefinitionJson = """
        {
          "manifest": {
            "id": "rose.ceramicsx",
            "displayName": "ROSE Ceramics X",
            "version": "1.0.1",
            "schemaVersion": 7,
            "runtimeApi": 3,
            "requires": ["driver.sandbox.v1", "driver.companionPeer"],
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
          },
          "driverRef": { "id": "rose.ceramicsx.driver" }
        }
    """.trimIndent()

    private val plainGattDefinitionJson = """
        {
          "manifest": {
            "id": "example.plain",
            "displayName": "Plain Earbuds",
            "version": "1.0.0",
            "schemaVersion": 6,
            "matchers": [{ "type": "nameRegex", "value": "^Plain$" }]
          },
          "protocol": {
            "transport": {
              "type": "gatt",
              "service": "0000abcd-0000-1000-8000-00805f9b34fb",
              "writeCharacteristic": "0000ab01-0000-1000-8000-00805f9b34fb",
              "notifyCharacteristic": "0000ab02-0000-1000-8000-00805f9b34fb",
              "withResponse": true
            }
          }
        }
    """.trimIndent()
}
