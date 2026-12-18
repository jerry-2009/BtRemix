package com.Fusion.Btremix.definition.packages

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverPackageManagerTest {
    private val sampleJs = "btremix.runtime.markReady();".toByteArray(Charsets.UTF_8)

    @Test
    fun writerReaderValidator_roundTripIsDeterministic() {
        val bytes1 = DriverPackageWriter.encode(
            driverId = "example.shared.driver",
            version = "1.2.3",
            displayName = "Shared Driver",
            driverBytes = sampleJs,
            author = "FusionBT",
            description = "Shared protocol driver",
        )
        val bytes2 = DriverPackageWriter.encode(
            driverId = "example.shared.driver",
            version = "1.2.3",
            displayName = "Shared Driver",
            driverBytes = sampleJs,
            author = "FusionBT",
            description = "Shared protocol driver",
        )
        assertArrayEquals(bytes1, bytes2)

        val raw = DriverPackageReader().read(bytes1, "shared.drpkg")
        val pkg = DriverPackageValidator().validate(raw)
        assertEquals("example.shared.driver", pkg.driverId)
        assertEquals("1.2.3", pkg.version)
        assertEquals("Shared Driver", pkg.displayName)
        assertEquals("FusionBT", pkg.author)
        assertEquals("Shared protocol driver", pkg.description)
        assertEquals(1, pkg.driverFormat)
        assertFalse(pkg.isBuiltIn)
        assertArrayEquals(sampleJs, pkg.driver.bytes)
    }

    @Test
    fun reader_rejectsExtraEntriesNonUtf8TamperedShaAndOversize() {
        val reader = DriverPackageReader()

        val withDefinition = zipOf(
            "package.json" to validMetadata(sampleJs),
            "driver/driver.js" to sampleJs,
            "definition.json" to "{}".toByteArray(),
        )
        val extraError = assertThrows(PackageException::class.java) { reader.read(withDefinition) }
        assertTrue(extraError.error is PackageError.UnsupportedFormat)

        val withTwoScripts = zipOf(
            "package.json" to validMetadata(sampleJs),
            "driver/driver.js" to sampleJs,
            "driver/extra.js" to sampleJs,
        )
        assertThrows(PackageException::class.java) { reader.read(withTwoScripts) }

        val nonUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte())
        val nonUtf8Archive = zipOf(
            "package.json" to """{"driverFormat":1,"id":"a.b","version":"1.0","displayName":"A","driver":{"runtime":"quickjs-v1","entry":"driver/driver.js","sha256":"${"0".repeat(64)}"}}""".toByteArray(),
            "driver/driver.js" to nonUtf8,
        )
        assertThrows(PackageException::class.java) { reader.read(nonUtf8Archive) }

        val tamperedArchive = zipOf(
            "package.json" to validMetadata(sampleJs),
            "driver/driver.js" to "btremix.runtime.failInit('x','y');".toByteArray(),
        )
        val shaError = assertThrows(PackageException::class.java) { reader.read(tamperedArchive) }
        assertTrue(shaError.error is PackageError.MetadataMismatch)

        val oversize = ByteArray(PackageDriver.MAX_BYTES + 1) { 'a'.code.toByte() }
        val oversizeArchive = zipOf(
            "package.json" to validMetadata(oversize),
            "driver/driver.js" to oversize,
        )
        val sizeError = assertThrows(PackageException::class.java) { reader.read(oversizeArchive) }
        assertTrue(sizeError.error is PackageError.SizeLimitExceeded)

        val badFormat = zipOf(
            "package.json" to validMetadata(sampleJs).decodeToString().replace("\"driverFormat\":1", "\"driverFormat\":2").toByteArray(),
            "driver/driver.js" to sampleJs,
        )
        val formatError = assertThrows(PackageException::class.java) { reader.read(badFormat) }
        assertTrue(formatError.error is PackageError.UnsupportedFormat)
    }

    @Test
    fun managerAndBootstrap_protectBuiltInsPersistAtomicallyAndRecoverFromCorruptDiskFile() {
        val dir = Files.createTempDirectory("driver-store-test").toFile()
        try {
            val builtInBytes = DriverPackageWriter.encode(
                driverId = "builtin.driver",
                version = "1.0.0",
                displayName = "Built-in Driver",
                driverBytes = sampleJs,
            )
            val installedV1 = DriverPackageWriter.encode(
                driverId = "user.driver",
                version = "1.0.0",
                displayName = "User Driver",
                driverBytes = sampleJs,
            )
            val installedV2 = DriverPackageWriter.encode(
                driverId = "user.driver",
                version = "2.0.0",
                displayName = "User Driver",
                driverBytes = "btremix.log.info('v2'); btremix.runtime.markReady();".toByteArray(),
            )

            val store = DriverPackageStore(dir)
            val manager = DriverPackageManager(store)
            val bootstrap = DriverPackageBootstrap(
                manager = manager,
                builtIns = object : BuiltInDriverSource {
                    override fun list(): List<String> = listOf("builtin.drpkg")
                    override fun read(name: String): ByteArray = builtInBytes
                },
            )
            assertEquals(emptyList<PackageLoadFailure>(), bootstrap.load())
            assertTrue(bootstrap.ready.value)
            assertNotNull(manager.registry.find("builtin.driver"))
            assertTrue(manager.registry.find("builtin.driver")!!.isBuiltIn)

            // Cannot overwrite or remove built-in.
            val overrideBuiltIn = DriverPackageWriter.encode(
                driverId = "builtin.driver",
                version = "9.9.9",
                displayName = "Spoof",
                driverBytes = sampleJs,
            )
            val conflictErr = assertThrows(PackageException::class.java) {
                manager.install(overrideBuiltIn, "spoof.drpkg", replace = true)
            }
            assertTrue(conflictErr.error is PackageError.PackageConflict)
            assertThrows(PackageException::class.java) { manager.uninstall("builtin.driver") }

            // Install, conflict without replace, upgrade with replace.
            val firstInstall = manager.install(installedV1, "user.drpkg")
            assertTrue(firstInstall is DriverInstallResult.Installed)
            val conflict = manager.install(installedV2, "user-v2.drpkg", replace = false)
            assertTrue(conflict is DriverInstallResult.Conflict)
            val replaced = manager.install(installedV2, "user-v2.drpkg", replace = true)
            assertTrue((replaced as DriverInstallResult.Installed).replacedExisting)
            assertEquals("2.0.0", manager.registry.find("user.driver")?.version)

            // Corrupt file on disk should be reported without crashing bootstrap.
            store.packageFile("corrupt.driver").writeBytes("not-a-zip".toByteArray())
            val freshManager = DriverPackageManager(DriverPackageStore(dir))
            val freshBootstrap = DriverPackageBootstrap(
                manager = freshManager,
                builtIns = object : BuiltInDriverSource {
                    override fun list(): List<String> = listOf("builtin.drpkg")
                    override fun read(name: String): ByteArray = builtInBytes
                },
            )
            val failures = freshBootstrap.load()
            assertEquals(1, failures.size)
            assertTrue(freshBootstrap.ready.value)
            assertEquals("2.0.0", freshManager.registry.find("user.driver")?.version)
            assertNotNull(freshManager.registry.find("builtin.driver"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun validMetadata(js: ByteArray): ByteArray {
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(js).toHexString()
        return """{"driverFormat":1,"id":"test.driver","version":"1.0.0","displayName":"Test","driver":{"runtime":"quickjs-v1","entry":"driver/driver.js","sha256":"$sha"}}"""
            .toByteArray(Charsets.UTF_8)
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
