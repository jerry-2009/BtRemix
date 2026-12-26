package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.definition.api.DEFAULT_TRANSPORT_CHANNEL
import com.Fusion.Btremix.definition.api.DefinitionProtocolFactory
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.PacketCodec
import com.Fusion.Btremix.protocol.api.PacketMatcherSpec
import com.Fusion.Btremix.protocol.api.ProtocolRuntime
import com.Fusion.Btremix.protocol.api.SessionIo
import com.Fusion.Btremix.protocol.api.SessionRequest
import com.Fusion.Btremix.protocol.api.SessionSubscription
import com.Fusion.Btremix.protocol.api.TransactionResult
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

internal class ChannelPipeline(
    val runtime: ProtocolRuntime,
    incoming: Flow<ByteArray>,
    val writeRaw: suspend (ByteArray) -> Unit,
    codec: PacketCodec,
    private val closeTransport: suspend () -> Unit = {},
    decodedPackets: Flow<Packet>? = null,
    channelName: String = DEFAULT_TRANSPORT_CHANNEL,
    val ready: CompletableDeferred<Unit>? = null,
) {
    val writeMutex = Mutex()
    // StreamTransport already multicasts frames. GATT without framing has one cold
    // notification subscription, so tap its bytes before attempting packet decoding.
    val frames = if (decodedPackets != null) incoming else null
    var tap: (suspend (ByteArray) -> Unit)? = null
    private val basePackets: Flow<Packet> = decodedPackets ?: incoming.mapNotNull { bytes ->
        tap?.invoke(bytes)
        runCatching { codec.decode(bytes) }.getOrNull()
    }
    val packets: Flow<Packet> = if (channelName == DEFAULT_TRANSPORT_CHANNEL) {
        basePackets
    } else {
        basePackets.map { packet -> if (packet.channel == channelName) packet else packet.copy(channel = channelName) }
    }

    suspend fun close() {
        runCatching { closeTransport() }
    }
}

/**
 * Definition-level implementation of the controlled Session I/O.
 *
 * Both adapters converge here after resolving their native endpoint (a characteristic or the raw
 * stream). Framing and transaction matching stay in the protocol runtime; script callers only see
 * logical transaction names and decoded packets.
 *
 * Declared channels may be attached lazily or detached during `DUAL` handoff while keeping packet
 * subscriptions intact via per-channel [ChannelSlot] flows.
 */
internal class DefinitionSessionIo(
    private val definition: LoadedDeviceDefinition,
    private val factory: DefinitionProtocolFactory,
    declaredChannels: Set<String>,
    initialChannels: Map<String, ChannelPipeline>,
    lifecycle: Flow<DeviceLifecycleState>,
    dispatcher: CoroutineDispatcher,
) : SessionIo {
    private val driverInput = Channel<Pair<String, ByteArray>>(capacity = 64)
    internal val driverFrames = driverInput.receiveAsFlow()
    internal var driver: ScriptDriverSessionBinder? = null

    private class ChannelSlot {
        val packetsFlow = MutableSharedFlow<Packet>(extraBufferCapacity = 64)
        @Volatile var pipeline: ChannelPipeline? = null
        @Volatile var forwardJob: Job? = null
    }

    constructor(
        definition: LoadedDeviceDefinition,
        factory: DefinitionProtocolFactory,
        channels: Map<String, ChannelPipeline>,
        lifecycle: Flow<DeviceLifecycleState>,
        dispatcher: CoroutineDispatcher,
    ) : this(
        definition = definition,
        factory = factory,
        declaredChannels = channels.keys,
        initialChannels = channels,
        lifecycle = lifecycle,
        dispatcher = dispatcher,
    )

    constructor(
        definition: LoadedDeviceDefinition,
        factory: DefinitionProtocolFactory,
        runtime: ProtocolRuntime,
        incoming: Flow<ByteArray>,
        lifecycle: Flow<DeviceLifecycleState>,
        writeRaw: suspend (ByteArray) -> Unit,
        dispatcher: CoroutineDispatcher,
        decodedPackets: Flow<Packet>? = null,
    ) : this(
        definition = definition,
        factory = factory,
        declaredChannels = setOf(DEFAULT_TRANSPORT_CHANNEL),
        initialChannels = mapOf(
            DEFAULT_TRANSPORT_CHANNEL to ChannelPipeline(
                runtime = runtime,
                incoming = incoming,
                writeRaw = writeRaw,
                codec = factory.packetCodec,
                decodedPackets = decodedPackets,
            ),
        ),
        lifecycle = lifecycle,
        dispatcher = dispatcher,
    )

    private val scope = CoroutineScope(
        SupervisorJob() + dispatcher + CoroutineName("DefinitionSessionIo:${definition.id}"),
    )
    private val slots = ConcurrentHashMap<String, ChannelSlot>().apply {
        (declaredChannels + initialChannels.keys).forEach { name ->
            put(name, ChannelSlot())
        }
    }
    private val jobs = Collections.synchronizedList(mutableListOf<Job>())
    private val closed = AtomicBoolean(false)

    override val endpoints: Set<String> = definition.protocol.transactions.keys.toSet()

    init {
        initialChannels.forEach { (name, pipeline) ->
            attachChannel(name, pipeline)
        }
        scope.launch {
            lifecycle.collect { state ->
                when (state) {
                    DeviceLifecycleState.Disconnecting,
                    DeviceLifecycleState.Disconnected,
                    is DeviceLifecycleState.Error,
                    -> close()
                    else -> Unit
                }
            }
        }
    }

    internal fun attachChannel(name: String, pipeline: ChannelPipeline) {
        if (closed.get()) return
        val slot = slots.computeIfAbsent(name) { ChannelSlot() }
        slot.forwardJob?.cancel()
        slot.pipeline = pipeline
        slot.forwardJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                if (definition.manifest.requiresDriver) {
                    val submit: suspend (ByteArray) -> Unit = { bytes -> driverInput.send(name to bytes.clone()) }
                    if (pipeline.frames == null) pipeline.tap = submit
                    else launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { pipeline.frames.collect(submit) }
                }
                pipeline.packets.collect { packet ->
                    slot.packetsFlow.emit(packet)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                pipeline.ready?.completeExceptionally(error)
            }
        }
    }

    internal suspend fun awaitChannelReady(channel: String) {
        slots[channel]?.pipeline?.ready?.await()
    }

    internal suspend fun awaitChannelsReady() {
        slots.values.forEach { slot -> slot.pipeline?.ready?.await() }
    }

    internal suspend fun detachChannel(name: String) {
        val slot = slots[name] ?: return
        val previous = slot.pipeline
        slot.pipeline = null
        slot.forwardJob?.cancel()
        slot.forwardJob = null
        previous?.close()
    }

    internal fun packets(channel: String = DEFAULT_TRANSPORT_CHANNEL): Flow<Packet> =
        slot(channel).packetsFlow.asSharedFlow()

    override suspend fun send(bytes: ByteArray) {
        send(bytes, DEFAULT_TRANSPORT_CHANNEL)
    }

    override suspend fun send(bytes: ByteArray, channel: String) {
        checkOpen()
        validateSize(bytes)
        val pipe = activePipeline(channel)
        pipe.writeMutex.withLock { pipe.writeRaw(bytes.clone()) }
    }

    override suspend fun send(request: SessionRequest) {
        checkOpen()
        val transaction = definition.protocol.transactions[request.endpoint]
            ?: throw IllegalArgumentException(
                "Unknown session endpoint '${request.endpoint}'; declared ${endpoints.sorted()}",
            )
        val pipe = activePipeline(transaction.channel)
        val declared = request.packet?.let { packet ->
            factory.transactionForPacket(request.endpoint, packet)
        } ?: factory.transaction(request.endpoint)
        pipe.writeMutex.withLock {
            pipe.runtime.send(request.packet ?: declared.request)
        }
    }

    override suspend fun request(request: SessionRequest): TransactionResult {
        checkOpen()
        val transaction = definition.protocol.transactions[request.endpoint]
            ?: throw IllegalArgumentException(
                "Unknown session endpoint '${request.endpoint}'; declared ${endpoints.sorted()}",
            )
        val pipe = activePipeline(transaction.channel)
        val declared = request.packet?.let { packet ->
            factory.transactionForPacket(request.endpoint, packet)
        } ?: factory.transaction(request.endpoint)
        val resolved = declared.copy(
            timeout = request.timeout ?: transaction.timeout,
            retries = request.retries ?: transaction.retries,
            matcherSpec = request.matcher ?: declared.matcherSpec,
        )
        return pipe.writeMutex.withLock { pipe.runtime.execute(resolved) }
    }

    override suspend fun waitFor(matcher: PacketMatcherSpec, timeout: Duration): Packet =
        waitFor(matcher, timeout, DEFAULT_TRANSPORT_CHANNEL)

    override suspend fun waitFor(matcher: PacketMatcherSpec, timeout: Duration, channel: String): Packet {
        checkOpen()
        require(!matcher.matchRequestSequence) {
            "waitFor cannot reference a request sequence"
        }
        val flow = packets(channel)
        return withTimeout(timeout) {
            flow.first { packet -> matcher.matches(packet, requestSequence = null) }
        }
    }

    override fun onFrame(
        matcher: PacketMatcherSpec,
        handler: suspend (Packet) -> Unit,
    ): SessionSubscription = onFrame(matcher, DEFAULT_TRANSPORT_CHANNEL, handler)

    override fun onFrame(
        matcher: PacketMatcherSpec,
        channel: String,
        handler: suspend (Packet) -> Unit,
    ): SessionSubscription {
        checkOpen()
        require(!matcher.matchRequestSequence) {
            "onFrame cannot reference a request sequence"
        }
        val flow = packets(channel)
        val cancelled = AtomicBoolean(false)
        val job = scope.launch {
            flow.collect { packet ->
                if (cancelled.get()) return@collect
                if (!matcher.matches(packet, requestSequence = null)) return@collect
                try {
                    handler(packet)
                } catch (cancelledError: CancellationException) {
                    throw cancelledError
                } catch (_: Throwable) {
                    // One bad event program must not terminate the session's frame fan-out.
                }
            }
        }
        jobs += job
        return SessionSubscription {
            if (cancelled.compareAndSet(false, true)) {
                job.cancel()
                jobs.remove(job)
            }
        }
    }

    override suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        driver?.close()
        driverInput.cancel()
        synchronized(jobs) {
            jobs.forEach(Job::cancel)
            jobs.clear()
        }
        val toClose = slots.values.mapNotNull { slot ->
            slot.forwardJob?.cancel()
            slot.forwardJob = null
            val p = slot.pipeline
            slot.pipeline = null
            p
        }
        scope.cancel()
        toClose.forEach { it.close() }
    }

    private fun slot(channel: String): ChannelSlot = slots[channel]
        ?: throw IllegalArgumentException(
            "Unknown transport channel '$channel'; declared ${slots.keys.sorted()}",
        )

    private fun activePipeline(channel: String): ChannelPipeline {
        val slot = slot(channel)
        return slot.pipeline
            ?: throw IllegalStateException("Transport channel '$channel' is not active")
    }

    private fun checkOpen() {
        check(!closed.get()) { "Session I/O is closed" }
    }

    private fun validateSize(bytes: ByteArray) {
        require(bytes.isNotEmpty()) { "Session send cannot be empty" }
        require(bytes.size <= MAX_SEND_BYTES) {
            "Session send is ${bytes.size} bytes; hard limit is $MAX_SEND_BYTES"
        }
    }

    private companion object {
        const val MAX_SEND_BYTES = 8192
    }
}
