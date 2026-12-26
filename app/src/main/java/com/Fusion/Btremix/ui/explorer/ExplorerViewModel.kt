package com.Fusion.Btremix.ui.explorer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleConnectionPriority
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleError
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.core.bluetooth.api.ConnectionState
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.logging.LogCategory
import com.Fusion.Btremix.core.logging.LogEntry
import com.Fusion.Btremix.core.permissions.AndroidBluetoothPermissionManager
import com.Fusion.Btremix.core.permissions.PermissionStatus
import com.Fusion.Btremix.definition.api.DeviceMatchInput
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.definition.matcher.DefinitionMatcher
import com.Fusion.Btremix.definition.packages.PackagedDevice
import com.Fusion.Btremix.definition.packages.DevicePackageManager
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceEvent
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.DeviceSession
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.session.DeviceSessionOpener
import com.Fusion.Btremix.device.session.SessionRegistry
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why a scanned device was recognised, shown next to the device in the list. */
data class DeviceDefinitionMatch(
    val packageId: String,
    val definitionId: String,
    val displayName: String,
    val version: String,
    val priority: Int,
    val rule: String,
    val matchedBy: String = MATCH_SCAN,
) {
    companion object {
        const val MATCH_SCAN: String = "scan"
        const val MATCH_GATT: String = "gatt"
        const val MATCH_CLASSIC: String = "classic"
    }
}

/** Which pane of a connected device is visible. */
enum class ExplorerView { GATT, MONITOR, DEVICE, LOGS }

enum class ExplorerScanSource(val label: String) {
    BLE("附近 BLE"),
    BONDED("已配对"),
}

data class ScanFilterState(
    val query: String = "",
    val hideUnnamed: Boolean = false,
    val minRssi: Int? = null,
    val onlyMatched: Boolean = false,
    val sortLocked: Boolean = false,
    val source: ExplorerScanSource = ExplorerScanSource.BLE,
)

data class CharacteristicValueState(
    val current: ByteArray,
    val previous: ByteArray? = null,
    val updatedAt: Instant,
    val updateCount: Int = 1,
) {
    override fun equals(other: Any?): Boolean = other is CharacteristicValueState &&
        updatedAt == other.updatedAt && updateCount == other.updateCount &&
        current.contentEquals(other.current) &&
        ((previous == null && other.previous == null) ||
            (previous != null && other.previous != null && previous.contentEquals(other.previous)))

    override fun hashCode(): Int = 31 * (31 * updatedAt.hashCode() + updateCount) + current.contentHashCode()
}

data class WriteHistoryEntry(
    val id: Long,
    val characteristicKey: String,
    val characteristicUuid: UUID,
    val payload: ByteArray,
    val withResponse: Boolean,
    val timestamp: Instant,
) {
    override fun equals(other: Any?): Boolean = other is WriteHistoryEntry &&
        id == other.id && characteristicKey == other.characteristicKey &&
        characteristicUuid == other.characteristicUuid && withResponse == other.withResponse &&
        timestamp == other.timestamp && payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * id.hashCode() + payload.contentHashCode()
}

data class WritePreset(
    val id: String,
    val name: String,
    val hex: String,
    val withResponse: Boolean = true,
)

/** Structured action failure rendered on the definition device page. */
data class DefinitionActionError(val code: String, val message: String)

data class ExplorerUiState(
    val devices: List<BleScanResult> = emptyList(),
    val matches: Map<String, DeviceDefinitionMatch> = emptyMap(),
    val scanning: Boolean = false,
    val connectedDevice: BleDevice? = null,
    val connectionState: ConnectionState = ConnectionState.Disconnected,
    val services: List<BleService> = emptyList(),
    val values: Map<String, ByteArray> = emptyMap(),
    val notifying: Set<String> = emptySet(),
    val connectedDefinition: LoadedDeviceDefinition? = null,
    val definitionState: Map<String, StateEntry> = emptyMap(),
    val actionError: DefinitionActionError? = null,
    val classicDevices: List<ClassicDevice> = emptyList(),
    /** False for byte-stream (SPP) sessions, which expose no GATT characteristics to explore. */
    val supportsRawGatt: Boolean = true,
    val view: ExplorerView = ExplorerView.GATT,
    val monitor: List<MonitorEntry> = emptyList(),
    val monitorQuery: String = "",
    val logs: List<LogEntry> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val permissionGranted: Boolean = false,
    // v2 workbench fields
    val filter: ScanFilterState = ScanFilterState(),
    val pinnedDeviceIds: Set<String> = emptySet(),
    val scanCounts: Map<String, Int> = emptyMap(),
    val allBondedDevices: List<ClassicDevice> = emptyList(),
    val connectedScanResult: BleScanResult? = null,
    val currentMtu: Int = BleConnection.DEFAULT_ATT_MTU,
    val liveRssi: Int? = null,
    val connectionPriority: BleConnectionPriority = BleConnectionPriority.BALANCED,
    val valueStates: Map<String, CharacteristicValueState> = emptyMap(),
    val descriptorValues: Map<String, ByteArray> = emptyMap(),
    val monitorDirections: Set<MonitorDirection> = MonitorDirection.entries.toSet(),
    val monitorPaused: Boolean = false,
    val monitorShowDiff: Boolean = true,
    val writeHistory: List<WriteHistoryEntry> = emptyList(),
    val presets: List<WritePreset> = emptyList(),
    val statusMessage: String? = null,
)

class ExplorerViewModel(application: Application) : AndroidViewModel(application) {
    /**
     * Session-creation material is process-scoped (MELODY_BRIDGE_SPEC §11.2/§12 M2a): the Explorer
     * borrows the shared repository, RFCOMM backend, runtime and definition factory so the Compose
     * page and the Melody bridge work on one [SessionRegistry] session per MAC.
     */
    private val app = application as BtRemixApplication
    private val repository = app.bleRepository
    private val rfcomm = app.rfcomm
    private val deviceRuntime = app.deviceRuntime
    private val sessionFactory = app.sessionFactory
    private val sessions: SessionRegistry = app.sessions
    private val permissionManager = AndroidBluetoothPermissionManager()
    private val packages: DevicePackageManager = app.packages
    private val presetsFile = File(application.filesDir, PRESETS_FILE_NAME)
    private val opener = DeviceSessionOpener(
        ble = repository,
        rfcomm = rfcomm,
        runtime = deviceRuntime,
        sessionFactory = sessionFactory,
        packages = packages.registry,
        l2cap = app.l2cap,
        identityCache = app.deviceIdentityCache,
        companionResolver = app.gattCompanionResolver,
    )
    private val mutableState = MutableStateFlow(ExplorerUiState())
    val state = mutableState.asStateFlow()
    private var session: ProtocolSession? = null

    /** Normalised MAC of the session this ViewModel currently holds a reference to, if any. */
    private var heldMac: String? = null
    private var gattSession: DeviceSession? = null
    private var scanJob: Job? = null
    private var connectionStateJob: Job? = null
    private var mtuJob: Job? = null
    private var definitionStateJob: Job? = null
    private var sessionEventsJob: Job? = null
    private var repeatWriteJob: Job? = null
    private val notificationJobs = mutableMapOf<String, Job>()
    private val lastMonitorPayloads = mutableMapOf<Pair<UUID, UUID>, ByteArray>()
    private var monitorSeqCounter = 0L
    private var writeHistoryCounter = 0L

    init {
        viewModelScope.launch {
            repository.logs.collect { logs -> mutableState.update { it.copy(logs = logs) } }
        }
        loadPresets()
    }

    fun updatePermissionStatus(isGranted: (String) -> Boolean) {
        val granted = permissionManager.status(android.os.Build.VERSION.SDK_INT, isGranted) == PermissionStatus.Granted
        mutableState.update { it.copy(permissionGranted = granted, error = if (granted) null else it.error) }
        if (granted) refreshClassicDevices()
    }

    /**
     * Lists bonded classic devices: [ExplorerUiState.allBondedDevices] carries all paired peers for
     * inspection while [ExplorerUiState.classicDevices] carries SPP-matched peers.
     */
    fun refreshClassicDevices() {
        viewModelScope.launch {
            val bonded = runCatching { rfcomm.bondedDevices() }.getOrDefault(emptyList())
            val matches = mutableMapOf<String, DeviceDefinitionMatch>()
            val enrichedAll = bonded.map { rawDevice -> app.deviceIdentityCache.enrich(rawDevice) }
            val usable = enrichedAll.filter { device ->
                val matched = packages.registry.match(DeviceMatchInput.Classic(device))?.takeIf {
                    val type = it.device.definition.protocol.transport?.type
                    type == TransportType.RFCOMM || type == TransportType.DUAL
                } ?: return@filter false
                matches[device.address] = matched.toUiMatch(DeviceDefinitionMatch.MATCH_CLASSIC)
                true
            }
            mutableState.update {
                it.copy(
                    classicDevices = usable,
                    allBondedDevices = enrichedAll,
                    matches = it.matches + matches,
                )
            }
        }
    }

    fun requiredPermissions(): Array<String> = permissionManager
        .requiredPermissions(android.os.Build.VERSION.SDK_INT)
        .toTypedArray()

    // --- Scan filters & pinning ---

    fun setScanQuery(query: String) = mutableState.update { it.copy(filter = it.filter.copy(query = query)) }

    fun toggleHideUnnamed() = mutableState.update { it.copy(filter = it.filter.copy(hideUnnamed = !it.filter.hideUnnamed)) }

    fun setMinRssi(minRssi: Int?) = mutableState.update { it.copy(filter = it.filter.copy(minRssi = minRssi)) }

    fun toggleOnlyMatched() = mutableState.update { it.copy(filter = it.filter.copy(onlyMatched = !it.filter.onlyMatched)) }

    fun toggleSortLocked() = mutableState.update { it.copy(filter = it.filter.copy(sortLocked = !it.filter.sortLocked)) }

    fun setScanSource(source: ExplorerScanSource) = mutableState.update { it.copy(filter = it.filter.copy(source = source)) }

    fun togglePinDevice(deviceId: String) {
        mutableState.update { current ->
            val nextPinned = if (deviceId in current.pinnedDeviceIds) {
                current.pinnedDeviceIds - deviceId
            } else {
                current.pinnedDeviceIds + deviceId
            }
            current.copy(pinnedDeviceIds = nextPinned, devices = orderDevices(current.devices, nextPinned, current.filter.sortLocked))
        }
    }

    fun toggleScan() {
        if (mutableState.value.scanning) stopScan() else startScan()
    }

    private fun startScan() {
        if (!mutableState.value.permissionGranted) {
            mutableState.update { it.copy(error = "需要蓝牙权限才能扫描设备") }
            return
        }
        scanJob?.cancel()
        mutableState.update {
            it.copy(
                scanning = true,
                devices = emptyList(),
                scanCounts = emptyMap(),
                error = null,
            )
        }
        scanJob = viewModelScope.launch {
            repository.scan().catch { error ->
                mutableState.update { it.copy(scanning = false, error = error.message ?: "BLE 扫描失败") }
                repository.log(LogCategory.ERROR, "Scan failed: ${error.message}")
            }.collect { result ->
                val match = matchFor(result)
                var firstSeen = false
                mutableState.update { current ->
                    val existingIndex = current.devices.indexOfFirst { it.device.id == result.device.id }
                    if (existingIndex < 0) firstSeen = true
                    val updatedList = if (current.filter.sortLocked && existingIndex >= 0) {
                        current.devices.toMutableList().apply { set(existingIndex, result) }
                    } else {
                        val merged = current.devices.filterNot { it.device.id == result.device.id } + result
                        orderDevices(merged, current.pinnedDeviceIds, current.filter.sortLocked)
                    }
                    val matches = if (match != null) current.matches + (result.device.id to match)
                    else current.matches - result.device.id
                    val count = (current.scanCounts[result.device.id] ?: 0) + 1
                    current.copy(
                        devices = updatedList,
                        matches = matches,
                        scanCounts = current.scanCounts + (result.device.id to count),
                    )
                }
                if (firstSeen) {
                    repository.log(
                        LogCategory.SCAN,
                        "${result.device.name ?: result.device.address}, RSSI ${result.rssi} dBm" +
                            (match?.let { " · matched ${it.definitionId}" } ?: ""),
                        result.device.id,
                    )
                }
            }
        }
    }

    private fun orderDevices(
        devices: List<BleScanResult>,
        pinned: Set<String>,
        sortLocked: Boolean,
    ): List<BleScanResult> {
        if (sortLocked) {
            val pinnedPart = devices.filter { it.device.id in pinned }
            val normalPart = devices.filterNot { it.device.id in pinned }
            return pinnedPart + normalPart
        }
        return devices.sortedWith(
            compareByDescending<BleScanResult> { it.device.id in pinned }
                .thenByDescending { it.rssi },
        )
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        viewModelScope.launch { runCatching { repository.stopScan() } }
        mutableState.update { it.copy(scanning = false) }
    }

    fun connectByMac(mac: String, rawOnly: Boolean = true) {
        val normalized = mac.trim().uppercase()
        if (!MAC_REGEX.matches(normalized)) {
            mutableState.update { it.copy(error = "请输入有效 MAC 地址，例如 AA:BB:CC:DD:EE:FF") }
            return
        }
        connect(BleDevice(id = normalized, name = null, address = normalized), rawOnly = rawOnly)
    }

    fun connect(device: BleDevice, rawOnly: Boolean = false) {
        if (!mutableState.value.permissionGranted) {
            mutableState.update { it.copy(error = "需要蓝牙权限才能连接设备") }
            return
        }
        viewModelScope.launch {
            stopScan()
            detachHeldSession()
            val scanMatch = mutableState.value.devices.firstOrNull { it.device.id == device.id }
            mutableState.update {
                it.copy(
                    connectedDevice = device,
                    connectedScanResult = scanMatch,
                    liveRssi = scanMatch?.rssi,
                    connectionState = ConnectionState.Connecting,
                    services = emptyList(),
                    values = emptyMap(),
                    valueStates = emptyMap(),
                    descriptorValues = emptyMap(),
                    notifying = emptySet(),
                    error = null,
                    statusMessage = null,
                    supportsRawGatt = true,
                )
            }
            val scannedMatch = mutableState.value.matches[device.id]
            val scannedPackage: PackagedDevice? = if (rawOnly) {
                null
            } else {
                scannedMatch?.let { packages.registry.findEnabledDevice(it.definitionId) }
                    ?: packages.registry.match(BleScanResult(device, rssi = 0))?.device
            }
            try {
                val definition = scannedPackage?.definition
                val key = SessionRegistry.normalize(device.id)
                val active = sessions.acquire(key) {
                    if (rawOnly) opener.openRawGatt(device.address, device.name)
                    else opener.openSession(device.address, device.name, definition)
                }
                session = active
                heldMac = key
                gattSession = active as? DeviceSession
                val services = (active as? DeviceSession)?.services?.value ?: emptyList()
                val matchedDefinition = if (rawOnly) {
                    null
                } else {
                    definition ?: (active as? DeviceSession)?.let {
                        packages.registry.match(it.services.value)?.device?.definition
                    }
                }
                if (!rawOnly) {
                    val match = if (active is DeviceSession) {
                        mutableState.value.matches[device.id]?.copy(matchedBy = DeviceDefinitionMatch.MATCH_SCAN)
                            ?: packages.registry.match(services)?.let { it.toUiMatch(DeviceDefinitionMatch.MATCH_GATT) }
                    } else {
                        mutableState.value.matches[device.id]
                            ?: packages.registry.match(BleScanResult(device, rssi = 0))?.toUiMatch(DeviceDefinitionMatch.MATCH_SCAN)
                    }
                    if (match != null) mutableState.update { it.copy(matches = it.matches + (device.id to match)) }
                }
                val initialView = when {
                    rawOnly -> ExplorerView.GATT
                    matchedDefinition != null && active !is DeviceSession -> ExplorerView.DEVICE
                    matchedDefinition != null -> ExplorerView.DEVICE
                    else -> ExplorerView.GATT
                }
                mutableState.update {
                    it.copy(
                        supportsRawGatt = active is DeviceSession,
                        view = initialView,
                        currentMtu = (active as? DeviceSession)?.mtu?.value ?: BleConnection.DEFAULT_ATT_MTU,
                    )
                }
                wireSession(active, matchedDefinition)
                repository.log(
                    LogCategory.GATT,
                    if (active is DeviceSession) {
                        "Discovered ${services.size} services" +
                            (matchedDefinition?.let { " · definition ${it.id} v${it.manifest.version}" } ?: "")
                    } else {
                        "Opened SPP session to ${device.address}" +
                            (matchedDefinition?.let { " · definition ${it.id} v${it.manifest.version}" } ?: "")
                    },
                    device.id,
                )
            } catch (cancelled: CancellationException) {
                detachHeldSession()
                throw cancelled
            } catch (error: Throwable) {
                detachHeldSession()
                mutableState.update {
                    it.copy(
                        connectionState = ConnectionState.Error(BleError.Unknown(error.message ?: "连接失败", error)),
                        error = error.message ?: "连接失败",
                    )
                }
                repository.log(LogCategory.ERROR, "Connection failed: ${error.message}", device.id)
            }
        }
    }

    private suspend fun wireSession(active: ProtocolSession, definition: LoadedDeviceDefinition?) {
        connectionStateJob?.cancel()
        connectionStateJob = viewModelScope.launch {
            active.lifecycle.collect { lifecycle ->
                mutableState.update {
                    it.copy(
                        connectionState = lifecycle.toConnectionState(),
                        services = (active as? DeviceSession)?.services?.value ?: emptyList(),
                    )
                }
            }
        }
        mtuJob?.cancel()
        (active as? DeviceSession)?.let { gatt ->
            mtuJob = viewModelScope.launch {
                gatt.mtu.collect { mtu ->
                    mutableState.update { it.copy(currentMtu = mtu) }
                }
            }
        }
        sessionEventsJob?.cancel()
        sessionEventsJob = viewModelScope.launch {
            active.events.collect { event -> recordMonitorEvent(event) }
        }
        if (definition != null) {
            mutableState.update { it.copy(connectedDefinition = definition, definitionState = active.state.entries.value) }
            definitionStateJob?.cancel()
            definitionStateJob = viewModelScope.launch {
                active.state.entries.collect { entries ->
                    mutableState.update { it.copy(definitionState = entries) }
                }
            }
        }
        mutableState.update { it.copy(connectionState = ConnectionState.Ready) }
    }

    // --- Link diagnostics ---

    fun requestMtu(mtu: Int) {
        val active = gattSession ?: return reportNoGatt()
        viewModelScope.launch {
            mutableState.update { it.copy(busy = true, error = null) }
            runCatching { active.requestMtu(mtu) }
                .onSuccess { negotiated ->
                    mutableState.update {
                        it.copy(
                            currentMtu = negotiated,
                            statusMessage = "MTU 已协商为 $negotiated 字节 (单包上限 ${negotiated - 3}B)",
                        )
                    }
                    repository.log(LogCategory.GATT, "MTU negotiated: $negotiated", mutableState.value.connectedDevice?.id)
                }
                .onFailure(::reportFailure)
            mutableState.update { it.copy(busy = false) }
        }
    }

    fun refreshRssi() {
        val active = gattSession ?: return reportNoGatt()
        viewModelScope.launch {
            runCatching { active.readRssi() }
                .onSuccess { rssi ->
                    if (rssi != null) {
                        mutableState.update { it.copy(liveRssi = rssi) }
                    } else {
                        mutableState.update { it.copy(statusMessage = "当前连接不支持 RSSI 读取") }
                    }
                }
                .onFailure(::reportFailure)
        }
    }

    fun setConnectionPriority(priority: BleConnectionPriority) {
        val active = gattSession ?: return reportNoGatt()
        val ok = active.requestConnectionPriority(priority)
        mutableState.update {
            it.copy(
                connectionPriority = if (ok) priority else it.connectionPriority,
                statusMessage = if (ok) "连接优先级已设为 ${priority.label()}" else "设置连接优先级失败",
            )
        }
    }

    fun generateDefinitionSkeleton(): String {
        val current = mutableState.value
        val device = current.connectedDevice ?: BleDevice("00:00:00:00:00:00", "BLE Device")
        return DefinitionSkeletonGenerator.generate(
            device = device,
            scanResult = current.connectedScanResult,
            services = current.services,
            notifyingKeys = current.notifying,
        )
    }

    // --- Actions & views ---

    fun executeAction(action: DeviceAction) {
        val active = session ?: return
        viewModelScope.launch {
            when (val result = active.execute(action)) {
                is ActionResult.Success -> mutableState.update { it.copy(actionError = null) }
                is ActionResult.Failure -> {
                    mutableState.update {
                        it.copy(actionError = DefinitionActionError(result.error.code, result.error.message))
                    }
                    repository.log(
                        LogCategory.ERROR,
                        "Action ${action.id} failed: ${result.error.message}",
                        mutableState.value.connectedDevice?.id,
                    )
                }
            }
        }
    }

    fun clearActionError() = mutableState.update { it.copy(actionError = null) }

    fun setView(view: ExplorerView) = mutableState.update { it.copy(view = view) }

    fun setMonitorQuery(query: String) = mutableState.update { it.copy(monitorQuery = query) }

    fun toggleMonitorDirection(direction: MonitorDirection) {
        mutableState.update { current ->
            val next = if (direction in current.monitorDirections) {
                current.monitorDirections - direction
            } else {
                current.monitorDirections + direction
            }
            current.copy(monitorDirections = next)
        }
    }

    fun toggleMonitorPaused() = mutableState.update { it.copy(monitorPaused = !it.monitorPaused) }

    fun toggleMonitorShowDiff() = mutableState.update { it.copy(monitorShowDiff = !it.monitorShowDiff) }

    fun clearMonitor() {
        lastMonitorPayloads.clear()
        mutableState.update { it.copy(monitor = emptyList()) }
    }

    fun clearStatusMessage() = mutableState.update { it.copy(statusMessage = null) }

    /** Records one session event into the bounded packet monitor. */
    private fun recordMonitorEvent(event: DeviceEvent) {
        if (mutableState.value.monitorPaused) return
        val entry = when (event) {
            is DeviceEvent.NotificationReceived -> {
                val pair = event.characteristic.serviceUuid to event.characteristic.uuid
                val prev = lastMonitorPayloads.put(pair, event.data.clone())
                MonitorEntry(
                    timestamp = event.timestamp,
                    direction = MonitorDirection.NOTIFY,
                    serviceUuid = event.characteristic.serviceUuid,
                    characteristicUuid = event.characteristic.uuid,
                    payload = event.data.clone(),
                    seqId = ++monitorSeqCounter,
                    previousPayload = prev,
                )
            }
            is DeviceEvent.GattRead -> {
                val pair = event.characteristic.serviceUuid to event.characteristic.uuid
                val prev = lastMonitorPayloads.put(pair, event.data.clone())
                MonitorEntry(
                    timestamp = event.timestamp,
                    direction = MonitorDirection.READ,
                    serviceUuid = event.characteristic.serviceUuid,
                    characteristicUuid = event.characteristic.uuid,
                    payload = event.data.clone(),
                    seqId = ++monitorSeqCounter,
                    previousPayload = prev,
                )
            }
            is DeviceEvent.GattWritten -> MonitorEntry(
                timestamp = event.timestamp,
                direction = MonitorDirection.WRITE,
                serviceUuid = event.characteristic.serviceUuid,
                characteristicUuid = event.characteristic.uuid,
                payload = event.data.clone(),
                detail = if (event.withResponse) "with response" else "without response",
                seqId = ++monitorSeqCounter,
            )
            is DeviceEvent.DecodeDiagnostic -> MonitorEntry(
                timestamp = event.timestamp,
                direction = MonitorDirection.DIAGNOSTIC,
                serviceUuid = DIAGNOSTIC_UUID,
                characteristicUuid = DIAGNOSTIC_UUID,
                payload = event.payloadPreview.clone(),
                detail = "${event.decoderId}${event.stateKey?.let { " -> $it" } ?: ""}: ${event.error} (#${event.failureCount})",
                seqId = ++monitorSeqCounter,
            )
            else -> null
        } ?: return
        mutableState.update { current ->
            current.copy(monitor = (current.monitor + entry).takeLast(MONITOR_LIMIT))
        }
    }

    fun disconnect() {
        repeatWriteJob?.cancel()
        repeatWriteJob = null
        viewModelScope.launch { detachHeldSession() }
        lastMonitorPayloads.clear()
        mutableState.update {
            it.copy(
                connectedDevice = null,
                connectedScanResult = null,
                connectionState = ConnectionState.Disconnected,
                services = emptyList(),
                values = emptyMap(),
                valueStates = emptyMap(),
                descriptorValues = emptyMap(),
                notifying = emptySet(),
                connectedDefinition = null,
                definitionState = emptyMap(),
                actionError = null,
                supportsRawGatt = true,
                view = ExplorerView.GATT,
                monitor = emptyList(),
                monitorQuery = "",
                monitorPaused = false,
                currentMtu = BleConnection.DEFAULT_ATT_MTU,
                liveRssi = null,
                connectionPriority = BleConnectionPriority.BALANCED,
                statusMessage = null,
            )
        }
    }

    private suspend fun detachHeldSession() {
        cancelSessionJobs()
        val mac = heldMac
        heldMac = null
        session = null
        gattSession = null
        if (mac != null) sessions.release(mac)
    }

    private fun cancelSessionJobs() {
        repeatWriteJob?.cancel()
        repeatWriteJob = null
        notificationJobs.values.forEach(Job::cancel)
        notificationJobs.clear()
        connectionStateJob?.cancel()
        connectionStateJob = null
        mtuJob?.cancel()
        mtuJob = null
        definitionStateJob?.cancel()
        definitionStateJob = null
        sessionEventsJob?.cancel()
        sessionEventsJob = null
    }

    override fun onCleared() {
        super.onCleared()
        cancelSessionJobs()
        val mac = heldMac ?: return
        heldMac = null
        session = null
        gattSession = null
        sessions.releaseAsync(mac)
    }

    // --- GATT operations ---

    fun read(characteristic: BleCharacteristic) {
        val active = gattSession ?: return reportNoGatt()
        viewModelScope.launch {
            mutableState.update { it.copy(busy = true, error = null) }
            runCatching { active.read(characteristic) }.onSuccess { bytes ->
                recordCharacteristicValue(characteristic, bytes)
                repository.log(LogCategory.GATT, "Read ${bytes.size} bytes", mutableState.value.connectedDevice?.id, characteristic.uuid.toString(), bytes)
            }.onFailure(::reportFailure)
            mutableState.update { it.copy(busy = false) }
        }
    }

    fun readDescriptor(characteristic: BleCharacteristic, descriptorUuid: UUID) {
        val active = gattSession ?: return reportNoGatt()
        viewModelScope.launch {
            mutableState.update { it.copy(busy = true, error = null) }
            runCatching { active.readDescriptor(characteristic, descriptorUuid) }.onSuccess { bytes ->
                if (bytes != null) {
                    val descKey = descriptorKey(characteristic, descriptorUuid)
                    mutableState.update { it.copy(descriptorValues = it.descriptorValues + (descKey to bytes)) }
                    repository.log(LogCategory.GATT, "Read descriptor ${BleUuidCatalog.shortUuid(descriptorUuid)}", mutableState.value.connectedDevice?.id, characteristic.uuid.toString(), bytes)
                }
            }.onFailure(::reportFailure)
            mutableState.update { it.copy(busy = false) }
        }
    }

    fun readAllReadable() {
        val active = gattSession ?: return reportNoGatt()
        val readable = mutableState.value.services.flatMap { it.characteristics }
            .filter { BleCharacteristicProperty.READ in it.properties }
        if (readable.isEmpty()) {
            mutableState.update { it.copy(statusMessage = "没有支持 Read 的特征") }
            return
        }
        viewModelScope.launch {
            mutableState.update { it.copy(busy = true, error = null) }
            var successCount = 0
            readable.forEach { characteristic ->
                runCatching { active.read(characteristic) }.onSuccess { bytes ->
                    successCount++
                    recordCharacteristicValue(characteristic, bytes)
                }
            }
            mutableState.update { it.copy(busy = false, statusMessage = "已读取 $successCount/${readable.size} 个特征") }
        }
    }

    fun subscribeAllNotifiable() {
        val notifiable = mutableState.value.services.flatMap { it.characteristics }
            .filter { BleCharacteristicProperty.NOTIFY in it.properties || BleCharacteristicProperty.INDICATE in it.properties }
        if (notifiable.isEmpty()) {
            mutableState.update { it.copy(statusMessage = "没有支持 Notify/Indicate 的特征") }
            return
        }
        notifiable.forEach { characteristic ->
            if (key(characteristic) !in mutableState.value.notifying) {
                toggleNotifications(characteristic)
            }
        }
    }

    fun unsubscribeAll() {
        val activeKeys = mutableState.value.notifying.toList()
        if (activeKeys.isEmpty()) return
        val byKey = mutableState.value.services.flatMap { it.characteristics }.associateBy { key(it) }
        activeKeys.forEach { chKey ->
            byKey[chKey]?.let(::toggleNotifications)
        }
    }

    fun write(characteristic: BleCharacteristic, hex: String, withResponse: Boolean) {
        val bytes = parseHex(hex) ?: run {
            mutableState.update { it.copy(error = "请输入有效 HEX 字节，例如: 01 A0 FF") }
            return
        }
        writeBytes(characteristic, bytes, withResponse)
    }

    fun writeBytes(
        characteristic: BleCharacteristic,
        bytes: ByteArray,
        withResponse: Boolean,
        repeatCount: Int = 1,
        intervalMs: Long = 200L,
    ) {
        val active = gattSession ?: return reportNoGatt()
        val count = repeatCount.coerceIn(1, 50)
        val gap = intervalMs.coerceIn(20L, 10_000L)
        repeatWriteJob?.cancel()
        repeatWriteJob = viewModelScope.launch {
            mutableState.update { it.copy(busy = true, error = null) }
            try {
                for (index in 0 until count) {
                    active.write(characteristic, bytes, withResponse)
                    if (index == 0) {
                        val historyEntry = WriteHistoryEntry(
                            id = ++writeHistoryCounter,
                            characteristicKey = key(characteristic),
                            characteristicUuid = characteristic.uuid,
                            payload = bytes.clone(),
                            withResponse = withResponse,
                            timestamp = Instant.now(),
                        )
                        mutableState.update {
                            it.copy(writeHistory = (listOf(historyEntry) + it.writeHistory).take(WRITE_HISTORY_LIMIT))
                        }
                    }
                    repository.log(
                        LogCategory.GATT,
                        "Wrote ${bytes.size} bytes" + if (count > 1) " (${index + 1}/$count)" else "",
                        mutableState.value.connectedDevice?.id,
                        characteristic.uuid.toString(),
                        bytes,
                    )
                    if (index < count - 1) delay(gap)
                }
                if (count > 1) {
                    mutableState.update { it.copy(statusMessage = "已完成 $count 次发送") }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                reportFailure(error)
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }

    fun toggleNotifications(characteristic: BleCharacteristic) {
        val characteristicKey = key(characteristic)
        notificationJobs.remove(characteristicKey)?.let { job ->
            job.cancel()
            mutableState.update { it.copy(notifying = it.notifying - characteristicKey) }
            repository.log(LogCategory.NOTIFICATION, "Notifications disabled", mutableState.value.connectedDevice?.id, characteristic.uuid.toString())
            return
        }
        val active = gattSession ?: return reportNoGatt()
        mutableState.update { it.copy(notifying = it.notifying + characteristicKey, error = null) }
        notificationJobs[characteristicKey] = viewModelScope.launch {
            active.notifications(characteristic).catch { error ->
                mutableState.update { it.copy(notifying = it.notifying - characteristicKey, error = error.message) }
                repository.log(LogCategory.ERROR, "Notification subscription failed: ${error.message}", mutableState.value.connectedDevice?.id, characteristic.uuid.toString())
            }.collect { bytes ->
                recordCharacteristicValue(characteristic, bytes)
                repository.log(LogCategory.NOTIFICATION, "Received ${bytes.size} bytes", mutableState.value.connectedDevice?.id, characteristic.uuid.toString(), bytes)
            }
        }
    }

    private fun recordCharacteristicValue(characteristic: BleCharacteristic, bytes: ByteArray) {
        val chKey = key(characteristic)
        val snapshot = bytes.clone()
        mutableState.update { current ->
            val oldState = current.valueStates[chKey]
            val nextState = CharacteristicValueState(
                current = snapshot,
                previous = oldState?.current,
                updatedAt = Instant.now(),
                updateCount = (oldState?.updateCount ?: 0) + 1,
            )
            current.copy(
                values = current.values + (chKey to snapshot),
                valueStates = current.valueStates + (chKey to nextState),
            )
        }
    }

    // --- Presets persistence ---

    fun savePreset(name: String, hex: String, withResponse: Boolean) {
        val cleanName = name.trim()
        val bytes = parseHex(hex) ?: run {
            mutableState.update { it.copy(error = "预设指令必须是有效 HEX 字节") }
            return
        }
        if (cleanName.isBlank()) return
        val formattedHex = bytes.toHex()
        val preset = WritePreset(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            hex = formattedHex,
            withResponse = withResponse,
        )
        mutableState.update { current ->
            val next = current.presets.filterNot { it.name == cleanName } + preset
            persistPresets(next)
            current.copy(presets = next, statusMessage = "已保存预设「$cleanName」")
        }
    }

    fun deletePreset(id: String) {
        mutableState.update { current ->
            val next = current.presets.filterNot { it.id == id }
            persistPresets(next)
            current.copy(presets = next)
        }
    }

    private fun loadPresets() {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    if (!presetsFile.isFile) return@runCatching emptyList()
                    val array = JsonParser.parse(presetsFile.readText()) as? JsonValue.Array
                        ?: return@runCatching emptyList()
                    array.values.mapNotNull { item ->
                        val obj = item as? JsonValue.Object ?: return@mapNotNull null
                        val id = (obj.values["id"] as? JsonValue.StringValue)?.value ?: return@mapNotNull null
                        val name = (obj.values["name"] as? JsonValue.StringValue)?.value ?: return@mapNotNull null
                        val hex = (obj.values["hex"] as? JsonValue.StringValue)?.value ?: return@mapNotNull null
                        val withResponse = (obj.values["withResponse"] as? JsonValue.BooleanValue)?.value ?: true
                        WritePreset(id, name, hex, withResponse)
                    }
                }.getOrDefault(emptyList())
            }
            mutableState.update { it.copy(presets = loaded) }
        }
    }

    private fun persistPresets(list: List<WritePreset>) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val json = JsonValue.Array(
                    list.map { p ->
                        JsonValue.Object(
                            linkedMapOf(
                                "id" to JsonValue.StringValue(p.id),
                                "name" to JsonValue.StringValue(p.name),
                                "hex" to JsonValue.StringValue(p.hex),
                                "withResponse" to JsonValue.BooleanValue(p.withResponse),
                            ),
                        )
                    },
                )
                presetsFile.writeText(JsonWriter.writePretty(json))
            }
        }
    }

    fun clearLogs() = repository.clearLogs()

    fun clearError() = mutableState.update { it.copy(error = null) }

    private fun reportFailure(error: Throwable) {
        mutableState.update { it.copy(error = error.message ?: "BLE 操作失败") }
        repository.log(LogCategory.ERROR, "GATT operation failed: ${error.message}", mutableState.value.connectedDevice?.id)
    }

    private fun reportNoGatt() {
        mutableState.update { it.copy(error = "当前会话没有 GATT 特征") }
    }

    private fun matchFor(scan: BleScanResult): DeviceDefinitionMatch? = packages.registry.match(scan)?.let { match ->
        match.toUiMatch(DeviceDefinitionMatch.MATCH_SCAN)
    }

    private fun com.Fusion.Btremix.definition.packages.DevicePackageMatch.toUiMatch(matchedBy: String) = DeviceDefinitionMatch(
        packageId = devicePackage.packageId,
        definitionId = device.definitionId,
        displayName = device.displayName,
        version = device.version,
        priority = priority,
        rule = DefinitionMatcher.label(rule),
        matchedBy = matchedBy,
    )

    private fun key(characteristic: BleCharacteristic) = "${characteristic.serviceUuid}/${characteristic.uuid}"

    private fun descriptorKey(characteristic: BleCharacteristic, descriptorUuid: UUID) =
        "${characteristic.serviceUuid}/${characteristic.uuid}/$descriptorUuid"

    private fun parseHex(input: String): ByteArray? =
        BlePayloadCodec.parseWriteInput(input, WriteInputFormat.HEX).getOrNull()

    private companion object {
        const val MONITOR_LIMIT = 400
        const val WRITE_HISTORY_LIMIT = 20
        const val PRESETS_FILE_NAME = "explorer-presets.json"
        val DIAGNOSTIC_UUID: UUID = UUID(0L, 0L)
        val MAC_REGEX = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")
    }
}

private fun BleConnectionPriority.label(): String = when (this) {
    BleConnectionPriority.BALANCED -> "均衡 (Balanced)"
    BleConnectionPriority.HIGH -> "高速 (High)"
    BleConnectionPriority.LOW_POWER -> "省电 (Low Power)"
}

private fun DeviceLifecycleState.toConnectionState(): ConnectionState = when (this) {
    DeviceLifecycleState.Created,
    DeviceLifecycleState.Discovered,
    DeviceLifecycleState.Connecting,
    -> ConnectionState.Connecting
    DeviceLifecycleState.Connected -> ConnectionState.Connected
    DeviceLifecycleState.Initializing -> ConnectionState.DiscoveringServices
    DeviceLifecycleState.Ready,
    DeviceLifecycleState.RefreshingState,
    -> ConnectionState.Ready
    DeviceLifecycleState.Disconnecting -> ConnectionState.Disconnecting
    DeviceLifecycleState.Disconnected -> ConnectionState.Disconnected
    is DeviceLifecycleState.Error -> ConnectionState.Error(
        BleError.Unknown(error.message, error.cause),
    )
}
