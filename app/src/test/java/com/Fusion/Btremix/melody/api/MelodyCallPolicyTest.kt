package com.Fusion.Btremix.melody.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The security boundary of the exported bridge service (MELODY_BRIDGE_SPEC §8).
 *
 * The service carries no `android:permission`, so this decision function - keyed on the un-forgeable
 * calling UID and the packages it owns - is the only thing standing between the bridge and any other
 * app that knows the component name.
 */
class MelodyCallPolicyTest {

    private val selfUid = 10_123
    private val melodyUid = 10_456
    private val otherUid = 10_789

    @Test
    fun hostPackage_isAllowed() {
        assertTrue(
            MelodyCallPolicy.isAuthorized(
                callerPackages = listOf(MelodyCallPolicy.HOST_PACKAGE),
                callerUid = melodyUid,
                selfUid = selfUid,
            ),
        )
    }

    @Test
    fun selfUid_isAllowedEvenWithoutAPackageList() {
        assertTrue(
            MelodyCallPolicy.isAuthorized(
                callerPackages = emptyList(),
                callerUid = selfUid,
                selfUid = selfUid,
            ),
        )
    }

    @Test
    fun sharedUidWithExtraPackages_isStillAllowed() {
        assertTrue(
            MelodyCallPolicy.isAuthorized(
                callerPackages = listOf("com.oplus.melody.heytapmius", MelodyCallPolicy.HOST_PACKAGE),
                callerUid = melodyUid,
                selfUid = selfUid,
            ),
        )
    }

    @Test
    fun foreignPackages_areRejected() {
        assertFalse(
            MelodyCallPolicy.isAuthorized(
                callerPackages = listOf("com.example.malware"),
                callerUid = otherUid,
                selfUid = selfUid,
            ),
        )
    }

    @Test
    fun emptyPackageListFromAForeignUid_isRejected() {
        assertFalse(
            MelodyCallPolicy.isAuthorized(
                callerPackages = emptyList(),
                callerUid = otherUid,
                selfUid = selfUid,
            ),
        )
    }

    @Test
    fun resolvedHostUid_isAllowedEvenIfThePackageListIsFiltered() {
        assertTrue(
            MelodyCallPolicy.isAuthorized(
                callerPackages = emptyList(),
                callerUid = melodyUid,
                selfUid = selfUid,
                hostUid = melodyUid,
            ),
        )
    }

    @Test
    fun aStaleHostUidDoesNotWidenThePolicy() {
        assertFalse(
            MelodyCallPolicy.isAuthorized(
                callerPackages = emptyList(),
                callerUid = otherUid,
                selfUid = selfUid,
                hostUid = melodyUid,
            ),
        )
    }

    @Test
    fun verifyBroadcastSender_rejectsMissingIdentity() {
        val allowed = setOf(MelodyCallPolicy.HOST_PACKAGE, MelodyDoorbellProtocol.MODULE_PACKAGE)
        assertEquals(
            BroadcastAuthResult.NO_IDENTITY,
            MelodyCallPolicy.verifyBroadcastSender(-1, listOf(MelodyCallPolicy.HOST_PACKAGE), allowed),
        )
        assertEquals(
            BroadcastAuthResult.NO_IDENTITY,
            MelodyCallPolicy.verifyBroadcastSender(0, listOf(MelodyCallPolicy.HOST_PACKAGE), allowed),
        )
    }

    @Test
    fun verifyBroadcastSender_rejectsNullOrUnauthorizedPackages() {
        val allowed = setOf(MelodyCallPolicy.HOST_PACKAGE, MelodyDoorbellProtocol.MODULE_PACKAGE)
        assertEquals(
            BroadcastAuthResult.UNAUTHORIZED_SENDER,
            MelodyCallPolicy.verifyBroadcastSender(otherUid, null, allowed),
        )
        assertEquals(
            BroadcastAuthResult.UNAUTHORIZED_SENDER,
            MelodyCallPolicy.verifyBroadcastSender(otherUid, emptyList(), allowed),
        )
        assertEquals(
            BroadcastAuthResult.UNAUTHORIZED_SENDER,
            MelodyCallPolicy.verifyBroadcastSender(otherUid, listOf("com.example.spoof"), allowed),
        )
    }

    @Test
    fun verifyBroadcastSender_allowsHostAndSelfPackages() {
        val allowed = setOf(MelodyCallPolicy.HOST_PACKAGE, MelodyDoorbellProtocol.MODULE_PACKAGE)
        assertEquals(
            BroadcastAuthResult.ALLOWED,
            MelodyCallPolicy.verifyBroadcastSender(melodyUid, listOf(MelodyCallPolicy.HOST_PACKAGE), allowed),
        )
        assertEquals(
            BroadcastAuthResult.ALLOWED,
            MelodyCallPolicy.verifyBroadcastSender(selfUid, listOf(MelodyDoorbellProtocol.MODULE_PACKAGE), allowed),
        )
    }

    @Test
    fun verifyHostBroadcastSender_isStrictFailClosed() {
        val allowed = setOf(MelodyDoorbellProtocol.MODULE_PACKAGE)
        assertEquals(
            BroadcastAuthResult.NO_IDENTITY,
            MelodyCallPolicy.verifyHostBroadcastSender(-1, MelodyDoorbellProtocol.MODULE_PACKAGE, allowed),
        )
        assertEquals(
            BroadcastAuthResult.UNAUTHORIZED_SENDER,
            MelodyCallPolicy.verifyHostBroadcastSender(selfUid, null, allowed),
        )
        assertEquals(
            BroadcastAuthResult.UNAUTHORIZED_SENDER,
            MelodyCallPolicy.verifyHostBroadcastSender(otherUid, "com.example.spoof", allowed),
        )
        assertEquals(
            BroadcastAuthResult.ALLOWED,
            MelodyCallPolicy.verifyHostBroadcastSender(selfUid, MelodyDoorbellProtocol.MODULE_PACKAGE, allowed),
        )
    }
}
