package com.Fusion.Btremix.melody.api

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyBatteryQueryPolicyTest {

    private val macA = "AA:BB:CC:DD:EE:01"
    private val macB = "AA:BB:CC:DD:EE:02"

    private fun snap(
        mac: String,
        lifecycle: String = "Ready",
        battery: MelodyEarphoneBattery? = null,
        updatedAtMs: Long = 100L,
    ) = MelodyBridgeCache.CachedSnapshot(
        mac = mac,
        lifecycle = lifecycle,
        stateKeys = emptyList(),
        battery = battery,
        updatedAtMs = updatedAtMs,
    )

    @Test
    fun singleEarBattery_backfillsBothColumns() {
        val result = MelodyBatteryQueryPolicy.resolve(
            queryParameters = emptyMap(),
            selectionArgs = null,
            managedMacs = setOf(macA),
            snapshots = listOf(snap(macA, battery = MelodyEarphoneBattery(left = 85))),
        )
        assertNotNull(result)
        assertArrayEquals(
            arrayOf("macAddress", "headsetLeftBattery", "headsetRightBattery"),
            result?.columns,
        )
        assertArrayEquals(arrayOf<Any?>(macA, 85, 85), result?.rows?.single())
    }

    @Test
    fun emptyOrCaseOnlyBattery_isSkippedWithoutFabricatingZero() {
        assertNull(
            MelodyBatteryQueryPolicy.resolve(
                queryParameters = emptyMap(),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = listOf(snap(macA, battery = MelodyEarphoneBattery(box = 90))),
            ),
        )
        assertNull(
            MelodyBatteryQueryPolicy.resolve(
                queryParameters = emptyMap(),
                selectionArgs = null,
                managedMacs = setOf(macA),
                snapshots = listOf(snap(macA, battery = MelodyEarphoneBattery.EMPTY)),
            ),
        )
    }

    @Test
    fun reqMacAndOnlineFiltering_areExact() {
        val result = MelodyBatteryQueryPolicy.resolve(
            queryParameters = emptyMap(),
            selectionArgs = arrayOf(macB.lowercase()),
            managedMacs = setOf(macA, macB),
            snapshots = listOf(
                snap(macA, battery = MelodyEarphoneBattery(left = 40, right = 45), updatedAtMs = 500L),
                snap(macB, battery = MelodyEarphoneBattery(left = 70, right = 75), updatedAtMs = 100L),
            ),
        )
        assertEquals(1, result?.rows?.size)
        assertArrayEquals(arrayOf<Any?>(macB, 70, 75), result?.rows?.single())

        assertNull(
            MelodyBatteryQueryPolicy.resolve(
                queryParameters = emptyMap(),
                selectionArgs = arrayOf(macA),
                managedMacs = setOf(macA),
                snapshots = listOf(snap(macA, lifecycle = "Disconnected", battery = MelodyEarphoneBattery(left = 80, right = 80))),
            ),
        )
    }

    @Test
    fun shouldReplaceOfficial_enforcesStrictManagedOnlyGuard() {
        assertTrue(MelodyBatteryQueryPolicy.shouldReplaceOfficial(emptyList(), setOf(macA)))
        assertTrue(MelodyBatteryQueryPolicy.shouldReplaceOfficial(listOf(macA.lowercase()), setOf(macA)))
        assertFalse(MelodyBatteryQueryPolicy.shouldReplaceOfficial(listOf(macB), setOf(macA)))
        assertFalse(MelodyBatteryQueryPolicy.shouldReplaceOfficial(listOf(macA, macB), setOf(macA)))
        assertFalse(MelodyBatteryQueryPolicy.shouldReplaceOfficial(listOf(""), setOf(macA)))
    }
}
