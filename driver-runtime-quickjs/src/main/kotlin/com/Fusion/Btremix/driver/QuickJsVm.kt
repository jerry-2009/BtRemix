package com.Fusion.Btremix.driver

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** Never created in the Android host process. All JNI calls run on one thread per runtime. */
class QuickJsVm(private val crypto: DriverCryptoProvider = StandardDriverCrypto()) : DriverVm {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "protocol-driver").apply { isDaemon = true } }
        .asCoroutineDispatcher()
    private val closed = AtomicBoolean()
    private var handle = 0L
    private val commands = mutableListOf<DriverCommand>()
    private var sends = 0
    private var total = 0
    private var failed = false

    private external fun create(heap: Int): Long
    private external fun run(handle: Long, kind: Int, input: ByteArray, timeout: Int): Int
    private external fun dispose(handle: Long)

    override suspend fun load(source: ByteArray): List<DriverCommand> {
        require(source.size <= DriverLimits.SCRIPT_BYTES)
        return execute(source.copyOf(), true)
    }

    override suspend fun dispatch(event: ByteArray): List<DriverCommand> {
        require(event.size <= DriverLimits.MESSAGE_BYTES)
        return execute(event.copyOf(), false)
    }

    private suspend fun execute(input: ByteArray, load: Boolean) = withContext(worker) {
        check(!closed.get() && !failed && (handle == 0L) == load)
        commands.clear()
        sends = 0
        total = 0
        if (load) {
            handle = create(DriverLimits.HEAP)
            if (handle == 0L) throw DriverFailure("driver.oom")
            evaluate(0, bootstrap)
        }
        evaluate(if (load) 1 else 2, input)
        commands.toList()
    }

    private fun evaluate(kind: Int, data: ByteArray) {
        val status = run(handle, kind, data, DriverLimits.TIME_MS)
        if (status == 0 && !failed) return
        failed = true
        throw DriverFailure(when (status) {
            1 -> "driver.timeout"
            2 -> "driver.oom"
            else -> "driver.fault"
        })
    }

    @Suppress("unused") // called only from driver.c
    private fun invoke(op: ByteArray, a: ByteArray, b: ByteArray, c: ByteArray): ByteArray? = try {
        val name = op.decodeToString()
        val key = a.decodeToString()
        val value = b.decodeToString()
        val type = c.decodeToString()
        if (name.startsWith("crypto.")) {
            crypto.compute(name.removePrefix("crypto."), key, value, type).encodeToByteArray()
        } else {
            val command = DriverCommand(Operation.valueOf(name), key, value, type)
            total += a.size + b.size + c.size + 20
            require(total <= DriverLimits.MESSAGE_BYTES && commands.size < DriverLimits.OPERATIONS)
            if (command.op == Operation.SEND) {
                require(++sends <= DriverLimits.SEND_COUNT && b.size <= DriverLimits.SEND_BYTES * 2)
            }
            commands.add(command)
            ByteArray(0)
        }
    } catch (_: Exception) {
        failed = true
        null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        worker.executor.execute {
            if (handle != 0L) dispose(handle)
            handle = 0
        }
        worker.close()
    }

    companion object {
        init { System.loadLibrary("btremix_driver") }
        private val bootstrap = requireNotNull(QuickJsVm::class.java.getResourceAsStream("/driver-bootstrap.js"))
            .use { it.readBytes() }
    }
}
