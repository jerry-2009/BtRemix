package com.Fusion.Btremix.melody.api

import com.Fusion.Btremix.definition.api.MelodyAncMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    @Test
    fun initializingLifecycle_isConsideredOnline() {
        assertTrue(MelodyControlQueryPolicy.isOnline("Initializing"))

        val active = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_ACTIVE_DEVICE,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA, lifecycle = "Initializing")),
            nameOf = { "Headset" },
            ancOf = { anc },
        )
        assertNotNull(active)
        assertFalse(active!!.audioFallback)
        assertArrayEquals(arrayOf<Any?>("Headset", macA), active.rows.single())

        val noise = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_NOISE_REDUCTION,
            queryParameters = emptyMap(),
            selectionArgs = arrayOf(macA),
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA, lifecycle = "Initializing", ancMode = "anc")),
            nameOf = { "Headset" },
            ancOf = { anc },
        )
        assertNotNull(noise)
        assertFalse(noise!!.audioFallback)
        assertArrayEquals(arrayOf<Any?>("Headset", macA, 5, "[5,1,2]"), noise.rows.single())
    }

    @Test
    fun audioFallback_resolvesActiveNoiseAndWearWhenNoOnlineSnapshot() {
        val scenarios = listOf(
            emptyList(),
            listOf(snap(macA, lifecycle = "Disconnected", ancMode = "ambient", wearBothInEar = false)),
        )
        for (snapshots in scenarios) {
            val active = MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_ACTIVE_DEVICE,
                queryParameters = emptyMap(),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = snapshots,
                nameOf = { "Headset" },
                ancOf = { anc },
                connectedAudioMacs = setOf(macA.lowercase()),
            )
            assertNotNull(active)
            assertTrue(active!!.audioFallback)
            assertArrayEquals(arrayOf<Any?>("Headset", macA), active.rows.single())

            val noise = MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_NOISE_REDUCTION,
                queryParameters = emptyMap(),
                selectionArgs = arrayOf(macA),
                managedMacs = setOf(macA),
                snapshots = snapshots,
                nameOf = { "Headset" },
                ancOf = { anc },
                connectedAudioMacs = setOf(macA.lowercase()),
            )
            assertNotNull(noise)
            assertTrue(noise!!.audioFallback)
            assertArrayEquals(arrayOf<Any?>("Headset", macA, 5, "[5,1,2]"), noise.rows.single())

            val wear = MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_CONTROL_WEAR,
                queryParameters = emptyMap(),
                selectionArgs = arrayOf(macA),
                managedMacs = setOf(macA),
                snapshots = snapshots,
                nameOf = { "Headset" },
                ancOf = { anc },
                connectedAudioMacs = setOf(macA.lowercase()),
            )
            assertNotNull(wear)
            assertTrue(wear!!.audioFallback)
            assertEquals("assumed_in_ear", wear.wearFallback)
            assertArrayEquals(arrayOf<Any?>("Headset", macA, 1, 1), wear.rows.single())
        }
    }

    @Test
    fun audioFallback_failsOpenForNoAncOrUnmanagedOrMismatchedReqMac() {
        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_ACTIVE_DEVICE,
                queryParameters = emptyMap(),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = emptyList(),
                nameOf = { "Headset" },
                ancOf = { MelodyAncPolicy.NONE },
                connectedAudioMacs = setOf(macA),
            ),
        )
        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_ACTIVE_DEVICE,
                queryParameters = emptyMap(),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = emptyList(),
                nameOf = { "Headset" },
                ancOf = { anc },
                connectedAudioMacs = setOf(macB),
            ),
        )
        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_NOISE_REDUCTION,
                queryParameters = mapOf("address" to macB),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = emptyList(),
                nameOf = { "Headset" },
                ancOf = { anc },
                connectedAudioMacs = setOf(macA),
            ),
        )
    }

    @Test
    fun liveOnlineSnapshot_takesPriorityOverAudioFallback() {
        val active = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_ACTIVE_DEVICE,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA, macB),
            snapshots = listOf(snap(macA, lifecycle = "Ready", ancMode = "ambient", wearBothInEar = false)),
            nameOf = { if (it == macA) "Buds A" else "Buds B" },
            ancOf = { anc },
            connectedAudioMacs = setOf(macB, macA),
        )
        assertNotNull(active)
        assertFalse(active!!.audioFallback)
        assertArrayEquals(arrayOf<Any?>("Buds A", macA), active.rows.single())

        val noise = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_NOISE_REDUCTION,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA, macB),
            snapshots = listOf(snap(macA, lifecycle = "Ready", ancMode = "ambient", wearBothInEar = false)),
            nameOf = { "Buds A" },
            ancOf = { anc },
            connectedAudioMacs = setOf(macB, macA),
        )
        assertNotNull(noise)
        assertFalse(noise!!.audioFallback)
        assertArrayEquals(arrayOf<Any?>("Buds A", macA, 2, "[5,1,2]"), noise.rows.single())

        val wear = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_CONTROL_WEAR,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA, macB),
            snapshots = listOf(snap(macA, lifecycle = "Ready", ancMode = "ambient", wearBothInEar = false)),
            nameOf = { "Buds A" },
            ancOf = { anc },
            connectedAudioMacs = setOf(macB, macA),
        )
        assertNotNull(wear)
        assertFalse(wear!!.audioFallback)
        assertNull(wear.wearFallback)
        assertArrayEquals(arrayOf<Any?>("Buds A", macA, 0, 0), wear.rows.single())
    }

    @Test
    fun controlNotifyFingerprint_distinguishesWearFlagChangesWhenAncBecomesAvailable() {
        val beforeProjection = MelodyControlQueryPolicy.controlNotifyFingerprint(
            online = true,
            modeType = null,
            wearBothInEar = null,
            wearFlags = null,
        )
        val afterProjection = MelodyControlQueryPolicy.controlNotifyFingerprint(
            online = true,
            modeType = null,
            wearBothInEar = null,
            wearFlags = MelodyControlQueryPolicy.NOTIFY_FLAG_WEAR_BOTH_IN_EAR,
        )
        assertNotEquals(beforeProjection, afterProjection)
    }

    @Test
    fun spatial_resolvesSupportedTypesAndClampsCurrentType() {
        val result = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_SPATIAL,
            queryParameters = emptyMap(),
            selectionArgs = arrayOf(macA),
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA)),
            nameOf = { "Headset" },
            ancOf = { MelodyAncPolicy.NONE },
            spatialTypesOf = { listOf(0, 1, 1) },
            phoneSpatialSupported = true,
            currentSpatialType = 1,
        )
        assertNotNull(result)
        assertFalse(result!!.audioFallback)
        assertArrayEquals(arrayOf("name", "address", "type", "supports"), result.columns)
        assertArrayEquals(arrayOf<Any?>("Headset", macA, 1, "[0,1]"), result.rows.single())

        val clampedToFixed = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_SPATIAL,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA)),
            nameOf = { "Headset" },
            ancOf = { MelodyAncPolicy.NONE },
            spatialTypesOf = { listOf(0, 1) },
            phoneSpatialSupported = true,
            currentSpatialType = 2,
        )
        assertArrayEquals(arrayOf<Any?>("Headset", macA, 1, "[0,1]"), clampedToFixed?.rows?.single())

        val fallbackToFirst = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_SPATIAL,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA)),
            nameOf = { "Headset" },
            ancOf = { MelodyAncPolicy.NONE },
            spatialTypesOf = { listOf(0, 1) },
            phoneSpatialSupported = true,
            currentSpatialType = 99,
        )
        assertArrayEquals(arrayOf<Any?>("Headset", macA, 0, "[0,1]"), fallbackToFirst?.rows?.single())

        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_SPATIAL,
                queryParameters = emptyMap(),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = listOf(snap(macA)),
                nameOf = { "Headset" },
                ancOf = { anc },
                spatialTypesOf = { listOf(0, 1) },
                phoneSpatialSupported = false,
                currentSpatialType = 1,
            ),
        )
        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_SPATIAL,
                queryParameters = emptyMap(),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = listOf(snap(macA)),
                nameOf = { "Headset" },
                ancOf = { anc },
                spatialTypesOf = { emptyList() },
                phoneSpatialSupported = true,
                currentSpatialType = 1,
            ),
        )
    }

    @Test
    fun audioFallback_spatialOnlyDeviceResolvesActiveAndSpatialOnly() {
        val active = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_ACTIVE_DEVICE,
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA),
            snapshots = emptyList(),
            nameOf = { "Spatial Buds" },
            ancOf = { MelodyAncPolicy.NONE },
            connectedAudioMacs = setOf(macA),
            spatialTypesOf = { listOf(0, 1) },
            phoneSpatialSupported = true,
            currentSpatialType = 0,
        )
        assertNotNull(active)
        assertTrue(active!!.audioFallback)
        assertArrayEquals(arrayOf<Any?>("Spatial Buds", macA), active.rows.single())

        val spatial = MelodyControlQueryPolicy.resolve(
            pathSegment = MelodyControlQueryPolicy.PATH_SPATIAL,
            queryParameters = emptyMap(),
            selectionArgs = arrayOf(macA),
            managedMacs = setOf(macA),
            snapshots = emptyList(),
            nameOf = { "Spatial Buds" },
            ancOf = { MelodyAncPolicy.NONE },
            connectedAudioMacs = setOf(macA),
            spatialTypesOf = { listOf(0, 1) },
            phoneSpatialSupported = true,
            currentSpatialType = 0,
        )
        assertNotNull(spatial)
        assertTrue(spatial!!.audioFallback)
        assertArrayEquals(arrayOf<Any?>("Spatial Buds", macA, 0, "[0,1]"), spatial.rows.single())

        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_NOISE_REDUCTION,
                queryParameters = emptyMap(),
                selectionArgs = arrayOf(macA),
                managedMacs = setOf(macA),
                snapshots = emptyList(),
                nameOf = { "Spatial Buds" },
                ancOf = { MelodyAncPolicy.NONE },
                connectedAudioMacs = setOf(macA),
                spatialTypesOf = { listOf(0, 1) },
                phoneSpatialSupported = true,
            ),
        )
        assertNull(
            MelodyControlQueryPolicy.resolve(
                pathSegment = MelodyControlQueryPolicy.PATH_CONTROL_WEAR,
                queryParameters = emptyMap(),
                selectionArgs = arrayOf(macA),
                managedMacs = setOf(macA),
                snapshots = emptyList(),
                nameOf = { "Spatial Buds" },
                ancOf = { MelodyAncPolicy.NONE },
                connectedAudioMacs = setOf(macA),
                spatialTypesOf = { listOf(0, 1) },
                phoneSpatialSupported = true,
            ),
        )
    }

    @Test
    fun controlNotifyFingerprint_distinguishesSpatialAvailability() {
        val withoutSpatial = MelodyControlQueryPolicy.controlNotifyFingerprint(
            online = true,
            modeType = null,
            wearBothInEar = null,
            wearFlags = null,
            hasSpatial = false,
        )
        val withSpatial = MelodyControlQueryPolicy.controlNotifyFingerprint(
            online = true,
            modeType = null,
            wearBothInEar = null,
            wearFlags = null,
            hasSpatial = true,
        )
        assertNotEquals(withoutSpatial, withSpatial)
    }
}
