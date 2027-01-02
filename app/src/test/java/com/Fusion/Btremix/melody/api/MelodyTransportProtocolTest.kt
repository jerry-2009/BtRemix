package com.Fusion.Btremix.melody.api

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pins the `IMelodyTransport` command/event contract and version-skew fallback rules. */
class MelodyTransportProtocolTest {

    @Test
    fun wireConstants_areStableAcrossProcesses() {
        assertEquals(1, MelodyTransportProtocol.PROTOCOL_VERSION)
        assertEquals("control.v1", MelodyTransportProtocol.CAPABILITY_CONTROL_V1)
        assertEquals("shm.mirror.v1", MelodyTransportProtocol.CAPABILITY_SHM_MIRROR_V1)
        assertEquals("icon.fd.v1", MelodyTransportProtocol.CAPABILITY_ICON_FD_V1)
        assertEquals("cmd.execute", MelodyTransportProtocol.CMD_EXECUTE)
        assertEquals("cmd.diagnostics", MelodyTransportProtocol.CMD_DIAGNOSTICS)
        assertEquals("cmd.anchor_report", MelodyTransportProtocol.CMD_ANCHOR_REPORT)
        assertEquals("cmd.request_sync", MelodyTransportProtocol.CMD_REQUEST_SYNC)
        assertEquals("cmd.request_doorbell", MelodyTransportProtocol.CMD_REQUEST_DOORBELL)
        assertEquals("evt.command_result", MelodyTransportProtocol.EVT_COMMAND_RESULT)
        assertEquals("evt.diagnostics_mode", MelodyTransportProtocol.EVT_DIAGNOSTICS_MODE)
        assertEquals("evt.cache_reset", MelodyTransportProtocol.EVT_CACHE_RESET)
    }

    @Test
    fun negotiateProtocolVersion_handlesSkewAndInvalidInputs() {
        assertEquals(0, MelodyTransportProtocol.negotiateProtocolVersion(0, 1))
        assertEquals(0, MelodyTransportProtocol.negotiateProtocolVersion(-1, 1))
        assertEquals(0, MelodyTransportProtocol.negotiateProtocolVersion(1, 0))
        assertEquals(1, MelodyTransportProtocol.negotiateProtocolVersion(1, 1))
        assertEquals(1, MelodyTransportProtocol.negotiateProtocolVersion(2, 1))
        assertEquals(2, MelodyTransportProtocol.negotiateProtocolVersion(2, 2))
        assertEquals(1, MelodyTransportProtocol.negotiateProtocolVersion(99, 1))
    }

    @Test
    fun classifyCommand_mapsKnownCommandsAndDegradesUnknowns() {
        assertEquals(TransportCommandKind.EXECUTE, MelodyTransportProtocol.classifyCommand("cmd.execute"))
        assertEquals(TransportCommandKind.DIAGNOSTICS, MelodyTransportProtocol.classifyCommand("cmd.diagnostics"))
        assertEquals(TransportCommandKind.ANCHOR_REPORT, MelodyTransportProtocol.classifyCommand("cmd.anchor_report"))
        assertEquals(TransportCommandKind.REQUEST_SYNC, MelodyTransportProtocol.classifyCommand("cmd.request_sync"))
        assertEquals(TransportCommandKind.REQUEST_DOORBELL, MelodyTransportProtocol.classifyCommand("cmd.request_doorbell"))
        assertEquals(TransportCommandKind.UNSUPPORTED, MelodyTransportProtocol.classifyCommand("cmd.future_op"))
        assertEquals(TransportCommandKind.UNSUPPORTED, MelodyTransportProtocol.classifyCommand(""))
        assertEquals(TransportCommandKind.UNSUPPORTED, MelodyTransportProtocol.classifyCommand(null))
    }
}
