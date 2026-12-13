package com.Fusion.Btremix.ui.devices

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.session.DefinitionBoundSession
import com.Fusion.Btremix.definition.simulator.DeviceSimulator
import com.Fusion.Btremix.device.registry.DeviceConnectionState
import com.Fusion.Btremix.device.registry.DeviceDiscoveryKind
import com.Fusion.Btremix.device.registry.DeviceEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SessionDescriptorResolutionTest {

    private val minimalDefinition = DefinitionJsonCodec.decode(
        """
        {
          "manifest": {
            "id": "lab.session.resolve",
            "displayName": "Resolve Lab",
            "version": "1.0.0",
            "schemaVersion": 6,
            "matchers": [{ "type": "nameExact", "value": "Resolve Lab" }]
          },
          "ui": {
            "children": [
              { "type": "section", "title": "EQ", "melodyPresentation": "link", "linkTarget": "eq",
                "children": [{ "type": "text", "text": "Band 1" }] }
            ]
          }
        }
        """.trimIndent(),
    )

    @Test
    fun coldStart_waitsForPackageBootstrapAndRefreshedDeviceRegistry(): Unit = runBlocking {
        val mac = "02:11:22:33:44:55"
        val packagesReady = MutableStateFlow(false)
        val devices = MutableStateFlow<List<DeviceEntry>>(emptyList())
        val expectedEntry = DeviceEntry(
            key = mac,
            mac = mac,
            name = "Resolve Lab",
            packageId = minimalDefinition.id,
            packageDisplayName = minimalDefinition.displayName,
            version = minimalDefinition.manifest.version,
            author = minimalDefinition.manifest.author,
            deviceType = minimalDefinition.manifest.deviceType,
            capabilities = emptyList(),
            discovery = DeviceDiscoveryKind.BONDED_CLASSIC,
            rssi = null,
            state = DeviceConnectionState.DISCONNECTED,
            batteryPercent = null,
        )
        launch {
            delay(20)
            packagesReady.value = true
        }

        val resolved = resolveSessionDescriptor(
            mac = mac,
            name = null,
            packagesReady = packagesReady,
            devices = devices,
            refreshDevices = { devices.value = listOf(expectedEntry) },
            existingSession = null,
            findPackageDefinition = { id -> minimalDefinition.takeIf { id == minimalDefinition.id } },
        )

        assertEquals(expectedEntry, resolved.entry)
        assertSame(minimalDefinition, resolved.definition)
        assertEquals("Resolve Lab", resolved.displayName)
    }

    @Test
    fun existingBoundSession_resolvesDefinitionWithoutWaitingForDiscovery(): Unit = runBlocking {
        val simulator = DeviceSimulator(minimalDefinition)
        val session = simulator.start()
        try {
            assertTrue(session is DefinitionBoundSession)
            val resolved = resolveSessionDescriptor(
                mac = "02:AA:BB:CC:DD:EE",
                name = null,
                packagesReady = MutableStateFlow(true),
                devices = MutableStateFlow(emptyList()),
                refreshDevices = { fail("must not refresh when session already exists") },
                existingSession = session,
                findPackageDefinition = { null },
            )
            assertNull(resolved.entry)
            assertSame(minimalDefinition, resolved.definition)
        } finally {
            simulator.stop()
        }
    }

    @Test
    fun coldStart_timeoutReturnsNullGracefullyWhenUnmatched(): Unit = runBlocking {
        val resolved = resolveSessionDescriptor(
            mac = "02:FF:EE:DD:CC:BB",
            name = "Unknown",
            packagesReady = MutableStateFlow(true),
            devices = MutableStateFlow(emptyList()),
            refreshDevices = {},
            existingSession = null,
            findPackageDefinition = { null },
            lookupTimeoutMs = 50L,
        )
        assertNull(resolved.entry)
        assertNull(resolved.definition)
        assertEquals("Unknown", resolved.displayName)
    }
}
