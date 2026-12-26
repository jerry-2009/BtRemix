package com.Fusion.Btremix.device.registry

import com.Fusion.Btremix.definition.packages.BundleDeviceSpec
import com.Fusion.Btremix.definition.packages.DevicePackageManager
import com.Fusion.Btremix.definition.packages.DevicePackageRepository
import com.Fusion.Btremix.definition.packages.DevicePackageStore
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.definition.packages.InstalledMetadataStore
import com.Fusion.Btremix.definition.packages.definitionJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeviceRegistryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun discoveryTracksEnabledModelsAndPackageOnlyVersionChanges() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val repo = DevicePackageRepository(
                DevicePackageManager(DevicePackageStore(temp.newFolder())), InstalledMetadataStore(temp.newFile()), scope,
            )
            val discovery = object : DeviceDiscoverySource {
                override val devices = MutableStateFlow(listOf(
                    DiscoveredDevice("AA:BB:CC:DD:EE:01", "Alpha"),
                    DiscoveredDevice("AA:BB:CC:DD:EE:02", "Beta"),
                ))
                override fun refresh() = Unit
            }
            val store = DeviceOverrideStore(temp.root)
            val registry = DeviceRegistry(repo.enabledDevices, discovery, MutableStateFlow(emptyList()), scope, store.state)
            val models = listOf("Alpha", "Beta").map { name ->
                val json = definitionJson(name, displayName = name).replace("Vendor", name)
                BundleDeviceSpec(name, "$name.json", json)
            }
            fun install(version: String) = repo.install(
                DevicePackageWriter.encodeBundle("bundle", version, "Bundle", models), "test", replace = true,
            )
            install("1")
            assertEquals(listOf("Alpha", "Beta"), registry.devices.value.map { it.definitionId })
            val first = "AA:BB:CC:DD:EE:01"
            store.save(first.lowercase(), DeviceOverride(OverrideMode.MANUAL, "bundle", "Beta", "Desk"))
            assertEquals("Beta", registry.devices.value.single { it.name == "Desk" }.definitionId)
            assertEquals(store.state.value, DeviceOverrideStore(temp.root).state.value)
            store.save(first, DeviceOverride(OverrideMode.EXCLUDED))
            assertEquals(1, registry.devices.value.size)
            assertEquals(2, registry.paired.value.size)
            store.save(first, DeviceOverride())
            assertTrue(DeviceOverrideStore(temp.root).state.value.isEmpty())
            repo.setDeviceEnabled("bundle", "Alpha", false)
            assertEquals("Beta", registry.devices.value.single().definitionId)
            install("2")
            assertEquals("2", registry.devices.value.single().packageVersion)
            assertEquals("bundle", registry.devices.value.single().packageId)
            repo.setEnabled("bundle", false)
            assertTrue(registry.devices.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun overrideStorePersistsNormalizesAndClearsCompanionMac() {
        val dir = temp.newFolder("companion-overrides")
        val store = DeviceOverrideStore(dir)
        val classic = "AA:BB:CC:DD:EE:01"
        val companion = "11-22-33-44-55-66"

        // Save companion-only override with hyphenated lowercase MAC.
        store.save(classic.lowercase(), DeviceOverride(companionMac = companion.lowercase()))
        assertEquals("11:22:33:44:55:66", store.companionMacOf(classic))
        assertEquals("11:22:33:44:55:66", DeviceOverrideStore(dir).companionMacOf(classic))

        // Self-binding is normalized to null and removes an otherwise default entry.
        store.save(classic, DeviceOverride(companionMac = classic.lowercase()))
        assertNull(store.companionMacOf(classic))
        assertTrue(DeviceOverrideStore(dir).state.value.isEmpty())

        // Invalid MAC is rejected.
        try {
            store.save(classic, DeviceOverride(companionMac = "NOT-A-MAC"))
            fail("Expected IllegalArgumentException for invalid companion MAC")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
