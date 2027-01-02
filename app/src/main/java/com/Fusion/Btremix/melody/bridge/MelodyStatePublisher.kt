package com.Fusion.Btremix.melody.bridge

import android.os.SharedMemory
import android.system.OsConstants
import com.Fusion.Btremix.definition.api.MelodyProductId
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.device.session.SessionRegistry
import com.Fusion.Btremix.melody.api.MelodyLifecycleWire
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.api.MelodyStateMirrorCodec
import com.Fusion.Btremix.melody.api.MirrorDeviceEntry
import com.Fusion.Btremix.melody.api.MirrorSnapshot
import com.Fusion.Btremix.melody.api.MirrorSupportInfo
import com.Fusion.Btremix.melody.api.toWire
import com.Fusion.Btremix.melody.config.MelodySupportRegistry
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Publishes coalesced, read-only `SharedMemory` state mirrors (`BTM2`) to attached v2 hosts.
 *
 * FD ownership invariant: this class owns every server-side `SharedMemory` handle. All swaps and
 * initial `pushCurrentTo(callback)` calls are serialized under [shmLock], and each `oneway` Binder
 * transact duplicates the FD before returning, so closing the previous segment immediately after
 * broadcasting is race-free and leak-free.
 */
internal class MelodyStatePublisher(
    private val sessions: SessionRegistry,
    private val registry: MelodySupportRegistry,
    private val projection: MelodyProjectionBuilder,
    private val diagnosticsEnabled: StateFlow<Boolean>,
    private val iconFdProvider: MelodyIconFdProvider,
    private val log: MelodyBridgeLog,
    private val scope: CoroutineScope,
    private val publishToClients: (Long, SharedMemory) -> Unit,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    private val genCounter = AtomicLong(0L)
    private val shmLock = Any()
    private val watcherLock = Any()
    private val debounceLock = Any()

    @Volatile
    private var closed = false

    private var currentGen = 0L
    private var currentShm: SharedMemory? = null
    private var debounceJob: Job? = null
    private val sessionWatchers = mutableMapOf<String, Pair<ProtocolSession, Job>>()

    private val jobs = mutableListOf<Job>()

    init {
        jobs += scope.launch {
            sessions.sessionRevision.collect {
                syncSessionWatchers()
                schedulePublish()
            }
        }
        jobs += scope.launch {
            registry.managedMacsFlow.drop(1).collect { schedulePublish() }
        }
        jobs += scope.launch {
            registry.definitionChanges.collect { schedulePublish() }
        }
        jobs += scope.launch {
            diagnosticsEnabled.drop(1).collect { schedulePublish() }
        }
        schedulePublish()
    }

    /** Schedules one coalesced mirror rebuild after [debounceMs]. */
    fun schedulePublish() {
        if (closed) return
        synchronized(debounceLock) {
            if (closed) return
            debounceJob?.cancel()
            debounceJob = scope.launch {
                if (debounceMs > 0L) delay(debounceMs)
                publishInternal("debounced")
            }
        }
    }

    /** Immediately builds and broadcasts a fresh mirror snapshot (used by `cmd.request_sync`). */
    fun publishNow(reason: String) {
        if (closed) return
        synchronized(debounceLock) {
            debounceJob?.cancel()
            debounceJob = null
        }
        publishInternal(reason)
    }

    /** Pushes the current read-only mirror to a newly attached callback while holding [shmLock]. */
    fun pushCurrentTo(callback: IMelodyTransportCallback) {
        val pushed = synchronized(shmLock) {
            if (closed) return
            val shm = currentShm ?: return@synchronized false
            runCatching { callback.onStateUpdated(currentGen, shm) }
                .onFailure { log.warn("melody.transport.initial_mirror_failed", it) }
            true
        }
        if (!pushed) {
            scope.launch { publishNow("initial_attach") }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        synchronized(debounceLock) {
            debounceJob?.cancel()
            debounceJob = null
        }
        jobs.forEach(Job::cancel)
        jobs.clear()
        synchronized(watcherLock) {
            sessionWatchers.values.forEach { it.second.cancel() }
            sessionWatchers.clear()
        }
        synchronized(shmLock) {
            currentShm?.let { runCatching { it.close() } }
            currentShm = null
            currentGen = 0L
        }
    }

    private fun syncSessionWatchers() {
        synchronized(watcherLock) {
            if (closed) return
            val currentMacs = sessions.managedMacs().toSet()
            val iterator = sessionWatchers.entries.iterator()
            while (iterator.hasNext()) {
                val (mac, entry) = iterator.next()
                if (mac !in currentMacs || sessions.find(mac) !== entry.first) {
                    entry.second.cancel()
                    iterator.remove()
                }
            }
            currentMacs.forEach { mac ->
                val session = sessions.find(mac) ?: return@forEach
                val existing = sessionWatchers[mac]
                if (existing?.first === session) return@forEach
                existing?.second?.cancel()
                val job = scope.launch { watchSession(session) }
                sessionWatchers[mac] = session to job
            }
        }
    }

    private suspend fun watchSession(session: ProtocolSession) = coroutineScope {
        launch { session.lifecycle.drop(1).collect { schedulePublish() } }
        launch { session.state.entries.drop(1).collect { schedulePublish() } }
    }

    private fun publishInternal(reason: String) {
        if (closed) return
        val gen = genCounter.incrementAndGet()
        val mirror = buildMirror(gen)
        val bytes = runCatching { MelodyStateMirrorCodec.encode(mirror) }.getOrElse {
            log.warn("melody.transport.mirror_encode_failed", it)
            return
        }
        val shm = runCatching {
            SharedMemory.create("btremix-melody-$gen", bytes.size).also { mem ->
                val buffer = mem.mapReadWrite()
                try {
                    buffer.put(bytes)
                } finally {
                    SharedMemory.unmap(buffer)
                }
                mem.setProtect(OsConstants.PROT_READ)
            }
        }.getOrElse {
            log.warn("melody.transport.mirror_alloc_failed", it)
            return
        }

        val old = synchronized(shmLock) {
            if (closed) {
                runCatching { shm.close() }
                return
            }
            val previous = currentShm
            currentShm = shm
            currentGen = gen
            runCatching { publishToClients(gen, shm) }
                .onFailure { log.warn("melody.transport.mirror_publish_failed", it) }
            previous
        }
        old?.let { runCatching { it.close() } }
        log.event(
            "melody.transport.mirror_published",
            "gen" to gen,
            "reason" to reason,
            "devices" to mirror.devices.size,
            "bytes" to bytes.size,
        )
    }

    private fun buildMirror(generation: Long): MirrorSnapshot {
        val macs = (sessions.managedMacs() + registry.managedMacs())
            .map(MelodyMac::normalize)
            .distinct()
            .sorted()
        val entries = ArrayList<MirrorDeviceEntry>(macs.size)
        for (mac in macs) {
            val device = registry.support(mac)
            val session = sessions.find(mac)
            val liveEntries = session?.state?.entries?.value.orEmpty()
            val wireStates = LinkedHashMap<String, com.Fusion.Btremix.melody.api.WireValue>(liveEntries.size)
            for ((stateKey, entry) in liveEntries) {
                wireStates[stateKey] = entry.value.toWire()
            }
            val lifecycle = session?.lifecycle?.value?.let(MelodyLifecycleWire::nameOf)
                ?: MelodyLifecycleWire.DISCONNECTED
            val support = device?.melody?.support?.let { s ->
                MirrorSupportInfo(
                    mac = mac,
                    managed = true,
                    name = s.name,
                    brand = s.brand ?: s.name,
                    productId = s.productId ?: MelodyProductId.derivedDecimalForMac(mac),
                    productType = s.productType,
                    uuid = s.uuid,
                    supportSpp = s.supportSpp,
                )
            } ?: MirrorSupportInfo(
                mac = mac,
                managed = session != null,
                name = null,
                brand = null,
                productId = null,
                productType = 1,
                uuid = null,
                supportSpp = false,
            )
            val projectionJson = device?.let { managed ->
                runCatching { projection.project(managed, liveState = liveEntries).json }
                    .onFailure { log.warn("melody.projection.failed", it) }
                    .getOrNull()
            }
            entries += MirrorDeviceEntry(
                mac = mac,
                support = support,
                projectionJson = projectionJson,
                lifecycle = lifecycle,
                iconRevision = iconFdProvider.iconRevision(mac),
                states = wireStates,
            )
        }
        return MirrorSnapshot(
            diagnosticsEnabled = diagnosticsEnabled.value,
            generation = generation,
            devices = entries,
        )
    }

    private companion object {
        const val DEFAULT_DEBOUNCE_MS = 32L
    }
}
