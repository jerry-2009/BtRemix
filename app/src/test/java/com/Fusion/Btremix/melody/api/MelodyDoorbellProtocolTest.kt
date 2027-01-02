package com.Fusion.Btremix.melody.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the doorbell wire contract (MELODY_BRIDGE_TRANSPORT_PLAN.md §4, §11.2).
 *
 * The two halves of the handshake live in different processes and cannot be compiled against each other
 * changes, so the action string, the extras keys and the accept/cadence rules are asserted here: a silent
 * rename would otherwise only show up as "the panel never connects" on a real device.
 */
class MelodyDoorbellProtocolTest {

    @Test
    fun wireConstants_areStableAcrossProcesses() {
        assertEquals("com.Fusion.Btremix.melody.BRIDGE_DOORBELL", MelodyDoorbellProtocol.ACTION)
        assertEquals(2, MelodyDoorbellProtocol.VERSION)
        assertEquals(1, MelodyDoorbellProtocol.LEGACY_COMPAT_VERSION)
        assertEquals("bridge", MelodyDoorbellProtocol.EXTRA_BRIDGE)
        assertEquals("transport", MelodyDoorbellProtocol.EXTRA_TRANSPORT)
        assertEquals("transport_protocol", MelodyDoorbellProtocol.EXTRA_TRANSPORT_PROTOCOL)
        assertEquals("generation", MelodyDoorbellProtocol.EXTRA_GENERATION)
        assertEquals("protocol", MelodyDoorbellProtocol.EXTRA_PROTOCOL)
        assertEquals("sender", MelodyDoorbellProtocol.EXTRA_SENDER)
        assertTrue(MelodyDoorbellProtocol.STOP_AFTER_ATTACHED)
    }

    @Test
    fun wireProtocolVersion_keepsLegacyV1WhileBridgeExtraIsIncluded() {
        assertEquals(1, MelodyDoorbellProtocol.wireProtocolVersion(includesLegacyBridge = true))
        assertEquals(2, MelodyDoorbellProtocol.wireProtocolVersion(includesLegacyBridge = false))
    }

    @Test
    fun accepts_dropsOnlyARepeatedGenerationWhileTheLinkIsAlive() {
        // Same binder, already registered: the keepalive must be idempotent.
        assertFalse(MelodyDoorbellProtocol.accepts(generation = 42, currentGeneration = 42, hasLiveProxy = true))
        // Same generation without a live proxy: the link died, so take it.
        assertTrue(MelodyDoorbellProtocol.accepts(generation = 42, currentGeneration = 42, hasLiveProxy = false))
        // A new binder always replaces the old one.
        assertTrue(MelodyDoorbellProtocol.accepts(generation = 43, currentGeneration = 42, hasLiveProxy = true))
        // Nothing has ever been attached.
        assertTrue(MelodyDoorbellProtocol.accepts(generation = 7, currentGeneration = 0, hasLiveProxy = false))
    }

    @Test
    fun isCompatible_acceptsOwnVersionAndRejectsUnknownOnes() {
        assertTrue(MelodyDoorbellProtocol.isCompatible(MelodyDoorbellProtocol.VERSION))
        assertTrue(MelodyDoorbellProtocol.isCompatible(1))
        assertFalse("a missing extra must not be treated as version 0 of the protocol", MelodyDoorbellProtocol.isCompatible(0))
        assertFalse(MelodyDoorbellProtocol.isCompatible(-1))
        assertFalse(MelodyDoorbellProtocol.isCompatible(MelodyDoorbellProtocol.VERSION + 1))
    }

    @Test
    fun nextDelayMs_runsShortBurstThenStops() {
        assertEquals(0L, MelodyDoorbellProtocol.nextDelayMs(attempt = 1, clientAttached = false))
        assertEquals(2_000L, MelodyDoorbellProtocol.nextDelayMs(attempt = 2, clientAttached = false))
        assertEquals(5_000L, MelodyDoorbellProtocol.nextDelayMs(attempt = 3, clientAttached = false))
        assertEquals(null, MelodyDoorbellProtocol.nextDelayMs(attempt = 4, clientAttached = false))
        assertEquals(null, MelodyDoorbellProtocol.nextDelayMs(attempt = 99, clientAttached = false))
        // Defensive: an attempt counter that was not incremented yet still yields the immediate slot.
        assertEquals(0L, MelodyDoorbellProtocol.nextDelayMs(attempt = 0, clientAttached = false))
    }

    @Test
    fun nextDelayMs_stopsOnceAClientIsAttached() {
        assertEquals(null, MelodyDoorbellProtocol.nextDelayMs(1, clientAttached = true))
        assertEquals(null, MelodyDoorbellProtocol.nextDelayMs(4, clientAttached = true))
    }

    // --- M5.4b: the reverse "we are here" nudge ---------------------------------------------------

    @Test
    fun helloConstants_areStableAcrossProcesses() {
        assertEquals("com.Fusion.Btremix.melody.HOST_ALIVE", MelodyDoorbellProtocol.HELLO_ACTION)
        assertEquals("com.Fusion.Btremix", MelodyDoorbellProtocol.MODULE_PACKAGE)
        assertEquals(1_000L, MelodyDoorbellProtocol.HELLO_MIN_INTERVAL_MS)
    }

    @Test
    fun shouldGreet_onlyWhenUnlinkedAndRateLimited() {
        // Linked process: it already holds the binder, so it stays quiet.
        assertFalse(MelodyDoorbellProtocol.shouldGreet(hasLink = true, elapsedSinceLastHelloMs = Long.MAX_VALUE))
        // Never greeted before (elapsed counts from 0) and no link yet.
        assertTrue(MelodyDoorbellProtocol.shouldGreet(hasLink = false, elapsedSinceLastHelloMs = Long.MAX_VALUE))
        assertTrue(MelodyDoorbellProtocol.shouldGreet(hasLink = false, elapsedSinceLastHelloMs = 1_000L))
        assertFalse(MelodyDoorbellProtocol.shouldGreet(hasLink = false, elapsedSinceLastHelloMs = 999L))
    }

    @Test
    fun acceptsHello_onlyWhileTheServiceIsAliveAndRateLimited() {
        assertTrue(MelodyDoorbellProtocol.acceptsHello(serviceAlive = true, elapsedSinceLastRingMs = Long.MAX_VALUE))
        // Not running: there is no binder to hand out, and ringing would only wake the app.
        assertFalse(MelodyDoorbellProtocol.acceptsHello(serviceAlive = false, elapsedSinceLastRingMs = Long.MAX_VALUE))
        assertFalse(MelodyDoorbellProtocol.acceptsHello(serviceAlive = true, elapsedSinceLastRingMs = 500L))
    }

    @Test
    fun helloRingDelayMs_coalescesSameSenderAndFastTracksCrossProcess() {
        assertEquals(null, MelodyDoorbellProtocol.helloRingDelayMs(serviceAlive = false, elapsedSinceLastRingMs = Long.MAX_VALUE, sameSender = false))
        assertEquals(0L, MelodyDoorbellProtocol.helloRingDelayMs(serviceAlive = true, elapsedSinceLastRingMs = 50L, sameSender = false))
        assertEquals(30L, MelodyDoorbellProtocol.helloRingDelayMs(serviceAlive = true, elapsedSinceLastRingMs = 20L, sameSender = false))
        assertEquals(0L, MelodyDoorbellProtocol.helloRingDelayMs(serviceAlive = true, elapsedSinceLastRingMs = 1_000L, sameSender = true))
        assertEquals(600L, MelodyDoorbellProtocol.helloRingDelayMs(serviceAlive = true, elapsedSinceLastRingMs = 400L, sameSender = true))
    }

    @Test
    fun coldStartRetryDelays_matchExpectedBackoff() {
        assertEquals(listOf(1_050L, 2_500L), MelodyDoorbellProtocol.coldStartRetryDelays())
    }
}
