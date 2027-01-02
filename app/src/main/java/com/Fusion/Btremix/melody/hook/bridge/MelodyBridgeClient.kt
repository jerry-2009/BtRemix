package com.Fusion.Btremix.melody.hook.bridge

import android.app.Application
import android.app.BroadcastOptions
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SharedMemory
import android.os.SystemClock
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.BridgeWorldState
import com.Fusion.Btremix.melody.api.MelodyAncPolicy
import com.Fusion.Btremix.melody.api.MelodyBindingsPolicy
import com.Fusion.Btremix.melody.api.MelodyBridgeCache
import com.Fusion.Btremix.melody.api.MelodyBridgeResult
import com.Fusion.Btremix.melody.api.MelodyBundleCodec
import com.Fusion.Btremix.melody.api.MelodyDeviceInfoIdentity
import com.Fusion.Btremix.melody.api.MelodyDeviceInfoProjection
import com.Fusion.Btremix.melody.api.MelodyDoorbellProtocol
import com.Fusion.Btremix.melody.api.MelodyEarphoneProjection
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.api.MelodyPanelPolicy
import com.Fusion.Btremix.melody.api.MelodyProjectionStore
import com.Fusion.Btremix.melody.api.MelodySnapshot
import com.Fusion.Btremix.melody.api.MelodySnapshotListeners
import com.Fusion.Btremix.melody.api.MelodyStateMirrorCodec
import com.Fusion.Btremix.melody.api.MelodySupportInfo
import com.Fusion.Btremix.melody.api.MelodyTransportProtocol
import com.Fusion.Btremix.melody.api.MelodyWhitelistIdentity
import com.Fusion.Btremix.melody.bridge.IMelodyBridge
import com.Fusion.Btremix.melody.bridge.IMelodyTransport
import com.Fusion.Btremix.melody.bridge.IMelodyTransportCallback
import com.Fusion.Btremix.melody.hook.MelodyHostGate
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Slim host-side Melody bridge client backed by an atomic [BridgeWorldState] mirror and 2 single-threaded
 * workers (`linkWorker` for state/icons/link, `cmdWorker` for commands). Steady-state reads perform zero IPC
 * and zero locking.
 */
internal class MelodyBridgeClient(
    private val context: Context,
    private val log: MelodyLog,
    private val transportV2Enabled: Boolean = true,
) {
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val processName: String = runCatching { Application.getProcessName() }.getOrNull() ?: context.packageName
    private val hostGate = MelodyHostGate(log) {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    }
    private val store = MelodyProjectionStore()
    private val storePreferences = MelodyProjectionPreferences(context, store)
    private val worldState = AtomicReference(BridgeWorldState.EMPTY)
    private val snapshotListeners = MelodySnapshotListeners()
    private val iconCache = ConcurrentHashMap<String, Pair<Long, ByteArray>>()
    private val pendingCommands = ConcurrentHashMap<Long, CompletableFuture<Int>>()
    private val coldStartRetries = mutableListOf<Runnable>()
    private val reqSeq = AtomicLong(0L)
    private val started = AtomicBoolean(false)

    private val linkWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "BtRemixMelodyLink").apply { isDaemon = true } }
    private val cmdWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "BtRemixMelodyCmd").apply { isDaemon = true } }

    @Volatile private var transport: IMelodyTransport? = null
    @Volatile private var hasLegacyService = false
    @Volatile private var diagnosticsUid: Int? = null
    @Volatile private var generation = 0
    @Volatile private var lastMirrorGeneration = 0L
    @Volatile private var lastHelloMs = 0L
    @Volatile private var doorbellRequested = false
    private var linkedBinder: IBinder? = null
    private var latch = CountDownLatch(1)

    private val sideEffects = MelodyHostSideEffects(
        context = context,
        log = log,
        processName = processName,
        activeTransport = { transport },
        nextReqId = ::nextReqId,
    )
    private val controlNotifier = MelodyControlNotifier(
        context = context,
        mainHandler = mainHandler,
        log = log,
        worldState = { worldState.get() },
        ensureControlSync = ::ensureControlSync,
    )
    private val legacy = MelodyLegacyBridgeFallback(
        log = log,
        linkWorker = linkWorker,
        cmdWorker = cmdWorker,
        worldState = worldState,
        store = store,
        storePreferences = storePreferences,
        gateAllows = ::gateAllows,
        onDeviceUpdated = controlNotifier::onDeviceUpdated,
        onSnapshotNotified = snapshotListeners::notifySnapshot,
        onLinkLost = ::onLinkLost,
    )
    private val receiver = MelodyDoorbellReceiver(log, ::onDoorbell)
    private val deathRecipient = IBinder.DeathRecipient { onLinkLost("binder_died") }

    private val transportCallback = object : IMelodyTransportCallback.Stub() {
        override fun onStateUpdated(generation: Long, mirror: SharedMemory?) {
            if (mirror == null) return
            if (generation <= lastMirrorGeneration) {
                runCatching { mirror.close() }
                return
            }
            linkWorker.execute { applyMirror(generation, mirror) }
        }

        override fun onEvent(event: String?, reqId: Long, payload: Bundle?) {
            val expectedUid = diagnosticsUid
            if (expectedUid != null && Binder.getCallingUid() != expectedUid) return
            when (event) {
                MelodyTransportProtocol.EVT_COMMAND_RESULT -> {
                    val code = payload?.getInt(MelodyTransportProtocol.KEY_CODE, MelodyBridgeResult.ERROR_INTERNAL)
                        ?: MelodyBridgeResult.ERROR_INTERNAL
                    pendingCommands.remove(reqId)?.complete(code)
                }
                MelodyTransportProtocol.EVT_DIAGNOSTICS_MODE -> {
                    val enabled = payload?.getBoolean(MelodyTransportProtocol.KEY_ENABLED, false) ?: false
                    val current = transport ?: return
                    linkWorker.execute { if (transport === current) sideEffects.applyDiagnosticsMode(enabled, current) }
                }
                MelodyTransportProtocol.EVT_CACHE_RESET -> linkWorker.execute(sideEffects::clearLocalAnchorCache)
            }
        }
    }

    init {
        if (!storePreferences.load() && storePreferences.hasPersisted()) {
            log.event("melody.projection.version_mismatch", "side" to SIDE, "expected" to MelodyProjectionBuilder.ENVELOPE_VERSION)
        }
        worldState.set(BridgeWorldState.fromColdStore(store, gateAllows = ::gateAllows))
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        receiver.register(context)
        sideEffects.registerClearCacheReceiver()
        log.event("melody.bridge.client_started", "side" to SIDE)
        requestLink("process_start")
        for (delay in MelodyDoorbellProtocol.coldStartRetryDelays()) {
            val task = Runnable { if (started.get() && !isLinked()) requestLink("cold_start_retry") }
            synchronized(coldStartRetries) { coldStartRetries.add(task) }
            mainHandler.postDelayed(task, delay)
        }
    }

    fun stop() {
        started.set(false)
        cancelColdStartRetries()
        receiver.unregister()
        sideEffects.unregisterClearCacheReceiver()
        unlinkCurrent()
    }

    @Synchronized
    fun requestLink(reason: String) {
        if (isLinked() && reason != "execute_timeout") return
        val now = SystemClock.elapsedRealtime()
        if (!MelodyDoorbellProtocol.shouldGreet(hasLink = false, elapsedSinceLastHelloMs = now - lastHelloMs)) return
        lastHelloMs = now
        val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
        val sent = runCatching {
            context.sendBroadcast(
                Intent(MelodyDoorbellProtocol.HELLO_ACTION)
                    .setPackage(MelodyDoorbellProtocol.MODULE_PACKAGE)
                    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                    .putExtra(MelodyDoorbellProtocol.EXTRA_PROTOCOL, MelodyDoorbellProtocol.VERSION)
                    .putExtra(MelodyDoorbellProtocol.EXTRA_SENDER, processName),
                null,
                options,
            )
        }
        if (sent.isSuccess) log.event("melody.bridge.hello_sent", "side" to SIDE, "reason" to reason)
        else log.warn("melody.bridge.hello_failed", sent.exceptionOrNull())
    }

    fun awaitConnected(timeoutMs: Long): Boolean {
        if (isLinked()) return true
        start()
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!isLinked()) {
            val remaining = deadline - SystemClock.uptimeMillis()
            if (remaining <= 0) return false
            val gate = synchronized(lock) { if (latch.count == 0L) latch = CountDownLatch(1); latch }
            runCatching { gate.await(remaining, TimeUnit.MILLISECONDS) }
        }
        return true
    }

    // --- Zero-lock, zero-IPC steady-state reads backed by BridgeWorldState -----------------------

    fun managedMacs(): List<String> = worldState.get().managedMacs
    internal fun managedMacs(persist: Boolean): List<String> = managedMacs()
    fun managedMacsFast(): List<String> = worldState.get().managedMacs
    fun managedMacSetFast(): Set<String> = worldState.get().managedMacSet
    fun isManagedFast(mac: String): Boolean = MelodyMac.normalize(mac) in worldState.get().managedMacSet
    fun projection(mac: String): String? = entryOf(mac)?.projectionJson
    internal fun projection(mac: String, persist: Boolean): String? = projection(mac)
    fun projectionFast(mac: String): String? = entryOf(mac)?.projectionJson
    fun lifecycleFast(mac: String): String? = entryOf(mac)?.lifecycle
    fun earphoneFast(mac: String): MelodyEarphoneProjection? = entryOf(mac)?.earphoneProjection
    fun bindingsFast(mac: String): MelodyBindingsPolicy = entryOf(mac)?.bindings ?: MelodyBindingsPolicy.DEFAULT
    fun ancFast(mac: String): MelodyAncPolicy = entryOf(mac)?.anc ?: MelodyAncPolicy.NONE
    fun spatialTypesFast(mac: String): List<Int> = entryOf(mac)?.spatialTypes ?: emptyList()
    fun currentAncIndexFast(mac: String): Int? = entryOf(mac)?.earphoneProjection?.noiseModeIndex
    fun whitelistIdentityFast(mac: String): MelodyWhitelistIdentity? = entryOf(mac)?.identity
    fun allSnapshotsFast(): List<MelodyBridgeCache.CachedSnapshot> = worldState.get().devices.values.map { it.snapshot }
    fun deviceNameFast(mac: String): String? = entryOf(mac)?.identity?.name
    fun hasIconFast(mac: String): Boolean = entryOf(mac)?.let { it.identity != null && it.policy.hasIcon } ?: false
    fun panelFast(mac: String): MelodyPanelPolicy? = entryOf(mac)?.panel
    fun stateTextFast(mac: String, state: String): String? = entryOf(mac)?.snapshot?.values?.get(state)
    fun wearState(mac: String): Boolean? = entryOf(mac)?.snapshot?.wearBothInEar

    fun transportSuppressedFast(mac: String): Boolean {
        val entry = entryOf(mac) ?: return true
        if (!entry.gateAllowed) return false
        return entry.identity?.let { entry.policy.suppressTransport } ?: true
    }

    fun deviceInfoFast(mac: String): MelodyDeviceInfoProjection? {
        val entry = entryOf(mac) ?: return null
        val identity = entry.identity ?: return null
        val info = MelodyDeviceInfoIdentity.of(identity, entry.policy) ?: return null
        return MelodyDeviceInfoProjection.from(info, entry.lifecycle)
    }

    fun resolveSupport(mac: String): MelodySupportInfo? {
        val entry = entryOf(mac) ?: return if (transport == null && hasLegacyService) legacy.resolveSupport(mac) else null
        val s = entry.support ?: return null
        return MelodySupportInfo(s.mac, s.managed, s.name, s.brand, s.productId, s.productType, s.uuid, s.supportSpp)
    }

    fun snapshot(mac: String): MelodySnapshot? {
        val key = MelodyMac.normalize(mac)
        val entry = worldState.get().devices[key]
        if (entry != null) {
            return MelodySnapshot(key, entry.lifecycle, null, MelodyBundleCodec.encodeValues(entry.rawValues))
        }
        return if (transport == null && hasLegacyService) legacy.pullSnapshot(key) else null
    }

    fun icon(mac: String): ByteArray? {
        val key = MelodyMac.normalize(mac)
        val expectedRev = worldState.get().devices[key]?.iconRevision ?: 0L
        iconCache[key]?.let { (rev, bytes) -> if (expectedRev == 0L || rev == expectedRev) return bytes }
        val active = transport
        if (active != null) {
            return sideEffects.fetchIconViaFd(active, key)?.also { iconCache[key] = expectedRev to it }
        }
        return if (hasLegacyService) legacy.icon(key)?.also { iconCache[key] = expectedRev to it } else null
    }

    // --- Control plane & notifications -----------------------------------------------------------

    fun execute(mac: String, actionId: String, args: Map<String, StateValue> = emptyMap()): Int {
        val key = MelodyMac.normalize(mac)
        if (!isLinked()) {
            requestLink("execute_reconnect")
            if (!awaitConnected(1_500L)) return MelodyBridgeResult.ERROR_SESSION_UNAVAILABLE
        }
        val active = transport
        val code = if (active != null) executeViaTransport(active, key, actionId, args)
        else legacy.execute(key, actionId, args)
        log.event(
            "melody.bridge.execute",
            "side" to SIDE,
            "mac" to key,
            "action" to actionId,
            "code" to code,
            "result" to MelodyBridgeResult.name(code),
            "via" to if (active != null) "transport_v2" else "legacy_v1",
        )
        return code
    }

    fun executeAsync(
        mac: String,
        actionId: String,
        args: Map<String, StateValue> = emptyMap(),
        onResult: (Int) -> Unit = {},
    ) {
        cmdWorker.execute {
            val code = runCatching { execute(mac, actionId, args) }.getOrElse {
                log.warn("melody.bridge.execute_failed", it)
                MelodyBridgeResult.ERROR_INTERNAL
            }
            mainHandler.post { runCatching { onResult(code) } }
        }
    }

    fun refreshSnapshotAsync(mac: String) {
        val active = transport
        if (active != null) {
            val payload = Bundle().apply { putString(MelodyTransportProtocol.KEY_REASON, "refresh:$mac") }
            runCatching { active.sendCommand(0L, MelodyTransportProtocol.CMD_REQUEST_SYNC, payload) }
        } else if (hasLegacyService) {
            linkWorker.execute { runCatching { legacy.pullSnapshot(mac) } }
        }
    }

    fun addSnapshotListener(listener: MelodySnapshotListeners.Listener) = snapshotListeners.add(listener)
    fun removeSnapshotListener(listener: MelodySnapshotListeners.Listener) = snapshotListeners.remove(listener)
    fun notifySpatialChanged() = controlNotifier.notifySpatialChanged()
    fun pushSpatialNotifyFast(): Boolean = controlNotifier.pushSpatialNotifyFast()
    fun pushWearNotifyFast(mac: String, connectedAudio: Boolean = false): Int? = controlNotifier.pushWearNotifyFast(mac, connectedAudio)
    fun clearPushedWearState(mac: String) = controlNotifier.clearPushedWearState(mac)
    fun ensureControlSync(mac: String, reason: String) {
        if (!isLinked()) requestLink(reason) else refreshSnapshotAsync(mac)
    }

    // --- Link lifecycle & SharedMemory mirror decoding -------------------------------------------

    private fun onDoorbell(
        bridgeBinder: IBinder?,
        transportBinder: IBinder?,
        incomingGeneration: Int,
        protocol: Int,
        sender: String?,
        moduleUid: Int?,
    ) {
        if (!MelodyDoorbellProtocol.accepts(incomingGeneration, generation, isLinked())) return
        val transportIface = if (transportV2Enabled && transportBinder != null) {
            runCatching { IMelodyTransport.Stub.asInterface(transportBinder) }.getOrNull()
        } else null
        val bridgeIface = if (transportIface == null && bridgeBinder != null) {
            runCatching { IMelodyBridge.Stub.asInterface(bridgeBinder) }.getOrNull()
        } else null
        if (transportIface == null && bridgeIface == null) return

        unlinkCurrent()
        val primaryBinder = if (transportIface != null) transportBinder else bridgeBinder
        val linked = primaryBinder?.let { runCatching { it.linkToDeath(deathRecipient, 0) }.isSuccess } ?: false
        synchronized(lock) {
            diagnosticsUid = moduleUid
            transport = transportIface
            hasLegacyService = bridgeIface != null
            legacy.attach(bridgeIface, moduleUid)
            linkedBinder = if (linked) primaryBinder else null
            generation = incomingGeneration
            lastMirrorGeneration = 0L
            latch.countDown()
        }
        cancelColdStartRetries()
        log.event(
            "melody.bridge.connected",
            "side" to SIDE,
            "generation" to incomingGeneration,
            "protocol" to protocol,
            "sender" to sender,
            "mode" to if (transportIface != null) "transport_v2" else "legacy_v1",
        )
        linkWorker.execute {
            if (transportIface != null) handshakeTransport(transportIface)
            else legacy.registerAndRefresh(requestDoorbell = claimDoorbellRequest())
        }
    }

    private fun handshakeTransport(iface: IMelodyTransport) {
        val resp = runCatching {
            iface.handshake(MelodyTransportProtocol.PROTOCOL_VERSION, processName, transportCallback)
        }.onFailure { log.warn("melody.transport.handshake_failed", it) }.getOrNull() ?: return
        val diagEnabled = resp.getBoolean(MelodyTransportProtocol.KEY_DIAGNOSTICS_ENABLED, false)
        log.event(
            "melody.transport.connected",
            "server_ver" to resp.getInt(MelodyTransportProtocol.KEY_SERVER_PROTOCOL_VERSION, 0),
            "negotiated" to resp.getInt(MelodyTransportProtocol.KEY_NEGOTIATED_VERSION, 0),
            "capabilities" to resp.getStringArrayList(MelodyTransportProtocol.KEY_CAPABILITIES).orEmpty().joinToString(","),
        )
        if (transport === iface) sideEffects.applyDiagnosticsMode(diagEnabled, iface)
        if (claimDoorbellRequest()) {
            val payload = Bundle().apply { putString(MelodyTransportProtocol.KEY_PROCESS_NAME, processName) }
            runCatching { iface.sendCommand(nextReqId(), MelodyTransportProtocol.CMD_REQUEST_DOORBELL, payload) }
        }
        sideEffects.sendAnchorReport(iface)
    }

    private fun applyMirror(gen: Long, mirror: SharedMemory) {
        val decoded = try {
            if (gen <= lastMirrorGeneration) return
            val buffer = mirror.mapReadOnly()
            val bytes = try { ByteArray(buffer.remaining()).also { buffer.get(it) } } finally { SharedMemory.unmap(buffer) }
            MelodyStateMirrorCodec.decode(bytes)
        } catch (error: Throwable) {
            log.warn("melody.transport.mirror_decode_failed", error)
            return
        } finally {
            runCatching { mirror.close() }
        }
        if (decoded.generation <= lastMirrorGeneration) return
        val next = BridgeWorldState.fromMirror(decoded, gateAllows = ::gateAllows)
        lastMirrorGeneration = decoded.generation
        val prev = worldState.getAndSet(next)
        var projectionChanged = prev.managedMacs != next.managedMacs
        if (projectionChanged) store.noteManagedMacs(next.managedMacs, MelodyProjectionBuilder.ENVELOPE_VERSION)
        for ((mac, entry) in next.devices) {
            if (entry.projectionJson != null && entry.projectionJson != prev.devices[mac]?.projectionJson) {
                store.put(mac, entry.projectionJson, MelodyProjectionBuilder.ENVELOPE_VERSION)
                projectionChanged = true
            }
            controlNotifier.onDeviceUpdated(entry)
            snapshotListeners.notifySnapshot(mac)
            if (entry.iconRevision != 0L && iconCache[mac]?.first != entry.iconRevision) {
                transport?.let { active -> sideEffects.fetchIconViaFd(active, mac)?.let { iconCache[mac] = entry.iconRevision to it } }
            }
        }
        if (projectionChanged) storePreferences.save()
    }

    private fun executeViaTransport(iface: IMelodyTransport, key: String, actionId: String, args: Map<String, StateValue>): Int {
        val reqId = nextReqId()
        val future = CompletableFuture<Int>()
        pendingCommands[reqId] = future
        val payload = Bundle().apply {
            putString(MelodyTransportProtocol.KEY_MAC, key)
            putString(MelodyTransportProtocol.KEY_ACTION_ID, actionId)
            putBundle(MelodyTransportProtocol.KEY_ARGS, MelodyBundleCodec.encodeArgs(args))
        }
        return try {
            iface.sendCommand(reqId, MelodyTransportProtocol.CMD_EXECUTE, payload)
            future.get(EXECUTE_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            mainHandler.post { if (started.get()) requestLink("execute_timeout") }
            MelodyBridgeResult.ERROR_SESSION_UNAVAILABLE
        } catch (e: Exception) {
            log.warn("melody.bridge.call_failed", e)
            if (e is DeadObjectException || e.cause is DeadObjectException) onLinkLost("dead_object")
            MelodyBridgeResult.ERROR_SESSION_UNAVAILABLE
        } finally {
            pendingCommands.remove(reqId)
        }
    }

    private fun onLinkLost(reason: String) {
        synchronized(lock) {
            transport = null; hasLegacyService = false; linkedBinder = null; latch = CountDownLatch(1)
        }
        legacy.detach()
        failPendingCommands()
        log.configureDiagnostics(null)
        for (delay in MelodyDoorbellProtocol.reconnectDelays(reason)) {
            mainHandler.postDelayed({ if (started.get()) requestLink("link_lost:$reason") }, delay)
        }
        log.event("melody.bridge.link_lost", "side" to SIDE, "reason" to reason)
    }

    private fun unlinkCurrent() {
        val (prevTransport, prevLinked) = synchronized(lock) {
            (transport to linkedBinder).also {
                transport = null; hasLegacyService = false; linkedBinder = null; latch = CountDownLatch(1)
            }
        }
        failPendingCommands()
        log.configureDiagnostics(null)
        prevLinked?.let { runCatching { it.unlinkToDeath(deathRecipient, 0) } }
        prevTransport?.let { runCatching { it.detach(transportCallback) } }
        legacy.detach()
    }

    private fun failPendingCommands() {
        for (key in pendingCommands.keys.toList()) pendingCommands.remove(key)?.complete(MelodyBridgeResult.ERROR_SESSION_UNAVAILABLE)
    }

    private fun cancelColdStartRetries() {
        synchronized(coldStartRetries) { coldStartRetries.toList().also { coldStartRetries.clear() } }.forEach(mainHandler::removeCallbacks)
    }

    private fun entryOf(mac: String) = worldState.get().devices[MelodyMac.normalize(mac)]
    private fun gateAllows(mac: String, hostVersions: String?): Boolean = hostGate.allows(mac, HOOK_PROJECTION, hostVersions)
    private fun isLinked(): Boolean = transport != null || hasLegacyService
    private fun nextReqId(): Long = (Process.myPid().toLong() shl 32) or (reqSeq.incrementAndGet() and 0xFFFF_FFFFL)
    private fun claimDoorbellRequest(): Boolean = synchronized(lock) { if (doorbellRequested) false else { doorbellRequested = true; true } }

    private companion object {
        const val SIDE = "melody"
        const val HOOK_PROJECTION = "projection"
        const val EXECUTE_CALL_TIMEOUT_MS = 5_000L
    }
}
