package com.Fusion.Btremix.melody.api

import com.Fusion.Btremix.definition.api.MelodyAncMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyControlQueryPolicyTest {

    private val macA = "AA:BB:CC:DD:EE:01"
    private val macB = "AA:BB:CC:DD:EE:02"

    private val anc = MelodyAncPolicy(
        uiVersion = 1,
        modes = listOf(
            MelodyAncMode(modeType = 5, protocolIndex = 0, state = "anc", label = "Noise canceling"),
            MelodyAncMode(modeType = 1, protocolIndex = 1, state = "off", label = "Off"),
            MelodyAncMode(modeType = 2, protocolIndex = 2, state = "ambient", label = "Ambient"),
        ),
    )

    private fun snap(
        mac: String,
        lifecycle: String = "Ready",
        ancMode: String? = "anc",
        updatedAtMs: Long = 100L,
        wearBothInEar: Boolean? = null,
    ) = MelodyBridgeCache.CachedSnapshot(
        mac = mac,
        lifecycle = lifecycle,
        stateKeys = emptyList(),
        battery = null,
        ancMode = ancMode,
        updatedAtMs = updatedAtMs,
        wearBothInEar = wearBothInEar,
    )

    @Test
    fun activeDevice_picksMostRecentlyUpdatedOnlineDevice() {
        val result = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_ACTIVE_DEVICE,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA, macB),
            snapshots = listOf(
                snap(macA, updatedAtMs = 100L),
                snap(macB, updatedAtMs = 500L),
            ),
            nameOf = { if (it == macB) "Buds B" else "Buds A" },
            ancOf = { anc },
        )
        assertNotNull(result)
        assertArrayEquals(arrayOf("name", "address"), result?.columns)
        assertArrayEquals(arrayOf<Any?>("Buds B", macB), result?.rows?.single())
    }

    @Test
    fun noiseReduction_usesDynamicRenderOrderAndLiveModeType() {
        val result = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_NOISE_REDUCTION,
            queryParameters = emptyMap(),
            selectionArgs = arrayOf(macA.lowercase()),
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA, ancMode = "ambient")),
            nameOf = { "Headset" },
            ancOf = { anc },
        )
        assertNotNull(result)
        assertArrayEquals(arrayOf("name", "address", "type", "supports"), result?.columns)
        // uiVersion=1 render order is [4,3,5,10,1,2,6], filtered to [5,1,2]
        assertArrayEquals(arrayOf<Any?>("Headset", macA, 2, "[5,1,2]"), result?.rows?.single())
    }

    @Test
    fun controlWear_reportsActualStateOrAssumesInEarWhenAncSupported() {
        val realOut = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_CONTROL_WEAR,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA, wearBothInEar = false)),
            nameOf = { "Headset" },
            ancOf = { anc },
        )
        assertArrayEquals(arrayOf<Any?>("Headset", macA, 0, 0), realOut?.rows?.single())

        val assumedIn = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_CONTROL_WEAR,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA, wearBothInEar = null)),
            nameOf = { "Headset" },
            ancOf = { anc },
        )
        assertArrayEquals(arrayOf<Any?>("Headset", macA, 1, 1), assumedIn?.rows?.single())
        assertEquals("assumed_in_ear", assumedIn?.wearFallback)

        val noAncNoWear = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_CONTROL_WEAR,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA, wearBothInEar = null)),
            nameOf = { "Headset" },
            ancOf = { MelodyAncPolicy.NONE },
        )
        assertNull(noAncNoWear)
    }

    @Test
    fun offlineOrUnknownMac_failsOpen() {
        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_ACTIVE_DEVICE,
                queryParameters = emptyMap(),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = listOf(snap(macA, lifecycle = "Disconnected")),
                nameOf = { "Headset" },
                ancOf = { anc },
            ),
        )
        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_NOISE_REDUCTION,
                queryParameters = mapOf("address" to macB),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = listOf(snap(macA)),
                nameOf = { "Headset" },
                ancOf = { anc },
            ),
        )
        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = "melody_method_spatial",
                queryParameters = emptyMap(),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = listOf(snap(macA)),
                nameOf = { "Headset" },
                ancOf = { anc },
            ),
        )
    }

    @Test
    fun shouldReplaceOfficial_enforcesStrictManagedOnlyGuard() {
        assertTrue(MelodyControlQueryPolicy.shouldReplaceOfficial(emptyList(), setOf(macA)))
        assertTrue(MelodyControlQueryPolicy.shouldReplaceOfficial(listOf(macA.lowercase()), setOf(macA)))
        assertFalse(MelodyControlQueryPolicy.shouldReplaceOfficial(listOf(macB), setOf(macA)))
        assertFalse(MelodyControlQueryPolicy.shouldReplaceOfficial(listOf(macA, macB), setOf(macA)))
        assertFalse(MelodyControlQueryPolicy.shouldReplaceOfficial(listOf(""), setOf(macA)))
        assertFalse(MelodyControlQueryPolicy.shouldReplaceOfficial(listOf("not-a-mac"), setOf(macA)))
        assertFalse(MelodyControlQueryPolicy.shouldReplaceOfficial(listOf(macA), emptySet()))
    }

    @Test
    fun wearNotifyFlags_mapsOnlineWearAndAncToColorOsBitmask() {
        assertEquals(
            MelodyControlQueryPolicy.NOTIFY_FLAG_WEAR_BOTH_IN_EAR,
            MelodyControlQueryPolicy.wearNotifyFlags(online = true, wearBothInEar = true, hasAnc = false),
        )
        assertEquals(
            MelodyControlQueryPolicy.NOTIFY_FLAG_WEAR_BASE,
            MelodyControlQueryPolicy.wearNotifyFlags(online = true, wearBothInEar = false, hasAnc = true),
        )
        assertEquals(
            MelodyControlQueryPolicy.NOTIFY_FLAG_WEAR_BOTH_IN_EAR,
            MelodyControlQueryPolicy.wearNotifyFlags(online = true, wearBothInEar = null, hasAnc = true),
        )
        assertNull(
            MelodyControlQueryPolicy.wearNotifyFlags(online = true, wearBothInEar = null, hasAnc = false),
        )
        assertEquals(
            MelodyControlQueryPolicy.NOTIFY_FLAG_WEAR_BASE,
            MelodyControlQueryPolicy.wearNotifyFlags(online = false, wearBothInEar = true, hasAnc = true),
        )
    }
}
