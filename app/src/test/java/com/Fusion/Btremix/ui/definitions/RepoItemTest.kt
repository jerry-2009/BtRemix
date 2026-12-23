package com.Fusion.Btremix.ui.definitions

import com.Fusion.Btremix.definition.repo.RepoDeviceEntry
import com.Fusion.Btremix.definition.repo.RepoDriverEntry
import com.Fusion.Btremix.definition.repo.RepoInstallPhase
import com.Fusion.Btremix.definition.repo.RepoInstallProgress
import com.Fusion.Btremix.definition.repo.RepoSourceConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepoItemTest {
    private val device = RepoDeviceEntry(
        id = "demo.device",
        displayName = "无线耳机",
        version = "1.2.3",
        url = "demo.dcpkg",
        sizeBytes = 100,
        schemaVersion = 7,
        author = "Demo Group",
        description = "测试设备",
        capabilities = listOf("battery"),
        driverRef = "shared.driver",
    )
    private val row = RepoItem(
        RepoSourceConfig("test", "测试仓库", "https://test/index.json"), device,
        localVersion = null, builtIn = false, dependencies = device.effectiveDriverRefs, unavailable = emptyList(), busy = false,
    )

    @Test
    fun installActionsRespectDependencyAndBusyState() {
        assertEquals("未安装", row.status)
        assertEquals("安装（含驱动）", row.action)
        assertTrue(row.canInstall)
        assertEquals("安装", row.copy(dependencies = emptyList()).action)
        assertFalse(row.copy(unavailable = listOf("shared.driver")).canInstall)
        assertFalse(row.copy(busy = true).canInstall)
    }

    @Test
    fun updatesAreAvailableOnlyForOlderNonBuiltInPackages() {
        val older = row.copy(localVersion = "1.2.3-beta.2", dependencies = emptyList())
        assertEquals("可更新", older.status)
        assertEquals("更新", older.action)
        assertTrue(older.canInstall)
        assertFalse(older.copy(builtIn = true).canInstall)
        assertEquals("内置", older.copy(builtIn = true).status)
        for (version in listOf("1.2.3", "1.10.0")) {
            val current = older.copy(localVersion = version)
            assertEquals("已安装", current.status)
            assertFalse(current.canInstall)
        }
    }

    @Test
    fun childSearchAndSecondMissingDriver() {
        val entry = device.copy(
            driverRef = null, driverRefs = listOf("first", "second"), deviceCount = 2,
            devices = listOf(
                com.Fusion.Btremix.definition.repo.RepoBundledDeviceSummary("child.one", "远山"),
                com.Fusion.Btremix.definition.repo.RepoBundledDeviceSummary("child.two", "云朵"),
            ),
        )
        val bundle = row.copy(entry = entry, dependencies = entry.effectiveDriverRefs, unavailable = listOf("second"))
        assertTrue(bundle.matches("云朵"))
        assertTrue(bundle.matches("CHILD.ONE"))
        assertFalse(bundle.canInstall)
        assertEquals("安装（含驱动）", bundle.copy(unavailable = emptyList()).action)
    }

    @Test
    fun searchIncludesIdNameAuthorDescriptionAndCapabilities() {
        assertTrue(row.matches(""))
        listOf("耳机", ".device", "GROUP", "测试", "Batt").forEach { assertTrue(row.matches(it)) }
        assertFalse(row.matches("unknown"))
    }

    @Test
    fun bondedMatcherAvoidsRegexWhileKeepingSemantics() {
        // Compact substring match ignoring separators
        assertTrue(matchesBonded("WF-1000XM5", "Sony WF1000XM5"))
        assertTrue(matchesBonded("Home Air-42", "air 42"))
        // Multi-token intersection match
        assertTrue(matchesBonded("Galaxy Buds Pro", "Samsung Buds Pro (2024)"))
        // Single 4+ char digit-containing token match
        assertTrue(matchesBonded("My xm5x Headset", "Vendor xm5x Audio"))
        // Short non-digit single-token rejection
        assertFalse(matchesBonded("ABC", "ABC"))
        assertFalse(matchesBonded("Pro Audio", "Pro Sound"))
        // Unicode/CJK token handling
        assertTrue(matchesBonded("漫步者 耳机", "漫步者 降噪 耳机"))
        assertTrue(matchesBonded("索尼耳机", "我的索尼耳机Pro"))
        // parseBondedQuery equivalence
        val cases = listOf(
            "WF-1000XM5" to "Sony WF1000XM5",
            "Pro Audio" to "Pro Sound",
            "漫步者 耳机" to "漫步者 降噪 耳机",
            "My xm5x Headset" to "Vendor xm5x Audio",
            "ABC" to "ABC",
        )
        for ((name, candidate) in cases) {
            assertEquals(
                matchesBonded(name, candidate),
                matchesBonded(parseBondedQuery(name), parseBondedQuery(candidate)),
            )
        }
    }

    @Test
    fun updatesPrecomputesHighestPerPackageWithDriversFirst() {
        val srcA = RepoSourceConfig("a", "Source A", "https://a/index.json")
        val srcB = RepoSourceConfig("b", "Source B", "https://b/index.json")
        val driverV1 = RepoDriverEntry("shared.driver", "Shared Driver", "1.1.0", "d1.drpkg", 10)
        val driverV2 = RepoDriverEntry("shared.driver", "Shared Driver", "1.3.0", "d2.drpkg", 10)
        val devV1 = device.copy(version = "1.2.0", driverRef = null)
        val devV2 = device.copy(version = "1.4.0", driverRef = null)
        val builtInDev = device.copy(id = "builtin.dev", version = "2.0.0", driverRef = null)
        val upToDateDev = device.copy(id = "current.dev", version = "1.0.0", driverRef = null)
        val missingDriverDev = device.copy(id = "missing.dev", version = "2.0.0", driverRef = "missing.drv")
        val busyDev = device.copy(id = "busy.dev", version = "2.0.0", driverRef = null)
        val notInstalledDev = device.copy(id = "new.dev", version = "1.0.0", driverRef = null)

        val state = RepoUiState(
            items = listOf(
                RepoItem(srcA, devV1, localVersion = "1.0.0", builtIn = false, dependencies = emptyList(), unavailable = emptyList(), busy = false),
                RepoItem(srcB, devV2, localVersion = "1.0.0", builtIn = false, dependencies = emptyList(), unavailable = emptyList(), busy = false),
                RepoItem(srcA, driverV1, localVersion = "1.0.0", builtIn = false, dependencies = emptyList(), unavailable = emptyList(), busy = false),
                RepoItem(srcB, driverV2, localVersion = "1.0.0", builtIn = false, dependencies = emptyList(), unavailable = emptyList(), busy = false),
                RepoItem(srcA, builtInDev, localVersion = "1.0.0", builtIn = true, dependencies = emptyList(), unavailable = emptyList(), busy = false),
                RepoItem(srcA, upToDateDev, localVersion = "1.0.0", builtIn = false, dependencies = emptyList(), unavailable = emptyList(), busy = false),
                RepoItem(srcA, missingDriverDev, localVersion = "1.0.0", builtIn = false, dependencies = listOf("missing.drv"), unavailable = listOf("missing.drv"), busy = false),
                RepoItem(srcA, busyDev, localVersion = "1.0.0", builtIn = false, dependencies = emptyList(), unavailable = emptyList(), busy = true),
                RepoItem(srcA, notInstalledDev, localVersion = null, builtIn = false, dependencies = emptyList(), unavailable = emptyList(), busy = false),
            ),
        )

        assertEquals(2, state.updates.size)
        assertEquals("shared.driver", state.updates[0].entry.id)
        assertEquals("1.3.0", state.updates[0].entry.version)
        assertEquals("demo.device", state.updates[1].entry.id)
        assertEquals("1.4.0", state.updates[1].entry.version)
    }

    @Test
    fun byteProgressFormatsBytesKbMbAndUnknownTotal() {
        assertEquals("512 B / 1 KB · 50%", formatByteProgress(512L, 1024L))
        assertEquals("640 KB / 1.0 MB · 62%", formatByteProgress(640L * 1024L, 1024L * 1024L))
        assertEquals("1.5 MB / 2.0 MB · 75%", formatByteProgress(1536L * 1024L, 2048L * 1024L))
        assertEquals("256 KB", formatByteProgress(256L * 1024L, 0L))
    }

    @Test
    fun installProgressMappingIsMonotonicAcrossPhases() {
        val dlKnown = mapInstallProgressToDialog(
            id = 1L,
            title = "Test",
            subtitle = "v1.0.0",
            batchLabel = null,
            progress = RepoInstallProgress(RepoInstallPhase.DOWNLOADING_PACKAGE, "Test", 512L, 1024L),
        )
        assertEquals(0.425f, dlKnown.progress!!, 0.001f)
        assertEquals("512 B / 1 KB · 50%", dlKnown.detailText)

        val dlUnknown = mapInstallProgressToDialog(
            id = 1L,
            title = "Test",
            subtitle = "v1.0.0",
            batchLabel = null,
            progress = RepoInstallProgress(RepoInstallPhase.DOWNLOADING_PACKAGE, "Test", 1024L, 0L),
        )
        assertEquals(null, dlUnknown.progress)
        assertEquals("1 KB", dlUnknown.detailText)

        val verifying = mapInstallProgressToDialog(
            id = 1L,
            title = "Test",
            subtitle = "v1.0.0",
            batchLabel = null,
            progress = RepoInstallProgress(RepoInstallPhase.VERIFYING, "Test"),
        )
        assertEquals(0.90f, verifying.progress!!, 0.001f)

        val dlDriver = mapInstallProgressToDialog(
            id = 1L,
            title = "Test",
            subtitle = "v1.0.0",
            batchLabel = null,
            progress = RepoInstallProgress(RepoInstallPhase.DOWNLOADING_DRIVER, "Driver", 50L, 100L),
        )
        assertEquals(0.925f, dlDriver.progress!!, 0.001f)

        val dlDriverUnknown = mapInstallProgressToDialog(
            id = 1L,
            title = "Test",
            subtitle = "v1.0.0",
            batchLabel = null,
            progress = RepoInstallProgress(RepoInstallPhase.DOWNLOADING_DRIVER, "Driver", 50L, 0L),
        )
        assertEquals(0.92f, dlDriverUnknown.progress!!, 0.001f)

        val installingDriver = mapInstallProgressToDialog(
            id = 1L,
            title = "Test",
            subtitle = "v1.0.0",
            batchLabel = null,
            progress = RepoInstallProgress(RepoInstallPhase.INSTALLING_DRIVER, "Driver"),
        )
        assertEquals(0.96f, installingDriver.progress!!, 0.001f)

        val installing = mapInstallProgressToDialog(
            id = 1L,
            title = "Test",
            subtitle = "v1.0.0",
            batchLabel = null,
            progress = RepoInstallProgress(RepoInstallPhase.INSTALLING, "Test"),
        )
        assertEquals(0.98f, installing.progress!!, 0.001f)

        assertTrue(dlKnown.progress!! < verifying.progress!!)
        assertTrue(verifying.progress!! < dlDriver.progress!!)
        assertTrue(dlDriver.progress!! < installingDriver.progress!!)
        assertTrue(installingDriver.progress!! < installing.progress!!)
    }
}
