package com.Fusion.Btremix.device.registry

import kotlinx.coroutines.flow.map
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.classic.api.ClassicDeviceId
import com.Fusion.Btremix.definition.api.DeviceMatchInput
import com.Fusion.Btremix.definition.matcher.DefinitionMatcher
import com.Fusion.Btremix.definition.packages.PackagedDevice
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.device.session.SessionRegistry
import com.Fusion.Btremix.device.session.SessionSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.util.UUID

/** Where a known device instance came from. */
enum class DeviceDiscoveryKind { BLE_SCAN, BONDED_CLASSIC, HOOK }

/** One discovered transport-level device, before package matching. */
data class DiscoveredDevice(
    val mac: String,
    val name: String? = null,
    val kind: DeviceDiscoveryKind = DeviceDiscoveryKind.BONDED_CLASSIC,
    val rssi: Int? = null,
    val bonded: Boolean = true,
    val serviceUuids: List<UUID> = emptyList(),
    val deviceId: ClassicDeviceId? = null,
) {
    /** Normalised MAC, used as the registry key. */
    val key: String get() = SessionRegistry.normalize(mac)
}

/**
 * Uniform abstraction over "what devices exist right now" (DEVICE_CENTER_UI_PLAN §3.2).
 *
 * Production uses bonded classic devices plus optional BLE scan results; tests (and later the
 * Melody hook) can supply their own fake without touching Bluetooth.
 */
interface DeviceDiscoverySource {
    val devices: StateFlow<List<DiscoveredDevice>>

    /** Re-reads the underlying transports. */
    fun refresh()
}

enum class DeviceConnectionState { CONNECTED, CONNECTING, DISCONNECTED, ERROR }

/** A device the UI can show: an enabled package matched with a known instance. */
data class DeviceEntry(
    val key: String,
    val mac: String,
    val name: String?,
    val packageId: String,
    val packageDisplayName: String,
    val version: String,
    val author: String?,
    val deviceType: String?,
    val capabilities: List<String>,
    val discovery: DeviceDiscoveryKind,
    val rssi: Int?,
    val state: DeviceConnectionState,
    val batteryPercent: Int?,
    val definitionId: String = packageId,
    val packageVersion: String = version,
) {
    val connected: Boolean get() = state == DeviceConnectionState.CONNECTED
}

/**
 * `PackagedDevice × discovered instance → DeviceEntry` (DEVICE_CENTER_UI_PLAN §3.2/§5.2).
 *
 * Only *enabled* packages participate, which is what makes disabling a package remove its devices
 * from the page. A previously seen device stays listed as "未连接" because bonded classic instances
 * are always discoverable - that is the difference between a device centre and a scanner.
 */
class DeviceRegistry(
    enabledDevices: StateFlow<List<PackagedDevice>>,
    private val discovery: DeviceDiscoverySource,
    private val sessions: StateFlow<List<SessionSnapshot>>,
    scope: CoroutineScope,
    overrides: StateFlow<Map<String, DeviceOverride>> = kotlinx.coroutines.flow.MutableStateFlow(emptyMap()),
    private val batteryOf: (String, SessionSnapshot) -> Int? = { _, _ -> null },
) {
    val paired = discovery.devices
        .map { devices -> devices.filter { it.bonded }.distinctBy { it.key } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    val devices: StateFlow<List<DeviceEntry>> = combine(
        enabledDevices,
        discovery.devices,
        sessions,
        overrides,
    ) { activeDevices, discovered, snapshots, settings ->
        val byMac = snapshots.associateBy { SessionRegistry.normalize(it.mac) }
        discovered
            .mapNotNull { device ->
                val config = settings[device.key]
                val matched = when (config?.mode) {
                    OverrideMode.EXCLUDED -> null
                    OverrideMode.MANUAL -> activeDevices.find {
                        it.packageId == config.packageId && it.definitionId == config.definitionId
                    }
                    else -> match(activeDevices, device)
                }
                matched?.let { device.copy(name = config?.customName ?: device.name) to it }
            }
            .map { (device, matched) ->
                val snapshot = byMac[device.key]
                matched.toEntry(device, snapshot, snapshot?.let { batteryOf(device.key, it) })
            }
            .distinctBy { it.key }
            .sortedWith(compareByDescending<DeviceEntry> { it.connected }.thenBy { it.packageDisplayName })
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun refresh() = discovery.refresh()

    private fun match(candidates: List<PackagedDevice>, device: DiscoveredDevice): PackagedDevice? {
        val input = device.toMatchInput()
        return candidates.asSequence()
            .mapNotNull { candidate -> DefinitionMatcher.rank(candidate.definition, input)?.let { candidate to it.priority } }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun DiscoveredDevice.toMatchInput(): DeviceMatchInput = when (kind) {
        DeviceDiscoveryKind.BLE_SCAN -> DeviceMatchInput.Advertisement(
            scan = BleScanResult(
                device = BleDevice(mac, name, mac),
                rssi = rssi ?: 0,
                serviceUuids = serviceUuids,
            ),
            deviceId = deviceId,
        )
        else -> DeviceMatchInput.Classic(
            ClassicDevice(
                address = mac,
                name = name,
                bonded = bonded,
                serviceUuids = serviceUuids,
                deviceId = deviceId,
            ),
        )
    }

    private fun PackagedDevice.toEntry(
        device: DiscoveredDevice,
        snapshot: SessionSnapshot?,
        battery: Int?,
    ): DeviceEntry = DeviceEntry(
        key = device.key,
        mac = device.mac,
        name = device.name,
        packageId = packageId,
        definitionId = definitionId,
        packageVersion = packageVersion,
        packageDisplayName = displayName,
        version = version,
        author = definition.manifest.author,
        deviceType = definition.manifest.deviceType,
        capabilities = capabilities,
        discovery = device.kind,
        rssi = device.rssi,
        state = snapshot.toConnectionState(),
        batteryPercent = battery,
    )
}

/** Lifecycle → UI state. */
fun SessionSnapshot?.toConnectionState(): DeviceConnectionState = when (this?.lifecycle) {
    null -> DeviceConnectionState.DISCONNECTED
    DeviceLifecycleState.Ready,
    DeviceLifecycleState.RefreshingState,
    DeviceLifecycleState.Connected,
    -> DeviceConnectionState.CONNECTED
    DeviceLifecycleState.Created,
    DeviceLifecycleState.Discovered,
    DeviceLifecycleState.Connecting,
    DeviceLifecycleState.Initializing,
    DeviceLifecycleState.Disconnecting,
    -> DeviceConnectionState.CONNECTING
    DeviceLifecycleState.Disconnected -> DeviceConnectionState.DISCONNECTED
    is DeviceLifecycleState.Error -> DeviceConnectionState.ERROR
}

/** Best-effort battery extraction from a session snapshot; `null` when the definition has none. */
fun batteryPercentOf(snapshot: SessionSnapshot): Int? {
    val candidate = BATTERY_KEYS.firstNotNullOfOrNull { key -> snapshot.state[key]?.value }
    val number = when (candidate) {
        is StateValue.IntValue -> candidate.value
        is StateValue.LongValue -> candidate.value.toInt()
        is StateValue.FloatValue -> candidate.value.toInt()
        is StateValue.DoubleValue -> candidate.value.toInt()
        is StateValue.StringValue -> candidate.value.toIntOrNull()
        else -> null
    } ?: return null
    return number.takeIf { it in 0..100 }
}

private val BATTERY_KEYS = listOf(
    "battery",
    "batteryLevel",
    "battery_level",
    "batteryPercent",
    "battery_percent",
)
