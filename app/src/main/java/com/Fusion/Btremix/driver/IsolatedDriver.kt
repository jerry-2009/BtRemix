package com.Fusion.Btremix.driver

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Process
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock

/**
 * Isolated sandbox service hosting one or more session-scoped [QuickJsVm] runtimes.
 *
 * Each session gets an independent `JSRuntime` (4MB heap, 256KB stack, dedicated worker thread).
 * Recoverable failures (`driver.crypto_error` / `driver.invalid_arg`) leave the VM alive; fatal
 * failures (`driver.oom` / `driver.timeout` / `driver.quota_exceeded` / `driver.fault`) tear down
 * only that session's VM without touching siblings in the same process.
 */
class DriverSandboxService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val vms = ConcurrentHashMap<Long, QuickJsVm>()

    private val endpoint = object : IDriverService.Stub() {
        override fun terminate() {
            check(Process.isIsolated())
            Process.killProcess(Process.myPid())
        }

        override fun openSession(sessionId: Long, bundle: ByteArray, reply: IDriverReply) {
            scope.launch {
                val kill = watchdog.schedule({ Process.killProcess(Process.myPid()) }, 2, TimeUnit.SECONDS)
                var vm: QuickJsVm? = null
                try {
                    check(vms.size < MAX_SESSIONS) { "Too many concurrent sessions in sandbox" }
                    require(bundle.size <= DriverBundleWire.MAX_ENCODED_BYTES) {
                        "Driver load payload exceeds ${DriverBundleWire.MAX_ENCODED_BYTES} bytes"
                    }
                    vm = QuickJsVm()
                    val commands = if (DriverBundleWire.isEncoded(bundle)) {
                        vm.loadBundle(DriverBundleWire.decode(bundle))
                    } else {
                        vm.load(bundle)
                    }
                    vms.put(sessionId, vm)?.close()
                    reply.complete("", "", false, DriverCommandWire.encode(commands))
                } catch (error: Throwable) {
                    val failure = error as? DriverFailure
                    val recoverable = failure?.severity == DriverFailureSeverity.RECOVERABLE
                    if (!recoverable) {
                        vm?.close()
                        vms.remove(sessionId)
                    } else if (vm != null) {
                        vms.putIfAbsent(sessionId, vm)
                    }
                    completeError(reply, failure, error)
                } finally {
                    kill.cancel(false)
                }
            }
        }

        override fun execute(sessionId: Long, input: ByteArray, reply: IDriverReply) {
            scope.launch {
                val kill = watchdog.schedule({ Process.killProcess(Process.myPid()) }, 2, TimeUnit.SECONDS)
                try {
                    val vm = vms[sessionId]
                        ?: throw DriverFailure("driver.fault", "Driver session not found", DriverFailureSeverity.FATAL)
                    val commands = vm.dispatch(input)
                    reply.complete("", "", false, DriverCommandWire.encode(commands))
                } catch (error: Throwable) {
                    val failure = error as? DriverFailure
                    val recoverable = failure?.severity == DriverFailureSeverity.RECOVERABLE
                    if (!recoverable) {
                        vms.remove(sessionId)?.close()
                    }
                    completeError(reply, failure, error)
                } finally {
                    kill.cancel(false)
                }
            }
        }

        override fun closeSession(sessionId: Long) {
            vms.remove(sessionId)?.close()
        }
    }

    private fun completeError(reply: IDriverReply, failure: DriverFailure?, raw: Throwable) {
        val code = failure?.code ?: "driver.fault"
        val message = (failure?.message ?: raw.message ?: code).replace('\r', ' ').replace('\n', ' ').take(256)
        val recoverable = failure?.severity == DriverFailureSeverity.RECOVERABLE
        runCatching { reply.complete(code, message, recoverable, byteArrayOf()) }
    }

    override fun onBind(intent: Intent): IBinder {
        check(Process.isIsolated())
        return endpoint
    }

    override fun onDestroy() {
        scope.cancel()
        vms.values.forEach { runCatching { it.close() } }
        vms.clear()
        watchdog.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val MAX_SESSIONS = 16
    }
}

/** Pooled isolated-process driver factory. Built-in/shared drivers reuse one isolated process; unknowns stay dedicated. */
class IsolatedDriverFactory(
    private val context: Context,
    idleRecycleMs: Long = DriverProcessPool.DEFAULT_IDLE_RECYCLE_MS,
) : DriverVmFactory {
    private val pool = DriverProcessPool(context, idleRecycleMs)

    override suspend fun open(): DriverVm =
        open(DriverTrustDomain.Isolated(UUID.randomUUID().toString()))

    override suspend fun open(trustDomain: DriverTrustDomain): DriverVm {
        val failures = MutableSharedFlow<DriverFailure>(replay = 1)
        val (sessionId, slot) = pool.acquire(trustDomain, failures)
        return Client(sessionId, slot, failures)
    }

    internal class Client(
        private val sessionId: Long,
        private val slot: DriverProcessPool.ProcessSlot,
        override val failures: MutableSharedFlow<DriverFailure>,
    ) : DriverVm {
        private val closed = AtomicBoolean(false)
        private val mutex = Mutex()

        override suspend fun load(source: ByteArray): List<DriverCommand> {
            require(source.size <= DriverLimits.SCRIPT_BYTES)
            return openRequest(DriverBundleWire.encode(DriverLoadBundle(baseSource = source)))
        }

        override suspend fun loadBundle(bundle: DriverLoadBundle): List<DriverCommand> =
            openRequest(DriverBundleWire.encode(bundle))

        override suspend fun dispatch(event: ByteArray): List<DriverCommand> = mutex.withLock {
            require(event.size <= DriverLimits.MESSAGE_BYTES)
            val reply = CompletableDeferred<ByteArray>()
            slot.service().execute(sessionId, event, replyAdapter(reply))
            awaitReply(reply)
        }

        private suspend fun openRequest(bytes: ByteArray): List<DriverCommand> = mutex.withLock {
            require(bytes.size <= DriverBundleWire.MAX_ENCODED_BYTES)
            val reply = CompletableDeferred<ByteArray>()
            slot.service().openSession(sessionId, bytes, replyAdapter(reply))
            awaitReply(reply)
        }

        private fun replyAdapter(reply: CompletableDeferred<ByteArray>) = object : IDriverReply.Stub() {
            override fun complete(error: String, message: String?, recoverable: Boolean, output: ByteArray) {
                if (error.isEmpty()) {
                    reply.complete(output)
                } else {
                    val severity = if (recoverable) DriverFailureSeverity.RECOVERABLE else DriverFailureSeverity.FATAL
                    reply.completeExceptionally(DriverFailure(error, message ?: error, severity))
                }
            }
        }

        private suspend fun awaitReply(reply: CompletableDeferred<ByteArray>): List<DriverCommand> {
            val data = withTimeoutOrNull(2500) {
                select<ByteArray> {
                    reply.onAwait { it }
                    slot.deathDeferred().onAwait { throw it }
                }
            } ?: run {
                terminate()
                throw DriverFailure("driver.timeout", "Driver call timed out", DriverFailureSeverity.FATAL)
            }
            return DriverCommandWire.decode(data)
        }

        internal suspend fun terminate() {
            slot.terminate()
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching {
                if (slot.deathDeferred().isActive) {
                    // Best-effort remote session release before pool recycle.
                    slot.let { s ->
                        if (!s.isDead()) {
                            runCatching {
                                // Only call if already bound.
                                @Suppress("DeferredResultUnused")
                                s.serviceBlockingOrNull()?.closeSession(sessionId)
                            }
                        }
                    }
                }
            }
            slot.detachSession(sessionId)
        }
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private fun DriverProcessPool.ProcessSlot.serviceBlockingOrNull(): IDriverService? =
    runCatching {
        // Avoid blocking close(); only retrieve if already completed.
        kotlinx.coroutines.runBlocking {
            withTimeoutOrNull(50L) { service() }
        }
    }.getOrNull()
