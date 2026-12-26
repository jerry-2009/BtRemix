package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.validator.DefinitionValidationException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverDependencyGateTest {
    private val baseDriverJs = "btremix.runtime.markReady();".toByteArray(Charsets.UTF_8)
    private val overlayJs = "btremix.log.info('overlay');".toByteArray(Charsets.UTF_8)

    @Test
    fun v7SchemaValidation_checksDriverRefRulesAndLimits() {
        // Valid v7 driverRef with config & overrideActions.
        val validDef = DefinitionJsonCodec.decode(deviceDefinitionJson(overrideAction = true))
        assertEquals("shared.driver", validDef.driverRef?.id)
        assertEquals(setOf("anc.setMode"), validDef.driverRef?.overrideActions)

        // Unknown action in overrideActions -> DefinitionValidationException.
        assertThrows(DefinitionValidationException::class.java) {
            DefinitionJsonCodec.decode(deviceDefinitionJson(overrideActionsJson = """["missing.action"]"""))
        }

        // Oversized config (> 32 KiB) -> DefinitionValidationException.
        val hugeValue = "x".repeat(33 * 1024)
        assertThrows(DefinitionValidationException::class.java) {
            DefinitionJsonCodec.decode(deviceDefinitionJson(configJson = """{"blob":"$hugeValue"}"""))
        }

        // schemaVersion 6 with driverRef -> DefinitionValidationException.
        assertThrows(DefinitionValidationException::class.java) {
            DefinitionJsonCodec.decode(deviceDefinitionJson(schemaVersion = 6))
        }
    }

    @Test
    fun companionPeerCapability_requiresDriverSandboxAndGattTransport() {
        val valid = DefinitionJsonCodec.decode(
            """
                {
                  "manifest": {
                    "id": "example.companion",
                    "displayName": "Example Companion",
                    "version": "1.0.0",
                    "schemaVersion": 7,
                    "runtimeApi": 3,
                    "requires": ["driver.sandbox.v1", "driver.companionPeer"],
                    "matchers": [{ "type": "nameRegex", "value": "^Example$" }]
                  },
                  "protocol": {
                    "transport": {
                      "type": "gatt",
                      "service": "0000abcd-0000-1000-8000-00805f9b34fb",
                      "writeCharacteristic": "0000ab01-0000-1000-8000-00805f9b34fb",
                      "notifyCharacteristic": "0000ab02-0000-1000-8000-00805f9b34fb"
                    }
                  },
                  "driverRef": { "id": "example.driver" }
                }
            """.trimIndent(),
        )
        assertTrue(valid.manifest.requiresCompanionPeer)

        // Missing driver.sandbox.v1 -> rejected.
        assertThrows(DefinitionValidationException::class.java) {
            DefinitionJsonCodec.decode(
                """
                    {
                      "manifest": {
                        "id": "example.companion",
                        "displayName": "Example Companion",
                        "version": "1.0.0",
                        "schemaVersion": 7,
                        "runtimeApi": 3,
                        "requires": ["driver.companionPeer"],
                        "matchers": [{ "type": "nameRegex", "value": "^Example$" }]
                      },
                      "protocol": {
                        "transport": {
                          "type": "gatt",
                          "service": "0000abcd-0000-1000-8000-00805f9b34fb",
                          "writeCharacteristic": "0000ab01-0000-1000-8000-00805f9b34fb",
                          "notifyCharacteristic": "0000ab02-0000-1000-8000-00805f9b34fb"
                        }
                      }
                    }
                """.trimIndent(),
            )
        }

        // RFCOMM transport -> rejected.
        assertThrows(DefinitionValidationException::class.java) {
            DefinitionJsonCodec.decode(
                """
                    {
                      "manifest": {
                        "id": "example.companion",
                        "displayName": "Example Companion",
                        "version": "1.0.0",
                        "schemaVersion": 7,
                        "runtimeApi": 3,
                        "requires": ["driver.sandbox.v1", "driver.companionPeer"],
                        "matchers": [{ "type": "nameRegex", "value": "^Example$" }]
                      },
                      "protocol": {
                        "transport": {
                          "type": "rfcomm",
                          "service": "00001101-0000-1000-8000-00805f9b34fb"
                        }
                      },
                      "driverRef": { "id": "example.driver" }
                    }
                """.trimIndent(),
            )
        }
    }

    @Test
    fun devicePackageValidator_allowsFormat1ReferencingPackAndEnforcesOverlayRules() {
        val validator = DevicePackageValidator()
        val reader = DevicePackageReader()

        // Zero-JS format 1 referencing pack passes validation.
        val format1RefArchive = DevicePackageWriter.encode(
            packageId = "vendor.trimmed",
            version = "1.0.0",
            definitionJson = deviceDefinitionJson(),
            packageFormat = 1,
        )
        val format1Pkg = validator.validate(reader.read(format1RefArchive))
        assertEquals(1, format1Pkg.packageFormat)
        assertNull(format1Pkg.primaryDevice.driver)
        assertEquals("shared.driver", format1Pkg.primaryDevice.definition.driverRef?.id)

        // Format 2 with overlay role & driverRef passes validation.
        val overlayArchive = DevicePackageWriter.encode(
            packageId = "vendor.trimmed",
            version = "1.0.0",
            definitionJson = deviceDefinitionJson(),
            driverBytes = overlayJs,
            packageFormat = 2,
            driverEntry = PackageDriver.DEFAULT_OVERLAY_ENTRY,
            driverRole = DriverRole.OVERLAY,
        )
        val overlayPkg = validator.validate(reader.read(overlayArchive))
        assertEquals(2, overlayPkg.packageFormat)
        assertEquals(DriverRole.OVERLAY, overlayPkg.primaryDevice.driver?.role)

        // Standalone + driverRef rejected.
        val standaloneConflict = DevicePackageWriter.encode(
            packageId = "vendor.trimmed",
            version = "1.0.0",
            definitionJson = deviceDefinitionJson(),
            driverBytes = baseDriverJs,
            packageFormat = 2,
            driverRole = DriverRole.STANDALONE,
        )
        val errStandalone = assertThrows(PackageException::class.java) {
            validator.validate(reader.read(standaloneConflict))
        }
        assertTrue(errStandalone.error is PackageError.MetadataMismatch)

        // Overlay without driverRef rejected.
        val overlayNoRef = DevicePackageWriter.encode(
            packageId = "vendor.trimmed",
            version = "1.0.0",
            definitionJson = deviceDefinitionJson(includeDriverRef = false),
            driverBytes = overlayJs,
            packageFormat = 2,
            driverEntry = PackageDriver.DEFAULT_OVERLAY_ENTRY,
            driverRole = DriverRole.OVERLAY,
        )
        assertThrows(PackageException::class.java) {
            validator.validate(reader.read(overlayNoRef))
        }

        // Overlay > 64 KiB rejected.
        val tooLargeOverlay = ByteArray(PackageDriver.MAX_OVERLAY_BYTES + 1) { 'a'.code.toByte() }
        val sizeEx = assertThrows(PackageException::class.java) {
            PackageDriver.fromBytes(tooLargeOverlay, PackageDriver.DEFAULT_OVERLAY_ENTRY, DriverRole.OVERLAY)
        }
        assertTrue(sizeEx.error is PackageError.SizeLimitExceeded)
    }

    @Test
    fun installAndUninstallGates_enforceStrictDependencyOrdering() {
        val rootDir = Files.createTempDirectory("dep-gate-test").toFile()
        try {
            val driverRegistry = DriverPackageRegistry()
            val deviceRegistry = DevicePackageRegistry()
            val driverManager = DriverPackageManager(
                store = DriverPackageStore(rootDir.resolve("drivers")),
                registry = driverRegistry,
                referencingDevicePackages = { driverId ->
                    deviceRegistry.all()
                        .filter { driverId in it.referencedDriverIds }
                        .map { it.packageId }
                        .sorted()
                },
            )
            val deviceManager = DevicePackageManager(
                store = DriverPackageStore(rootDir.resolve("devices")).let {
                    DevicePackageStore(rootDir.resolve("devices"))
                },
                registry = deviceRegistry,
                driverLookup = { id -> driverRegistry.find(id) },
            )

            val driverV1 = DriverPackageWriter.encode(
                driverId = "shared.driver",
                version = "1.0.0",
                displayName = "Shared Driver",
                driverBytes = baseDriverJs,
            )
            val driverV2 = DriverPackageWriter.encode(
                driverId = "shared.driver",
                version = "2.0.0",
                displayName = "Shared Driver",
                driverBytes = "btremix.log.info('v2'); btremix.runtime.markReady();".toByteArray(),
            )
            val deviceArchive = DevicePackageWriter.encode(
                packageId = "vendor.trimmed",
                version = "1.0.0",
                definitionJson = deviceDefinitionJson(),
                packageFormat = 1,
            )

            // 1. Installing referencing device package before driver fails with MissingDriverDependency.
            val missingEx = assertThrows(PackageException::class.java) {
                deviceManager.install(deviceArchive, "trimmed.dcpkg")
            }
            val missingErr = missingEx.error as PackageError.MissingDriverDependency
            assertEquals("shared.driver", missingErr.driverId)
            assertEquals("vendor.trimmed", missingErr.packageId)

            // 2. Installing driver first, then device package succeeds.
            assertTrue(driverManager.install(driverV1, "shared.drpkg") is DriverInstallResult.Installed)
            assertTrue(deviceManager.install(deviceArchive, "trimmed.dcpkg") is PackageInstallResult.Installed)

            // 3. Uninstalling referenced driver is blocked with DriverInUse listing referencers.
            val inUseEx = assertThrows(PackageException::class.java) {
                driverManager.uninstall("shared.driver")
            }
            val inUseErr = inUseEx.error as PackageError.DriverInUse
            assertEquals("shared.driver", inUseErr.driverId)
            assertEquals(listOf("vendor.trimmed"), inUseErr.referencingPackageIds)

            // 4. Upgrading referenced driver in-place succeeds.
            val upgraded = driverManager.install(driverV2, "shared-v2.drpkg", replace = true)
            assertTrue((upgraded as DriverInstallResult.Installed).replacedExisting)
            assertEquals("2.0.0", driverRegistry.find("shared.driver")?.version)

            // 5. After uninstalling device package, uninstalling driver succeeds.
            assertTrue(deviceManager.uninstall("vendor.trimmed"))
            assertTrue(driverManager.uninstall("shared.driver"))
            assertNull(driverRegistry.find("shared.driver"))

            // 6. Startup refresh skips broken dependency without crashing.
            driverManager.install(driverV1, "shared.drpkg")
            deviceManager.install(deviceArchive, "trimmed.dcpkg")
            rootDir.resolve("drivers/shared.driver.drpkg").delete()
            driverRegistry.clear()
            deviceRegistry.clear()
            driverManager.refreshInstalled()
            val refreshErrors = deviceManager.refreshInstalled()
            assertEquals(1, refreshErrors.size)
            assertTrue(refreshErrors.single() is PackageError.MissingDriverDependency)
            assertTrue(deviceRegistry.all().isEmpty())

            // Re-install driver and refresh recovers the device package.
            driverManager.install(driverV1, "shared.drpkg")
            assertEquals(emptyList<PackageError>(), deviceManager.refreshInstalled())
            assertNotNull(deviceRegistry.find("vendor.trimmed"))
        } finally {
            rootDir.deleteRecursively()
        }
    }

    private fun deviceDefinitionJson(
        schemaVersion: Int = 7,
        includeDriverRef: Boolean = true,
        configJson: String = """{"keyHex":"00112233"}""",
        overrideAction: Boolean = false,
        overrideActionsJson: String = if (overrideAction) """["anc.setMode"]""" else "[]",
    ): String {
        val driverRefSection = if (includeDriverRef) {
            """
            "driverRef": {
              "id": "shared.driver",
              "config": $configJson,
              "overrideActions": $overrideActionsJson
            },
            """.trimIndent()
        } else {
            ""
        }
        return """
        {
          "manifest": {
            "id": "vendor.trimmed",
            "displayName": "Trimmed Device",
            "version": "1.0.0",
            "schemaVersion": $schemaVersion,
            "runtimeApi": 3,
            "requires": ["driver.sandbox.v1"],
            "matchers": [{ "type": "namePrefix", "value": "Trimmed" }]
          },
          $driverRefSection
          "protocol": {
            "transport": {
              "type": "rfcomm",
              "service": "00001101-0000-1000-8000-00805f9b34fb"
            }
          },
          "states": {
            "battery.left": { "type": "integer", "min": 0, "max": 100, "default": 0 }
          },
          "actions": {
            "anc.setMode": { "displayName": "Set ANC", "parameters": [{ "name": "value", "type": "string" }] }
          }
        }
        """.trimIndent()
    }
}
