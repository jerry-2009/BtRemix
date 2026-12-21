package com.Fusion.Btremix.melody.hook

import com.Fusion.Btremix.melody.api.MelodyDiagnosticPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyDiagnosticRelayTest {
    private val relay = MelodyDiagnosticRelay()
    private val events = mutableListOf<String>()
    private val sink: DiagnosticSink = { name, _ -> events.add(name) }

    @Test
    fun firstRegistration_forwardsOnlyStartupMetadataOnceWhenEnabled() {
        relay.forward("melody.anchor.hit", arrayOf("hook" to "panel"))
        relay.forward("melody.redirect.anc", emptyArray())
        relay.forward("melody.host.version_unsupported", arrayOf("mac" to "AA"))
        relay.forward("melody.host.anchors_sent", emptyArray())
        assertFalse(relay.enabled)

        assertTrue(relay.configure(sink))
        assertFalse(relay.configure(sink))
        relay.forward("melody.bridge.execute", emptyArray())
        relay.forward("melody.redirect.anc", emptyArray())

        assertEquals(listOf("melody.anchor.hit", "melody.host.anchors_sent", "melody.redirect.anc"), events)
    }

    @Test
    fun switch_offDiscardsPendingAndDoesNotReplayEventsOnReconnect() {
        relay.forward("melody.anchor.hit", emptyArray())
        relay.configure(null)
        relay.forward("melody.anchor.missing", emptyArray())
        relay.configure(sink)
        relay.forward("melody.diag.connected", emptyArray())
        relay.configure(null)
        relay.forward("melody.redirect.anc", emptyArray())
        relay.configure(sink)
        relay.forward("melody.redirect.skip", emptyArray())

        assertEquals(listOf("melody.diag.connected", "melody.redirect.skip"), events)
    }

    @Test
    fun startupQueue_boundsEventsAndFieldsAndSurvivesSinkFailure() {
        val fields = Array(50) { "k$it" to it }
        repeat(220) { relay.forward("melody.anchor.hit", fields) }
        val sizes = mutableListOf<Int>()
        relay.configure { _, pairs ->
            sizes.add(pairs.size)
            if (sizes.size == 1) error("transport unavailable")
        }
        assertEquals(200, sizes.size)
        assertTrue(sizes.all { it == MelodyDiagnosticPolicy.MAX_FIELDS })
    }
}
