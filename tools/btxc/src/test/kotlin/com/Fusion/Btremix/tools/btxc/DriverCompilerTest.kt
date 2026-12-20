package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.PackageDriver
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriverCompilerTest {
    @get:Rule val temp = TemporaryFolder()
    private val compiler = BtxcCompiler()

    private fun source(extra: String = "") = Files.writeString(temp.root.toPath().resolve("device.btdsl.json5"), """
        {
            $extra
            manifest: {
                id: "test.driver", displayName: "Test", version: "1",
                matchers: [{ type: "nameExact", value: "Test" }]
            },
            protocol: { transport: { type: "l2cap", psm: 129 } },
            states: { "battery.left": { type: "integer" } }
        }
    """)

    @Test fun implicitAndExplicitEntry_generateDeterministicFormatTwo() {
        val dir = temp.newFolder("driver").toPath()
        val bytes = "throw Error('must never run in compiler')".encodeToByteArray()
        val script = Files.write(dir.resolve("driver.js"), bytes)
        val entry = source()
        val first = compiler.compile(entry)
        assertArrayEquals(first.dcpkgBytes, compiler.compile(entry, 7).dcpkgBytes)
        assertThrows(BtxcException::class.java) { compiler.compile(entry, 5) }
        assertThrows(BtxcException::class.java) { compiler.compile(entry, 6) }
        Files.move(script, dir.resolve("custom.js"))
        val explicit = compiler.compile(source("driver: {entry:'driver/custom.js'},"))
        for (pkg in listOf(first, explicit)) {
            val result = DevicePackageValidator().validate(DevicePackageReader().read(pkg.dcpkgBytes))
            assertEquals(7, pkg.schemaVersion)
            assertEquals(3, result.primaryDevice.definition.manifest.runtimeApi)
            assertTrue(result.primaryDevice.definition.manifest.requiresDriver)
            assertArrayEquals(bytes, result.primaryDevice.driver!!.bytes)
        }
    }

    @Test fun unsafeMissingOrOversizeFiles_failBeforePackaging() {
        val dir = temp.newFolder("driver").toPath()
        for (entry in listOf("driver/missing.js", "../driver.js", "driver/a..b.js", "driver/x.ts")) {
            assertThrows(BtxcException::class.java) { compiler.compile(source("driver: {entry:'$entry'},")) }
        }
        val file = Files.write(dir.resolve("driver.js"), ByteArray(PackageDriver.MAX_BYTES + 1))
        assertThrows(BtxcException::class.java) { compiler.compile(source()) }
        Files.delete(file)
        val external = temp.newFile("external.js").toPath()
        Files.createSymbolicLink(file, external)
        assertThrows(BtxcException::class.java) { compiler.compile(source()) }
    }
}
