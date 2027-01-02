package com.Fusion.Btremix.melody.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeWorldStateTest {

    private val envelopeJson = """
        {
          "version": 5,
          "mac": "AA:BB:CC:DD:EE:11",
          "whitelist": {
            "name": "Demo Buds",
            "id": "06F010",
            "deviceType": 1,
            "isSupportSpp": true
          },
          "definition": {
            "suppressTransport": false,
            "hasIcon": true
          },
          "panel": {
            "sectionTitle": "Demo Controls"
          },
          "bindings": {
            "batteryLeft": "battery.left",
            "batteryRight": "battery.right",
            "batteryCase": "battery.case",
            "ancMode": "ancMode",
            "wearBoth": "wear.both"
          },
          "anc": {
            "modes": [
              { "state": "cancel", "protocolIndex": 2, "modeType": 1 },
              { "state": "off", "protocolIndex": 0, "modeType": 0 }
            ]
          }
        }
    """.trimIndent()

    @Test
    fun fromMirror_precomputesAllFieldsForZeroLockReads() {
        val mirror = MirrorSnapshot(
            diagnosticsEnabled = true,
            generation = 12L,
            devices = listOf(
                MirrorDeviceEntry(
                    mac = "aa:bb:cc:dd:ee:11",
                    support = MirrorSupportInfo("AA:BB:CC:DD:EE:11", true, "Demo Buds", "Fusion", "12345", 1, null, true),
                    projectionJson = envelopeJson,
                    lifecycle = MelodyLifecycleWire.READY,
                    iconRevision = 77L,
                    states = mapOf(
                        "battery.left" to WireValue.Int32(90),
                        "battery.right" to WireValue.Int32(85),
                        "battery.case" to WireValue.Int32(60),
                        "ancMode" to WireValue.Text("cancel"),
                        "wear.both" to WireValue.Bool(true),
                    ),
                ),
            ),
        )

        val world = BridgeWorldState.fromMirror(mirror)
        assertEquals(12L, world.generation)
        assertTrue(world.fromLiveMirror)
        assertTrue(world.diagnosticsEnabled)
        assertEquals(listOf("AA:BB:CC:DD:EE:11"), world.managedMacs)

        val entry = requireNotNull(world.devices["AA:BB:CC:DD:EE:11"])
        assertTrue(entry.gateAllowed)
        assertEquals(77L, entry.iconRevision)
        assertEquals(MelodyLifecycleWire.READY, entry.lifecycle)
        assertEquals("cancel", entry.snapshot.ancMode)
        assertEquals(90, entry.snapshot.battery?.left)
        assertEquals(85, entry.snapshot.battery?.right)
        assertEquals(60, entry.snapshot.battery?.box)
        assertEquals("90", entry.snapshot.values["battery.left"])
        assertFalse(entry.policy.suppressTransport)
        assertTrue(entry.policy.hasIcon)
        assertNotNull(entry.identity)
        assertNotNull(entry.panel)
        assertNotNull(entry.earphoneProjection)
    }

    @Test
    fun fromMirror_respectsHostVersionGateRejection() {
        val mirror = MirrorSnapshot(
            diagnosticsEnabled = false,
            generation = 3L,
            devices = listOf(
                MirrorDeviceEntry(
                    mac = "AA:BB:CC:DD:EE:22",
                    support = null,
                    projectionJson = envelopeJson,
                    lifecycle = MelodyLifecycleWire.CONNECTED,
                    iconRevision = 10L,
                    states = emptyMap(),
                ),
            ),
        )
        val world = BridgeWorldState.fromMirror(mirror, gateAllows = { _, _ -> false })
        val entry = requireNotNull(world.devices["AA:BB:CC:DD:EE:22"])
        assertFalse(entry.gateAllowed)
        assertNull(entry.projectionJson)
        assertNull(entry.identity)
        assertNull(entry.panel)
        assertNull(entry.earphoneProjection)
    }

    @Test
    fun fromColdStore_buildsDisconnectedBaseline() {
        val store = MelodyProjectionStore()
        store.put("aa:bb:cc:dd:ee:33", envelopeJson, version = 5)
        val world = BridgeWorldState.fromColdStore(store)
        assertEquals(0L, world.generation)
        assertFalse(world.fromLiveMirror)
        assertEquals(listOf("AA:BB:CC:DD:EE:33"), world.managedMacs)
        val entry = requireNotNull(world.devices["AA:BB:CC:DD:EE:33"])
        assertEquals(MelodyLifecycleWire.DISCONNECTED, entry.lifecycle)
        assertNotNull(entry.projectionJson)
    }
}
