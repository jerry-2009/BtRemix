package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.GattByteStream
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.classic.api.RfcommConnection
import com.Fusion.Btremix.core.classic.api.RfcommTarget
import com.Fusion.Btremix.core.l2cap.api.L2capConnection
import com.Fusion.Btremix.core.l2cap.api.L2capTarget
import com.Fusion.Btremix.core.transport.api.ByteStream
import com.Fusion.Btremix.core.transport.api.TransportState
import com.Fusion.Btremix.definition.api.DEFAULT_TRANSPORT_CHANNEL
import com.Fusion.Btremix.definition.api.DualLifecycleMode
import com.Fusion.Btremix.definition.api.InitializationPhase
import com.Fusion.Btremix.definition.api.InitializationStepDefinition
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.TransportChannelDefinition
import com.Fusion.Btremix.definition.api.TransportDefinition
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.definition.packages.PackageDriver
import com.Fusion.Btremix.driver.DriverLoadBundle
import com.Fusion.Btremix.driver.DriverTrustDomain
import com.Fusion.Btremix.driver.DriverVmFactory
import com.Fusion.Btremix.driver.DriverFailure
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.CompositeProtocolSession
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.DeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceSession
import com.Fusion.Btremix.device.runtime.InitializationDiagnostic
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.device.runtime.RuntimeError
import com.Fusion.Btremix.device.runtime.StateSource
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.device.runtime.StreamDeviceSession
import com.Fusion.Btremix.protocol.api.DefaultProtocolRuntime
import com.Fusion.Btremix.protocol.api.PacketCodec
import com.Fusion.Btremix.protocol.api.ProtocolRuntime
import com.Fusion.Btremix.protocol.api.ProtocolTransport
import com.Fusion.Btremix.protocol.api.SessionFrameTransformHolder
import com.Fusion.Btremix.protocol.api.SessionIo
import com.Fusion.Btremix.protocol.api.SessionRequest
import com.Fusion.Btremix.protocol.api.SimplePacketCodec
import com.Fusion.Btremix.protocol.api.StreamCodecRegistry
import com.Fusion.Btremix.protocol.api.TogglingSequenceGenerator
import com.Fusion.Btremix.protocol.api.TransactionResult
import com.Fusion.Btremix.protocol.api.TransformingPacketCodec
import com.Fusion.Btremix.protocol.extension.ExtensionValue
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.protocol.stream.StreamTransport
import com.Fusion.Btremix.scripting.api.DefaultScriptDriver
import com.Fusion.Btremix.scripting.runtime.bindScripts
import com.Fusion.Btremix.scripting.runtime.bindStreamScripts
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.withContext

/** Opened transport handle supplied to [DefinitionSessionFactory.openDual] for one channel. */
sealed interface OpenedChannelTransport {
    data class Gatt(val session: DeviceSession) : OpenedChannelTransport
    data class Stream(
        val stream: ByteStream,
        val state: StateFlow<TransportState>,
    ) : OpenedChannelTransport
}

/** Runtime overrides resolved from bootstrap state before opening the handoff primary channel. */
data class DynamicChannelTarget(
    val rfcommServiceUuid: UUID? = null,
    val rfcommChannel: Int? = null,
    val l2capPsm: Int? = null,
)

/** Opens one named channel for a `TransportType.DUAL` definition. */
fun interface DualChannelConnector {
    suspend fun open(
        channelName: String,
        channel: TransportChannelDefinition,
        overrides: DynamicChannelTarget,
    ): OpenedChannelTransport
}

/** Raised when a Definition could not be attached to an otherwise connected session. */
class DefinitionSessionException(
    val definitionId: String,
    val error: RuntimeError,
    cause: Throwable? = null,
) : IllegalStateException("${error.code}: ${error.message}", cause)

/** Implemented by sessions bound to a [LoadedDeviceDefinition] by [DefinitionSessionFactory]. */
interface DefinitionBoundSession : ProtocolSession {
    val definition: LoadedDeviceDefinition
}

/** Resolved base and optional overlay scripts attached to a device definition. */
data class ResolvedDriverBundle(
    val base: PackageDriver,
    val overlay: PackageDriver? = null,
    val trustDomain: DriverTrustDomain? = null,
)

/**
 * Opens a runtime session and wires a Definition while keeping protocol-controlled initialization
 * between `Initializing` and `Ready`.
 */
class DefinitionSessionFactory(
    private val runtime: DeviceRuntime = DefaultDeviceRuntime(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: Clock = Clock.systemUTC(),
    private val extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
    private val driverFactory: DriverVmFactory? = null,
    private val resolveDriver: (LoadedDeviceDefinition) -> PackageDriver? = { null },
    private val driverInitTimeoutMs: Long = 10_000,
    private val resolveDriverBundle: ((LoadedDeviceDefinition) -> ResolvedDriverBundle?)? = null,
) {
    suspend fun open(
        device: BleDevice,
        connection: BleConnection,
        definition: LoadedDeviceDefinition,
    ): DeviceSession = attach(
        runtime.openForDefinitionBinding(device, connection),
        definition,
    )

    /**
     * Attaches to an existing GATT session. Sessions opened with a ready lifecycle keep the existing
     * v1-v4 behavior; new required steps still fail closed if they cannot complete.
     */
    suspend fun attach(session: DeviceSession, definition: LoadedDeviceDefinition): DeviceSession {
        var bindings: DefinitionBindings? = null
        var triggers: TriggerRuntime? = null
        var sessionIo: DefinitionSessionIo? = null
        var protocolExtensions: ProtocolExtensionSession? = null
        val transformHolder = SessionFrameTransformHolder()
        try {
            seedStates(session, definition)
            session.beginInitialization()
            val transport = definition.protocol.transport
            if (transport != null) {
                val requestedMtu = listOfNotNull(
                    transport.mtu,
                    transport.channels.values.mapNotNull { it.mtu }.maxOrNull(),
                ).maxOrNull()
                if (requestedMtu != null) {
                    try {
                        session.requestMtu(requestedMtu)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        // Fail-open: keep default ATT MTU (23) when peer or stack rejects MTU negotiation.
                    }
                }
                val channels = buildGattChannels(session, definition, transport, transformHolder)
                sessionIo = DefinitionSessionIo(
                    definition = definition,
                    factory = definition.protocolFactory(),
                    channels = channels,
                    lifecycle = session.lifecycle,
                    dispatcher = dispatcher,
                )
                sessionIo.awaitChannelsReady()
            }
            protocolExtensions = sessionIo?.let { io ->
                ProtocolExtensionSession(
                    definition = definition,
                    registry = extensionRegistry,
                    sessionIo = io,
                    deviceHints = deviceHintsFor(session.device),
                    onFrameTransform = transformHolder::install,
                )
            }
            val driver = session.bindScripts(definition, sessionIo, protocolExtensions)
            val gattBindings = DefinitionBindings(
                session = session,
                definition = definition,
                sessionIo = sessionIo,
                dispatcher = dispatcher,
            )
            bindings = gattBindings
            gattBindings.start()
            val runtimeTriggers = sessionIo?.let { io ->
                TriggerRuntime(session, definition, io, driver)
            }
            triggers = runtimeTriggers
            runtimeTriggers?.start()
            runInitialization(session, definition, sessionIo, driver)
            bindDriver(session, definition, sessionIo)
            session.markReady()
            requireReady(session)
            gattBindings.startLegacyInitialization()
            return BoundDefinitionSession(
                session,
                definition,
                gattBindings,
                triggers,
                protocolExtensions,
                sessionIo,
                transformHolder,
            )
        } catch (cancelled: CancellationException) {
            triggers?.close()
            bindings?.close()
            protocolExtensions?.close()
            sessionIo?.close()
            transformHolder.close()
            closeQuietly(session)
            throw cancelled
        } catch (error: Throwable) {
            triggers?.close()
            bindings?.close()
            protocolExtensions?.close()
            sessionIo?.close()
            transformHolder.close()
            closeQuietly(session)
            val runtimeError = (error as? RequiredInitializationException)?.error
                ?: (error as? DriverFailure)?.let { RuntimeError.DriverFailed(it.code, it.message ?: it.code) }
                ?: RuntimeError.DefinitionBindingFailed(
                    definitionId = definition.id,
                    message = error.message ?: "Failed to attach definition '${definition.id}'",
                    cause = error,
                )
            throw DefinitionSessionException(definition.id, runtimeError, error)
        }
    }

    /** Opens a classic-Bluetooth stream, wires JSON programs, then completes initialization. */
    suspend fun openStream(
        device: BleDevice,
        connection: RfcommConnection,
        definition: LoadedDeviceDefinition,
    ): ProtocolSession {
        val framing = definition.protocol.framing
        val codec = definition.streamCodec(framing)
        val transformHolder = SessionFrameTransformHolder()
        val session = StreamDeviceSession(
            device = device,
            connection = connection,
            codec = codec,
            clock = clock,
            dispatcher = dispatcher,
            reassembly = framing?.reassembly,
            transformHolder = transformHolder,
        )
        return attachStream(session, definition, transformHolder)
    }

    /** Opens an L2CAP CoC stream, wires JSON programs, then completes initialization. */
    suspend fun openStream(
        device: BleDevice,
        connection: L2capConnection,
        definition: LoadedDeviceDefinition,
    ): ProtocolSession {
        val framing = definition.protocol.framing
        val codec = definition.streamCodec(framing)
        val transformHolder = SessionFrameTransformHolder()
        val session = StreamDeviceSession(
            device = device,
            connection = connection,
            codec = codec,
            clock = clock,
            dispatcher = dispatcher,
            reassembly = framing?.reassembly,
            transformHolder = transformHolder,
        )
        return attachStream(session, definition, transformHolder)
    }

    /** Opens a multi-transport `TransportType.DUAL` session (`CONCURRENT` or `HANDOFF`). */
    suspend fun openDual(
        device: BleDevice,
        definition: LoadedDeviceDefinition,
        connector: DualChannelConnector,
    ): ProtocolSession {
        val transport = requireNotNull(definition.protocol.transport) {
            "Definition '${definition.id}' has no protocol.transport"
        }
        require(transport.type == TransportType.DUAL) {
            "Definition '${definition.id}' transport type must be DUAL, got ${transport.type}"
        }
        val compositeSession = CompositeProtocolSession(device, clock, dispatcher)
        var bindings: StreamDefinitionBindings? = null
        var triggers: TriggerRuntime? = null
        var sessionIo: DefinitionSessionIo? = null
        var protocolExtensions: ProtocolExtensionSession? = null
        val transformHolder = SessionFrameTransformHolder()
        val ownedGattSessions = mutableSetOf<DeviceSession>()
        try {
            seedStates(compositeSession, definition)
            compositeSession.initializeForBinding()
            compositeSession.beginInitialization()

            val io = DefinitionSessionIo(
                definition = definition,
                factory = definition.protocolFactory(),
                declaredChannels = transport.channels.keys,
                initialChannels = emptyMap(),
                lifecycle = compositeSession.lifecycle,
                dispatcher = dispatcher,
            )
            sessionIo = io
            protocolExtensions = ProtocolExtensionSession(
                definition = definition,
                registry = extensionRegistry,
                sessionIo = io,
                deviceHints = deviceHintsFor(device),
                onFrameTransform = transformHolder::install,
            )
            val driver = compositeSession.bindStreamScripts(definition, io, protocolExtensions)
            val streamBindings = StreamDefinitionBindings(compositeSession, definition, io, dispatcher)
            bindings = streamBindings
            streamBindings.start()
            val runtimeTriggers = TriggerRuntime(compositeSession, definition, io, driver)
            triggers = runtimeTriggers
            runtimeTriggers.start()

            suspend fun openAndAttachChannel(
                channelName: String,
                channelDef: TransportChannelDefinition,
                required: Boolean,
                overrides: DynamicChannelTarget = DynamicChannelTarget(),
            ) {
                val opened = connector.open(channelName, channelDef, overrides)
                val pipeline = try {
                    buildDualChannelPipeline(
                        channelName = channelName,
                        channelDef = channelDef,
                        opened = opened,
                        transport = transport,
                        definition = definition,
                        transformHolder = transformHolder,
                    )
                } catch (error: Throwable) {
                    when (opened) {
                        is OpenedChannelTransport.Gatt -> {
                            if (opened.session !in ownedGattSessions) {
                                withContext(NonCancellable) { runCatching { opened.session.close() } }
                            }
                        }
                        is OpenedChannelTransport.Stream -> {
                            withContext(NonCancellable) { runCatching { opened.stream.close() } }
                        }
                    }
                    throw error
                }
                when (opened) {
                    is OpenedChannelTransport.Gatt -> {
                        val owns = ownedGattSessions.add(opened.session)
                        compositeSession.attachGattLeg(channelName, required, opened.session, ownsSession = owns)
                    }
                    is OpenedChannelTransport.Stream -> {
                        compositeSession.attachStreamLeg(channelName, required, opened.state) {
                            opened.stream.close()
                        }
                    }
                }
                io.attachChannel(channelName, pipeline)
                io.awaitChannelReady(channelName)
            }

            val dualMode = transport.dualMode ?: DualLifecycleMode.CONCURRENT
            when (dualMode) {
                DualLifecycleMode.CONCURRENT -> {
                    val requiredSet = transport.requiredChannels.ifEmpty { transport.channels.keys }
                    transport.channels.forEach { (name, channelDef) ->
                        openAndAttachChannel(name, channelDef, required = name in requiredSet)
                    }
                    runInitialization(
                        compositeSession,
                        definition,
                        io,
                        driver,
                        definition.protocol.initialization,
                    )
                }
                DualLifecycleMode.HANDOFF -> {
                    val bootstrapName = requireNotNull(transport.bootstrapChannel) {
                        "DUAL HANDOFF requires 'bootstrapChannel'"
                    }
                    val primaryName = requireNotNull(transport.primaryChannel) {
                        "DUAL HANDOFF requires 'primaryChannel'"
                    }
                    val bootstrapDef = requireNotNull(transport.channels[bootstrapName]) {
                        "Unknown bootstrapChannel '$bootstrapName'"
                    }
                    val primaryDef = requireNotNull(transport.channels[primaryName]) {
                        "Unknown primaryChannel '$primaryName'"
                    }

                    openAndAttachChannel(bootstrapName, bootstrapDef, required = true)
                    val bootstrapSteps = definition.protocol.initialization.filter {
                        it.phase == InitializationPhase.BOOTSTRAP
                    }
                    runInitialization(compositeSession, definition, io, driver, bootstrapSteps)

                    val overrides = resolveDynamicChannelTarget(compositeSession, primaryDef)
                    openAndAttachChannel(primaryName, primaryDef, required = true, overrides = overrides)

                    if (transport.closeBootstrapOnHandoff) {
                        val sharedGattSession = (bootstrapDef.type == TransportType.GATT && primaryDef.type == TransportType.GATT)
                        // Stop supervision first. Closing a stream pipeline also disconnects its
                        // underlying transport and would otherwise tear down the new primary.
                        compositeSession.detachLeg(
                            bootstrapName,
                            close = bootstrapDef.type == TransportType.GATT && !sharedGattSession,
                        )
                        io.detachChannel(bootstrapName)
                    }
                    val primarySteps = definition.protocol.initialization.filter {
                        it.phase == InitializationPhase.PRIMARY
                    }
                    runInitialization(compositeSession, definition, io, driver, primarySteps)
                }
            }

            bindDriver(compositeSession, definition, io)
            compositeSession.markReady()
            requireReady(compositeSession)
            streamBindings.startLegacyInitialization()
            return BoundCompositeSession(
                compositeSession,
                definition,
                streamBindings,
                triggers,
                protocolExtensions,
                io,
                transformHolder,
            )
        } catch (cancelled: CancellationException) {
            triggers?.close()
            bindings?.close()
            protocolExtensions?.close()
            sessionIo?.close()
            transformHolder.close()
            closeQuietly(compositeSession)
            throw cancelled
        } catch (error: Throwable) {
            triggers?.close()
            bindings?.close()
            protocolExtensions?.close()
            sessionIo?.close()
            transformHolder.close()
            closeQuietly(compositeSession)
            val runtimeError = (error as? RequiredInitializationException)?.error
                ?: (error as? DriverFailure)?.let { RuntimeError.DriverFailed(it.code, it.message ?: it.code) }
                ?: RuntimeError.DefinitionBindingFailed(
                    definitionId = definition.id,
                    message = error.message ?: "Failed to attach dual definition '${definition.id}'",
                    cause = error,
                )
            throw DefinitionSessionException(definition.id, runtimeError, error)
        }
    }

    private suspend fun attachStream(
        session: StreamDeviceSession,
        definition: LoadedDeviceDefinition,
        transformHolder: SessionFrameTransformHolder = SessionFrameTransformHolder(),
    ): ProtocolSession {
        var bindings: StreamDefinitionBindings? = null
        var triggers: TriggerRuntime? = null
        var sessionIo: DefinitionSessionIo? = null
        var protocolExtensions: ProtocolExtensionSession? = null
        try {
            seedStates(session, definition)
            session.initializeForBinding()
            session.beginInitialization()
            val factory = definition.protocolFactory()
            val transformingEncoder = TransformingPacketCodec(factory.packetCodec, transformHolder)
            val protocolRuntime = DefaultProtocolRuntime(
                transport = session.transport,
                packetEncoder = transformingEncoder,
                packetDecoder = factory.packetCodec,
                sequenceGenerator = definition.protocol.framing?.sequence?.createGenerator()
                    ?: TogglingSequenceGenerator(),
            )
            val io = DefinitionSessionIo(
                definition = definition,
                factory = factory,
                runtime = protocolRuntime,
                incoming = session.transport.frames(),
                lifecycle = session.lifecycle,
                writeRaw = session.transport::write,
                dispatcher = dispatcher,
                decodedPackets = session.transport.packets(),
            )
            sessionIo = io
            protocolExtensions = ProtocolExtensionSession(
                definition = definition,
                registry = extensionRegistry,
                sessionIo = io,
                deviceHints = deviceHintsFor(session.device),
                onFrameTransform = transformHolder::install,
            )
            val driver = session.bindStreamScripts(definition, io, protocolExtensions)
            val streamBindings = StreamDefinitionBindings(session, definition, io, dispatcher)
            bindings = streamBindings
            streamBindings.start()
            val runtimeTriggers = TriggerRuntime(session, definition, io, driver)
            triggers = runtimeTriggers
            runtimeTriggers.start()
            runInitialization(session, definition, io, driver)
            bindDriver(session, definition, sessionIo)
            session.markReady()
            requireReady(session)
            streamBindings.startLegacyInitialization()
            return BoundStreamSession(
                session,
                definition,
                streamBindings,
                triggers,
                protocolExtensions,
                io,
                transformHolder,
            )
        } catch (cancelled: CancellationException) {
            triggers?.close()
            bindings?.close()
            protocolExtensions?.close()
            sessionIo?.close()
            transformHolder.close()
            closeQuietly(session)
            throw cancelled
        } catch (error: Throwable) {
            triggers?.close()
            bindings?.close()
            protocolExtensions?.close()
            sessionIo?.close()
            transformHolder.close()
            closeQuietly(session)
            val runtimeError = (error as? RequiredInitializationException)?.error
                ?: (error as? DriverFailure)?.let { RuntimeError.DriverFailed(it.code, it.message ?: it.code) }
                ?: RuntimeError.DefinitionBindingFailed(
                    definitionId = definition.id,
                    message = error.message ?: "Failed to attach definition '${definition.id}'",
                    cause = error,
                )
            throw DefinitionSessionException(definition.id, runtimeError, error)
        }
    }

    private suspend fun bindDriver(
        session: ProtocolSession,
        definition: LoadedDeviceDefinition,
        io: DefinitionSessionIo?,
    ) {
        if (!definition.manifest.requiresDriver) return
        val resolved = resolveDriverBundle?.invoke(definition)
            ?: resolveDriver(definition)?.let { ResolvedDriverBundle(base = it) }
        if (driverFactory == null || resolved == null || io == null) {
            throw DriverFailure("driver.fault", "Verified package driver or runtime unavailable")
        }
        val configBytes = definition.driverRef?.config
            ?.let { JsonWriter.write(it).encodeToByteArray() }
            ?: "{}".encodeToByteArray()
        val bundle = DriverLoadBundle(
            baseSource = resolved.base.bytes,
            configJson = configBytes,
            overlaySource = resolved.overlay?.bytes,
        )
        val trustDomain = resolved.trustDomain ?: DriverTrustDomain.Isolated(definition.id)
        val binder = ScriptDriverSessionBinder(session, definition, io, driverFactory, dispatcher, trustDomain)
        io.driver = binder
        binder.start(bundle, driverInitTimeoutMs)
    }

    private suspend fun runInitialization(
        session: ProtocolSession,
        definition: LoadedDeviceDefinition,
        sessionIo: SessionIo?,
        driver: DefaultScriptDriver,
        steps: List<InitializationStepDefinition> = definition.protocol.initialization,
    ) {
        steps.forEachIndexed { index, step ->
            requireTransportAlive(session)
            val failure: Throwable? = try {
                executeInitializationStep(session, definition, sessionIo, driver, step)
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                error
            }
            if (failure != null) {
                requireTransportAlive(session)
                val error = RuntimeError.InitializationFailed(
                    "Initialization step $index (${step.label}) failed: ${failure.message ?: failure::class.simpleName}",
                )
                if (step.required) {
                    session.failInitialization(error)
                    throw RequiredInitializationException(error)
                }
                session.recordInitializationFailure(InitializationDiagnostic(step.label, false, error))
            }
        }
        requireTransportAlive(session)
    }

    private fun requireTransportAlive(session: ProtocolSession) {
        when (val lc = session.lifecycle.value) {
            DeviceLifecycleState.Disconnected,
            DeviceLifecycleState.Disconnecting,
            is DeviceLifecycleState.Error,
            -> {
                val error = (lc as? DeviceLifecycleState.Error)?.error
                    ?: RuntimeError.ConnectionFailed("Transport disconnected during initialization")
                throw RequiredInitializationException(error)
            }
            else -> Unit
        }
    }

    private fun requireReady(session: ProtocolSession) {
        val settled = session.lifecycle.value
        if (settled != DeviceLifecycleState.Ready) {
            val error = (settled as? DeviceLifecycleState.Error)?.error
                ?: RuntimeError.ConnectionFailed("Session failed to reach Ready (lifecycle=$settled)")
            throw RequiredInitializationException(error)
        }
    }

    private suspend fun executeInitializationStep(
        session: ProtocolSession,
        definition: LoadedDeviceDefinition,
        sessionIo: SessionIo?,
        driver: DefaultScriptDriver,
        step: InitializationStepDefinition,
    ) {
        val stepTransaction = step.transaction
        val stepAction = step.action
        val stepProgram = step.program
        when {
            stepTransaction != null -> {
                val result = requireNotNull(sessionIo) {
                    "Initialization transaction '$stepTransaction' requires protocol.transport"
                }.request(SessionRequest(stepTransaction))
                if (result is TransactionResult.Failure) throw result.errorException()
            }
            stepAction != null -> {
                val action = requireNotNull(definition.actions[stepAction]) {
                    "Unknown initialization action '$stepAction'"
                }
                val program = requireNotNull(action.script) {
                    "Initialization action '$stepAction' must use a JSON program"
                }
                val result = driver.execute(program, DeviceAction(action.id))
                if (result is ActionResult.Failure) throw result.errorException()
            }
            stepProgram != null -> {
                val result = driver.execute(stepProgram, DeviceAction("initialization"))
                if (result is ActionResult.Failure) throw result.errorException()
            }
        }
    }

    private suspend fun seedStates(session: ProtocolSession, definition: LoadedDeviceDefinition) {
        definition.states.forEach { (key, model) ->
            val default = model.defaultValue ?: return@forEach
            session.state.set(key, default, StateSource.INITIAL)
        }
    }

    private suspend fun buildGattChannels(
        session: DeviceSession,
        definition: LoadedDeviceDefinition,
        transport: TransportDefinition,
        transformHolder: SessionFrameTransformHolder,
    ): Map<String, ChannelPipeline> {
        val pipelines = linkedMapOf<String, ChannelPipeline>()
        try {
            val defaultWriteUuid = transport.writeCharacteristic ?: transport.characteristic
            val defaultNotifyUuid = transport.notifyCharacteristic ?: transport.characteristic
            if (defaultWriteUuid != null || defaultNotifyUuid != null || transport.channels.isEmpty()) {
                pipelines[DEFAULT_TRANSPORT_CHANNEL] = buildGattChannelPipeline(
                    channelName = DEFAULT_TRANSPORT_CHANNEL,
                    session = session,
                    definition = definition,
                    service = transport.service,
                    writeCharacteristic = defaultWriteUuid,
                    notifyCharacteristic = defaultNotifyUuid,
                    withResponse = transport.withResponse,
                    maxWriteChunkBytes = transport.maxWriteChunkBytes,
                    transformHolder = transformHolder,
                )
            }
            transport.channels.forEach { (name, channel) ->
                val writeUuid = channel.writeCharacteristic ?: channel.characteristic
                val notifyUuid = channel.notifyCharacteristic ?: channel.characteristic
                pipelines[name] = buildGattChannelPipeline(
                    channelName = name,
                    session = session,
                    definition = definition,
                    service = channel.service ?: transport.service,
                    writeCharacteristic = writeUuid,
                    notifyCharacteristic = notifyUuid,
                    withResponse = channel.withResponse ?: transport.withResponse,
                    maxWriteChunkBytes = channel.maxWriteChunkBytes ?: transport.maxWriteChunkBytes,
                    transformHolder = transformHolder,
                )
            }
            return pipelines
        } catch (error: Throwable) {
            pipelines.values.forEach { it.close() }
            throw error
        }
    }

    private fun buildGattChannelPipeline(
        channelName: String,
        session: DeviceSession,
        definition: LoadedDeviceDefinition,
        service: String,
        writeCharacteristic: String?,
        notifyCharacteristic: String?,
        withResponse: Boolean,
        maxWriteChunkBytes: Int?,
        transformHolder: SessionFrameTransformHolder,
    ): ChannelPipeline {
        val writeChar = writeCharacteristic?.let { findCharacteristic(session, service, it) }
        val notifyChar = notifyCharacteristic?.let { findCharacteristic(session, service, it) }
        if (writeChar == null && notifyChar == null) {
            throw IllegalArgumentException("GATT channel '$channelName' requires at least one characteristic")
        }
        val factory = definition.protocolFactory()
        val transformingCodec = TransformingPacketCodec(factory.packetCodec, transformHolder, channelName)
        val framing = definition.protocol.framing
        val (notifyFlow, subscribed) = subscribedNotifications(session, notifyChar)
        return if (framing != null) {
            val streamCodec = StreamCodecRegistry.create(framing.codec, framing.toSpec())
                ?: error("Unknown framing codec '${framing.codec}'")
            val stream = GattByteStream(
                writeChunk = { chunk ->
                    val target = requireNotNull(writeChar) {
                        "GATT channel '$channelName' has no write characteristic"
                    }
                    session.write(target, chunk, withResponse)
                },
                incoming = { notifyFlow },
                maxPayloadBytes = {
                    val attPayload = (session.mtu.value - GattByteStream.ATT_HEADER_BYTES).coerceAtLeast(1)
                    maxWriteChunkBytes?.let { minOf(attPayload, it) } ?: attPayload
                },
            )
            val streamTransport = StreamTransport(
                stream = stream,
                codec = streamCodec,
                dispatcher = dispatcher,
                reassembly = framing.reassembly,
                transformHolder = transformHolder,
                channelName = channelName,
            )
            val protocolRuntime = DefaultProtocolRuntime(
                transport = streamTransport,
                packetEncoder = transformingCodec,
                packetDecoder = factory.packetCodec,
                sequenceGenerator = framing.sequence?.createGenerator() ?: TogglingSequenceGenerator(),
            )
            ChannelPipeline(
                runtime = protocolRuntime,
                incoming = streamTransport.frames(),
                writeRaw = streamTransport::write,
                codec = factory.packetCodec,
                closeTransport = streamTransport::close,
                decodedPackets = streamTransport.packets(),
                channelName = channelName,
                ready = subscribed,
            )
        } else {
            val protocolTransport = GattProtocolTransport(
                session = session,
                writeCharacteristic = writeChar,
                notifyCharacteristic = notifyChar,
                withResponse = withResponse,
            )
            val protocolRuntime = DefaultProtocolRuntime(
                transport = protocolTransport,
                packetEncoder = transformingCodec,
                packetDecoder = transformingCodec,
            )
            ChannelPipeline(
                runtime = protocolRuntime,
                incoming = notifyFlow,
                writeRaw = { bytes ->
                    val target = requireNotNull(writeChar) {
                        "GATT channel '$channelName' has no write characteristic"
                    }
                    session.write(target, bytes, withResponse)
                },
                codec = transformingCodec,
                channelName = channelName,
                ready = subscribed,
            )
        }
    }

    private suspend fun buildDualChannelPipeline(
        channelName: String,
        channelDef: TransportChannelDefinition,
        opened: OpenedChannelTransport,
        transport: TransportDefinition,
        definition: LoadedDeviceDefinition,
        transformHolder: SessionFrameTransformHolder,
    ): ChannelPipeline {
        val factory = definition.protocolFactory()
        val framing = channelDef.framing ?: definition.protocol.framing
        return when (opened) {
            is OpenedChannelTransport.Gatt -> {
                channelDef.mtu?.let { requestedMtu ->
                    try {
                        opened.session.requestMtu(requestedMtu)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        // Fail-open on ATT MTU negotiation rejection.
                    }
                }
                val service = channelDef.service ?: transport.service
                val writeUuid = channelDef.writeCharacteristic ?: channelDef.characteristic
                val notifyUuid = channelDef.notifyCharacteristic ?: channelDef.characteristic
                val writeChar = writeUuid?.let { findCharacteristic(opened.session, service, it) }
                val notifyChar = notifyUuid?.let { findCharacteristic(opened.session, service, it) }
                if (writeChar == null && notifyChar == null) {
                    throw IllegalArgumentException("GATT channel '$channelName' requires at least one characteristic")
                }
                val withResponse = channelDef.withResponse ?: transport.withResponse
                val maxWriteChunkBytes = channelDef.maxWriteChunkBytes ?: transport.maxWriteChunkBytes
                val (notifyFlow, subscribed) = subscribedNotifications(opened.session, notifyChar)
                val channelFraming = channelDef.framing
                if (channelFraming != null) {
                    val streamCodec = StreamCodecRegistry.create(channelFraming.codec, channelFraming.toSpec())
                        ?: error("Unknown framing codec '${channelFraming.codec}'")
                    val transformingCodec = TransformingPacketCodec(streamCodec, transformHolder, channelName)
                    val stream = GattByteStream(
                        writeChunk = { chunk ->
                            val target = requireNotNull(writeChar) {
                                "GATT channel '$channelName' has no write characteristic"
                            }
                            opened.session.write(target, chunk, withResponse)
                        },
                        incoming = { notifyFlow },
                        maxPayloadBytes = {
                            val attPayload = (opened.session.mtu.value - GattByteStream.ATT_HEADER_BYTES).coerceAtLeast(1)
                            maxWriteChunkBytes?.let { minOf(attPayload, it) } ?: attPayload
                        },
                    )
                    val streamTransport = StreamTransport(
                        stream = stream,
                        codec = streamCodec,
                        dispatcher = dispatcher,
                        reassembly = channelFraming.reassembly,
                        transformHolder = transformHolder,
                        channelName = channelName,
                    )
                    val protocolRuntime = DefaultProtocolRuntime(
                        transport = streamTransport,
                        packetEncoder = transformingCodec,
                        packetDecoder = streamCodec,
                        sequenceGenerator = channelFraming.sequence?.createGenerator() ?: TogglingSequenceGenerator(),
                    )
                    ChannelPipeline(
                        runtime = protocolRuntime,
                        incoming = streamTransport.frames(),
                        writeRaw = streamTransport::write,
                        codec = streamCodec,
                        closeTransport = streamTransport::close,
                        decodedPackets = streamTransport.packets(),
                        channelName = channelName,
                        ready = subscribed,
                    )
                } else {
                    val basePacketCodec: PacketCodec = SimplePacketCodec(definition.protocol.packet.includesSequence)
                    val transformingCodec = TransformingPacketCodec(basePacketCodec, transformHolder, channelName)
                    val protocolTransport = GattProtocolTransport(
                        session = opened.session,
                        writeCharacteristic = writeChar,
                        notifyCharacteristic = notifyChar,
                        withResponse = withResponse,
                    )
                    val protocolRuntime = DefaultProtocolRuntime(
                        transport = protocolTransport,
                        packetEncoder = transformingCodec,
                        packetDecoder = transformingCodec,
                    )
                    ChannelPipeline(
                        runtime = protocolRuntime,
                        incoming = notifyFlow,
                        writeRaw = { bytes ->
                            val target = requireNotNull(writeChar) {
                                "GATT channel '$channelName' has no write characteristic"
                            }
                            opened.session.write(target, bytes, withResponse)
                        },
                        codec = transformingCodec,
                        channelName = channelName,
                        ready = subscribed,
                    )
                }
            }
            is OpenedChannelTransport.Stream -> {
                val streamCodec = definition.streamCodec(framing)
                val transformingCodec = TransformingPacketCodec(streamCodec, transformHolder, channelName)
                val streamTransport = StreamTransport(
                    stream = opened.stream,
                    codec = streamCodec,
                    dispatcher = dispatcher,
                    reassembly = framing?.reassembly,
                    transformHolder = transformHolder,
                    channelName = channelName,
                )
                val protocolRuntime = DefaultProtocolRuntime(
                    transport = streamTransport,
                    packetEncoder = transformingCodec,
                    packetDecoder = streamCodec,
                    sequenceGenerator = framing?.sequence?.createGenerator() ?: TogglingSequenceGenerator(),
                )
                ChannelPipeline(
                    runtime = protocolRuntime,
                    incoming = streamTransport.frames(),
                    writeRaw = streamTransport::write,
                    codec = streamCodec,
                    closeTransport = streamTransport::close,
                    decodedPackets = streamTransport.packets(),
                    channelName = channelName,
                )
            }
        }
    }

    private fun subscribedNotifications(
        session: DeviceSession,
        notifyChar: BleCharacteristic?,
    ): Pair<Flow<ByteArray>, CompletableDeferred<Unit>?> {
        if (notifyChar == null) return emptyFlow<ByteArray>() to null
        val subscribed = CompletableDeferred<Unit>()
        val flow = session.notifications(notifyChar) { subscribed.complete(Unit) }
            .onCompletion { cause ->
                if (!subscribed.isCompleted) {
                    if (cause != null) subscribed.completeExceptionally(cause)
                    else subscribed.complete(Unit)
                }
            }
        return flow to subscribed
    }

    private fun deviceHintsFor(device: BleDevice): Map<String, ExtensionValue> = buildMap {
        put("address", ExtensionValue.Text(device.address))
        device.name?.let { put("name", ExtensionValue.Text(it)) }
    }

    private suspend fun resolveDynamicChannelTarget(
        session: ProtocolSession,
        channel: TransportChannelDefinition,
    ): DynamicChannelTarget {
        val serviceUuid = channel.dynamicServiceState?.let { stateKey ->
            val raw = session.state.value(stateKey) as? StateValue.StringValue
                ?: throw IllegalStateException("Bootstrap did not populate string state '$stateKey'")
            runCatching { UUID.fromString(raw.value) }.getOrElse { error ->
                throw IllegalStateException("Invalid UUID in state '$stateKey': '${raw.value}'", error)
            }
        }
        val rfcommChannel = channel.dynamicChannelState?.let { stateKey ->
            val raw = session.state.value(stateKey) as? StateValue.IntValue
                ?: throw IllegalStateException("Bootstrap did not populate integer state '$stateKey'")
            val ch = raw.value.toInt()
            require(ch in RfcommTarget.MIN_CHANNEL..RfcommTarget.MAX_CHANNEL) {
                "Dynamic RFCOMM channel in state '$stateKey' out of range (${RfcommTarget.MIN_CHANNEL}..${RfcommTarget.MAX_CHANNEL}): $ch"
            }
            ch
        }
        val l2capPsm = channel.dynamicPsmState?.let { stateKey ->
            val raw = session.state.value(stateKey) as? StateValue.IntValue
                ?: throw IllegalStateException("Bootstrap did not populate integer state '$stateKey'")
            val psm = raw.value.toInt()
            require(psm in L2capTarget.MIN_PSM..L2capTarget.MAX_PSM) {
                "Dynamic L2CAP PSM in state '$stateKey' out of range (${L2capTarget.MIN_PSM}..${L2capTarget.MAX_PSM}): $psm"
            }
            psm
        }
        return DynamicChannelTarget(
            rfcommServiceUuid = serviceUuid,
            rfcommChannel = rfcommChannel,
            l2capPsm = l2capPsm,
        )
    }

    private fun findCharacteristic(
        session: DeviceSession,
        service: String,
        characteristic: String,
    ): BleCharacteristic {
        val serviceId = UUID.fromString(service)
        val characteristicId = UUID.fromString(characteristic)
        return session.services.value
            .firstOrNull { it.uuid == serviceId }
            ?.characteristics
            ?.firstOrNull { it.uuid == characteristicId }
            ?: throw IllegalArgumentException(
                "Characteristic $characteristicId is not available in service $serviceId",
            )
    }

    private suspend fun closeQuietly(session: ProtocolSession) {
        withContext(NonCancellable) {
            runCatching { session.close() }
        }
    }
}

private class RequiredInitializationException(
    val error: RuntimeError,
) : IllegalStateException(error.message)

private fun TransactionResult.Failure.errorException(): Throwable =
    IllegalStateException(error.message)

private fun ActionResult.Failure.errorException(): Throwable =
    IllegalStateException(error.message, error.cause)

private val InitializationStepDefinition.label: String
    get() = transaction?.let { "transaction:$it" }
        ?: action?.let { "action:$it" }
        ?: "program"

/** Routes GATT protocol I/O through the session and its event bus. */
private class GattProtocolTransport(
    private val session: DeviceSession,
    private val writeCharacteristic: BleCharacteristic?,
    private val notifyCharacteristic: BleCharacteristic?,
    private val withResponse: Boolean,
) : ProtocolTransport {
    override suspend fun write(data: ByteArray) {
        val target = requireNotNull(writeCharacteristic) { "GATT transport has no write characteristic" }
        session.write(target, data, withResponse)
    }

    override fun notifications(): Flow<ByteArray> =
        notifyCharacteristic?.let(session::notifications) ?: emptyFlow()
}

private class BoundDefinitionSession(
    private val delegate: DeviceSession,
    override val definition: LoadedDeviceDefinition,
    private val bindings: DefinitionBindings,
    private val triggers: TriggerRuntime?,
    private val protocolExtensions: ProtocolExtensionSession?,
    private val sessionIo: DefinitionSessionIo?,
    private val transformHolder: SessionFrameTransformHolder,
) : DeviceSession by delegate, DefinitionBoundSession {
    override suspend fun close() {
        triggers?.close()
        bindings.close()
        protocolExtensions?.close()
        sessionIo?.close()
        transformHolder.close()
        delegate.close()
    }
}

private class BoundStreamSession(
    private val delegate: StreamDeviceSession,
    override val definition: LoadedDeviceDefinition,
    private val bindings: StreamDefinitionBindings,
    private val triggers: TriggerRuntime?,
    private val protocolExtensions: ProtocolExtensionSession?,
    private val sessionIo: DefinitionSessionIo?,
    private val transformHolder: SessionFrameTransformHolder,
) : ProtocolSession by delegate, DefinitionBoundSession {
    override suspend fun close() {
        triggers?.close()
        bindings.close()
        protocolExtensions?.close()
        sessionIo?.close()
        transformHolder.close()
        delegate.close()
    }
}

private class BoundCompositeSession(
    private val delegate: CompositeProtocolSession,
    override val definition: LoadedDeviceDefinition,
    private val bindings: StreamDefinitionBindings,
    private val triggers: TriggerRuntime?,
    private val protocolExtensions: ProtocolExtensionSession?,
    private val sessionIo: DefinitionSessionIo?,
    private val transformHolder: SessionFrameTransformHolder,
) : ProtocolSession by delegate, DefinitionBoundSession {
    override suspend fun close() {
        triggers?.close()
        bindings.close()
        protocolExtensions?.close()
        sessionIo?.close()
        transformHolder.close()
        delegate.close()
    }
}
