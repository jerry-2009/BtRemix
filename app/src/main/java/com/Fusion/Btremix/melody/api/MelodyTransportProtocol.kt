package com.Fusion.Btremix.melody.api

/**
 * Pure Kotlin wire contract for the frozen 3-primitive (+ `openIcon`) `IMelodyTransport` channel.
 *
 * No Android imports on purpose: version negotiation, command classification, and wire key names
 * are pinned by JVM tests so cross-process version skew degrades cleanly to `ERROR_UNSUPPORTED`.
 */
object MelodyTransportProtocol {

    const val PROTOCOL_VERSION: Int = 1

    // --- Capabilities advertised during handshake -----------------------------------------------
    const val CAPABILITY_CONTROL_V1: String = "control.v1"
    const val CAPABILITY_SHM_MIRROR_V1: String = "shm.mirror.v1"
    const val CAPABILITY_ICON_FD_V1: String = "icon.fd.v1"

    // --- Handshake response Bundle keys ---------------------------------------------------------
    const val KEY_SERVER_PROTOCOL_VERSION: String = "server_protocol_version"
    const val KEY_NEGOTIATED_VERSION: String = "negotiated_version"
    const val KEY_CAPABILITIES: String = "capabilities"
    const val KEY_DIAGNOSTICS_ENABLED: String = "diagnostics_enabled"
    const val KEY_INITIAL_GEN: String = "initial_gen"
    const val KEY_INITIAL_SHM: String = "initial_shm"

    // --- Commands (host -> BtRemix) -------------------------------------------------------------
    const val CMD_EXECUTE: String = "cmd.execute"
    const val CMD_DIAGNOSTICS: String = "cmd.diagnostics"
    const val CMD_ANCHOR_REPORT: String = "cmd.anchor_report"
    const val CMD_REQUEST_SYNC: String = "cmd.request_sync"
    const val CMD_REQUEST_DOORBELL: String = "cmd.request_doorbell"

    // --- Events (BtRemix -> host) ---------------------------------------------------------------
    const val EVT_COMMAND_RESULT: String = "evt.command_result"
    const val EVT_DIAGNOSTICS_MODE: String = "evt.diagnostics_mode"
    const val EVT_CACHE_RESET: String = "evt.cache_reset"

    // --- Payload Bundle keys --------------------------------------------------------------------
    const val KEY_MAC: String = "mac"
    const val KEY_ACTION_ID: String = "actionId"
    const val KEY_ARGS: String = "args"
    const val KEY_NAME: String = "name"
    const val KEY_FIELDS: String = "fields"
    const val KEY_INSTALL_ID: String = "installId"
    const val KEY_HOST_PACKAGE: String = "hostPackage"
    const val KEY_PROCESS: String = "process"
    const val KEY_VERSION: String = "version"
    const val KEY_ANCHORS_JSON: String = "anchorsJson"
    const val KEY_REASON: String = "reason"
    const val KEY_PROCESS_NAME: String = "processName"
    const val KEY_CODE: String = "code"
    const val KEY_MESSAGE: String = "message"
    const val KEY_ENABLED: String = "enabled"

    /** Negotiates the common protocol version, or `0` when either side reports an invalid version. */
    fun negotiateProtocolVersion(
        clientProtocolVersion: Int,
        serverProtocolVersion: Int = PROTOCOL_VERSION,
    ): Int = if (clientProtocolVersion <= 0 || serverProtocolVersion <= 0) {
        0
    } else {
        minOf(clientProtocolVersion, serverProtocolVersion)
    }

    /** Maps a wire command string to a known handler kind, degrading unknowns to [TransportCommandKind.UNSUPPORTED]. */
    fun classifyCommand(command: String?): TransportCommandKind = when (command) {
        CMD_EXECUTE -> TransportCommandKind.EXECUTE
        CMD_DIAGNOSTICS -> TransportCommandKind.DIAGNOSTICS
        CMD_ANCHOR_REPORT -> TransportCommandKind.ANCHOR_REPORT
        CMD_REQUEST_SYNC -> TransportCommandKind.REQUEST_SYNC
        CMD_REQUEST_DOORBELL -> TransportCommandKind.REQUEST_DOORBELL
        else -> TransportCommandKind.UNSUPPORTED
    }
}

enum class TransportCommandKind {
    EXECUTE,
    DIAGNOSTICS,
    ANCHOR_REPORT,
    REQUEST_SYNC,
    REQUEST_DOORBELL,
    UNSUPPORTED,
}
