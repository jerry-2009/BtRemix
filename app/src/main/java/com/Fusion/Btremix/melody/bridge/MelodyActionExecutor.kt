package com.Fusion.Btremix.melody.bridge

import android.os.Bundle
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.session.SessionRegistry
import com.Fusion.Btremix.melody.api.MelodyBridgeResult
import com.Fusion.Btremix.melody.api.MelodyBundleCodec
import com.Fusion.Btremix.melody.api.MelodyMac

/** Shared action execution helper used by both `MelodyBridgeBinder` (v1) and `MelodyTransportBinder` (v2). */
internal object MelodyActionExecutor {

    suspend fun execute(
        sessions: SessionRegistry,
        mac: String?,
        actionId: String?,
        args: Bundle?,
        log: MelodyBridgeLog,
    ): Pair<Int, String?> {
        val key = mac?.let(MelodyMac::normalize)
        if (key.isNullOrBlank() || actionId.isNullOrBlank()) {
            log.warn("melody.bridge.execute.invalid")
            return MelodyBridgeResult.ERROR_INVALID_ARGUMENT to "invalid_argument"
        }
        val session = sessions.find(key)
        if (session == null) {
            log.event("melody.bridge.execute.unavailable", "mac" to key, "action" to actionId)
            return MelodyBridgeResult.ERROR_SESSION_UNAVAILABLE to "session_unavailable"
        }
        val action = runCatching { DeviceAction(actionId, MelodyBundleCodec.decodeArgs(args)) }
            .getOrElse {
                log.warn("melody.bridge.execute.bad_args", it)
                return MelodyBridgeResult.ERROR_INVALID_ARGUMENT to "bad_args"
            }
        val (code, message) = runCatching {
            when (val result = session.execute(action)) {
                is ActionResult.Success -> MelodyBridgeResult.OK to null
                is ActionResult.Failure -> MelodyBridgeResult.from(result.error) to result.error.message
            }
        }.getOrElse {
            log.warn("melody.bridge.execute.failed", it)
            MelodyBridgeResult.ERROR_INTERNAL to it.message
        }
        log.event(
            "melody.bridge.execute",
            "mac" to key,
            "action" to actionId,
            "code" to code,
            "result" to MelodyBridgeResult.name(code),
        )
        return code to message
    }
}
