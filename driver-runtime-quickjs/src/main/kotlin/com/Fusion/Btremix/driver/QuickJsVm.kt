package com.Fusion.Btremix.driver

import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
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
        return loadBundle(DriverLoadBundle(baseSource = source))
    }

    override suspend fun loadBundle(bundle: DriverLoadBundle): List<DriverCommand> {
        require(bundle.baseSource.size <= DriverLimits.SCRIPT_BYTES)
        require(bundle.configJson.size <= DriverLimits.CONFIG_BYTES)
        val overlay = bundle.overlaySource
        require(overlay == null || overlay.size <= DriverLimits.OVERLAY_BYTES)
        val baseCopy = bundle.baseSource.copyOf()
        val overlayCopy = overlay?.copyOf()
        val configText = bundle.configJson.decodeToString(throwOnInvalidSequence = true).ifBlank { "{}" }
        val configObj = JsonParser.parse(configText) as? JsonValue.Object
            ?: throw IllegalArgumentException("driver config must be a JSON object")
        val initConfigEvent = """{"kind":"__init_config","config":${JsonWriter.write(configObj)}}""".encodeToByteArray()

        return withContext(worker) {
            check(!closed.get() && !failed && handle == 0L)
            commands.clear()
            sends = 0
            total = 0
            handle = create(DriverLimits.HEAP)
            if (handle == 0L) throw DriverFailure("driver.oom")
            evaluate(0, bootstrap)
            evaluate(2, initConfigEvent)
            evaluate(1, baseCopy)
            if (overlayCopy != null) {
                evaluate(2, ENTER_OVERLAY_EVENT)
                evaluate(3, overlayCopy)
            }
            evaluate(2, FINISH_LOAD_EVENT)
            commands.toList()
        }
    }

    override suspend fun dispatch(event: ByteArray): List<DriverCommand> {
        require(event.size <= DriverLimits.MESSAGE_BYTES)
        val eventCopy = event.copyOf()
        return withContext(worker) {
            check(!closed.get() && !failed && handle != 0L)
            commands.clear()
            sends = 0
            total = 0
            evaluate(2, eventCopy)
            commands.toList()
        }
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
        private val ENTER_OVERLAY_EVENT = """{"kind":"__enter_overlay"}""".encodeToByteArray()
        private val FINISH_LOAD_EVENT = """{"kind":"__finish_load"}""".encodeToByteArray()
    }
}
