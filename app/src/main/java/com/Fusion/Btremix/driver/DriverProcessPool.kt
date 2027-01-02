package com.Fusion.Btremix.driver

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Pure trust-domain routing rules pinned by JVM tests. */
internal object DriverPoolPolicy {
    fun poolKey(domain: DriverTrustDomain, nonce: String = UUID.randomUUID().toString()): String = when (domain) {
        is DriverTrustDomain.BuiltInOrShared -> "shared:${domain.driverId}"
        is DriverTrustDomain.Isolated -> "isolated:${domain.sessionKey}:$nonce"
    }

    fun shouldRecycleLazily(domain: DriverTrustDomain): Boolean = domain is DriverTrustDomain.BuiltInOrShared
}

/**
 * Pool of `DriverSandboxService` isolated processes keyed by [DriverTrustDomain].
 *
 * - [DriverTrustDomain.BuiltInOrShared]: concurrent sessions share one isolated process (each session
 *   still runs in its own `QuickJsVm` with an independent 4MB `JSRuntime`, 256KB stack, and worker
 *   thread). When the last session closes, the process stays warm for [idleRecycleMs] before unbinding.
 * - [DriverTrustDomain.Isolated]: always gets a dedicated isolated process unbound immediately on close.
 */
internal class DriverProcessPool(
    private val context: Context,
    private val idleRecycleMs: Long = DEFAULT_IDLE_RECYCLE_MS,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val slots = ConcurrentHashMap<String, ProcessSlot>()
    private val sessionSeq = AtomicLong(0L)
    private val lock = Any()

    fun nextSessionId(): Long = sessionSeq.incrementAndGet()

    suspend fun acquire(domain: DriverTrustDomain, failures: MutableSharedFlow<DriverFailure>): Pair<Long, ProcessSlot> {
        val key = DriverPoolPolicy.poolKey(domain)
        val lazyRecycle = DriverPoolPolicy.shouldRecycleLazily(domain)
        val sessionId = nextSessionId()
        val slot = synchronized(lock) {
            val existing = slots[key]?.takeIf { !it.isDead() }
            val chosen = existing ?: ProcessSlot(
                key = key,
                lazyRecycle = lazyRecycle,
                context = context,
                scope = scope,
                idleRecycleMs = idleRecycleMs,
                onEvict = { evicted -> synchronized(lock) { if (slots[key] === evicted) slots.remove(key) } },
            ).also { slots[key] = it }
            chosen.attachSession(sessionId, failures)
            chosen
        }
        try {
            slot.ensureBound()
            return sessionId to slot
        } catch (error: Throwable) {
            slot.detachSession(sessionId)
            throw error
        }
    }

    internal class ProcessSlot(
        val key: String,
        private val lazyRecycle: Boolean,
        private val context: Context,
        private val scope: CoroutineScope,
        private val idleRecycleMs: Long,
        private val onEvict: (ProcessSlot) -> Unit,
    ) : ServiceConnection {
        private val connection = CompletableDeferred<IDriverService>()
        private val death = CompletableDeferred<DriverFailure>()
        private val bindingStarted = AtomicBoolean(false)
        private val unbound = AtomicBoolean(false)
        private val dead = AtomicBoolean(false)
        private val sessions = ConcurrentHashMap<Long, MutableSharedFlow<DriverFailure>>()
        private var idleJob: Job? = null

        fun isDead(): Boolean = dead.get() || unbound.get()
        fun deathDeferred(): CompletableDeferred<DriverFailure> = death

        suspend fun ensureBound(): IDriverService {
            if (bindingStarted.compareAndSet(false, true)) {
                val instanceName = UUID.randomUUID().toString().replace("-", "")
                val intent = Intent(context, DriverSandboxService::class.java)
                val ok = context.bindIsolatedService(intent, Context.BIND_AUTO_CREATE, instanceName, context.mainExecutor, this)
                if (!ok) {
                    val failure = DriverFailure("driver.fault", "Cannot bind isolated process", DriverFailureSeverity.FATAL)
                    markDead(failure)
                    throw failure
                }
            }
            return withTimeoutOrNull(BIND_TIMEOUT_MS) { connection.await() }
                ?: throw DriverFailure("driver.timeout", "Isolated service startup timed out", DriverFailureSeverity.FATAL)
        }

        @Synchronized
        fun attachSession(sessionId: Long, failures: MutableSharedFlow<DriverFailure>) {
            idleJob?.cancel()
            idleJob = null
            sessions[sessionId] = failures
        }

        @Synchronized
        fun detachSession(sessionId: Long) {
            sessions.remove(sessionId)
            if (sessions.isNotEmpty() || unbound.get() || dead.get()) return
            if (lazyRecycle && idleRecycleMs > 0L) {
                idleJob?.cancel()
                idleJob = scope.launch {
                    delay(idleRecycleMs)
                    maybeUnbindIfIdle()
                }
            } else {
                unbindNow()
            }
        }

        @Synchronized
        private fun maybeUnbindIfIdle() {
            if (sessions.isEmpty()) unbindNow()
        }

        @Synchronized
        private fun unbindNow() {
            if (!unbound.compareAndSet(false, true)) return
            idleJob?.cancel()
            idleJob = null
            onEvict(this)
            if (bindingStarted.get()) {
                runCatching { context.unbindService(this) }
            }
        }

        suspend fun service(): IDriverService = connection.await()

        suspend fun terminate() {
            runCatching { connection.await().terminate() }
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            runCatching {
                service.linkToDeath({ died() }, 0)
                connection.complete(IDriverService.Stub.asInterface(service))
            }.onFailure { died() }
        }

        override fun onServiceDisconnected(name: ComponentName) = died()
        override fun onBindingDied(name: ComponentName) = died()
        override fun onNullBinding(name: ComponentName) = died()

        private fun died() {
            markDead(DriverFailure("driver.process_died", "Isolated driver process exited", DriverFailureSeverity.FATAL))
        }

        private fun markDead(reason: DriverFailure) {
            if (!dead.compareAndSet(false, true)) return
            death.complete(reason)
            connection.completeExceptionally(reason)
            onEvict(this)
            sessions.values.forEach { it.tryEmit(reason) }
            sessions.clear()
            if (bindingStarted.get() && unbound.compareAndSet(false, true)) {
                runCatching { context.unbindService(this) }
            }
        }
    }

    companion object {
        const val DEFAULT_IDLE_RECYCLE_MS = 30_000L
        private const val BIND_TIMEOUT_MS = 10_000L
    }
}
