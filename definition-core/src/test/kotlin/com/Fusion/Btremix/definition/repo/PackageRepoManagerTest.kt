package com.Fusion.Btremix.definition.repo

import com.Fusion.Btremix.definition.packages.BundleDeviceSpec
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageManager
import com.Fusion.Btremix.definition.packages.DevicePackageRepository
import com.Fusion.Btremix.definition.packages.DevicePackageStore
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.definition.packages.DriverInstallResult
import com.Fusion.Btremix.definition.packages.DriverPackageManager
import com.Fusion.Btremix.definition.packages.DriverPackageRepository
import com.Fusion.Btremix.definition.packages.DriverPackageStore
import com.Fusion.Btremix.definition.packages.DriverPackageWriter
import com.Fusion.Btremix.definition.packages.InstalledMetadataStore
import com.Fusion.Btremix.definition.packages.PackageInstallResult
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackageRepoManagerTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val pool = Executors.newCachedThreadPool()
    private val base = "http://127.0.0.1:${server.address.port}"
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val redirects = ConcurrentHashMap<String, String>()
    private val transport = HttpUrlConnectionRepoTransport("test", allowCleartextHttp = true)
    private val source = RepoSourceConfig(
        "test", "Test", "$base/main/index.json", isOfficial = true, fallbackUrls = listOf("$base/mirror/index.json"),
    )
    private lateinit var drivers: DriverPackageRepository
    private lateinit var devices: DevicePackageRepository
    private lateinit var manager: PackageRepoManager
    private lateinit var store: PackageRepoSourceStore
    @Volatile private var gate: CountDownLatch? = null

    @Before
    fun start() {
        server.executor = pool
        server.createContext("/") { exchange ->
            exchange.use {
                val path = it.requestURI.path
                val data = files[path]
                val location = redirects[path]
                val barrier = gate
                if (barrier != null) barrier.countDown()
                when {
                    barrier != null && !barrier.await(5, TimeUnit.SECONDS) -> it.sendResponseHeaders(503, -1)
                    location != null -> {
                        it.responseHeaders.add("Location", location)
                        it.sendResponseHeaders(302, -1)
                    }
                    data == null -> it.sendResponseHeaders(404, -1)
                    else -> {
                        it.sendResponseHeaders(200, 0) // Chunked, without a declared length.
                        it.responseBody.write(data)
                    }
                }
            }
        }
        server.start()
        drivers = DriverPackageRepository(DriverPackageManager(DriverPackageStore(temp.newFolder())))
        devices = DevicePackageRepository(
            DevicePackageManager(DevicePackageStore(temp.newFolder()), driverLookup = drivers::find),
            InstalledMetadataStore(temp.root.resolve("metadata.json")), scope,
        )
        store = PackageRepoSourceStore(temp.root.resolve("sources.json"), allowCleartextHttp = true, official = source)
        manager = PackageRepoManager(store, transport, drivers, devices, allowCleartextHttp = true)
    }

    @After
    fun stop() {
        server.stop(0)
        pool.shutdownNow()
        scope.cancel()
    }

    private fun index(driver: RepoDriverEntry? = null, device: RepoDeviceEntry? = null): ByteArray =
        RepoIndexCodec.writePretty(
            RepoIndex(
                "test", "自动名称", "2026-12-19T00:00:00Z",
                drivers = listOfNotNull(driver), devices = listOfNotNull(device),
            ),
        ).toByteArray()

    private fun driver(folder: String, version: String = "1.0.0"): RepoDriverEntry {
        val bytes = DriverPackageWriter.encode("shared.driver", version, "Shared", "var x = 1;".toByteArray())
        files["/$folder/d.drpkg"] = bytes
        return RepoDriverEntry("shared.driver", "Shared", version, "d.drpkg", bytes.size.toLong(), RepoDigest.sha256Hex(bytes))
    }

    private fun device(): RepoDeviceEntry {
        val bytes = DevicePackageWriter.encode(
            "demo.device", "1.0.0",
            """{
                "manifest": {
                    "id":"demo.device","displayName":"Device","version":"1.0.0","schemaVersion":7,
                    "runtimeApi":3,"requires":["driver.sandbox.v1"],
                    "matchers":[{"type":"namePrefix","value":"Demo"}]
                },
                "driverRef":{"id":"shared.driver"},
                "protocol":{"transport":{"type":"rfcomm","service":"00001101-0000-1000-8000-00805f9b34fb"}},
                "states":{"battery.left":{"type":"integer","min":0,"max":100,"default":0}}
            }""",
        )
        files["/main/dev.dcpkg"] = bytes
        return RepoDeviceEntry(
            "demo.device", "Device", "1.0.0", "dev.dcpkg", bytes.size.toLong(), 7,
            sha256 = RepoDigest.sha256Hex(bytes), driverRef = "shared.driver",
        )
    }

    @Test
    fun parallelRefreshIsolatesFailedSourcesAndPersistsNames() = runBlocking {
        files["/main/index.json"] = index()
        files["/custom/index.json"] = index()
        val added = manager.addCustomSource("$base/custom")
        assertEquals("自动名称", added.name)
        assertEquals(added, store.read().last())
        val broken = manager.addCustomSource("$base/broken", "失效")
        gate = CountDownLatch(3)
        manager.refreshAll()
        val snapshots = manager.snapshots.value
        assertTrue(snapshots.take(2).all { it.index != null && it.error == null && !it.loading })
        assertEquals(404, (snapshots.last().error as RepoError.Http).status)
        manager.setSourceEnabled(added.id, false)
        assertNull(manager.snapshots.value[1].index)
        manager.removeCustomSource(broken.id)
        assertEquals(2, manager.sources.value.size)
    }

    @Test
    fun mirrorAndRedirectDetermineBaseAndPackageCanFallBackOnUpgrade() = runBlocking {
        redirects["/mirror/index.json"] = "../actual/index.json"
        val first = driver("actual")
        files["/actual/index.json"] = index(first)
        manager.refreshAll()
        assertEquals("$base/actual/index.json", manager.snapshots.value.single().effectiveIndexUrl)
        manager.installDriver(source.id, first)
        assertEquals("1.0.0", drivers.find(first.id)?.version)
        val next = driver("mirror", "2.0.0")
        files["/main/index.json"] = index(next)
        manager.refreshAll()
        assertEquals(source.url, manager.snapshots.value.single().effectiveIndexUrl)
        assertTrue((manager.installDriver(source.id, next) as DriverInstallResult.Installed).replacedExisting)
        assertEquals("2.0.0", drivers.find(first.id)?.version)
    }

    @Test
    fun digestIdentityAndStreamLimitsBlockInstallation() {
        val entry = driver("main")
        assertThrows(RepoError.DigestMismatch::class.java) {
            runBlocking { manager.installDriver(source.id, entry.copy(sha256 = "0".repeat(64))) }
        }
        assertThrows(RepoError.PackageMismatch::class.java) {
            runBlocking { manager.installDriver(source.id, entry.copy(id = "other")) }
        }
        val tooLarge = ByteArray(2 * 1024 * 1024 + 1)
        files["/main/index.json"] = tooLarge
        files["/main/d.drpkg"] = tooLarge
        runBlocking { manager.refreshAll() }
        assertTrue(manager.snapshots.value.single().error is RepoError.TooLarge)
        assertThrows(RepoError.TooLarge::class.java) { runBlocking { manager.installDriver(source.id, entry) } }
        assertNull(drivers.find(entry.id))
    }

    @Test
    fun redirectsAreBoundedAndCannotChangeToLocalSchemes() {
        redirects["/loop"] = "/loop"
        redirects["/bad"] = "file:///etc/invalid"
        assertThrows(RepoError.Http::class.java) { transport.fetch("$base/loop", 10) }
        assertThrows(RepoError.InvalidUrl::class.java) { transport.fetch("$base/bad", 10) }
        assertThrows(RepoError.InvalidUrl::class.java) { HttpUrlConnectionRepoTransport("test").fetch(base, 10) }
    }

    @Test
    fun missingDependencyCanBeSuppliedByAnotherEnabledSource() {
        val entry = device()
        files["/main/index.json"] = index(device = entry)
        runBlocking { manager.refreshAll() }
        assertThrows(RepoError.MissingDriver::class.java) { runBlocking { manager.installDevice(source.id, entry) } }
        files["/other/index.json"] = index(driver("other"))
        runBlocking {
            manager.addCustomSource("$base/other")
            val installed = manager.installDevice(source.id, entry)
            assertEquals(entry.driverRef, installed.installedDriver?.driverInstalled?.driverId)
            assertTrue(installed.result is PackageInstallResult.Installed)
            assertEquals(source.url, devices.metadataOf(entry.id)?.updateSource)
            assertNull(manager.installDevice(source.id, entry).installedDriver)
        }
    }

    @Test
    fun resolvesAllDependenciesBeforeInstallingAndChecksBundleIndex() = runBlocking {
        device()
        val json = DevicePackageReader().read(files.getValue("/main/dev.dcpkg")).entries.single().definitionJson
        val specs = listOf("first", "second").map { id ->
            BundleDeviceSpec("child.$id", "$id.json", json.replace("demo.device", "child.$id").replace("shared.driver", id))
        }
        val bytes = DevicePackageWriter.encodeBundle("collection", "2", "Collection", specs)
        files["/main/pack.dcpkg"] = bytes
        val entry = RepoDeviceEntry(
            "collection", "Collection", "2", "pack.dcpkg", bytes.size.toLong(), 7, packageFormat = 3,
            driverRefs = listOf("first", "second"), deviceCount = 2,
            devices = specs.map { RepoBundledDeviceSummary(it.definitionId, "Device") },
        )
        val dependencies = entry.driverRefs.map { id ->
            val data = DriverPackageWriter.encode(id, "1", id, "void 0".toByteArray())
            files["/main/$id.drpkg"] = data
            RepoDriverEntry(id, id, "1", "$id.drpkg", data.size.toLong())
        }
        suspend fun publish(count: Int) {
            val index = RepoIndex("test", "Test", "2026-12-19T00:00:00Z", drivers = dependencies.take(count), devices = listOf(entry))
            val text = RepoIndexCodec.writePretty(index)
            assertEquals(entry, RepoIndexCodec.parse(text).devices.single())
            files["/main/index.json"] = text.toByteArray()
            manager.refreshAll()
        }
        publish(1)
        assertTrue(runCatching { manager.installDevice(source.id, entry) }.exceptionOrNull() is RepoError.MissingDriver)
        assertNull(drivers.find("first"))
        publish(2)
        for (bad in listOf(entry.copy(deviceCount = 1), entry.copy(schemaVersion = 6), entry.copy(driverRefs = listOf("first")))) {
            assertTrue(runCatching { manager.installDevice(source.id, bad) }.exceptionOrNull() is RepoError.PackageMismatch)
        }
        assertNull(drivers.find("first"))
        val result = manager.installDevice(source.id, entry)
        assertEquals(entry.driverRefs, result.installedDrivers.map { it.driverInstalled.driverId })
        assertTrue(result.result is PackageInstallResult.Installed)
    }

    @Test
    fun existingDriverUpgradesAcrossSourcesAndNeverDowngrades() = runBlocking {
        val entry = device()
        files["/main/index.json"] = index(driver("main"), entry)
        manager.refreshAll()
        manager.installDevice(source.id, entry)
        files["/other/index.json"] = index(driver("other", "1.3.0"))
        manager.addCustomSource("$base/other")
        val updated = manager.installDevice(source.id, entry)
        assertEquals("1.3.0", updated.installedDrivers.single().driverInstalled.version)
        assertTrue(manager.installDevice(source.id, entry).installedDrivers.isEmpty())
    }

    @Test
    fun sameSourceTakesPriorityEvenWhenListedLast() = runBlocking {
        files["/main/index.json"] = index(driver("main"))
        manager.refreshAll()
        val entry = device()
        files["/other/dev.dcpkg"] = files.getValue("/main/dev.dcpkg")
        files["/other/index.json"] = index(driver("other", "1.2.3"), entry)
        val custom = manager.addCustomSource("$base/other")
        val result = manager.installDevice(custom.id, entry)
        assertEquals("1.2.3", result.installedDriver?.driverInstalled?.version)
        assertEquals(custom.url, devices.metadataOf(entry.id)?.updateSource)
    }

    @Test
    fun installDeviceStreamsProgressPhasesWithoutReparsing() = runBlocking {
        val entry = device()
        files["/main/index.json"] = index(driver("main"), entry)
        manager.refreshAll()
        val events = mutableListOf<RepoInstallProgress>()
        val result = manager.installDevice(source.id, entry) { events += it }
        assertTrue(result.result is PackageInstallResult.Installed)
        assertEquals(1, result.installedDrivers.size)
        val phases = events.map { it.phase }
        assertTrue(RepoInstallPhase.DOWNLOADING_PACKAGE in phases)
        assertTrue(RepoInstallPhase.VERIFYING in phases)
        assertTrue(RepoInstallPhase.DOWNLOADING_DRIVER in phases)
        assertTrue(RepoInstallPhase.INSTALLING_DRIVER in phases)
        assertTrue(RepoInstallPhase.INSTALLING in phases)
        val completedDeviceDownload = events.last { it.phase == RepoInstallPhase.DOWNLOADING_PACKAGE }
        assertEquals(entry.sizeBytes, completedDeviceDownload.downloadedBytes)
        assertEquals(entry.sizeBytes, completedDeviceDownload.totalBytes)
        assertEquals(1f, completedDeviceDownload.fraction)
    }
}
