package com.Fusion.Btremix.melody.hook

import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClients
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeInstaller
import com.Fusion.Btremix.melody.hook.injection.MelodyInjectionInstaller
import com.Fusion.Btremix.melody.hook.observation.MelodyObservationInstaller
import com.Fusion.Btremix.melody.hook.settings.MelodyWirelessSettingsInjection
import com.Fusion.Btremix.melody.api.MelodyAnchorPrefs
import com.Fusion.Btremix.melody.api.MelodyAnchorReport
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorHost
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * libxposed API 101 entry point for the Melody bridge (MELODY_BRIDGE_SPEC §11.1).
 *
 * The framework instantiates this class once per injected process generation. M0 only proved that the
 * module is installed, scoped and loaded; since M1 the host branch also installs the read-only
 * observation hooks. Every installer is wrapped in `runCatching`, so a host update that removes an
 * anchor degrades to a missing-anchor log line instead of a crash inside `com.oplus.melody`.
 *
 * The switch set grew with the milestones: `melody_bridge.observation_enabled` (M1, default on) and
 * `melody_bridge.bridge_enabled` (M2b, default on) are opt-out diagnostics, while
 * `melody_bridge.injection_enabled` (M3.3, default off) is the opt-in that synthesises whitelist rows.
 * When the remote preference pipe is unavailable observation/bridge stay on and injection stays off.
 */
class MelodyBridgeEntry : XposedModule() {

    private var actualProcess: String? = null

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        actualProcess = runCatching { param.processName }.getOrNull()
        if (actualProcess?.substringBefore(':') in com.Fusion.Btremix.keepalive.BluetoothKeepAliveProtocol.BLUETOOTH_PACKAGES) return
        val log = MelodyLog(this)
        log.event(
            "melody.scope.loaded",
            "stage" to "module",
            "process" to param.processName,
            "system_server" to param.isSystemServer,
        )
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        val packageName = runCatching { param.packageName }.getOrNull()
        if (packageName == MYDEVICES_PACKAGE) {
            if (!(actualProcess ?: param.applicationInfo.processName).orEmpty().contains(':')) {
                runCatching { com.Fusion.Btremix.melody.hook.fluidcloud.MyDevicesFluidCloudHook(this).install() }
            }
            return
        }
        if (packageName in com.Fusion.Btremix.keepalive.BluetoothKeepAliveProtocol.BLUETOOTH_PACKAGES) {
            runCatching {
                val processName = actualProcess ?: param.applicationInfo.processName
                if (!processName.orEmpty().contains(':')) {
                    com.Fusion.Btremix.melody.hook.bluetooth.BluetoothKeepAliveInstaller(
                        module = this, log = MelodyLog(this), processName = processName,
                    ).install()
                }
            }
            return
        }
        val log = MelodyLog(this)
        // The scope is a fixed list (scope.list); anything else - an over-broad scope, or the module
        // being enabled for a system package - must not install a branch by accident.
        if (packageName != HOST_PACKAGE && packageName != SETTINGS_PACKAGE) {
            log.event("melody.scope.skipped", "package" to packageName)
            return
        }
        val processName = actualProcess ?: runCatching { param.applicationInfo.processName }.getOrNull()
        log.event(
            "melody.scope.loaded",
            "stage" to "package",
            "package" to packageName,
            "process" to processName,
            "first_package" to runCatching { param.isFirstPackage }.getOrNull(),
        )
        // M6 debug override, read before the branch so it also applies to the settings process.
        MelodyHostGateOverrides.installId = modulePref(log, MelodyAnchorPrefs.INSTALL_OVERRIDE)
        val anchorDataDirs = anchorDataDirs(param)
        if (packageName == SETTINGS_PACKAGE) {
            beginAnchorSession(log, param, MelodyAnchorHost.Settings, anchorDataDirs)
            installSettingsBranch(log, param.defaultClassLoader, processName)
            finishAnchorSession(this, log, MelodyAnchorHost.Settings, anchorDataDirs)
            return
        }
        // M5.4 D-26: debug-only overrides for the host version gate, so the fail branch can be
        // exercised on a real device without a substitute APK. Both default to empty (= no override).
        MelodyHostGateOverrides.range = modulePref(log, KEY_HOST_VERSIONS_OVERRIDE)
        MelodyHostGateOverrides.version = modulePref(log, KEY_HOST_VERSION_OVERRIDE)
        beginAnchorSession(log, param, MelodyAnchorHost.Melody, anchorDataDirs)
        // This framework preference gates load-time observation only. The app controls
        // structured event forwarding independently through IMelodyBridgeListener.
        val diagnostics = startupObservationEnabled(log)
        if (diagnostics) log.enableStartupObservation()
        if (!diagnostics || !observationEnabled(log)) {
            log.event(
                "melody.observation.disabled",
                "process" to processName,
                "reason" to if (!diagnostics) "diagnostics_off" else "observation_off",
            )
        } else {
            runCatching {
                MelodyObservationInstaller(
                    module = this,
                    log = log,
                    loader = param.defaultClassLoader,
                    processName = processName,
                ).install()
            }.onFailure { log.warn("melody.observation.install_failed", it) }
        }
        val bridge = bridgeEnabled(log)
        if (!bridge) {
            log.event("melody.bridge.disabled", "process" to processName)
        } else {
            val transportV2 = transportV2Enabled(log)
            MelodyBridgeClients.setTransportV2Enabled(transportV2)
            log.event("melody.transport.config", "process" to processName, "v2_enabled" to transportV2)
            runCatching {
                MelodyBridgeInstaller(module = this, log = log, processName = processName).install()
            }.onFailure { log.warn("melody.bridge.install_failed", it) }
        }
        // M3.3/M3.4: while the module is enabled and scoped to the host, the projection hooks are
        // always installed - there is no separate "injection" switch (decision M3-D5, revised
        // 2026-10-04: "模块开着就要一直 hook"). The hooks still need the bridge for the projection
        // envelopes; without it (or before it connects) they simply find no data and stay inert.
        runCatching {
            MelodyInjectionInstaller(
                module = this,
                log = log,
                loader = param.defaultClassLoader,
                processName = processName,
                hostApkPath = runCatching { param.applicationInfo.sourceDir }.getOrNull(),
            ).install()
        }.onFailure { log.warn("melody.injection.install_failed", it) }
        finishAnchorSession(this, log, MelodyAnchorHost.Melody, anchorDataDirs)
    }

    private fun anchorDataDirs(param: XposedModuleInterface.PackageLoadedParam): List<String> =
        runCatching {
            val info = param.applicationInfo
            listOfNotNull(info.dataDir, info.deviceProtectedDataDir)
                .filter { it.isNotBlank() }
                .distinct()
        }.getOrDefault(emptyList())

    /**
     * M6: opens the process-scoped anchor session before any hook resolves a class, feeding it the
     * report cached for the *same* install fingerprint. A different (or missing) fingerprint
     * means "Melody was updated or this is the first run", which is exactly when the resolver has to
     * scan with DexKit again.
     */
    private fun beginAnchorSession(
        log: MelodyLog,
        param: XposedModuleInterface.PackageLoadedParam,
        host: MelodyAnchorHost,
        dataDirs: List<String>,
    ) {
        val applicationInfo = runCatching { param.applicationInfo }.getOrNull()
        val computed = MelodyInstallId.of(applicationInfo)
        val hasOverride = MelodyHostGateOverrides.installId != null
        val installId = MelodyHostGateOverrides.installId ?: computed
        val processName = actualProcess ?: applicationInfo?.processName
            ?: host.hostPackage
        val localCached = if (!hasOverride) {
            MelodyHostAnchorCache.read(dataDirs, host, processName, installId)
        } else {
            null
        }
        val persisted = if (localCached == null) {
            runCatching { MelodyAnchorReport.decode(modulePref(log, MelodyAnchorPrefs.reportKey(host.hostPackage))) }
                .getOrNull()
        } else {
            null
        }
        if (localCached == null && persisted != null && persisted.installId != installId) {
            log.event(
                "melody.host.update",
                "host" to host.hostPackage,
                "from" to persisted.installId,
                "to" to installId,
                "previous_version" to (persisted.version ?: "?"),
            )
        }
        runCatching {
            MelodyAnchorSession.begin(
                log = log,
                loader = param.defaultClassLoader,
                processName = processName,
                host = host,
                installId = installId,
                cached = localCached,
                apkPath = applicationInfo?.sourceDir,
            )
        }.onFailure { log.warn("melody.anchor.session_failed", it) }
    }

    /** M6: closes the session, persists host-local cache, and hands the report to the broadcaster. */
    private fun finishAnchorSession(
        module: XposedModule,
        log: MelodyLog,
        host: MelodyAnchorHost,
        dataDirs: List<String>,
    ) {
        val installId = MelodyAnchorSession.installId ?: MelodyInstallId.of(null)
        val report = runCatching { MelodyAnchorSession.finish() }.getOrNull() ?: return
        if (MelodyHostGateOverrides.installId == null) {
            MelodyHostAnchorCache.write(dataDirs, host, installId, report)
        }
        if (host.hostPackage == HOST_PACKAGE) {
            MelodyBridgeClients.setPendingAnchorReport(
                MelodyBridgeClients.PendingAnchorReport(
                    installId = installId,
                    hostPackage = host.hostPackage,
                    report = report,
                ),
            )
        }
        runCatching {
            MelodyAnchorBroadcaster(
                module = module,
                log = log,
                report = report,
                installId = installId,
                hostPackage = host.hostPackage,
            ).install()
        }.onFailure { log.warn("melody.host.anchors_broadcaster_failed", it) }
    }

    /**
     * `com.oplus.wirelesssettings` branch (M3.4c): the Bluetooth device detail page is rendered by the
     * settings app, not by Melody, so its dynamic "耳机功能" row is inserted from inside that process
     * (see [MelodyWirelessSettingsInjection]).
     *
     * Only this one hook is installed here - no observation, no doorbell, no provider injection: the
     * settings process has no need for the bridge, and its own whitelist copy is what the hook reads.
     */
    private fun installSettingsBranch(
        log: MelodyLog,
        loader: ClassLoader,
        processName: String?,
    ) {
        log.event("melody.settings.branch", "process" to processName)
        runCatching {
            MelodyWirelessSettingsInjection(module = this, log = log, loader = loader).install()
        }.onFailure { log.warn("melody.settings.install_failed", it) }
    }

    /**
     * Reads the module preference pipe. Defaults to enabled on any error so a flaky framework state
     * never silently disables the M1 observation that the milestone is validated with.
     */
    private fun observationEnabled(log: MelodyLog): Boolean = runCatching {
        getRemotePreferences(MODULE_PREFS).getBoolean(KEY_OBSERVATION_ENABLED, true)
    }.getOrElse {
        log.warn("melody.observation.prefs_unavailable", it)
        true
    }

    /**
     * M2b link switch; defaults to enabled for the same reason observation does. Turning it off leaves the
     * module installed but stops this process from registering the doorbell receiver, so it keeps using the
     * cold-start cache instead of the live bridge (the service itself is started by BtRemix, not by us).
     */
    private fun bridgeEnabled(log: MelodyLog): Boolean = runCatching {
        getRemotePreferences(MODULE_PREFS).getBoolean(KEY_BRIDGE_ENABLED, true)
    }.getOrElse {
        log.warn("melody.bridge.prefs_unavailable", it)
        true
    }

    /** Feature flag for the v2 `IMelodyTransport` control channel; defaults on with remote rollback. */
    private fun transportV2Enabled(log: MelodyLog): Boolean = runCatching {
        getRemotePreferences(MODULE_PREFS).getBoolean(KEY_IPC_TRANSPORT_V2_ENABLED, true)
    }.getOrElse {
        log.warn("melody.transport.prefs_unavailable", it)
        true
    }

    /** M5.4 D-29; defaults off, so collecting evidence in M5.5 is an explicit opt-in. */
    private fun startupObservationEnabled(log: MelodyLog): Boolean = runCatching {
        getRemotePreferences(MODULE_PREFS).getBoolean(KEY_DIAGNOSTICS_ENABLED, false)
    }.getOrElse {
        log.warn("melody.diag.prefs_unavailable", it)
        false
    }

    /** A string preference from the module pipe; `null` (no override) on any error. */
    private fun modulePref(log: MelodyLog, key: String): String? = runCatching {
        getRemotePreferences(MODULE_PREFS).getString(key, null)?.trim()?.ifEmpty { null }
    }.getOrElse {
        log.warn("melody.prefs.string_unavailable", it)
        null
    }

    companion object {
        /** logcat tag used by the module; `logcat -s BtRemixMelody` shows the load events. */
        const val TAG: String = MelodyLog.TAG

        const val HOST_PACKAGE: String = "com.oplus.melody"

        /** Declared in `scope.list` from M3.4c onwards; the Bluetooth detail page lives here. */
        const val SETTINGS_PACKAGE: String = "com.oplus.wirelesssettings"

        /** Module preference group; only the observation/bridge diagnostics are still switchable. */
        const val MODULE_PREFS: String = "melody_bridge"
        const val KEY_OBSERVATION_ENABLED: String = "observation_enabled"
        const val KEY_BRIDGE_ENABLED: String = "bridge_enabled"
        const val KEY_IPC_TRANSPORT_V2_ENABLED: String = "ipc_transport_v2_enabled"

        /** M5.4 D-26 debug overrides; empty by default, see [MelodyHostGateOverrides]. */
        const val KEY_HOST_VERSIONS_OVERRIDE: String = "host_versions_override"
        const val KEY_HOST_VERSION_OVERRIDE: String = "host_version_override"

        /** Optional framework override for early observation hooks. */
        const val KEY_DIAGNOSTICS_ENABLED: String = "diagnostics_enabled"
    }
}

private const val MYDEVICES_PACKAGE = com.Fusion.Btremix.fluidcloud.FluidCloudProtocol.TARGET_PACKAGE
