package com.Fusion.Btremix.melody.bridge

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteCallbackList
import android.os.SharedMemory
import android.os.SystemClock
import com.Fusion.Btremix.device.session.SessionRegistry
import com.Fusion.Btremix.melody.api.MelodyBridgeResult
import com.Fusion.Btremix.melody.api.MelodyCallPolicy
import com.Fusion.Btremix.melody.api.MelodyDiagnosticPolicy
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.api.MelodyTransportProtocol
import com.Fusion.Btremix.melody.api.TransportCommandKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Frozen 3-primitive (+ `openIcon`) server stub for the Melody control plane.
 *
 * Every method enforces the same `Binder.getCallingUid()` + package allow-list check as
 * [MelodyBridgeBinder]. All `sendCommand` work runs asynchronously on [scope] and replies through
 * `evt.command_result`, so no `oneway` Binder thread ever blocks on Bluetooth I/O or `runBlocking`.
 */
internal class MelodyTransportBinder(
    private val context: Context,
    private val sessions: SessionRegistry,
    private val diagnosticsEnabled: StateFlow<Boolean>,
    private val log: MelodyBridgeLog = MelodyBridgeLog(),
    private val scope: CoroutineScope,
    private val selfUid: Int = Process.myUid(),
    private val onDoorbellRequested: (String) -> Unit = {},
    private val onSyncRequested: (String) -> Unit = {},
    private val onClientAttached: (IMelodyTransportCallback) -> Unit = {},
    private val iconFdProvider: (String) -> ParcelFileDescriptor? = { null },
    private val capabilitiesProvider: () -> List<String> = { listOf(MelodyTransportProtocol.CAPABILITY_CONTROL_V1) },
) : IMelodyTransport.Stub() {

    private val callbacks = RemoteCallbackList<IMelodyTransportCallback>()
    private val callbackLock = Any()

    private val hostUid: Int? = runCatching {
        context.packageManager.getPackageInfo(MelodyCallPolicy.HOST_PACKAGE, 0).applicationInfo?.uid
    }.getOrNull()

    @Volatile
    private var closed = false

    private var lastDoorbellRequestMs = 0L

    private val diagnosticsJob: Job = scope.launch {
        diagnosticsEnabled.collect { enabled ->
            if (!closed) {
                broadcastEvent(
                    MelodyTransportProtocol.EVT_DIAGNOSTICS_MODE,
                    0L,
                    Bundle().apply { putBoolean(MelodyTransportProtocol.KEY_ENABLED, enabled) },
                )
            }
        }
    }

    override fun handshake(
        clientProtocolVersion: Int,
        processName: String?,
        callback: IMelodyTransportCallback?,
    ): Bundle? {
        if (!authorize("handshake")) return null
        val negotiated = MelodyTransportProtocol.negotiateProtocolVersion(clientProtocolVersion)
        if (negotiated <= 0) {
            log.event(
                "melody.transport.handshake_rejected",
                "client_ver" to clientProtocolVersion,
                "server_ver" to MelodyTransportProtocol.PROTOCOL_VERSION,
            )
            return Bundle().apply {
                putInt(MelodyTransportProtocol.KEY_SERVER_PROTOCOL_VERSION, MelodyTransportProtocol.PROTOCOL_VERSION)
                putInt(MelodyTransportProtocol.KEY_NEGOTIATED_VERSION, 0)
                putInt(MelodyTransportProtocol.KEY_CODE, MelodyBridgeResult.ERROR_UNSUPPORTED)
            }
        }
        val count = synchronized(callbackLock) {
            if (callback != null && !closed) {
                callbacks.register(callback, processName ?: "")
            }
            callbacks.registeredCallbackCount
        }
        log.event(
            "melody.transport.handshake",
            "process" to processName,
            "client_ver" to clientProtocolVersion,
            "negotiated" to negotiated,
            "clients" to count,
        )
        if (callback != null && !closed) {
            runCatching { onClientAttached(callback) }
                .onFailure { log.warn("melody.transport.client_attached_failed", it) }
        }
        return Bundle().apply {
            putInt(MelodyTransportProtocol.KEY_SERVER_PROTOCOL_VERSION, MelodyTransportProtocol.PROTOCOL_VERSION)
            putInt(MelodyTransportProtocol.KEY_NEGOTIATED_VERSION, negotiated)
            putStringArrayList(MelodyTransportProtocol.KEY_CAPABILITIES, ArrayList(capabilitiesProvider()))
            putBoolean(MelodyTransportProtocol.KEY_DIAGNOSTICS_ENABLED, diagnosticsEnabled.value)
        }
    }

    override fun sendCommand(reqId: Long, command: String?, payload: Bundle?) {
        if (!authorize("sendCommand")) return
        val callerUid = Binder.getCallingUid()
        val data = payload?.let { Bundle(it) } ?: Bundle()
        when (MelodyTransportProtocol.classifyCommand(command)) {
            TransportCommandKind.EXECUTE -> {
                val mac = data.getString(MelodyTransportProtocol.KEY_MAC)
                val actionId = data.getString(MelodyTransportProtocol.KEY_ACTION_ID)
                val args = data.getBundle(MelodyTransportProtocol.KEY_ARGS)
                scope.launch {
                    val (code, message) = MelodyActionExecutor.execute(sessions, mac, actionId, args, log)
                    emitCommandResult(reqId, code, message)
                }
            }
            TransportCommandKind.DIAGNOSTICS -> {
                if (!diagnosticsEnabled.value) return
                val name = data.getString(MelodyTransportProtocol.KEY_NAME) ?: return
                if (!MelodyDiagnosticPolicy.forwardsToBridge(name)) return
                val fields = data.getBundle(MelodyTransportProtocol.KEY_FIELDS)
                val pairs = ArrayList<Pair<String, Any?>>(fields?.size() ?: 0)
                fields?.keySet()?.forEach { key -> pairs += key to fields.getString(key) }
                MelodyDiagnosticStore.record(name, pairs)
            }
            TransportCommandKind.ANCHOR_REPORT -> {
                val installId = data.getString(MelodyTransportProtocol.KEY_INSTALL_ID)
                val hostPackage = data.getString(MelodyTransportProtocol.KEY_HOST_PACKAGE)
                val processName = data.getString(MelodyTransportProtocol.KEY_PROCESS)
                val version = data.getString(MelodyTransportProtocol.KEY_VERSION)
                val anchorsJson = data.getString(MelodyTransportProtocol.KEY_ANCHORS_JSON)
                scope.launch {
                    val ok = MelodyAnchorIngestion.ingest(
                        context = context,
                        installId = installId,
                        hostPackage = hostPackage,
                        processName = processName,
                        version = version,
                        anchorsJson = anchorsJson,
                        log = log,
                        source = "transport",
                    )
                    emitCommandResult(
                        reqId,
                        if (ok) MelodyBridgeResult.OK else MelodyBridgeResult.ERROR_INVALID_ARGUMENT,
                        null,
                    )
                }
            }
            TransportCommandKind.REQUEST_SYNC -> {
                val reason = data.getString(MelodyTransportProtocol.KEY_REASON) ?: "host"
                scope.launch {
                    runCatching { onSyncRequested(reason) }
                        .onFailure { log.warn("melody.transport.sync_failed", it) }
                    emitCommandResult(reqId, MelodyBridgeResult.OK, null)
                }
            }
            TransportCommandKind.REQUEST_DOORBELL -> {
                val proc = data.getString(MelodyTransportProtocol.KEY_PROCESS_NAME)
                val accepted = synchronized(this) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastDoorbellRequestMs < DOORBELL_REQUEST_MIN_INTERVAL_MS) {
                        false
                    } else {
                        lastDoorbellRequestMs = now
                        true
                    }
                }
                if (accepted) {
                    log.event("melody.transport.doorbell_request", "caller_uid" to callerUid, "process" to proc)
                    runCatching { onDoorbellRequested("transport:${proc ?: "unknown"}") }
                        .onFailure { log.warn("melody.transport.doorbell_request_failed", it) }
                }
                emitCommandResult(reqId, MelodyBridgeResult.OK, null)
            }
            TransportCommandKind.UNSUPPORTED -> {
                log.event(
                    "melody.transport.unsupported_command",
                    "command" to command,
                    "req_id" to reqId,
                    "caller_uid" to callerUid,
                )
                emitCommandResult(
                    reqId,
                    MelodyBridgeResult.ERROR_UNSUPPORTED,
                    "unsupported:${command ?: ""}",
                )
            }
        }
    }

    override fun detach(callback: IMelodyTransportCallback?) {
        if (!authorize("detach")) return
        if (callback == null) return
        val count = synchronized(callbackLock) {
            callbacks.unregister(callback)
            callbacks.registeredCallbackCount
        }
        log.event("melody.transport.detach", "clients" to count)
    }

    override fun openIcon(mac: String?): ParcelFileDescriptor? {
        if (!authorize("openIcon")) return null
        val key = mac?.let(MelodyMac::normalize)?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { iconFdProvider(key) }
            .onFailure { log.warn("melody.transport.open_icon_failed", it) }
            .getOrNull()
    }

    fun hasClients(): Boolean = !closed && synchronized(callbackLock) { callbacks.registeredCallbackCount > 0 }

    fun notifyCacheReset(reason: String) {
        if (closed) return
        broadcastEvent(
            MelodyTransportProtocol.EVT_CACHE_RESET,
            0L,
            Bundle().apply { putString(MelodyTransportProtocol.KEY_REASON, reason) },
        )
    }

    fun publishMirror(generation: Long, mirror: SharedMemory) {
        if (closed) return
        broadcast { callback -> callback.onStateUpdated(generation, mirror) }
    }

    fun close() {
        if (closed) return
        closed = true
        diagnosticsJob.cancel()
        synchronized(callbackLock) {
            callbacks.kill()
        }
    }

    private fun emitCommandResult(reqId: Long, code: Int, message: String?) {
        if (reqId == 0L || closed) return
        val payload = Bundle().apply {
            putInt(MelodyTransportProtocol.KEY_CODE, code)
            if (message != null) putString(MelodyTransportProtocol.KEY_MESSAGE, message)
        }
        broadcastEvent(MelodyTransportProtocol.EVT_COMMAND_RESULT, reqId, payload)
    }

    private fun broadcastEvent(event: String, reqId: Long, payload: Bundle) {
        broadcast { callback -> callback.onEvent(event, reqId, payload) }
    }

    private inline fun broadcast(action: (IMelodyTransportCallback) -> Unit) {
        synchronized(callbackLock) {
            if (closed || callbacks.registeredCallbackCount == 0) return
            val count = callbacks.beginBroadcast()
            try {
                for (index in 0 until count) {
                    val callback = callbacks.getBroadcastItem(index)
                    runCatching { action(callback) }
                        .onFailure { log.warn("melody.transport.push_failed", it) }
                }
            } finally {
                callbacks.finishBroadcast()
            }
        }
    }

    private fun authorize(method: String): Boolean {
        if (closed) return false
        val uid = Binder.getCallingUid()
        val packages = runCatching {
            context.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
        }.getOrElse {
            log.warn("melody.bridge.packages_failed", it)
            emptyList()
        }
        val allowed = MelodyCallPolicy.isAuthorized(packages, uid, selfUid, hostUid)
        if (!allowed) {
            log.event(
                "melody.bridge.rejected",
                "method" to "transport.$method",
                "uid" to uid,
                "packages" to packages.joinToString(","),
            )
        }
        return allowed
    }

    private companion object {
        const val DOORBELL_REQUEST_MIN_INTERVAL_MS = 1_000L
    }
}
