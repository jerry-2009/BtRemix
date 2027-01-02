package com.Fusion.Btremix.driver

import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import java.security.GeneralSecurityException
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
    private var fatalCode: String? = null
    private var recoverableCode: String? = null
    private var recoverableMessage: String? = null

    private external fun create(heap: Int): Long
    private external fun run(handle: Long, kind: Int, input: ByteArray, timeout: Int): Int
    private external fun runBinary(
        handle: Long,
        eventKind: Int,
        channel: ByteArray,
        payload: ByteArray,
        metaJson: ByteArray,
        timeout: Int,
    ): Int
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
            resetTurn()
            handle = create(DriverLimits.HEAP)
            if (handle == 0L) throw DriverFailure("driver.oom", "Driver memory limit exceeded", DriverFailureSeverity.FATAL)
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
            resetTurn()
            if (DriverEventWire.isEncoded(eventCopy)) {
                val decoded = DriverEventWire.decode(eventCopy)
                val metaJson = buildMetaJson(decoded).encodeToByteArray()
                val status = runBinary(
                    handle = handle,
                    eventKind = decoded.kind.code,
                    channel = decoded.channel.encodeToByteArray(),
                    payload = decoded.payload,
                    metaJson = metaJson,
                    timeout = DriverLimits.TIME_MS,
                )
                handleStatus(status)
            } else {
                evaluate(2, eventCopy)
            }
            commands.toList()
        }
    }

    private fun resetTurn() {
        commands.clear()
        sends = 0
        total = 0
        fatalCode = null
        recoverableCode = null
        recoverableMessage = null
    }

    private fun evaluate(kind: Int, data: ByteArray) {
        handleStatus(run(handle, kind, data, DriverLimits.TIME_MS))
    }

    private fun handleStatus(status: Int) {
        if (status == 0 && !failed) {
            recoverableCode = null
            recoverableMessage = null
            return
        }
        when {
            status == 1 -> {
                failed = true
                throw DriverFailure("driver.timeout", "Driver execution timed out", DriverFailureSeverity.FATAL)
            }
            status == 2 -> {
                failed = true
                throw DriverFailure("driver.oom", "Driver memory limit exceeded", DriverFailureSeverity.FATAL)
            }
            fatalCode != null -> {
                val code = fatalCode!!
                fatalCode = null
                failed = true
                throw DriverFailure(code, code, DriverFailureSeverity.FATAL)
            }
            recoverableCode != null && !failed -> {
                val code = recoverableCode!!
                val msg = recoverableMessage ?: code
                recoverableCode = null
                recoverableMessage = null
                throw DriverFailure(code, msg, DriverFailureSeverity.RECOVERABLE)
            }
            else -> {
                failed = true
                throw DriverFailure("driver.fault", "Driver execution fault", DriverFailureSeverity.FATAL)
            }
        }
    }

    @Suppress("unused") // called only from driver.c
    private fun takeRecoverableError(): String? = recoverableMessage

    @Suppress("unused") // called only from driver.c
    private fun invoke(op: ByteArray, a: ByteArray, b: ByteArray, c: ByteArray): ByteArray? = try {
        val name = op.decodeToString()
        val key = a.decodeToString()
        val value = b.decodeToString()
        val type = c.decodeToString()
        if (name.startsWith("crypto.")) {
            handleCryptoError {
                crypto.compute(name.removePrefix("crypto."), key, value, type).encodeToByteArray()
            }
        } else {
            val operation = parseOperation(name) ?: return null
            val addedSize = a.size + b.size + c.size + 20
            if (!checkQuota(operation, addedSize, isBinarySend = false, b.size)) return null
            commands.add(DriverCommand(operation, key, textValue = value, type = type))
            ByteArray(0)
        }
    } catch (e: Exception) {
        recordRecoverable("driver.invalid_arg", e.message)
        null
    }

    @Suppress("unused") // called only from driver.c
    private fun invokeBinary(op: ByteArray, a: ByteArray, b: ByteArray, c: ByteArray): ByteArray? = try {
        val name = op.decodeToString()
        if (name.startsWith("crypto.")) {
            val sub = name.removePrefix("crypto.")
            val options = if (sub == "randomBytes" || sub.startsWith("crc8") || sub.startsWith("crc16")) {
                c.decodeToString()
            } else {
                a.decodeToString()
            }
            val keyBytes = if (sub == "randomBytes" || sub.startsWith("crc8") || sub.startsWith("crc16")) {
                ByteArray(0)
            } else {
                c
            }
            handleCryptoError {
                crypto.computeBinary(sub, b, keyBytes, options)
            }
        } else {
            val key = a.decodeToString()
            val operation = parseOperation(name) ?: return null
            val type = if (operation == Operation.SET) "bytes" else c.decodeToString()
            val addedSize = a.size + b.size + c.size + 20
            if (!checkQuota(operation, addedSize, isBinarySend = true, b.size)) return null
            commands.add(DriverCommand(operation, key, type = type, rawBytes = b.copyOf()))
            ByteArray(0)
        }
    } catch (e: Exception) {
        recordRecoverable("driver.invalid_arg", e.message)
        null
    }

    private fun parseOperation(name: String): Operation? =
        Operation.entries.firstOrNull { it.name == name } ?: run {
            recordRecoverable("driver.invalid_arg", "unknown op: $name")
            null
        }

    private fun checkQuota(operation: Operation, addedSize: Int, isBinarySend: Boolean, payloadLen: Int): Boolean {
        total += addedSize
        if (total > DriverLimits.MESSAGE_BYTES || commands.size >= DriverLimits.OPERATIONS) {
            fatalCode = "driver.quota_exceeded"
            failed = true
            return false
        }
        if (operation == Operation.SEND) {
            val maxLen = if (isBinarySend) DriverLimits.SEND_BYTES else DriverLimits.SEND_BYTES * 2
            if (++sends > DriverLimits.SEND_COUNT || payloadLen > maxLen) {
                fatalCode = "driver.quota_exceeded"
                failed = true
                return false
            }
        }
        return true
    }

    private inline fun handleCryptoError(block: () -> ByteArray): ByteArray? = try {
        block()
    } catch (e: IllegalArgumentException) {
        recordRecoverable("driver.crypto_error", e.message)
        null
    } catch (e: GeneralSecurityException) {
        recordRecoverable("driver.crypto_error", e.message)
        null
    }

    private fun recordRecoverable(code: String, message: String?) {
        recoverableCode = code
        recoverableMessage = sanitize(message ?: code)
    }

    private fun sanitize(message: String?): String =
        message.orEmpty().replace('\r', ' ').replace('\n', ' ').trim().take(256).ifEmpty { "driver error" }

    private fun buildMetaJson(event: DriverBinaryEvent): String {
        val fields = linkedMapOf<String, JsonValue>()
        if (event.states.isNotEmpty()) {
            fields["state"] = wireMapToJson(event.states)
        }
        when (event.kind) {
            DriverEventKind.CONNECT -> if (event.text.isNotEmpty()) fields["name"] = JsonValue.StringValue(event.text)
            DriverEventKind.DISCONNECT -> if (event.text.isNotEmpty()) fields["reason"] = JsonValue.StringValue(event.text)
            DriverEventKind.TIMER -> fields["id"] = JsonValue.NumberValue(event.timerId.toString())
            DriverEventKind.ACTION -> {
                fields["id"] = JsonValue.StringValue(event.id)
                fields["token"] = JsonValue.StringValue(event.token)
                fields["params"] = wireMapToJson(event.params)
            }
            DriverEventKind.BYTES -> Unit
        }
        return JsonWriter.write(JsonValue.Object(fields))
    }

    private fun wireMapToJson(map: Map<String, DriverWireValue>): JsonValue.Object {
        val out = LinkedHashMap<String, JsonValue>(map.size)
        for ((k, v) in map) {
            out[k] = when (v) {
                is DriverWireValue.Bool -> JsonValue.BooleanValue(v.value)
                is DriverWireValue.Int32 -> JsonValue.NumberValue(v.value.toString())
                is DriverWireValue.Int64 -> JsonValue.NumberValue(v.value.toString())
                is DriverWireValue.Float64 -> JsonValue.NumberValue(v.value.toString())
                is DriverWireValue.Text -> JsonValue.StringValue(v.value)
                is DriverWireValue.Bytes -> JsonValue.Object(linkedMapOf("hex" to JsonValue.StringValue(v.value.toHexString())))
            }
        }
        return JsonValue.Object(out)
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
