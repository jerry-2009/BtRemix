package com.Fusion.Btremix.ui.definitions

import com.Fusion.Btremix.definition.repo.RepoDeviceEntry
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
        listOf("耳机", ".device", "GROUP", "测试", "Batt").forEach { assertTrue(row.matches(it)) }
        assertFalse(row.matches("unknown"))
    }
}
