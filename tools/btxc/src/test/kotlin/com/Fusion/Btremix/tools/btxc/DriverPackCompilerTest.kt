package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DriverPackageReader
import com.Fusion.Btremix.definition.packages.DriverPackageValidator
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.PackageDriver
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriverPackCompilerTest {
    @get:Rule val temp = TemporaryFolder()
    private val driverCompiler = DriverPackCompiler()
    private val deviceCompiler = BtxcCompiler()

    @Test
    fun compileDriverCliAndCompiler_produceDeterministicDrpkg_andRejectDeviceSections() {
        val driverDir = temp.newFolder("shared-driver").toPath()
        val jsDir = Files.createDirectories(driverDir.resolve("driver"))
        val jsBytes = "btremix.driver.export({v:1}); btremix.runtime.markReady();".toByteArray(Charsets.UTF_8)
        Files.write(jsDir.resolve("driver.js"), jsBytes)
        val manifest = Files.writeString(
            driverDir.resolve("driver.btdsl.json5"),
            """
            {
              driverFormat: 1,
              id: "example.test.driver",
              version: "1.2.0",
              displayName: "Example Test Driver",
              author: "FusionBT",
              description: "Reusable test driver",
              driver: { runtime: "quickjs-v1", entry: "driver/driver.js" }
            }
            """.trimIndent(),
        )

        val compiled1 = driverCompiler.compile(manifest)
        val compiled2 = driverCompiler.compile(manifest)
        assertArrayEquals(compiled1.drpkgBytes, compiled2.drpkgBytes)

        val pkg = DriverPackageValidator().validate(DriverPackageReader().read(compiled1.drpkgBytes))
        assertEquals("example.test.driver", pkg.driverId)
        assertEquals("1.2.0", pkg.version)
        assertArrayEquals(jsBytes, pkg.driver.bytes)

        val outDir = temp.newFolder("driver-out").toPath()
        assertEquals(0, runCli(arrayOf("compile-driver", "--input", driverDir.toString(), "--out", outDir.toString())))
        assertTrue(Files.isRegularFile(outDir.resolve("example.test.driver-1.2.0.drpkg")))
        assertTrue(Files.isRegularFile(outDir.resolve("example.test.driver/package.json")))

        val badManifest = Files.writeString(
            temp.newFile("bad-driver.btdsl.json5").toPath(),
            """{ id: "bad.driver", version: "1", displayName: "Bad", states: {} }""",
        )
        assertThrows(BtxcException::class.java) { driverCompiler.compile(badManifest) }
    }

    @Test
    fun compileDeviceWithDriverRef_outputsFormat1WithoutOverlay_andFormat2WithOverlay() {
        // 1. Referencing device pack with NO overlay -> packageFormat == 1 (zero JS)
        val refOnlyDir = temp.newFolder("ref-only").toPath()
        val refOnlySrc = Files.writeString(
            refOnlyDir.resolve("device.btdsl.json5"),
            """
            {
              manifest: {
                id: "example.refonly",
                displayName: "Ref Only",
                version: "1.0.0",
                matchers: [{ type: "nameExact", value: "Ref Only" }]
              },
              driverRef: {
                id: "example.test.driver",
                config: { mode: 1 }
              },
              protocol: { transport: { type: "l2cap", psm: 129 } },
              states: { "battery.left": { type: "integer", min: 0, max: 100 } }
            }
            """.trimIndent(),
        )
        val refOnlyCompiled = deviceCompiler.compile(refOnlySrc)
        val refOnlyPkg = DevicePackageValidator().validate(DevicePackageReader().read(refOnlyCompiled.dcpkgBytes))
        assertEquals(1, refOnlyPkg.packageFormat)
        assertEquals(7, refOnlyPkg.primaryDevice.definition.manifest.schemaVersion)
        assertEquals(3, refOnlyPkg.primaryDevice.definition.manifest.runtimeApi)
        assertTrue(refOnlyPkg.primaryDevice.definition.manifest.requiresDriver)
        assertNull(refOnlyPkg.primaryDevice.driver)
        assertEquals("example.test.driver", refOnlyPkg.primaryDevice.definition.driverRef?.id)

        // 2. Referencing device pack WITH overlay.js -> packageFormat == 2 & role == OVERLAY
        val overlayDir = temp.newFolder("with-overlay").toPath()
        val overlayDriverDir = Files.createDirectories(overlayDir.resolve("driver"))
        val overlayBytes = "btremix.action.override('a', async (_p, next) => next());".toByteArray(Charsets.UTF_8)
        Files.write(overlayDriverDir.resolve("overlay.js"), overlayBytes)
        val overlaySrc = Files.writeString(
            overlayDir.resolve("device.btdsl.json5"),
            """
            {
              manifest: {
                id: "example.overlay",
                displayName: "With Overlay",
                version: "1.0.0",
                matchers: [{ type: "nameExact", value: "With Overlay" }]
              },
              driverRef: { id: "example.test.driver" },
              driver: { role: "overlay", entry: "driver/overlay.js" },
              protocol: { transport: { type: "l2cap", psm: 129 } },
              states: { "battery.left": { type: "integer", min: 0, max: 100 } }
            }
            """.trimIndent(),
        )
        val overlayCompiled = deviceCompiler.compile(overlaySrc)
        val overlayPkg = DevicePackageValidator().validate(DevicePackageReader().read(overlayCompiled.dcpkgBytes))
        assertEquals(2, overlayPkg.packageFormat)
        assertEquals(DriverRole.OVERLAY, overlayPkg.primaryDevice.driver?.role)
        assertArrayEquals(overlayBytes, overlayPkg.primaryDevice.driver?.bytes)

        // 3. Reject standalone + driverRef, overlay without driverRef, and > 64 KiB overlay
        val badStandalone = Files.writeString(
            overlayDir.resolve("bad-standalone.btdsl.json5"),
            """
            {
              manifest: { id: "example.bad1", displayName: "Bad1", version: "1", matchers: [{ type: "nameExact", value: "B" }] },
              driverRef: { id: "example.test.driver" },
              driver: { role: "standalone", entry: "driver/overlay.js" },
              protocol: { transport: { type: "l2cap", psm: 129 } }
            }
            """.trimIndent(),
        )
        assertThrows(BtxcException::class.java) { deviceCompiler.compile(badStandalone) }

        val badOverlayNoRef = Files.writeString(
            overlayDir.resolve("bad-noref.btdsl.json5"),
            """
            {
              manifest: { id: "example.bad2", displayName: "Bad2", version: "1", matchers: [{ type: "nameExact", value: "B" }] },
              driver: { role: "overlay", entry: "driver/overlay.js" },
              protocol: { transport: { type: "l2cap", psm: 129 } }
            }
            """.trimIndent(),
        )
        assertThrows(BtxcException::class.java) { deviceCompiler.compile(badOverlayNoRef) }

        Files.write(overlayDriverDir.resolve("overlay.js"), ByteArray(PackageDriver.MAX_OVERLAY_BYTES + 1) { ' '.code.toByte() })
        assertThrows(BtxcException::class.java) { deviceCompiler.compile(overlaySrc) }
    }
}
