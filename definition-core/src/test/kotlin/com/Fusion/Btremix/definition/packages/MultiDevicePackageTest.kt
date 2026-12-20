package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MultiDevicePackageTest {
    @get:Rule val temp = TemporaryFolder()

    private val script = PackageDriver.fromBytes("void 0".toByteArray(), "driver/shared.js", DriverRole.OVERLAY)

    private fun spec(id: String, priority: Int = 1, ref: String? = null, driver: PackageDriver? = null): BundleDeviceSpec {
        val requires = if (ref == null && driver == null) "[]" else """["driver.sandbox.v1"]"""
        val reference = ref?.let { """"driverRef":{"id":"$it"},""" }.orEmpty()
        val protocol = if (requires == "[]") "{}" else """
            {"transport":{"type":"rfcomm","service":"00001101-0000-1000-8000-00805f9b34fb"}}
        """.trimIndent()
        val json = """
            {
              "manifest":{"id":"$id","version":"1.0","displayName":"$id","schemaVersion":7,
                "runtimeApi":3,"requires":$requires,
                "matchers":[{"type":"namePrefix","value":"Demo","priority":$priority}]},
              $reference
              "protocol":$protocol,
              "states":{"battery":{"type":"integer","default":0}}
            }
        """.trimIndent()
        return BundleDeviceSpec(id, "devices/$id/definition.json", json, driver)
    }

    private fun bundle(vararg entries: BundleDeviceSpec, id: String = "collection") =
        DevicePackageWriter.encodeBundle(id, "2.0", "Collection", entries.toList(), assets = listOf(
            "icon.png" to byteArrayOf(1), "devices/a/icon.png" to byteArrayOf(2), "special.PNG" to byteArrayOf(3),
        ))

    private fun load(bytes: ByteArray) = DevicePackageValidator().validate(DevicePackageReader().read(bytes))

    private fun change(bytes: ByteArray, extra: String? = null, transform: (String) -> String = { it }): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            ZipInputStream(bytes.inputStream()).use { input ->
                while (true) {
                    val name = input.nextEntry?.name ?: break
                    zip.putNextEntry(ZipEntry(name))
                    val data = input.readBytes()
                    zip.write(if (name == "package.json") transform(data.decodeToString()).toByteArray() else data)
                    zip.closeEntry()
                }
            }
            if (extra != null) {
                zip.putNextEntry(ZipEntry(extra))
                zip.write(32)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun failure(block: () -> Unit) = assertThrows(PackageException::class.java) { block() }.error

    @Test
    fun mixedBundle_roundTripsWithIndependentVersionsSharedScriptAndIcons() {
        fun build() = bundle(
            spec("a", ref = "base", driver = script), spec("b", ref = "other", driver = script),
            spec("c").copy(iconPath = "assets/special.PNG"), spec("d", driver = PackageDriver.fromBytes(byteArrayOf(32))),
        )
        val bytes = build()
        assertArrayEquals(bytes, build())
        val pkg = load(bytes)
        assertEquals(3, pkg.packageFormat)
        assertEquals("2.0", pkg.version)
        assertEquals("1.0", pkg.primaryDevice.version)
        assertEquals(setOf("base", "other"), pkg.referencedDriverIds)
        assertEquals(4, pkg.matcherCount)
        assertSame(pkg.primaryDevice.driver, pkg.devices[1].driver)
        assertEquals(listOf("assets/devices/a/icon.png", "assets/icon.png", "assets/special.PNG", "assets/icon.png"),
            pkg.devices.map { it.iconPath })
        val limited = DevicePackageReader(PackageLimits(maxTotalDriverBytes = script.bytes.size.toLong() + 1))
        assertEquals(4, limited.read(bytes).entries.size)
    }

    @Test
    fun rejectsUnboundFilesConflictingDeclarationsUnsafePathsAndExcessiveContent() {
        val bytes = bundle(spec("a", ref = "base", driver = script), spec("b", ref = "base", driver = script))
        for (extra in listOf("driver/unused.js", "extra.json", "assets/other.JSON", "assets/payload.dex", "assets/x.js")) {
            assertTrue(failure { load(change(bytes, extra)) } is PackageError.UnsupportedFormat)
        }
        for (field in listOf("driver", "entry")) {
            assertTrue(failure { load(change(bytes) { it.replaceFirst("{", """{"$field":null,""") }) } is PackageError.UnsupportedFormat)
        }
        assertTrue(failure { load(change(bytes) { it.replaceFirst("overlay", "standalone") }) } is PackageError.UnsupportedFormat)
        assertTrue(failure { load(change(bytes) { it.replaceFirst(script.sha256, "0".repeat(64)) }) } is PackageError.MetadataMismatch)
        assertTrue(failure { load(change(bytes) { it.replace("devices/b/", "devices/a/") }) } is PackageError.UnsupportedFormat)
        assertTrue(failure { load(change(bytes) { it.replace("\"b\"", "\"a\"") }) } is PackageError.UnsupportedFormat)
        assertTrue(failure { load(change(bytes) { it.replace("\"b\"", "\"c\"") }) } is PackageError.MetadataMismatch)
        assertTrue(failure { bundle(spec("a").copy(iconPath = "../icon.png")) } is PackageError.UnsafePath)
        assertTrue(failure { bundle(spec("a").copy(iconPath = "assets/absent.png")) } is PackageError.MissingEntry)
        for (limits in listOf(PackageLimits(maxDevicesPerPackage = 1), PackageLimits(maxTotalDriverBytes = 5))) {
            assertTrue(failure { DevicePackageReader(limits).read(bytes) } is PackageError.SizeLimitExceeded)
        }
        assertTrue(failure { load(bundle(spec("a", driver = script))) } is PackageError.MetadataMismatch)
        assertTrue(failure { load(bundle(spec("a", ref = "base", driver = PackageDriver.fromBytes(byteArrayOf(32))))) }
            is PackageError.MetadataMismatch)
    }

    @Test
    fun registrationChecksAllOwnersBeforeWritingAndRefreshSkipsOnlyConflicts() {
        val store = DevicePackageStore(temp.root)
        val manager = DevicePackageManager(store)
        val registry = manager.registry
        manager.registerBuiltIns(listOf(load(bundle(spec("builtin"))).primaryDevice.definition))
        assertTrue(failure { manager.install(bundle(spec("builtin")), "x") } is PackageError.DefinitionConflict)
        val original = bundle(spec("a"), spec("b", 5))
        manager.install(original, "x")
        val scan = BleScanResult(BleDevice("AA:BB:CC", "Demo buds"), -40)
        assertEquals("b", registry.match(scan)?.device?.definitionId)
        assertEquals("collection", registry.findPackageByDefinition("b")?.packageId)
        manager.install(bundle(spec("c"), id = "other"), "y")
        assertTrue(failure { manager.install(bundle(spec("c")), "x", true) } is PackageError.DefinitionConflict)
        assertArrayEquals(original, store.packageFile("collection").readBytes())
        store.write("duplicate", bundle(spec("b"), spec("orphan"), id = "duplicate"))
        assertTrue(manager.refreshInstalled().single() is PackageError.DefinitionConflict)
        assertNull(registry.findDevice("orphan"))
        assertEquals(4, registry.definitions().size)
        manager.install(bundle(spec("d")), "x", true)
        assertNull(registry.findDevice("a"))
        assertEquals("builtin", registry.match(scan)?.device?.definitionId)
    }

    @Test
    fun checksSecondDriverAndRestoresChildSwitchesAcrossReloadAndUpgrade() = runBlocking {
        val drivers = DriverPackageManager(DriverPackageStore(temp.newFolder()))
        drivers.install(DriverPackageWriter.encode("first", "1", "First", "void 0".toByteArray()), "first")
        val manager = DevicePackageManager(DevicePackageStore(temp.newFolder()), driverLookup = drivers.registry::find)
        val missing = failure {
            manager.install(bundle(spec("a", ref = "first"), spec("b", ref = "second")), "bundle")
        }
        assertEquals("second", (missing as PackageError.MissingDriverDependency).driverId)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val metadata = InstalledMetadataStore(temp.newFile())
        try {
            val repo = DevicePackageRepository(manager, metadata, scope)
            repo.install(bundle(spec("a"), spec("b")), "bundle")
            repo.setDeviceEnabled("collection", "a", false)
            assertEquals("b", repo.enabledDevices.value.single().definitionId)
            repo.setEnabled("collection", false)
            assertTrue(repo.enabledDevices.value.isEmpty())
            repo.setEnabled("collection", true)
            assertFalse(repo.isDeviceEnabled("collection", "a"))
            assertTrue(repo.isDeviceEnabled("collection", "b"))
            withTimeout(3000) {
                while (metadata.read()["collection"]?.let { it.enabled && "a" in it.disabledDeviceIds } != true) delay(10)
            }
            val restored = DevicePackageRepository(manager, metadata, scope)
            assertFalse(restored.isDeviceEnabled("collection", "a"))
            restored.install(bundle(spec("b"), spec("c")), "updated", true)
            assertTrue(restored.metadataOf("collection")!!.disabledDeviceIds.isEmpty())
            assertEquals(listOf("b", "c"), restored.enabledDevices.value.map { it.definitionId })
        } finally {
            scope.cancel()
        }
    }
}
