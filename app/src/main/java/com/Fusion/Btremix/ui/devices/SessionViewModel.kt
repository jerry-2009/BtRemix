package com.Fusion.Btremix.ui.devices

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.core.activity.ActivityKind
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.session.DefinitionBoundSession
import com.Fusion.Btremix.device.registry.DeviceEntry
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceEvent
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.session.DeviceSessionOpener
import com.Fusion.Btremix.device.session.HoldReason
import com.Fusion.Btremix.device.session.SessionRegistry
import com.Fusion.Btremix.device.session.isLive
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class SessionUiState(
    val mac: String = "",
    val name: String? = null,
    val packageDisplayName: String? = null,
    val author: String? = null,
    val deviceType: String? = null,
    val definition: LoadedDeviceDefinition? = null,
    val lifecycle: DeviceLifecycleState = DeviceLifecycleState.Created,
    val state: Map<String, StateEntry> = emptyMap(),
    val elapsedSeconds: Long = 0,
    val recentEvents: List<String> = emptyList(),
    val pendingActionId: String? = null,
    val actionError: String? = null,
    val error: String? = null,
    val opening: Boolean = true,
    val releasing: Boolean = false,
    val released: Boolean = false,
)

internal data class ResolvedSessionDescriptor(
    val entry: DeviceEntry?,
    val definition: LoadedDeviceDefinition?,
    val displayName: String?,
)

internal suspend fun resolveSessionDescriptor(
    mac: String,
    name: String?,
    packagesReady: StateFlow<Boolean>,
    devices: StateFlow<List<DeviceEntry>>,
    refreshDevices: () -> Unit,
    existingSession: ProtocolSession?,
    findPackageDefinition: (String) -> LoadedDeviceDefinition?,
    lookupTimeoutMs: Long = 500L,
): ResolvedSessionDescriptor {
    packagesReady.first { it }
    val entry = devices.value.firstOrNull { it.key == mac }
        ?: if (existingSession == null) {
            refreshDevices()
            withTimeoutOrNull(lookupTimeoutMs) {
                devices.mapNotNull { list -> list.firstOrNull { it.key == mac } }.first()
            }
        } else {
            null
        }
    val definition = entry?.let { findPackageDefinition(it.definitionId) }
        ?: (existingSession as? DefinitionBoundSession)?.definition
    return ResolvedSessionDescriptor(
        entry = entry,
        definition = definition,
        displayName = name ?: entry?.name,
    )
}

/**
 * Device Session (DEVICE_CENTER_UI_PLAN §5.3, D-UI-3).
 *
 * Acquires the shared session on entry ([SessionRegistry.acquire]) and releases it on exit unless
 * "后台运行" is on, in which case an app-scoped hold keeps the connection alive. The control area
 * reuses `DefinitionRenderer`, so only the existing nine UI node types are supported this milestone.
 */
class SessionViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BtRemixApplication
    private val opener = DeviceSessionOpener(
        ble = app.bleRepository,
        rfcomm = app.rfcomm,
        runtime = app.deviceRuntime,
        sessionFactory = app.sessionFactory,
        packages = app.packages.registry,
        l2cap = app.l2cap,
        identityCache = app.deviceIdentityCache,
        companionResolver = app.gattCompanionResolver,
    )

    private val mutableState = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = mutableState.asStateFlow()

    private var session: ProtocolSession? = null
    private var currentMac: String? = null
    private var startedAtMillis: Long = 0
    private val collectors = mutableListOf<Job>()
    private var openJob: Job? = null
    private var timerJob: Job? = null

    fun open(mac: String, name: String? = null) {
        val normalized = SessionRegistry.normalize(mac)
        if (session != null && currentMac == normalized && session?.lifecycle?.value?.isLive() == true) {
            startCollecting()
            return
        }
        openJob?.cancel()
        openJob = viewModelScope.launch {
            mutableState.update { it.copy(opening = true, error = null, releasing = false, released = false) }
            val resolved = resolveSessionDescriptor(
                mac = normalized,
                name = name,
                packagesReady = app.packageBootstrap.ready,
                devices = app.deviceRegistry.devices,
                refreshDevices = app.deviceRegistry::refresh,
                existingSession = app.sessions.find(normalized),
                findPackageDefinition = { id -> app.packages.registry.findEnabledDevice(id)?.definition },
            )
            val entry = resolved.entry
            val definition = resolved.definition
            val displayName = resolved.displayName
            app.activity.registerDeviceName(normalized, displayName ?: entry?.packageDisplayName)
            runCatching {
                val existingSnapshot = app.sessions.snapshot(normalized)
                if (existingSnapshot != null && !existingSnapshot.lifecycle.isLive()) {
                    runCatching { app.sessions.close(normalized) }
                }
                app.sessionManager.noteHeld(normalized)
                opener.acquire(
                    registry = app.sessions,
                    mac = normalized,
                    name = displayName,
                    definition = definition,
                )
            }.onSuccess { active ->
                session = active
                currentMac = normalized
                startedAtMillis = System.currentTimeMillis()
                val resolvedDefinition = definition ?: (active as? DefinitionBoundSession)?.definition
                mutableState.update {
                    it.copy(
                        mac = normalized,
                        name = displayName,
                        packageDisplayName = entry?.packageDisplayName ?: resolvedDefinition?.displayName,
                        author = entry?.author ?: resolvedDefinition?.manifest?.author,
                        deviceType = entry?.deviceType ?: resolvedDefinition?.manifest?.deviceType,
                        definition = resolvedDefinition,
                        lifecycle = active.lifecycle.value,
                        state = active.state.entries.value,
                        opening = false,
                        error = null,
                    )
                }
                startCollecting()
            }.onFailure { failure ->
                mutableState.update { it.copy(opening = false, error = failure.message ?: "无法建立会话") }
            }
        }
    }

    fun execute(action: DeviceAction) {
        val active = session ?: return
        viewModelScope.launch {
            mutableState.update { it.copy(pendingActionId = action.id, actionError = null) }
            when (val result = active.execute(action)) {
                is ActionResult.Success -> mutableState.update { it.copy(pendingActionId = null) }
                is ActionResult.Failure -> mutableState.update {
                    it.copy(pendingActionId = null, actionError = result.error.message)
                }
            }
        }
    }

    fun clearActionError() = mutableState.update { it.copy(actionError = null) }

    fun retry() {
        val mac = mutableState.value.mac
        session = null
        currentMac = null
        if (mac.isNotBlank()) open(mac, mutableState.value.name)
    }

    fun releaseSession(onReleased: () -> Unit = {}) {
        val mac = currentMac ?: mutableState.value.mac.takeIf { it.isNotBlank() }?.let(SessionRegistry::normalize) ?: return
        if (mutableState.value.releasing) return
        openJob?.cancel()
        openJob = null
        cancelCollectors()
        session = null
        currentMac = null
        mutableState.update { it.copy(releasing = true, pendingActionId = null, actionError = null) }
        viewModelScope.launch {
            withContext(NonCancellable) {
                runCatching { app.sessionManager.forceRelease(mac) }
                app.activity.record(
                    kind = ActivityKind.CONNECTION,
                    title = "手动释放会话",
                    deviceId = mac,
                )
            }
            mutableState.update {
                it.copy(
                    lifecycle = DeviceLifecycleState.Disconnected,
                    state = emptyMap(),
                    elapsedSeconds = 0,
                    releasing = false,
                    released = true,
                    opening = false,
                    error = null,
                    recentEvents = (listOf("会话已手动释放") + it.recentEvents).take(EVENT_LIMIT),
                )
            }
            onReleased()
        }
    }

    /**
     * Called when the screen leaves. With [backgroundRun] the connection is kept alive through an
     * app-scoped hold; otherwise the reference is released immediately.
     */
    fun leave(backgroundRun: Boolean) {
        cancelCollectors()
        val mac = currentMac ?: return
        if (backgroundRun) {
            app.sessionManager.hold(mac, HoldReason.BACKGROUND_RUN)
        } else {
            app.sessionManager.noteReleased(mac)
            app.sessions.releaseAsync(mac)
        }
        session = null
        currentMac = null
    }

    override fun onCleared() {
        super.onCleared()
        // Safety net: a ViewModel destroyed without an explicit leave() must not leak its reference.
        openJob?.cancel()
        openJob = null
        cancelCollectors()
        val mac = currentMac
        if (mac != null) {
            app.sessions.releaseAsync(mac)
            app.sessionManager.noteReleased(mac)
        }
        session = null
        currentMac = null
    }

    private fun startCollecting() {
        val active = session ?: return
        cancelCollectors()
        collectors += viewModelScope.launch {
            active.lifecycle.collect { lifecycle -> mutableState.update { it.copy(lifecycle = lifecycle) } }
        }
        collectors += viewModelScope.launch {
            active.state.entries.collect { entries -> mutableState.update { it.copy(state = entries) } }
        }
        collectors += viewModelScope.launch {
            active.events.collect { event -> onEvent(event) }
        }
        timerJob = viewModelScope.launch {
            while (isActive) {
                mutableState.update { it.copy(elapsedSeconds = (System.currentTimeMillis() - startedAtMillis) / 1000) }
                delay(1_000)
            }
        }
    }

    private fun cancelCollectors() {
        collectors.forEach(Job::cancel)
        collectors.clear()
        timerJob?.cancel()
        timerJob = null
    }

    private fun onEvent(event: DeviceEvent) {
        val mac = currentMac
        if (mac != null) app.activity.recordEvent(mac, event)
        val line = when (event) {
            is DeviceEvent.LifecycleChanged -> "生命周期 ${event.previous::class.simpleName} → ${event.current::class.simpleName}"
            is DeviceEvent.ActionStarted -> "动作开始 ${event.action.id}"
            is DeviceEvent.ActionCompleted -> "动作完成 ${event.action.id}"
            is DeviceEvent.ActionFailed -> "动作失败 ${event.action.id}: ${event.error.message}"
            is DeviceEvent.StateChanged -> "状态 ${event.key} 更新"
            is DeviceEvent.Error -> "错误 ${event.error.message}"
            is DeviceEvent.DecodeDiagnostic -> "诊断 ${event.decoderId}: ${event.error}"
            else -> null
        } ?: return
        mutableState.update { it.copy(recentEvents = (listOf(line) + it.recentEvents).take(EVENT_LIMIT)) }
    }

    private companion object {
        const val EVENT_LIMIT = 20
    }
}
