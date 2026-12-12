package com.Fusion.Btremix.scripting.runtime

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.expressionLookupContext
import com.Fusion.Btremix.definition.api.toStateValueMap
import com.Fusion.Btremix.definition.session.ProtocolExtensionSession
import com.Fusion.Btremix.device.runtime.DeviceSession
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.device.runtime.RuntimeError
import com.Fusion.Btremix.device.runtime.StateSource
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.device.runtime.StreamDeviceSession
import com.Fusion.Btremix.protocol.api.SessionIo
import com.Fusion.Btremix.scripting.api.DefaultScriptDriver
import com.Fusion.Btremix.scripting.api.ExpressionLookupContext
import com.Fusion.Btremix.scripting.api.ScriptHost
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/** Binds validated action scripts to a connected session. */
fun DeviceSession.bindScripts(
    definition: LoadedDeviceDefinition,
    sessionIo: SessionIo? = null,
    protocolExtensions: ProtocolExtensionSession? = null,
): DefaultScriptDriver {
    val host = SessionScriptHost(this, definition, sessionIo, protocolExtensions)
    val driver = DefaultScriptDriver(host)
    registerScriptActions(definition, driver)
    return driver
}

/** Binds a JSON program over the transport-neutral Session I/O (P3 RFCOMM / L2CAP / DUAL path). */
fun ProtocolSession.bindStreamScripts(
    definition: LoadedDeviceDefinition,
    sessionIo: SessionIo,
    protocolExtensions: ProtocolExtensionSession? = null,
): DefaultScriptDriver {
    val driver = DefaultScriptDriver(StreamScriptHost(this, definition, sessionIo, protocolExtensions))
    registerScriptActions(definition, driver)
    return driver
}

private fun ProtocolSession.registerScriptActions(
    definition: LoadedDeviceDefinition,
    driver: DefaultScriptDriver,
) {
    definition.actions.values.forEach { action ->
        action.script?.let { program -> registerAction(action.id) { input -> driver.execute(program, input) } }
    }
}

class SessionScriptHost(
    private val session: DeviceSession,
    private val definition: LoadedDeviceDefinition,
    override val sessionIo: SessionIo? = null,
    private val protocolExtensions: ProtocolExtensionSession? = null,
) : ScriptHost {
    private fun characteristic(service: String, characteristic: String): BleCharacteristic {
        val serviceId = UUID.fromString(service)
        val characteristicId = UUID.fromString(characteristic)
        return session.services.value.firstOrNull { it.uuid == serviceId }
            ?.characteristics?.firstOrNull { it.uuid == characteristicId }
            ?: throw IllegalArgumentException("Characteristic $characteristic is not available in service $service")
    }

    override suspend fun read(service: String, characteristic: String): ByteArray =
        session.read(characteristic(service, characteristic))

    override suspend fun write(service: String, characteristic: String, value: ByteArray, withResponse: Boolean) =
        session.write(characteristic(service, characteristic), value.clone(), withResponse)

    override fun notifications(service: String, characteristic: String): Flow<ByteArray> =
        session.notifications(characteristic(service, characteristic))

    override suspend fun getState(key: String): StateValue? {
        require(key in definition.states) { "Undeclared state '$key'" }
        return session.state.value(key)
    }

    override suspend fun setState(key: String, value: StateValue) {
        require(key in definition.states) { "Undeclared state '$key'" }
        session.state.set(key, value, StateSource.ACTION)
    }

    override suspend fun emit(name: String, value: StateValue) = session.emitScriptEvent(name, value)

    override suspend fun reportError(error: RuntimeError) = session.reportError(error)

    override val runtimeApi: Int
        get() = definition.manifest.runtimeApi

    override val lookupContext: ExpressionLookupContext = definition.expressionLookupContext()

    override fun decodeResponseMessage(endpoint: String, payload: ByteArray): StateValue.MapValue? {
        val messageName = definition.protocol.transactions[endpoint]?.responseMessage ?: return null
        return definition.protocolFactory().codec(messageName, inbound = true).decode(payload).toStateValueMap()
    }

    override suspend fun executeExtension(
        extensionId: String,
        entry: String,
        input: ByteArray,
        timeout: kotlin.time.Duration,
    ): ByteArray = protocolExtensions?.execute(extensionId, entry, input, timeout)
        ?: throw IllegalArgumentException("Protocol extensions are not available")

    override suspend fun executeExtensionWithValues(
        extensionId: String,
        entry: String,
        input: ByteArray,
        timeout: kotlin.time.Duration,
    ): Pair<ByteArray, Map<String, StateValue>> =
        protocolExtensions?.executeWithValues(extensionId, entry, input, timeout)
            ?: throw IllegalArgumentException("Protocol extensions are not available")
}

/**
 * RFCOMM script host. Legacy GATT primitives remain unavailable because this transport has no
 * service/characteristic model; protocol work goes exclusively through SessionIo.
 */
private class StreamScriptHost(
    private val session: ProtocolSession,
    private val definition: LoadedDeviceDefinition,
    override val sessionIo: SessionIo,
    private val protocolExtensions: ProtocolExtensionSession? = null,
) : ScriptHost {
    override val runtimeApi: Int
        get() = definition.manifest.runtimeApi

    override val lookupContext: ExpressionLookupContext = definition.expressionLookupContext()

    override fun decodeResponseMessage(endpoint: String, payload: ByteArray): StateValue.MapValue? {
        val messageName = definition.protocol.transactions[endpoint]?.responseMessage ?: return null
        return definition.protocolFactory().codec(messageName, inbound = true).decode(payload).toStateValueMap()
    }

    override suspend fun read(service: String, characteristic: String): ByteArray =
        throw IllegalArgumentException("ble.read is not available on a byte-stream session")

    override suspend fun write(
        service: String,
        characteristic: String,
        value: ByteArray,
        withResponse: Boolean,
    ) {
        throw IllegalArgumentException("ble.write is not available on a byte-stream session")
    }

    override fun notifications(service: String, characteristic: String): Flow<ByteArray> =
        throw IllegalArgumentException("ble.subscribe is not available on a byte-stream session")

    override suspend fun getState(key: String): StateValue? {
        require(key in definition.states) { "Undeclared state '$key'" }
        return session.state.value(key)
    }

    override suspend fun setState(key: String, value: StateValue) {
        require(key in definition.states) { "Undeclared state '$key'" }
        session.state.set(key, value, StateSource.ACTION)
    }

    override suspend fun emit(name: String, value: StateValue) = session.emitScriptEvent(name, value)

    override suspend fun reportError(error: RuntimeError) = session.reportError(error)

    override suspend fun executeExtension(
        extensionId: String,
        entry: String,
        input: ByteArray,
        timeout: kotlin.time.Duration,
    ): ByteArray = protocolExtensions?.execute(extensionId, entry, input, timeout)
        ?: throw IllegalArgumentException("Protocol extensions are not available")

    override suspend fun executeExtensionWithValues(
        extensionId: String,
        entry: String,
        input: ByteArray,
        timeout: kotlin.time.Duration,
    ): Pair<ByteArray, Map<String, StateValue>> =
        protocolExtensions?.executeWithValues(extensionId, entry, input, timeout)
            ?: throw IllegalArgumentException("Protocol extensions are not available")
}
