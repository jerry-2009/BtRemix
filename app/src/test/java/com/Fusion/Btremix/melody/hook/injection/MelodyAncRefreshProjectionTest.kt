package com.Fusion.Btremix.melody.hook.injection

import com.Fusion.Btremix.melody.api.MelodyDeviceInfoProjection
import com.Fusion.Btremix.melody.api.MelodyEarphoneBattery
import com.Fusion.Btremix.melody.api.MelodyEarphoneProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun deliveryTracker_retriesUndeliveredConnectedThenSuppressesAfterDelivery() {
        val tracker = MelodyAncRefreshDeliveryTracker(longArrayOf(120L, 250L))
        val mac = "AA:BB:CC:DD:EE:FF"
        val fp1 = melodyProjectionFingerprint(projection(index = 1))

        assertTrue(tracker.needsDelivery(mac, fp1))
        assertEquals(120L, tracker.recordAttempt(mac, fp1, delivered = false, retryWhenUndelivered = true))
        assertTrue("undelivered projection must not poison fingerprint", tracker.needsDelivery(mac, fp1))
        assertNull(tracker.deliveredFingerprint(mac))

        assertEquals(250L, tracker.recordAttempt(mac, fp1, delivered = false, retryWhenUndelivered = true))
        assertTrue(tracker.needsDelivery(mac, fp1))

        // Exhausted retry budget stops scheduling extra retries, while still leaving delivery open.
        assertNull(tracker.recordAttempt(mac, fp1, delivered = false, retryWhenUndelivered = true))
        assertTrue(tracker.needsDelivery(mac, fp1))

        // Successful delivery records the fingerprint and clears retries.
        assertNull(tracker.recordAttempt(mac, fp1, delivered = true, retryWhenUndelivered = true))
        assertFalse(tracker.needsDelivery(mac, fp1))
        assertEquals(fp1, tracker.deliveredFingerprint(mac))
    }

    @Test
    fun deliveryTracker_resetsRetriesOnFingerprintChangeAndSkipsRetryWhenDisconnected() {
        val tracker = MelodyAncRefreshDeliveryTracker(longArrayOf(120L, 250L))
        val mac = "AA:BB:CC:DD:EE:FF"
        val fp1 = melodyProjectionFingerprint(projection(index = 1))
        val fp2 = melodyProjectionFingerprint(projection(index = 2))
        val offline = melodyProjectionFingerprint(
            projection(state = MelodyDeviceInfoProjection.STATE_DISCONNECTED, left = null, right = null, box = null, index = null),
        )

        assertEquals(120L, tracker.recordAttempt(mac, fp1, delivered = false, retryWhenUndelivered = true))
        // Fingerprint change resets attempt counter back to first delay.
        assertEquals(120L, tracker.recordAttempt(mac, fp2, delivered = false, retryWhenUndelivered = true))
        assertTrue(tracker.needsDelivery(mac, fp2))

        // Disconnected projection does not loop retries even when undelivered.
        assertNull(tracker.recordAttempt(mac, offline, delivered = false, retryWhenUndelivered = false))
        assertFalse(tracker.needsDelivery(mac, offline))
    }

    @Test
    fun matchesActiveEarphoneMac_validatesNormalizedAddress() {
        assertTrue(matchesActiveEarphoneMac("AA:BB:CC:DD:EE:FF", "AA:BB:CC:DD:EE:FF"))
        assertTrue(matchesActiveEarphoneMac(" aa:bb:cc:dd:ee:ff ", "AA:BB:CC:DD:EE:FF"))
        assertFalse(matchesActiveEarphoneMac("11:22:33:44:55:66", "AA:BB:CC:DD:EE:FF"))
        assertFalse(matchesActiveEarphoneMac(null, "AA:BB:CC:DD:EE:FF"))
    }
}
