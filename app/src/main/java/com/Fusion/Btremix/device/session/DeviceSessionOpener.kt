package com.Fusion.Btremix.device.session

import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.core.l2cap.api.L2capManager
import com.Fusion.Btremix.core.l2cap.api.UnsupportedL2capManager
import com.Fusion.Btremix.core.logging.LogCategory
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.api.l2capTarget
import com.Fusion.Btremix.definition.api.rfcommTargets
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.definition.session.DualChannelConnector
import com.Fusion.Btremix.definition.session.OpenedChannelTransport
import com.Fusion.Btremix.device.registry.DeviceIdentityCache
import com.Fusion.Btremix.device.runtime.DeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceSession
import com.Fusion.Btremix.device.runtime.ProtocolSession
import kotlinx.coroutines.CancellationException

/**
 * The single place that turns "a device the user tapped" into a live [ProtocolSession].
 *
 * Both the BLE Explorer and the Device Center need the same rules: SPP definitions open an RFCOMM
 * socket, L2CAP definitions open an L2CAP CoC socket, DUAL definitions coordinate multi-leg
 * channels, BLE definitions attach to a GATT connection, and a definition-less device gets one
 * chance at connect-time service matching before it is handed to the UI. Keeping this out of the
 * ViewModels also guarantees the [SessionRegistry] is the only owner of live sessions (D-UI-3).
 */
class DeviceSessionOpener(
    private val ble: BleRepository,
    private val rfcomm: RfcommManager,
    private val runtime: DeviceRuntime,
    private val sessionFactory: DefinitionSessionFactory,
    private val packages: DevicePackageRegistry,
    private val l2cap: L2capManager = UnsupportedL2capManager,
    private val identityCache: DeviceIdentityCache? = null,
    private val companionResolver: GattCompanionResolver = GattCompanionResolver(ble, rfcomm),
) {
    /**
     * Acquires the shared session for the device identified by [mac], opening it on first use.
     *
     * The caller stays in the device/UI layer and never has to construct a `BleDevice`; that type
     * belongs to `core.bluetooth`, which the product UI is not allowed to import (D-UI-4).
     */
    suspend fun acquire(
        registry: SessionRegistry,
        mac: String,
        name: String?,
        definition: LoadedDeviceDefinition?,
    ): ProtocolSession = registry.acquire(SessionRegistry.normalize(mac)) {
        val device = BleDevice(id = mac, name = name, address = mac)
        open(device, definition)
    }

    /**
     * Opens the session described by [mac]/[definition] **without** registering it in a
     * [SessionRegistry].
     *
     * The auto-connect connector (HANDOFF_AUTO_SESSION.md §6 step 3) owns exactly one registry
     * reference per device and takes it through [SessionManager.holdOrOpen], so it must not let this
     * opener register a second one. Keeping the neutral `BleDevice` construction here means the
     * connector stays free of `core.bluetooth` types, exactly like [acquire].
     */
    suspend fun openSession(
        mac: String,
        name: String?,
        definition: LoadedDeviceDefinition?,
    ): ProtocolSession = open(BleDevice(id = mac, name = name, address = mac), definition)

    /**
     * Opens a plain Raw GATT session without attaching or matching any Definition.
     * Used by BLE Explorer when inspecting a device at the raw GATT level.
     */
    suspend fun openRawGatt(mac: String, name: String?): DeviceSession {
        val device = BleDevice(id = mac, name = name, address = mac)
        val connection = ble.connect(device)
        val plain = runtime.open(device, connection)
        identityCache?.probeBleDeviceInformation(device.address, plain)
        return plain
    }

    private suspend fun open(device: BleDevice, definition: LoadedDeviceDefinition?): ProtocolSession {
        val transport = definition?.protocol?.transport
        if (transport != null) {
            when (transport.type) {
                TransportType.RFCOMM -> {
                    val connection = rfcomm.connectTargets(device.address, transport.rfcommTargets())
                    return sessionFactory.openStream(device, connection, definition)
                }
                TransportType.L2CAP -> {
                    val connection = l2cap.connect(device.address, transport.l2capTarget())
                    return sessionFactory.openStream(device, connection, definition)
                }
                TransportType.DUAL -> {
                    var sharedGattSession: DeviceSession? = null
                    val connector = DualChannelConnector { _, channel, overrides ->
                        when (requireNotNull(channel.type)) {
                            TransportType.GATT -> {
                                val gatt = sharedGattSession ?: run {
                                    val bleConnection = ble.connect(device)
                                    runtime.openForDefinitionBinding(device, bleConnection).also { opened ->
                                        identityCache?.probeBleDeviceInformation(device.address, opened)
                                        sharedGattSession = opened
                                    }
                                }
                                OpenedChannelTransport.Gatt(gatt)
                            }
                            TransportType.RFCOMM -> {
                                val targets = channel.rfcommTargets(
                                    parentService = transport.service,
                                    dynamicServiceUuid = overrides.rfcommServiceUuid,
                                    dynamicChannel = overrides.rfcommChannel,
                                )
                                val conn = rfcomm.connectTargets(device.address, targets)
                                OpenedChannelTransport.Stream(conn, conn.state)
                            }
                            TransportType.L2CAP -> {
                                val conn = l2cap.connect(device.address, channel.l2capTarget(overrides.l2capPsm))
                                OpenedChannelTransport.Stream(conn, conn.state)
                            }
                            TransportType.DUAL -> error("Nested dual transport channels are not supported")
                        }
                    }
                    return sessionFactory.openDual(device, definition, connector)
                }
                TransportType.GATT -> Unit
            }
        }
        if (definition != null) {
            return openGattWithDefinition(device, definition)
        }
        val connection = ble.connect(device)
        // Only the advertised name/address was known at scan time; give service matching a chance.
        val plain = runtime.openForDefinitionBinding(device, connection)
        identityCache?.probeBleDeviceInformation(device.address, plain)
        val gattMatch = packages.match(plain.services.value)
        return gattMatch?.let { sessionFactory.attach(plain, it.device.definition) } ?: plain.also { it.markReady() }
    }

    private suspend fun openGattWithDefinition(
        device: BleDevice,
        definition: LoadedDeviceDefinition,
    ): DeviceSession {
        if (!definition.manifest.requiresCompanionPeer) {
            return connectAndAttach(device, device, definition)
        }

        val cachedCompanion = companionResolver.cached(device.address)
        if (cachedCompanion != null) {
            try {
                return connectAndAttach(device, cachedCompanion, definition)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                companionResolver.invalidate(device.address)
            }
        }

        return when (
            val decision = companionResolver.resolveBeforeDirect(
                device = device,
                definition = definition,
                excludeAddress = cachedCompanion?.address,
            )
        ) {
            PreConnectCompanionDecision.DirectOnly -> connectAndAttach(device, device, definition)
            is PreConnectCompanionDecision.Preferred -> {
                val target = decision.target
                if (target != null) {
                    companionResolver.remember(device.address, target)
                    try {
                        return connectAndAttach(device, target, definition)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        companionResolver.invalidate(device.address)
                        if (decision.fromBonded) {
                            val scanned = companionResolver.resolveFallback(
                                device = device,
                                definition = definition,
                                excludeAddress = target.address,
                                includeBonded = false,
                            )
                            if (scanned != null) {
                                companionResolver.remember(device.address, scanned)
                                try {
                                    return connectAndAttach(device, scanned, definition)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Throwable) {
                                    companionResolver.invalidate(device.address)
                                }
                            }
                        }
                    }
                }
                connectAndAttach(device, device, definition)
            }
            PreConnectCompanionDecision.DirectThenFallback -> {
                try {
                    connectAndAttach(device, device, definition)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (directError: Throwable) {
                    val companion = companionResolver.resolveFallback(
                        device = device,
                        definition = definition,
                        excludeAddress = cachedCompanion?.address,
                    ) ?: throw directError
                    try {
                        connectAndAttach(device, companion, definition).also {
                            companionResolver.remember(device.address, companion)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        throw directError
                    }
                }
            }
        }
    }

    private suspend fun connectAndAttach(
        logicalDevice: BleDevice,
        transportDevice: BleDevice,
        definition: LoadedDeviceDefinition,
    ): DeviceSession {
        if (transportDevice.address != logicalDevice.address) {
            ble.log(
                LogCategory.CONNECTION,
                "Using companion BLE ${transportDevice.address}",
                logicalDevice.id,
            )
        }
        val connection = ble.connect(transportDevice)
        return sessionFactory.open(logicalDevice, connection, definition).also { opened ->
            identityCache?.probeBleDeviceInformation(logicalDevice.address, opened)
        }
    }

    /** True when the definition drives a streaming or multi-transport link rather than pure GATT. */
    fun isStreaming(definition: LoadedDeviceDefinition?): Boolean =
        when (definition?.protocol?.transport?.type) {
            TransportType.RFCOMM, TransportType.L2CAP, TransportType.DUAL -> true
            else -> false
        }

    /** The GATT view of a session, or `null` for byte-stream sessions. */
    fun gattSession(session: ProtocolSession): DeviceSession? = session as? DeviceSession
}
