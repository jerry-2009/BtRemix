package com.Fusion.Btremix.definition.fixture

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.PriorityQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable

/** Mutable virtual [Clock] controlled by [VirtualTimeDispatcher]. */
class FixtureVirtualClock(
    initialEpochMillis: Long = 1_700_000_000_000L,
    private val zoneId: ZoneId = ZoneOffset.UTC,
) : Clock() {
    @Volatile
    private var currentMillis: Long = initialEpochMillis

    fun currentTimeMillis(): Long = currentMillis

    internal fun setMillis(millis: Long) {
        currentMillis = millis
    }

    override fun getZone(): ZoneId = zoneId

    override fun withZone(zone: ZoneId): Clock = FixtureVirtualClock(currentMillis, zone)

    override fun instant(): Instant = Instant.ofEpochMilli(currentMillis)

    override fun millis(): Long = currentMillis
}

/**
 * Pure-Kotlin deterministic dispatcher + [Delay] without test-library dependencies so both
 * `:tools:btxc` and Android Studio simulations share identical virtual-time execution.
 */
@OptIn(InternalCoroutinesApi::class, ExperimentalCoroutinesApi::class)
class VirtualTimeDispatcher(
    val clock: FixtureVirtualClock = FixtureVirtualClock(),
) : CoroutineDispatcher(), Delay {

    private class ScheduledTask(
        val fireAtMs: Long,
        val order: Long,
        val block: Runnable,
    ) : Comparable<ScheduledTask>, DisposableHandle {
        @Volatile
        var cancelled: Boolean = false

        override fun compareTo(other: ScheduledTask): Int {
            val timeCmp = fireAtMs.compareTo(other.fireAtMs)
            return if (timeCmp != 0) timeCmp else order.compareTo(other.order)
        }

        override fun dispose() {
            cancelled = true
        }
    }

    private val lock = ReentrantLock()
    private val wakeCondition = lock.newCondition()
    private val seq = AtomicLong(0L)
    private val externalInFlight = AtomicInteger(0)
    private val immediateQueue = ArrayDeque<Runnable>()
    private val timerQueue = PriorityQueue<ScheduledTask>()

    fun beginExternalCall() {
        externalInFlight.incrementAndGet()
    }

    fun endExternalCall() {
        lock.withLock {
            externalInFlight.decrementAndGet()
            wakeCondition.signalAll()
        }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        lock.withLock {
            immediateQueue.addLast(block)
            wakeCondition.signalAll()
        }
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        if (timeMillis <= 0L) {
            lock.withLock {
                immediateQueue.addLast(Runnable {
                    if (continuation.isActive) {
                        with(continuation) { resumeUndispatched(Unit) }
                    }
                })
                wakeCondition.signalAll()
            }
            return
        }
        val fireAt = clock.currentTimeMillis().let { now ->
            if (Long.MAX_VALUE - now < timeMillis) Long.MAX_VALUE else now + timeMillis
        }
        val task = ScheduledTask(fireAt, seq.incrementAndGet(), Runnable {
            if (continuation.isActive) {
                with(continuation) { resumeUndispatched(Unit) }
            }
        })
        lock.withLock {
            timerQueue.add(task)
        }
        continuation.invokeOnCancellation {
            task.dispose()
            lock.withLock {
                timerQueue.remove(task)
            }
        }
    }

    override fun invokeOnTimeout(
        timeMillis: Long,
        block: Runnable,
        context: CoroutineContext,
    ): DisposableHandle {
        val delayMs = timeMillis.coerceAtLeast(0L)
        val fireAt = clock.currentTimeMillis().let { now ->
            if (Long.MAX_VALUE - now < delayMs) Long.MAX_VALUE else now + delayMs
        }
        val task = ScheduledTask(fireAt, seq.incrementAndGet(), block)
        lock.withLock {
            timerQueue.add(task)
        }
        return object : DisposableHandle {
            override fun dispose() {
                task.dispose()
                lock.withLock {
                    timerQueue.remove(task)
                }
            }
        }
    }

    private fun pollNextImmediate(): Runnable? = lock.withLock {
        if (immediateQueue.isNotEmpty()) immediateQueue.removeFirst() else null
    }

    private fun pollDueTimer(limitMs: Long): ScheduledTask? = lock.withLock {
        while (true) {
            val head = timerQueue.peek() ?: return@withLock null
            if (head.cancelled) {
                timerQueue.poll()
                continue
            }
            if (head.fireAtMs <= limitMs) {
                return@withLock timerQueue.poll()
            }
            return@withLock null
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    fun runCurrent(maxSteps: Int = 10_000, externalWaitTimeoutMs: Long = 5_000L) {
        var steps = 0
        while (true) {
            val nextImmediate = pollNextImmediate()
            if (nextImmediate != null) {
                if (++steps > maxSteps) {
                    throw IllegalStateException("VirtualTimeDispatcher exceeded $maxSteps immediate steps (possible infinite loop)")
                }
                nextImmediate.run()
                continue
            }
            val dueTimer = pollDueTimer(clock.currentTimeMillis())
            if (dueTimer != null) {
                if (++steps > maxSteps) {
                    throw IllegalStateException("VirtualTimeDispatcher exceeded $maxSteps timer steps (possible infinite loop)")
                }
                dueTimer.block.run()
                continue
            }
            if (externalInFlight.get() > 0) {
                val waited = awaitExternalOrDispatch(externalWaitTimeoutMs)
                if (waited) continue
            }
            break
        }
    }

    private fun awaitExternalOrDispatch(timeoutMs: Long): Boolean {
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        lock.withLock {
            while (immediateQueue.isEmpty() && externalInFlight.get() > 0) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) return false
                wakeCondition.awaitNanos(minOf(remainingNs, TimeUnit.MILLISECONDS.toNanos(50L)))
            }
            return immediateQueue.isNotEmpty() || externalInFlight.get() == 0
        }
    }

    fun advanceTimeBy(deltaMs: Long, maxSteps: Int = 10_000) {
        require(deltaMs >= 0L) { "deltaMs must be >= 0, got $deltaMs" }
        val targetMs = clock.currentTimeMillis().let { now ->
            if (Long.MAX_VALUE - now < deltaMs) Long.MAX_VALUE else now + deltaMs
        }
        runCurrent(maxSteps)
        while (true) {
            val nextTimer = pollDueTimer(targetMs) ?: break
            if (nextTimer.fireAtMs > clock.currentTimeMillis()) {
                clock.setMillis(nextTimer.fireAtMs)
            }
            nextTimer.block.run()
            runCurrent(maxSteps)
        }
        if (clock.currentTimeMillis() < targetMs) {
            clock.setMillis(targetMs)
        }
        runCurrent(maxSteps)
    }
}
