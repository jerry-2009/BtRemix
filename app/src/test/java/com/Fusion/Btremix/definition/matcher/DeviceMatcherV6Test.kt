package com.Fusion.Btremix.definition.matcher

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.classic.api.ClassicDeviceId
import com.Fusion.Btremix.core.classic.api.RfcommConnection
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.definition.api.DeviceMatchInput
import com.Fusion.Btremix.definition.api.DeviceMatchRule
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DevicePackage
import com.Fusion.Btremix.definition.packages.DevicePackageSource
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.device.registry.DeviceDiscoveryKind
import com.Fusion.Btremix.device.registry.DeviceDiscoverySource
import com.Fusion.Btremix.device.registry.DeviceIdentityCache
import com.Fusion.Btremix.device.registry.DeviceRegistry
import com.Fusion.Btremix.device.registry.DiscoveredDevice
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.FakeBleConnection
import com.Fusion.Btremix.melody.config.MelodySupportRegistry
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceMatcherV6Test {
    @Test
    fun parsePnpId_parsesValid7ByteLittleEndianAndRejectsShortPayloads() {
        val raw = byteArrayOf(
            0x01, // Bluetooth SIG
            0x8F.toByte(), 0x03, // vendorId 0x038F (little-endian)
            0x24, 0x10, // productId 0x1024
            0x02, 0x01, // version 0x0102
        )
        val parsed = ClassicDeviceId.parsePnpId(raw)
        assertEquals(ClassicDeviceId(1, 0x038F, 0x1024, 0x0102), parsed)
        assertNull(ClassicDeviceId.parsePnpId(byteArrayOf(0x01, 0x02, 0x03)))
    }

    @Test
    fun deviceIdentityCache_persistsAndBackfillsFromBleDisPnpId_soRenamedClassicMatchesEverywhere(): Unit = runBlocking {
        val dir = Files.createTempDirectory("identity-cache-test").toFile()
        try {
            val file = File(dir, "cache.json")
            val cache = DeviceIdentityCache(file)

            val pnpChar = BleCharacteristic(
                serviceUuid = ClassicDeviceId.DIS_SERVICE_UUID,
                uuid = ClassicDeviceId.PNP_ID_CHARACTERISTIC_UUID,
                properties = setOf(BleCharacteristicProperty.READ),
            )
            val bleConnection = FakeBleConnection(
                discoveredServices = listOf(BleService(uuid = ClassicDeviceId.DIS_SERVICE_UUID, characteristics = listOf(pnpChar))),
                readValue = byteArrayOf(0x01, 0x8F.toByte(), 0x03, 0x24, 0x10, 0x00, 0x01),
            )
            val session = DefaultDeviceRuntime().open(BleDevice("88:C9:E8:11:22:33", "Renamed Buds"), bleConnection)

            val probed = cache.probeBleDeviceInformation("88:C9:E8:11:22:33", session)
            assertEquals(ClassicDeviceId(1, 0x038F, 0x1024, 0x0100), probed)
            session.close()

            // Reload cache from disk and enrich a renamed classic bonded device
            val reloaded = DeviceIdentityCache(file)
            val renamedClassic = reloaded.enrich(
                ClassicDevice(
                    address = "88:c9:e8:11:22:33",
                    name = "My Custom Buds Name",
                    bonded = true,
                ),
            )
            assertEquals(ClassicDeviceId(1, 0x038F, 0x1024, 0x0100), renamedClassic.deviceId)

            val definition = DefinitionJsonCodec.decode(v6NonNamePackageJson)
            val pkg = DevicePackage(
                packageId = definition.id,
                version = definition.manifest.version,
                sourceName = "test.dcpkg",
                definition = definition,
                source = DevicePackageSource.INSTALLED,
            )
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                // DeviceRegistry matches renamed classic device via DeviceId
                val discovery = object : DeviceDiscoverySource {
                    override val devices: StateFlow<List<DiscoveredDevice>> = MutableStateFlow(
                        listOf(
                            DiscoveredDevice(
                                mac = renamedClassic.address,
                                name = renamedClassic.name,
                                kind = DeviceDiscoveryKind.BONDED_CLASSIC,
                                bonded = true,
                                serviceUuids = renamedClassic.serviceUuids,
                                deviceId = renamedClassic.deviceId,
                            ),
                        ),
                    )
                    override fun refresh() = Unit
                }
                val registry = DeviceRegistry(
                    packages = MutableStateFlow(listOf(pkg)),
                    enabledPackageIds = MutableStateFlow(setOf(pkg.packageId)),
                    discovery = discovery,
                    sessions = MutableStateFlow(emptyList()),
                    scope = scope,
                )
                val entries = withTimeout(2_000) { registry.devices.first { it.isNotEmpty() } }
                assertEquals(pkg.packageId, entries.single().packageId)

                // MelodySupportRegistry also matches renamed classic device via DeviceId
                val melodySupport = MelodySupportRegistry(
                    packages = MutableStateFlow(listOf(pkg)),
                    rfcomm = object : RfcommManager {
                        override suspend fun bondedDevices(): List<ClassicDevice> = emptyList()
                        override suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection = error("unused")
                        override suspend fun close() = Unit
                    },
                    scope = scope,
                    identityCache = reloaded,
                )
                melodySupport.refreshFrom(listOf(ClassicDevice("88:c9:e8:11:22:33", "My Custom Buds Name", bonded = true)))
                assertEquals(listOf("88:C9:E8:11:22:33"), melodySupport.managedMacs())
                assertNotNull(melodySupport.support("88:C9:E8:11:22:33"))
            } finally {
                scope.cancel()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun allOfBondedServiceUuidAndMacOui_matchAcrossClassicAdvertisementAndMelody() {
        val definition = DefinitionJsonCodec.decode(v6NonNamePackageJson)
        val sppUuid = UUID.fromString("0000fd2d-0000-1000-8000-00805f9b34fb")

        // Classic with matching OUI + bondedServiceUuid -> matches via AllOf (priority 220)
        val classicMatch = DefinitionMatcher.rank(
            definition,
            DeviceMatchInput.Classic(
                ClassicDevice(
                    address = "88:C9:E8:AA:BB:CC",
                    name = "Completely Different Name",
                    serviceUuids = listOf(sppUuid),
                ),
            ),
        )
        assertNotNull(classicMatch)
        assertTrue(classicMatch!!.rule is DeviceMatchRule.AllOf)
        assertEquals(220, classicMatch.priority)

        // Classic with matching UUID but wrong OUI -> does NOT match AllOf, falls back to MacOui? No (wrong OUI too)
        val wrongOui = DefinitionMatcher.rank(
            definition,
            DeviceMatchInput.Classic(
                ClassicDevice(
                    address = "11:22:33:AA:BB:CC",
                    name = "Completely Different Name",
                    serviceUuids = listOf(sppUuid),
                ),
            ),
        )
        assertNull(wrongOui)

        // Melody input matches MacOui across transport types
        val melodyMatch = DefinitionMatcher.rank(
            definition,
            DeviceMatchInput.Melody(mac = "AC:C1:EE:01:02:03", name = "Renamed"),
        )
        assertNotNull(melodyMatch)
        assertTrue(melodyMatch!!.rule is DeviceMatchRule.MacOui)

        // Advertisement input does NOT match BondedServiceUuid inside AllOf
        val bleAd = DeviceMatchInput.Advertisement(
            BleScanResult(
                device = BleDevice("11:22:33:44:55:66", "Renamed"),
                rssi = -50,
                serviceUuids = listOf(sppUuid),
            ),
        )
        assertFalse(DeviceMatchRule.BondedServiceUuid(sppUuid).matches(bleAd))
    }

    @Test
    fun v5Gating_rejectsV6MatchersAndInvalidMacOui() {
        val v5Def = DefinitionJsonCodec.decode(
            v6NonNamePackageJson.replace("\"schemaVersion\": 6,", "\"schemaVersion\": 5,"),
            validate = false,
        )
        val v5Errors = DefinitionValidator.validate(v5Def)
        assertTrue(v5Errors.any { it.path == "manifest.matchers[0]" })
        assertTrue(v5Errors.any { it.path == "manifest.matchers[1]" })

        val badOui = DefinitionJsonCodec.decode(
            v6NonNamePackageJson.replace("\"88:C9:E8\"", "\"88:C9\""),
            validate = false,
        )
        val ouiErrors = DefinitionValidator.validate(badOui)
        assertTrue(ouiErrors.any { it.path.endsWith(".values[0]") })
    }

    private val v6NonNamePackageJson = """
        {
          "manifest": {
            "id": "test.nonname.v6",
            "displayName": "Non-Name Match Buds",
            "version": "1.0.0",
            "schemaVersion": 6,
            "requires": ["matcher.deviceId", "matcher.bondedServiceUuid", "matcher.macOui", "matcher.allOf"],
            "matchers": [
              { "type": "deviceId", "vendorId": "0x038F", "productId": "0x1024", "priority": 320 },
              {
                "type": "allOf",
                "priority": 220,
                "rules": [
                  { "type": "bondedServiceUuid", "value": "0000fd2d-0000-1000-8000-00805f9b34fb" },
                  { "type": "macOui", "values": ["88:C9:E8", "AC:C1:EE"] }
                ]
              },
              { "type": "macOui", "values": ["AC:C1:EE"], "priority": 80 }
            ]
          },
          "melody": {
            "support": { "name": "Non-Name Match Buds", "productType": 2, "supportSpp": true }
          }
        }
    """.trimIndent()
}
