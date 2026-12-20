package com.Fusion.Btremix.definition.packages

import org.junit.Assert.*
import org.junit.Test

class DriverPackageTest {
    private fun assertPackageError(block: () -> Unit) = assertThrows(PackageException::class.java) { block() }.error
    private val reader = DevicePackageReader()
    private val validator = DevicePackageValidator()
    private val script = "btremix.runtime.markReady()".encodeToByteArray()
    private val source = definitionJson().replace(
        "\"manifest\": {",
        """ "protocol":{"transport":{"type":"l2cap","psm":129}},
            "manifest":{"schemaVersion":7,"runtimeApi":3,"requires":["driver.sandbox.v1"],""",
    )
    private val archive = DevicePackageWriter.encode("vendor.device", "1.0.0", source, driverBytes = script)
    private val raw = reader.read(archive)

    private fun read(
        json: String = raw.packageJson,
        entry: String = PackageDriver.DEFAULT_ENTRY,
        bytes: ByteArray = script,
        extra: List<Pair<String, ByteArray>> = emptyList(),
    ) = reader.read(storedZip(
        entry to bytes, *extra.toTypedArray(), "definition.json" to source.encodeToByteArray(),
        "package.json" to json.encodeToByteArray(),
    ))

    @Test fun unorderedArchiveAndInstalledPackage_preserveOnlyVerifiedBytes() {
        val pkg = validator.validate(read())
        assertEquals(2, pkg.packageFormat)
        assertTrue(pkg.assets.isEmpty())
        val driver = requireNotNull(pkg.primaryDevice.driver)
        driver.bytes.fill(0)
        assertArrayEquals(script, driver.bytes)
        val dir = java.nio.file.Files.createTempDirectory("driver").toFile()
        try {
            val store = DevicePackageStore(dir)
            DevicePackageManager(store).install(archive, "test")
            val manager = DevicePackageManager(store)
            assertTrue(manager.refreshInstalled().isEmpty())
            assertArrayEquals(script, manager.registry.all().single().primaryDevice.driver!!.bytes)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun frozenV1_rejectsScriptsAndEvenNullMetadata() {
        val json = packageJson()
        assertPackageError { read(json) }
        assertPackageError { read(json.dropLast(1) + ""","driver":null}""", "assets/a.png") }
        assertPackageError { read(raw.packageJson.replace("\"packageFormat\": 2", "\"packageFormat\": 1")) }
        val plain = DevicePackageWriter.encode("vendor.device", "1.0.0", definitionJson(), packageFormat = 2)
        assertNull(validator.validate(reader.read(plain)).primaryDevice.driver)
    }

    @Test fun formatTwo_rejectsMismatchesExtraExecutablesAndOversize() {
        for (path in listOf("driver/x.js", "driver/driver.js", "x.JS", "assets/x.mjs", "assets/x.cjs",
            "assets/x.ts", "assets/x.so", "assets/x.dex", "assets/x.jar", "assets/x.class", "assets/x.apk")) {
            assertPackageError { read(extra = listOf(path to script)) }
        }
        for (path in listOf("../x.js", "driver/x/driver.js", "driver/a..b.js", "driver/other.js", "assets/b.js")) {
            assertPackageError { read(entry = path) }
        }
        assertPackageError { read(raw.packageJson.replace("quickjs-v1", "other")) }
        assertPackageError { read(raw.packageJson.replace(raw.entries.single().driver!!.sha256, "00")) }
        assertTrue(assertPackageError { read(bytes = script.copyOf().apply { this[0] = 65 }) } is PackageError.MetadataMismatch)
        assertTrue(assertPackageError { read(bytes = ByteArray(PackageDriver.MAX_BYTES + 1)) } is PackageError.SizeLimitExceeded)
        assertPackageError { validator.validate(raw.copySingleEntry(driver = null)) }
        assertPackageError { validator.validate(raw.copySingleEntry(definitionJson = source.replace("\"driver.sandbox.v1\"", ""))) }
        assertPackageError { validator.validate(raw.copySingleEntry(definitionJson = source.replace("Version\":7", "Version\":6"))) }
        assertPackageError { validator.validate(raw.copySingleEntry(definitionJson = source.replace("Api\":3", "Api\":2"))) }
        assertPackageError { validator.validate(reader.read(validPackageBytes(definition = source))) }
    }
}
