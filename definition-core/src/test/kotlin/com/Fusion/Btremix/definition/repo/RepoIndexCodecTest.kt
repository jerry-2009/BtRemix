package com.Fusion.Btremix.definition.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RepoIndexCodecTest {
    private val driver = RepoDriverEntry("d.1", "协议", "1.0.0", "d.drpkg", 8, "a".repeat(64))
    private val device = RepoDeviceEntry(
        "dev", "设备", "2.1.0-beta.1", "dev.dcpkg", 12, 7,
        author = "Author", capabilities = listOf("battery"), driverRef = driver.id,
    )
    private val index = RepoIndex(
        "test", "测试", "2026-12-19T00:00:00Z",
        drivers = listOf(driver), devices = listOf(device),
    )

    @Test
    fun prettyRoundTripAndOrdering() {
        val json = RepoIndexCodec.writePretty(index)
        assertEquals(index, RepoIndexCodec.parse(json))
        assertEquals(json, RepoIndexCodec.writePretty(RepoIndexCodec.parse(json)))
        val sorted = index.copy(drivers = listOf(driver, driver.copy(id = "z")))
        assertEquals(sorted, RepoIndexCodec.parse(RepoIndexCodec.writePretty(sorted.copy(drivers = sorted.drivers.reversed()))))
    }

    @Test
    fun legacyIndexWithoutBundleFieldsUsesSingleDriverAndOneDevice() {
        val legacy = """
            {"schemaVersion":1,"repoId":"legacy","name":"Legacy","updatedAt":"2026-12-19T00:00:00Z",
             "drivers":[],"devices":[{"id":"dev","displayName":"Device","version":"1","url":"dev.dcpkg",
             "sizeBytes":12,"packageFormat":1,"schemaVersion":7,"capabilities":[],"driverRef":"base"}]}
        """.trimIndent()
        val parsed = RepoIndexCodec.parse(legacy).devices.single()
        assertEquals(1, parsed.deviceCount)
        assertTrue(parsed.devices.isEmpty())
        assertEquals(listOf("base"), parsed.effectiveDriverRefs)
    }

    @Test
    fun rejectsInvalidFieldsAndDuplicates() {
        val json = RepoIndexCodec.writePretty(index)
        listOf(
            json.replaceFirst("\"schemaVersion\": 1", "\"schemaVersion\": 2"),
            json.replace("\"repoId\"", "\"missing\""),
            json.replace("\"d.1\"", "\"../x\""),
            json.replace("\"driverRef\": \"d.1\"", "\"driverRef\": true"),
            json.replace("\"battery\"", "5"),
            json.replace("\"sizeBytes\": 8", "\"sizeBytes\": -1"),
            json.replace("a".repeat(64), "abc"),
            json.replace("\"Author\"", "{}"),
            RepoIndexCodec.writePretty(index.copy(drivers = listOf(driver, driver))),
            "{",
        ).forEach { broken ->
            assertTrue(broken != json)
            assertThrows(RepoError.InvalidIndex::class.java) { RepoIndexCodec.parse(broken) }
        }
    }
}
