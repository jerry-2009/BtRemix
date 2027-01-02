package com.Fusion.Btremix.melody.hook.bridge

import android.app.Application
import android.os.Binder
import android.os.Bundle
import android.os.DeadObjectException
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.BridgeWorldState
import com.Fusion.Btremix.melody.api.MelodyBridgeResult
import com.Fusion.Btremix.melody.api.MelodyBundleCodec
import com.Fusion.Btremix.melody.api.MelodyLifecycleWire
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.api.MelodyProjectionStore
import com.Fusion.Btremix.melody.api.MelodySnapshot
import com.Fusion.Btremix.melody.api.MelodyStateTexts
import com.Fusion.Btremix.melody.api.MelodySupportInfo
import com.Fusion.Btremix.melody.api.MirrorSupportInfo
import com.Fusion.Btremix.melody.api.WireValue
import com.Fusion.Btremix.melody.bridge.IMelodyBridge
import com.Fusion.Btremix.melody.bridge.IMelodyBridgeListener
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Legacy v1 `IMelodyBridge` adapter kept strictly for rollback (`ipc_transport_v2_enabled = false`)
 * and dex-skew compatibility with un-restarted servers. Reuses the client's two single-threaded
 * workers and writes into the shared [BridgeWorldState] reference.
 */
internal class MelodyLegacyBridgeFallback(
    private val log: MelodyLog,
    private val linkWorker: ExecutorService,
    private val cmdWorker: ExecutorService,
    private val worldState: AtomicReference<BridgeWorldState>,
    private val store: MelodyProjectionStore,
    private val storePreferences: MelodyProjectionPreferences,
    private val gateAllows: (String, String?) -> Boolean,
    private val onDeviceUpdated: (com.Fusion.Btremix.melody.api.DeviceMirrorEntry) -> Unit,
    private val onSnapshotNotified: (String) -> Unit,
    private val onLinkLost: (String) -> Unit,
) {
    @Volatile
    private var bridge: IMelodyBridge? = null

    @Volatile
    private var allowedUid: Int? = null

    private val updateLock = Any()

    private val listener = object : IMelodyBridgeListener.Stub() {
        override fun onDiagnosticsChanged(enabled: Boolean) {
            val active = bridge ?: return
            if (allowedUid != null && Binder.getCallingUid() != allowedUid) return
            linkWorker.execute {
                if (bridge !== active) return@execute
                if (!enabled) {
                    log.configureDiagnostics(null)
                    return@execute
                }
                val started = log.configureDiagnostics { name, fields ->
                    if (bridge === active) reportDiagnostics(active, name, fields)
                }
                if (started) log.event("melody.diag.connected", "process" to Application.getProcessName())
            }
        }

        override fun onSnapshot(mac: String?, snapshot: MelodySnapshot?) {
            if (snapshot == null) return
            val key = MelodyMac.normalize(mac ?: snapshot.mac)
            applySnapshot(key, snapshot)
        }

        override fun onSupportChanged() {
            log.event("melody.bridge.support_changed", "side" to SIDE)
            linkWorker.execute { runCatching { refreshAll() }.onFailure { log.warn("melody.bridge.list_failed", it) } }
        }
    }

    fun attach(iface: IMelodyBridge?, moduleUid: Int?) {
        bridge = iface
        allowedUid = moduleUid
    }

    fun detach(): IMelodyBridge? {
        val prev = bridge
        bridge = null
        allowedUid = null
        prev?.let { runCatching { it.unregister(listener) } }
        return prev
    }

    fun registerAndRefresh(requestDoorbell: Boolean) {
        val active = bridge ?: return
        runCatching { active.register(listener) }.onFailure { log.warn("melody.bridge.register_failed", it) }
        if (requestDoorbell) {
            runCatching { active.requestDoorbell() }.onFailure { log.warn("melody.bridge.doorbell_request_failed", it) }
        }
        runCatching { refreshAll() }.onFailure { log.warn("melody.bridge.list_failed", it) }
    }

    fun refreshAll() {
        val active = bridge ?: return
        val macs = call("listManagedMacs", CALL_TIMEOUT_MS) { it.listManagedMacs().map(MelodyMac::normalize) }
            ?: return
        val projections = LinkedHashMap<String, String?>()
        val supports = LinkedHashMap<String, MirrorSupportInfo?>()
        val snapshots = LinkedHashMap<String, MelodySnapshot?>()
        for (mac in macs) {
            projections[mac] = call("resolveProjection", CALL_TIMEOUT_MS) { it.resolveProjection(mac) }
            supports[mac] = call("resolveSupport", CALL_TIMEOUT_MS) { it.resolveSupport(mac) }?.toMirror()
            snapshots[mac] = call("snapshot", CALL_TIMEOUT_MS) { it.snapshot(mac) }
        }
        synchronized(updateLock) {
            if (bridge !== active) return
            store.noteManagedMacs(macs, MelodyProjectionBuilder.ENVELOPE_VERSION)
            val prev = worldState.get()
            val devices = LinkedHashMap<String, com.Fusion.Btremix.melody.api.DeviceMirrorEntry>()
            for (mac in macs) {
                val json = projections[mac] ?: store.envelope(mac)
                if (projections[mac] != null) {
                    store.put(mac, projections[mac]!!, MelodyProjectionBuilder.ENVELOPE_VERSION)
                }
                val snap = snapshots[mac]
                val rawValues = snap?.let(MelodyStateTexts::rawValuesOfSnapshot)
                    ?: prev.devices[mac]?.rawValues
                    ?: emptyMap()
                val lifecycle = snap?.lifecycle ?: prev.devices[mac]?.lifecycle ?: MelodyLifecycleWire.DISCONNECTED
                val entry = BridgeWorldState.buildDeviceEntry(
                    mac = mac,
                    support = supports[mac] ?: prev.devices[mac]?.support,
                    rawProjectionJson = json,
                    lifecycle = lifecycle,
                    iconRevision = prev.devices[mac]?.iconRevision ?: 0L,
                    rawValues = rawValues,
                    gateAllows = gateAllows,
                )
                devices[mac] = entry
                onDeviceUpdated(entry)
            }
            val sorted = devices.keys.sorted()
            worldState.set(
                prev.copy(
                    managedMacs = sorted,
                    managedMacSet = sorted.toSet(),
                    devices = devices,
                ),
            )
        }
        storePreferences.save()
        macs.forEach(onSnapshotNotified)
    }

    fun pullSnapshot(mac: String): MelodySnapshot? {
        val key = MelodyMac.normalize(mac)
        val snap = call("snapshot", CALL_TIMEOUT_MS) { it.snapshot(key) } ?: return null
        applySnapshot(key, snap)
        return snap
    }

    fun resolveSupport(mac: String): MelodySupportInfo? =
        call("resolveSupport", CALL_TIMEOUT_MS) { it.resolveSupport(MelodyMac.normalize(mac)) }

    fun icon(mac: String): ByteArray? =
        call("resolveIcon", ICON_TIMEOUT_MS) { it.resolveIcon(MelodyMac.normalize(mac)) }?.takeIf { it.isNotEmpty() }

    fun execute(mac: String, actionId: String, args: Map<String, StateValue>): Int =
        call("execute", EXECUTE_TIMEOUT_MS) {
            it.execute(MelodyMac.normalize(mac), actionId, MelodyBundleCodec.encodeArgs(args))
        } ?: MelodyBridgeResult.ERROR_SESSION_UNAVAILABLE

    private fun applySnapshot(key: String, snapshot: MelodySnapshot) {
        val rawValues: Map<String, WireValue> = MelodyStateTexts.rawValuesOfSnapshot(snapshot)
        val updatedEntry = synchronized(updateLock) {
            val prev = worldState.get()
            val existing = prev.devices[key]
            val json = existing?.projectionJson ?: store.envelope(key)
            val entry = BridgeWorldState.buildDeviceEntry(
                mac = key,
                support = existing?.support,
                rawProjectionJson = json,
                lifecycle = snapshot.lifecycle,
                iconRevision = existing?.iconRevision ?: 0L,
                rawValues = rawValues,
                gateAllows = gateAllows,
            )
            val nextDevices = LinkedHashMap(prev.devices).apply { put(key, entry) }
            val nextMacs = nextDevices.keys.sorted()
            worldState.set(
                prev.copy(
                    managedMacs = nextMacs,
                    managedMacSet = nextMacs.toSet(),
                    devices = nextDevices,
                ),
            )
            entry
        }
        onDeviceUpdated(updatedEntry)
        onSnapshotNotified(key)
    }

    private fun reportDiagnostics(active: IMelodyBridge, name: String, fields: List<Pair<String, Any?>>) {
        val bundle = Bundle().apply {
            for ((key, value) in fields) putString(key, value?.toString())
        }
        runCatching { active.reportDiagnostics(name, bundle) }.onFailure { error ->
            if (error is DeadObjectException || error.cause is DeadObjectException) onLinkLost("dead_object")
        }
    }

    private fun <T> call(name: String, timeoutMs: Long, block: (IMelodyBridge) -> T): T? {
        val active = bridge ?: return null
        val worker = if (name == "execute") cmdWorker else linkWorker
        return try {
            worker.submit(Callable { block(active) }).get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            log.warn("melody.bridge.call_failed", e)
            if (e is DeadObjectException || e.cause is DeadObjectException) onLinkLost("dead_object")
            null
        }
    }

    private fun MelodySupportInfo.toMirror(): MirrorSupportInfo =
        MirrorSupportInfo(mac, managed, name, brand, productId, productType, uuid, supportSpp)

    private companion object {
        const val SIDE = "melody"
        const val CALL_TIMEOUT_MS = 2_000L
        const val EXECUTE_TIMEOUT_MS = 5_000L
        const val ICON_TIMEOUT_MS = 400L
    }
}
