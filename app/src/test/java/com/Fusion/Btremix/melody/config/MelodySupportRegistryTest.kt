package com.Fusion.Btremix.melody.config

import com.Fusion.Btremix.device.registry.DeviceOverride
import com.Fusion.Btremix.device.registry.OverrideMode
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.classic.api.RfcommConnection
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DevicePackage
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3.1 acceptance (`HANDOFF_MELODY_M3_PLAN.md` §4): a paired device is "managed" only when a
 * registered Definition with a `melody` section matches it. A Definition without the section must
 * stay invisible, which is what protects every pre-M3 package.
 */
class MelodySupportRegistryTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val rfcomm = FakeRfcommManager()

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun manualBindingRequiresEnabledDefinitionAndExclusionWins() = runBlocking {
        val model = DevicePackage.builtIn(Definitions.sony).primaryDevice
        val enabled = MutableStateFlow(listOf(model))
        val config = DeviceOverride(OverrideMode.MANUAL, model.packageId, model.definitionId, "Desk")
        val settings = MutableStateFlow(mapOf(MAC to config))
        val registry = MelodySupportRegistry(enabled, rfcomm, scope, overrides = settings)
        val paired = listOf(ClassicDevice(MAC, "Unknown"))
        registry.refreshFrom(paired)
        assertEquals("Desk", registry.support(MAC)?.name)
        enabled.value = emptyList()
        registry.refreshFrom(paired)
        assertNull(registry.support(MAC))
        enabled.value = listOf(model)
        settings.value = mapOf(MAC to config.copy(mode = OverrideMode.EXCLUDED))
        registry.refreshFrom(listOf(ClassicDevice(MAC, "WF-1000XM3")))
        assertNull(registry.support(MAC))
    }

    @Test
    fun pairedMatchingDevice_isManaged() = runBlocking {
        val registry = registry()

        registry.refreshFrom(listOf(ClassicDevice(MAC, "WF-1000XM3")))

        assertEquals(listOf(MAC), registry.managedMacs())
        assertEquals(listOf(MAC), registry.managedMacsFlow.value)
        assertEquals("sony.wf1000xm3", registry.support(MAC)?.packageId)
        assertEquals("Sony WF-1000XM3", registry.support(MAC)?.melody?.support?.name)
    }

    @Test
    fun unpairedOrNonMatchingDevice_isNotManaged() = runBlocking {
        val registry = registry()

        registry.refreshFrom(listOf(ClassicDevice("AA:BB:CC:DD:EE:01", "Some Speaker")))
        assertTrue(registry.managedMacs().isEmpty())
        assertNull(registry.support("AA:BB:CC:DD:EE:01"))

        // A device that is present but not bonded is not a support-injection target.
        registry.refreshFrom(listOf(ClassicDevice(MAC, "WF-1000XM3", bonded = false)))
        assertTrue(registry.managedMacs().isEmpty())
    }

    @Test
    fun definitionWithoutMelodySection_isNeverManaged() = runBlocking {
        val registry = registry(Definitions.plain)

        registry.refreshFrom(listOf(ClassicDevice(MAC, "WF-1000XM3")))

        assertTrue(registry.managedMacs().isEmpty())
        assertNull(registry.support(MAC))
    }

    @Test
    fun highestPriorityDefinitionWinsForTheSameDevice() = runBlocking {
        val registry = registry(Definitions.lowPriority, Definitions.highPriority)

        registry.refreshFrom(listOf(ClassicDevice(MAC, "WF-1000XM3")))

        assertEquals("sony.high", registry.support(MAC)?.packageId)
    }

    @Test
    fun refresh_dropsDevicesThatAreNoLongerBonded() = runBlocking {
        val registry = registry()

        registry.refreshFrom(listOf(ClassicDevice(MAC, "WF-1000XM3")))
        assertEquals(listOf(MAC), registry.managedMacs())

        registry.refreshFrom(emptyList())
        assertTrue(registry.managedMacs().isEmpty())
        assertNull(registry.support(MAC))
    }

    /**
     * M4.2 robustness: re-installing a device package keeps the same MAC, so the managed-MAC flow does
     * not re-emit. The registry must still re-publish (and emit a definition change) so the bridge can
     * invalidate the host's cached projection envelope and the new `melody.panel` policy takes effect.
     */
    @Test
    fun definitionVersionChangeForTheSameMac_isRepublished() = runBlocking {
        val packages = MutableStateFlow(listOf(DevicePackage.builtIn(Definitions.sony).primaryDevice))
        var published = 0
        val registry = MelodySupportRegistry(packages, rfcomm, scope) { published++ }

        registry.refreshFrom(listOf(ClassicDevice(MAC, "WF-1000XM3")))
        assertEquals(1, published)
        assertEquals(listOf(MAC), registry.managedMacs())

        // Same MAC and same Definition: nothing changed, so nothing is republished.
        registry.refreshFrom(listOf(ClassicDevice(MAC, "WF-1000XM3")))
        assertEquals(1, published)

        // Same MAC, new Definition version: the published signature changed.
        packages.value = listOf(DevicePackage.builtIn(Definitions.sonyV2).primaryDevice)
        registry.refreshFrom(listOf(ClassicDevice(MAC, "WF-1000XM3")))
        assertEquals(2, published)
        assertEquals(listOf(MAC), registry.managedMacs())
        assertEquals("1.1.0", registry.support(MAC)?.definition?.manifest?.version)
    }

    @Test
    fun ownerVersionAloneInvalidatesProjectionAndDisabledChildFallsBackToSibling() = runBlocking {
        val high = DevicePackage.builtIn(Definitions.highPriority).primaryDevice.copy(packageId = "bundle")
        val low = DevicePackage.builtIn(Definitions.lowPriority).primaryDevice.copy(packageId = "bundle")
        val devices = MutableStateFlow(listOf(high, low))
        var version = "1"
        var changes = 0
        val registry = MelodySupportRegistry(devices, rfcomm, scope, packageVersionOf = { version }) { changes++ }
        val bonded = listOf(ClassicDevice(MAC, "WF-1000XM3"))
        registry.refreshFrom(bonded)
        assertEquals(high.definitionId, registry.support(MAC)?.definitionId)
        assertEquals("bundle", registry.support(MAC)?.packageId)
        version = "2"
        registry.refreshFrom(bonded)
        assertEquals(2, changes)
        devices.value = listOf(low)
        registry.refreshFrom(bonded)
        assertEquals(low.definitionId, registry.support(MAC)?.definitionId)
        assertEquals(3, changes)
    }

    private fun registry(vararg definitions: LoadedDeviceDefinition): MelodySupportRegistry {
        val effective = if (definitions.isEmpty()) arrayOf(Definitions.sony) else definitions
        val packages = MutableStateFlow(
            effective.map { DevicePackage.builtIn(it).primaryDevice },
        )
        return MelodySupportRegistry(packages, rfcomm, scope)
    }

    private companion object {
        const val MAC = "14:3F:A6:02:5F:B0"
    }

    /** Melody definitions used by the tests; `plain` deliberately omits the section. */
    private object Definitions {
        val sony = decode(
            id = "sony.wf1000xm3",
            displayName = "Sony WF-1000XM3",
            melody = true,
            priority = 60,
            name = "Sony WF-1000XM3",
        )
        val sonyV2 = decode(
            id = "sony.wf1000xm3",
            displayName = "Sony WF-1000XM3",
            melody = true,
            priority = 60,
            name = "Sony WF-1000XM3",
            version = "1.1.0",
        )
        val plain = decode(id = "sony.plain", displayName = "Plain", melody = false, priority = 10, name = null)
        val lowPriority: LoadedDeviceDefinition =
            decode(id = "sony.low", displayName = "Low", melody = true, priority = 40, name = "Low")
        val highPriority: LoadedDeviceDefinition =
            decode(id = "sony.high", displayName = "High", melody = true, priority = 80, name = "High")

        private fun decode(
            id: String,
            displayName: String,
            melody: Boolean,
            priority: Int,
            name: String?,
            version: String = "1.0.0",
        ): LoadedDeviceDefinition {
            val melodySection = if (!melody) "" else
                """,
                "melody": {
                  "support": { "name": "$name", "brand": "Sony" },
                  "panel": { "sectionTitle": "BtRemix" }
                }"""
            return DefinitionJsonCodec.decode(
                """
                {
                  "manifest": {
                    "id": "$id",
                    "displayName": "$displayName",
                    "version": "$version",
                    "schemaVersion": 4,
                    "matchers": [{ "type": "namePrefix", "value": "WF-1000XM3", "priority": $priority }]
                  }$melodySection
                }
                """.trimIndent(),
            )
        }
    }

    /** Only [bondedDevices] is exercised here; connecting is the SPP session suite's job. */
    private class FakeRfcommManager : RfcommManager {
        override suspend fun bondedDevices(): List<ClassicDevice> = emptyList()

        override suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection =
            error("not used in this test")

        override suspend fun close() = Unit
    }
}
