package com.Fusion.Btremix.melody.hook.injection

import com.Fusion.Btremix.melody.api.MelodyDeviceInfoProjection
import com.Fusion.Btremix.melody.api.MelodyEarphoneBattery
import com.Fusion.Btremix.melody.api.MelodyEarphoneProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MelodyAncRefreshProjectionTest {

    private fun projection(
        state: Int = MelodyDeviceInfoProjection.STATE_CONNECTED,
        left: Int? = 80,
        right: Int? = 75,
        box: Int? = 60,
        index: Int? = 0,
    ) = MelodyEarphoneProjection(
        connectionState = state,
        headsetState = state,
        aclState = state,
        a2dpState = state,
        capabilityReady = if (state == MelodyDeviceInfoProjection.STATE_CONNECTED) true else null,
        battery = if (left == null && right == null && box == null) null else MelodyEarphoneBattery(left, right, box),
        noiseModeIndex = index,
    )

    @Test
    fun fingerprint_changesOnConnectionBatteryAndAncUpdates() {
        val base = melodyProjectionFingerprint(projection())
        val same = melodyProjectionFingerprint(projection())
        val batteryChanged = melodyProjectionFingerprint(projection(left = 79))
        val ancChanged = melodyProjectionFingerprint(projection(index = 2))
        val disconnected = melodyProjectionFingerprint(
            projection(state = MelodyDeviceInfoProjection.STATE_DISCONNECTED, left = null, right = null, box = null, index = null),
        )

        assertEquals(base, same)
        assertNotEquals(base, batteryChanged)
        assertNotEquals(base, ancChanged)
        assertNotEquals(base, disconnected)
    }
}
