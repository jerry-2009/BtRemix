package com.Fusion.Btremix

import com.Fusion.Btremix.keepalive.BluetoothKeepAliveService
import com.Fusion.Btremix.keepalive.ServiceForegroundPolicy
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import com.Fusion.Btremix.core.activity.ActivityKind
import com.Fusion.Btremix.core.activity.ActivityRepository
import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.bluetooth.android.AndroidBleManager
import com.Fusion.Btremix.core.classic.android.AndroidClassicConnectionMonitor
import com.Fusion.Btremix.core.classic.android.AndroidRfcommManager
import com.Fusion.Btremix.core.classic.api.ClassicConnectionMonitor
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.core.hook.ModuleStatusRepository
import com.Fusion.Btremix.core.l2cap.android.AndroidL2capManager
import com.Fusion.Btremix.core.l2cap.api.L2capManager
import com.Fusion.Btremix.core.logging.InMemoryLogger
import com.Fusion.Btremix.core.settings.SettingsRepository
import com.Fusion.Btremix.core.settings.settingsDataStore
import com.Fusion.Btremix.definition.loader.AndroidAssetBuiltInDefinitionSource
import com.Fusion.Btremix.definition.loader.AndroidAssetDriverSource
import com.Fusion.Btremix.definition.loader.DefinitionLoader
import com.Fusion.Btremix.definition.packages.DevicePackageBootstrap
import com.Fusion.Btremix.definition.packages.DevicePackageManager
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.packages.DevicePackageRepository
import com.Fusion.Btremix.definition.packages.DevicePackageStore
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DriverPackageBootstrap
import com.Fusion.Btremix.definition.packages.DriverPackageManager
import com.Fusion.Btremix.definition.packages.DriverPackageRegistry
import com.Fusion.Btremix.definition.packages.DriverPackageRepository
import com.Fusion.Btremix.definition.packages.DriverPackageStore
import com.Fusion.Btremix.definition.packages.InstalledMetadataStore
import com.Fusion.Btremix.definition.repo.HttpUrlConnectionRepoTransport
import com.Fusion.Btremix.definition.repo.PackageRepoManager
import com.Fusion.Btremix.definition.repo.PackageRepoSourceStore
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.device.registry.AndroidDeviceArtworkProvider
import com.Fusion.Btremix.device.registry.AndroidDeviceDiscoverySource
import com.Fusion.Btremix.device.registry.DeviceDiscoverySource
import com.Fusion.Btremix.device.registry.DeviceIdentityCache
import com.Fusion.Btremix.device.registry.DeviceRegistry
import com.Fusion.Btremix.device.registry.batteryPercentOf
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceRuntime
import com.Fusion.Btremix.device.session.AutoSessionConnector
import com.Fusion.Btremix.device.session.AutoSessionEvent
import com.Fusion.Btremix.device.session.AutoSessionService
import com.Fusion.Btremix.device.session.DeviceSessionOpener
import com.Fusion.Btremix.device.session.HoldReason
import com.Fusion.Btremix.device.session.SessionManager
import com.Fusion.Btremix.device.session.SessionRegistry
import com.Fusion.Btremix.device.session.resolveDriverBundle
import com.Fusion.Btremix.melody.api.MelodyCallPolicy
import com.Fusion.Btremix.melody.bridge.MelodyBridgeLog
import com.Fusion.Btremix.melody.bridge.MelodyHookGateway
import com.Fusion.Btremix.melody.bridge.MelodyHostUpdateTracker
import com.Fusion.Btremix.melody.bridge.MelodySessionService
import com.Fusion.Btremix.melody.config.MelodySupportRegistry
import com.Fusion.Btremix.melody.projection.AndroidMelodyTemplateSource
import com.Fusion.Btremix.melody.projection.MelodyCapabilityDebug
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Process-scoped owner of the device package registry and the session-creation material.
 *
 * The BLE Explorer, the Packages developer tools and (from M2) the Melody bridge must observe the
 * same registry, so the store, manager and bootstrap live here instead of inside a ViewModel.
 * Loading happens once per process; restarting the app re-scans the private package directory,
 * matching the milestone 1 policy.
 *
 * MELODY_BRIDGE_SPEC §11.2/§12 M2a also makes this class the holder of every session-creation
 * material - the BLE repository, RFCOMM manager, device runtime and definition factory - so the
 * Compose UI and the Melody bridge share one [SessionRegistry] instead of each opening their own
 * connection. The Explorer ViewModel only borrows these; it no longer constructs them.
 */
class BtRemixApplication : Application() {
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    private val bootstrapReady = CompletableDeferred<Unit>()

    /**
     * Explicit composition root for compiled first-party protocol extensions.
     *
     * Packages can reference these IDs but cannot discover, download or load implementations.
     */
    val protocolExtensions by lazy { firstPartyProtocolExtensions() }

    private val driverRegistry = DriverPackageRegistry()
    private val packageRegistry: DevicePackageRegistry = DevicePackageRegistry {
        packageRepository.isDeviceEnabled(it.packageId, it.definitionId)
    }

    val driverBootstrap: DriverPackageBootstrap by lazy {
        DriverPackageBootstrap(
            manager = DriverPackageManager(
                store = DriverPackageStore(File(filesDir, DriverPackageStore.DIRECTORY_NAME)),
                registry = driverRegistry,
                referencingDevicePackages = { driverId ->
                    packageRegistry.all()
                        .filter { driverId in it.referencedDriverIds }
                        .map { it.packageId }
                        .sorted()
                },
            ),
            builtIns = AndroidAssetDriverSource(assets),
        )
    }

    /** The shared standalone protocol driver manager used across the process. */
    val drivers: DriverPackageManager get() = driverBootstrap.manager

    val driverRepository: DriverPackageRepository by lazy {
        DriverPackageRepository(drivers)
    }

    val packageRepo: PackageRepoManager by lazy {
        PackageRepoManager(
            store = PackageRepoSourceStore(File(filesDir, PackageRepoSourceStore.FILE_NAME)),
            transport = HttpUrlConnectionRepoTransport("BtRemix/${BuildConfig.VERSION_NAME} (Android)"),
            driverRepository = driverRepository,
            deviceRepository = packageRepository,
        )
    }

    val packageBootstrap: DevicePackageBootstrap by lazy {
        DevicePackageBootstrap(
            manager = DevicePackageManager(
                DevicePackageStore(File(filesDir, DevicePackageStore.DIRECTORY_NAME)),
                validator = DevicePackageValidator(protocolExtensions),
                registry = packageRegistry,
                driverLookup = { driverId -> driverRegistry.find(driverId) },
            ),
            builtIns = AndroidAssetBuiltInDefinitionSource(assets),
            loader = DefinitionLoader(protocolExtensions),
        )
    }

    /** The shared package manager used by every screen in the process. */
    val packages: DevicePackageManager get() = packageBootstrap.manager

    /**
     * Product-facing package surface: enable/disable, install metadata, and the filtered list that
     * `DeviceRegistry` and the Melody projection both consume (DEVICE_CENTER_UI_PLAN §3.5C).
     */
    val packageRepository: DevicePackageRepository by lazy {
        DevicePackageRepository(
            manager = packages,
            metadataStore = InstalledMetadataStore(
                File(packageDirectory(), InstalledMetadataStore.FILE_NAME),
            ),
            scope = scope,
        )
    }

    private fun packageDirectory(): File =
        File(filesDir, DevicePackageStore.DIRECTORY_NAME)

    /** Structured log bus shared by the BLE Explorer and (later) the Melody bridge. */
    val logger by lazy { InMemoryLogger() }

    /** One-shot seed JSON passed from BLE Explorer into Definition Studio. */
    val pendingStudioSeedJson: kotlinx.coroutines.flow.MutableStateFlow<String?> =
        kotlinx.coroutines.flow.MutableStateFlow(null)

    /** Home "最近活动": merges the transport log with explicit package/hook events. */
    val activity: ActivityRepository by lazy { ActivityRepository(logger) }

    /** Persisted product settings (theme, logging, module behaviour). */
    val settings: SettingsRepository by lazy { SettingsRepository(settingsDataStore) }

    /** Neutral hook view for the UI; the only implementation targets ColorOS Melody (D-UI-6). */
    val hookGateway: MelodyHookGateway by lazy { MelodyHookGateway(this, scope) }
    val moduleStatus: ModuleStatusRepository by lazy { ModuleStatusRepository(hookGateway, scope) }

    /** BLE transport, repository-scoped so logs and connection state outlive one screen. */
    val bleRepository: BleRepository by lazy { BleRepository(AndroidBleManager(this), logger) }

    /** Persistent MAC-keyed cache of BLE DIS PnP Device IDs and discovered service UUIDs. */
    val deviceIdentityCache: DeviceIdentityCache by lazy {
        DeviceIdentityCache(File(filesDir, "device-identity-cache.json"))
    }

    /** Classic Bluetooth (RFCOMM/SPP) transport backend. */
    val rfcomm: RfcommManager by lazy { AndroidRfcommManager(this, deviceIdentityCache) }

    /** L2CAP CoC transport backend. */
    val l2cap: L2capManager by lazy { AndroidL2capManager(this) }

    private val driverVmFactory: com.Fusion.Btremix.driver.DriverVmFactory by lazy {
        com.Fusion.Btremix.driver.IsolatedDriverFactory(this)
    }

    /** Device runtime and the Definition->session wiring layer, reused for every session. */
    val deviceRuntime: DeviceRuntime by lazy { DefaultDeviceRuntime() }
    val sessionFactory: DefinitionSessionFactory by lazy {
        DefinitionSessionFactory(
            runtime = deviceRuntime,
            extensionRegistry = protocolExtensions,
            driverFactory = driverVmFactory,
            resolveDriverBundle = { definition -> packageRegistry.resolveDriverBundle(definition, driverRegistry) },
        )
    }

    /**
     * Process-scoped session ownership (MELODY_BRIDGE_SPEC §3.3/§11.2).
     *
     * The Compose UI acquires/releases through it, and the Melody bridge acquires the same instance,
     * which is what makes "both front-ends share exactly one control channel" true by construction.
     */
    val sessions by lazy { SessionRegistry(scope) }

    /** UI-facing session view: polled snapshots plus the "会话时间" anchor (D-UI-3). */
    val sessionManager: SessionManager by lazy { SessionManager(sessions, scope) }

    /**
     * Classic Bluetooth link monitor used as the auto-session trigger source
     * (HANDOFF_AUTO_SESSION.md §6 step 1). Process-scoped so the service can start/stop it.
     */
    val classicConnections: ClassicConnectionMonitor by lazy { AndroidClassicConnectionMonitor(this) }

    /** Shared companion BLE endpoint resolver/cache across UI, Explorer, and auto-connect. */
    val gattCompanionResolver by lazy {
        com.Fusion.Btremix.device.session.GattCompanionResolver(
            ble = bleRepository,
            rfcomm = rfcomm,
            driverFactory = driverVmFactory,
            resolveDriverBundle = { definition -> packageRegistry.resolveDriverBundle(definition, driverRegistry) },
        )
    }

    /**
     * Opens a session without registering it, so the auto-connect hold can own the single registry
     * reference (HANDOFF_AUTO_SESSION.md §6 step 3).
     */
    private val autoSessionOpener: DeviceSessionOpener by lazy {
        DeviceSessionOpener(
            ble = bleRepository,
            rfcomm = rfcomm,
            runtime = deviceRuntime,
            sessionFactory = sessionFactory,
            packages = packages.registry,
            l2cap = l2cap,
            identityCache = deviceIdentityCache,
            companionResolver = gattCompanionResolver,
        )
    }

    /** Bonded classic + optional BLE scan discovery feeding the Devices page. */
    val deviceDiscovery: DeviceDiscoverySource by lazy {
        AndroidDeviceDiscoverySource(rfcomm, bleRepository, scope, identityCache = deviceIdentityCache)
    }

    /** `DevicePackage × discovered instance → DeviceEntry` for the Devices page. */
    val overrides by lazy { com.Fusion.Btremix.device.registry.DeviceOverrideStore(filesDir) }

    val deviceRegistry: DeviceRegistry by lazy {
        DeviceRegistry(
            overrides = overrides.state,
            enabledDevices = packageRepository.enabledDevices,
            discovery = deviceDiscovery,
            sessions = sessionManager.snapshots,
            scope = scope,
            batteryOf = { _, snapshot -> batteryPercentOf(snapshot) },
        )
    }

    /** Device artwork reader with monogram fallback handled by the UI (D-UI-5). */
    val artwork: AndroidDeviceArtworkProvider by lazy {
        AndroidDeviceArtworkProvider(
            overrides = overrides,
            assets = assets,
            packageDirectory = packageDirectory(),
            registry = packageRegistry,
        )
    }

    private val bridgeLog by lazy { MelodyBridgeLog() }

    /**
     * "Which paired devices does Melody have to see as supported?" (HANDOFF_MELODY_M3_PLAN.md §4 M3.1).
     * Device packages provide the Definitions with a `melody` section; the RFCOMM backend provides the
     * bonded classic devices. Keeping this process-scoped lets the service start for a paired-but-idle
     * headset, before any session exists (M3-D6).
     */
    val melodySupport: MelodySupportRegistry by lazy {
        MelodySupportRegistry(
            overrides = overrides.state,
            // Only enabled packages project into Melody: disabling a package must stop the panel
            // from offering it without restarting either process (§3.5C).
            enabledDevices = packageRepository.enabledDevices,
            packageVersionOf = { packageRegistry.find(it)?.version },
            rfcomm = rfcomm,
            scope = scope,
            onManagedChanged = { macs ->
                bridgeLog.event("melody.managed.refresh", "count" to macs.size, "macs" to macs.joinToString(","))
            },
            identityCache = deviceIdentityCache,
        )
    }

    /** Synthetic whitelist envelope builder; reads the M3.-1 template from the APK assets. */
    val melodyProjection: MelodyProjectionBuilder by lazy {
        MelodyProjectionBuilder(
            templates = AndroidMelodyTemplateSource(assets),
            capabilityOverrides = melodyCapabilityDebug,
            hasCustomIcon = { overrides.bytes(it) != null },
            hasPackageIcon = { packageId -> artwork.hasIcon(packageId) },
        )
    }

    /**
     * M4.1 experiment only: raw capability bits forced from `files/melody-capability-debug.txt`.
     * Always empty in a release build ([MelodyCapabilityDebug.read]), so shipping behaviour is the
     * rule table alone.
     *
     * Lazily initialised on purpose: an `Application` property initialiser runs before
     * `attachBaseContext`, where `filesDir` is not available yet.
     */
    private val melodyCapabilityDebug by lazy {
        MelodyCapabilityDebug.read(
            debugBuild = BuildConfig.DEBUG,
            file = File(filesDir, MelodyCapabilityDebug.FILE_NAME),
        )
    }

    override fun onCreate() {
        super.onCreate()
        if (android.os.Process.isIsolated()) return
        if (melodyCapabilityDebug.isNotEmpty()) {
            bridgeLog.event(
                "melody.capability.debug",
                "count" to melodyCapabilityDebug.size,
                "keys" to melodyCapabilityDebug.entries.joinToString(",") { "${it.key}=${it.value}" },
            )
        }
        scope.launch {
            try {
                driverBootstrap.load()
                packageBootstrap.load()
            } finally {
                bootstrapReady.complete(Unit)
            }
        }
        scope.launch { packageRepository.packages.collect { artwork.invalidate() } }
        melodySupport.start()
        com.Fusion.Btremix.fluidcloud.FluidCloudCapsuleController(this).start(scope)
        com.Fusion.Btremix.melody.popup.MelodyPopupController(this).start(scope)
        watchSessionsForMelodyBridge()
        // The switches are persisted, so a process that starts has to sync the boot receiver and
        // bring the auto-session foreground service back up (HANDOFF_AUTO_SESSION.md §6 step 4).
        // A background start may be refused by the platform; that is logged and retried on the next visible start.
        scope.launch {
            val current = runCatching { settings.settings.first() }.getOrNull()
            if (current != null) syncBootReceiverEnabled(current.startOnBoot)
            if (current?.autoSessionOnBluetoothConnect == true) startAutoSessionService()
        }
        // M6: detect a Melody update (install fingerprint changed) and arm the in-app/system prompt.
        runCatching { MelodyHostUpdateTracker.refresh(this) }
    }

    /**
     * Builds the auto-session connector for [AutoSessionService]
     * (HANDOFF_AUTO_SESSION.md §5). Kept here so the service stays a thin Android shell and the
     * connector can be exercised from JVM tests with fakes.
     */
    fun createAutoSessionConnector(
        scope: CoroutineScope,
        monitor: ClassicConnectionMonitor,
        enabled: StateFlow<Boolean>,
    ): AutoSessionConnector = AutoSessionConnector(
        monitor = monitor,
        devices = deviceRegistry.devices,
        sessions = sessionManager,
        packageRegistry = packages.registry,
        enabled = enabled,
        open = { mac, name, definition -> autoSessionOpener.openSession(mac, name, definition) },
        scope = scope,
        onEvent = ::logAutoSessionEvent,
    )

    /** Enables or disables [BootCompletedReceiver] to match the "开机启动" setting. */
    fun syncBootReceiverEnabled(enabled: Boolean) {
        runCatching {
            packageManager.setComponentEnabledSetting(
                ComponentName(this, BootCompletedReceiver::class.java),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }.onFailure { bridgeLog.warn("app.keepalive.boot_receiver_toggle_failed", it) }
    }

    /** Ensures enabled foreground services are running once package bootstrap has completed. */
    suspend fun ensureBackgroundServicesRunning(reason: String) {
        bootstrapReady.await()
        runCatching { melodySupport.refresh() }
        val managedCount = (sessions.managedMacs() + melodySupport.managedMacs()).distinct().size
        if (managedCount > 0 && !MelodySessionService.isRunning()) {
            startMelodyBridgeService(managedCount)
        }
        val autoSessionOn = runCatching {
            settings.settings.first().autoSessionOnBluetoothConnect
        }.getOrDefault(false)
        if (autoSessionOn && !AutoSessionService.isRunning()) {
            startAutoSessionService()
        }
        bridgeLog.event(
            "app.keepalive.ensure",
            "reason" to reason,
            "managed" to managedCount,
            "auto_session" to autoSessionOn,
            "melody_running" to MelodySessionService.isRunning(),
            "auto_running" to AutoSessionService.isRunning(),
        )
    }

    fun ensureBackgroundServicesRunningAsync(reason: String) {
        scope.launch { ensureBackgroundServicesRunning(reason) }
    }

    fun runKeepAliveInBackground(
        timeoutMs: Long = 8_000L,
        onFinished: () -> Unit,
        block: suspend () -> Unit,
    ) {
        scope.launch {
            try {
                withTimeoutOrNull(timeoutMs) { block() }
            } finally {
                onFinished()
            }
        }
    }

    /** Starts the auto-session foreground service; called from the Settings switch and app start. */
    fun startAutoSessionService() = startLocalService(AutoSessionService::class.java)

    suspend fun awaitBootstrapReady() = bootstrapReady.await()

    suspend fun handleBluetoothWakeBroadcast(connectedMacs: List<String>, reason: String) {
        handleBluetoothKeepAliveSync(connectedMacs, reason)
    }

    suspend fun handleBluetoothKeepAliveSync(connectedMacs: List<String>, reason: String): Int {
        awaitBootstrapReady()
        melodySupport.refresh()
        deviceRegistry.refresh()
        val keys = connectedMacs.map { it.trim().uppercase() }.toSet()
        val managed = sessions.managedMacs().isNotEmpty() ||
            melodySupport.managedMacs().any { it.uppercase() in keys } ||
            withTimeoutOrNull(750L) {
                deviceRegistry.devices.first { entries -> entries.any { it.key in keys } }
            } != null
        bridgeLog.event("bt.keepalive.match", "reason" to reason, "managed" to managed)
        if (!managed) return com.Fusion.Btremix.keepalive.BluetoothKeepAliveProtocol.RESULT_UNNEEDED
        if (!MelodySessionService.isRunning()) startMelodyBridgeService(keys.size)
        MelodySessionService.requestDoorbellFromHost()
        if (settings.settings.first().autoSessionOnBluetoothConnect) {
            if (!AutoSessionService.isRunning()) startAutoSessionService()
            AutoSessionService.requestReconcileNow(keys.toList())
        }
        return com.Fusion.Btremix.keepalive.BluetoothKeepAliveProtocol.RESULT_KEEP_BOUND
    }

    private fun hasConnectedDeviceFgsPermission(): Boolean =
        checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    fun startLocalService(type: Class<out android.app.Service>, ordinary: Boolean = false) {
        val intent = Intent(this, type)
        val extra = ServiceForegroundPolicy.EXTRA_FOREGROUND_REQUESTED
        if (!ordinary) {
            if (hasConnectedDeviceFgsPermission()) {
                val attempt = runCatching { checkNotNull(startForegroundService(intent.putExtra(extra, true))) }
                if (attempt.isSuccess) return
                bridgeLog.warn("bt.keepalive.foreground_denied", attempt.exceptionOrNull())
            } else {
                bridgeLog.event("bt.keepalive.foreground_permission_missing", "service" to type.simpleName)
            }
            if (!BluetoothKeepAliveService.isBound()) return
        }
        runCatching { checkNotNull(startService(intent.putExtra(extra, false))) }
            .onSuccess { bridgeLog.event("bt.keepalive.service_fallback", "service" to type.simpleName) }
            .onFailure { bridgeLog.warn("bt.keepalive.service_denied", it) }
    }

    /** Stops the service; its `onDestroy` releases every auto hold. */
    fun stopAutoSessionService() {
        runCatching { stopService(Intent(this, AutoSessionService::class.java)) }
            .onFailure { bridgeLog.warn("auto.session.service_stop_failed", it) }
    }

    /** Releases auto-connect holds outside the service lifecycle (e.g. service death races). */
    fun releaseAutoSessionHolds() {
        scope.launch { runCatching { sessionManager.releaseHolds(HoldReason.AUTO_CONNECT) } }
    }

    private fun logAutoSessionEvent(event: AutoSessionEvent) {
        when (event) {
            is AutoSessionEvent.Opened -> {
                bridgeLog.event(
                    "auto.session.opened",
                    "mac" to event.mac,
                    "package" to event.packageId,
                )
                activity.record(
                    kind = ActivityKind.CONNECTION,
                    title = "自动建立会话",
                    detail = event.packageId,
                    deviceId = event.mac,
                    packageId = event.packageId,
                )
            }
            is AutoSessionEvent.Failed -> {
                bridgeLog.warn("auto.session.failed", event.error)
                activity.record(
                    kind = ActivityKind.CONNECTION,
                    title = "自动建立会话失败",
                    detail = event.error?.message ?: event.error?.javaClass?.simpleName,
                    deviceId = event.mac,
                )
            }

            is AutoSessionEvent.Released -> {
                bridgeLog.event(
                    "auto.session.released",
                    "mac" to event.mac,
                    "reason" to event.reason,
                )
                activity.record(
                    kind = ActivityKind.CONNECTION,
                    title = "自动会话已释放",
                    detail = event.reason,
                    deviceId = event.mac,
                )
            }

            is AutoSessionEvent.Skipped -> bridgeLog.event(
                "auto.session.skipped",
                "mac" to event.mac,
                "reason" to event.reason,
            )

            is AutoSessionEvent.Link -> bridgeLog.event(
                "auto.session.link",
                "mac" to event.mac,
                "connected" to event.connected,
            )
        }
    }

    /**
     * Starts the Melody bridge service while there is a session *or* a managed device
     * (MELODY_BRIDGE_TRANSPORT_PLAN.md §7 strategy b, M3-D6).
     *
     * The host cannot bind to the service (package visibility, §8.1), so BtRemix has to announce itself.
     * Tying the service to the session/managed-device lifetime is what keeps the bridge from being a
     * permanent background service: a connected *or* paired headset is exactly when the Melody panel can
     * show anything, and the service stops itself again once neither remains and no client is bound.
     */
    private fun watchSessionsForMelodyBridge() {
        scope.launch {
            combine(sessions.managedMacsFlow, melodySupport.managedMacsFlow) { live, managed ->
                (live + managed).distinct()
            }.collect { macs ->
                if (macs.isNotEmpty()) startMelodyBridgeService(macs.size)
            }
        }
    }

    private fun startMelodyBridgeService(deviceCount: Int) {
        if (!hasMelodyHost()) {
            // Silent before: a host that is actually installed but filtered out by package visibility
            // looked exactly like "BtRemix was never started". One line is enough to tell them apart.
            bridgeLog.event(
                "melody.bridge.service_skipped",
                "reason" to "no_host",
                "devices" to deviceCount,
            )
            return
        }
        startLocalService(MelodySessionService::class.java)
    }

    /** The bridge is only useful when ColorOS Melody is installed; the `<queries>` entry makes this lookup legal. */
    private fun hasMelodyHost(): Boolean = runCatching {
        packageManager.getPackageInfo(MelodyCallPolicy.HOST_PACKAGE, 0)
    }.isSuccess
}
