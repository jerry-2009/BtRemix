package com.Fusion.Btremix.fluidcloud

import android.app.BroadcastOptions
import android.content.Intent
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.definition.session.DefinitionBoundSession
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.melody.api.MelodyArtworkContract
import com.Fusion.Btremix.melody.bridge.MelodyBridgeLog
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol as P
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class FluidCloudCapsuleController(private val app: BtRemixApplication) {
    private val log = MelodyBridgeLog()

    fun start(scope: CoroutineScope) = scope.launch {
        app.settings.settings.map { it.fluidCloudCapsule }.distinctUntilChanged().collectLatest { enabled ->
            if (!enabled) return@collectLatest
            coroutineScope {
                val jobs = mutableMapOf<String, Pair<ProtocolSession, Job>>()
                combine(app.sessions.managedMacsFlow, app.sessions.sessionRevision) { _, _ ->
                    app.sessions.managedMacsFlow.value
                }.collect { macs ->
                    jobs.entries.removeAll { (mac, watcher) ->
                        val replaced = app.sessions.find(mac) !== watcher.first
                        if (replaced) watcher.second.cancel()
                        replaced
                    }
                    for (mac in macs) {
                        val session = app.sessions.find(mac) ?: continue
                        jobs.getOrPut(mac) { session to launch { observe(mac, session) } }
                    }
                }
            }
        }
    }

    private suspend fun observe(mac: String, session: ProtocolSession) {
        val policy = FluidCloudTriggerPolicy()
        combine(session.lifecycle, session.state.entries, ::Pair).collectLatest { (state, entries) ->
            val support = app.melodySupport.support(mac)
            val definition = (session as? DefinitionBoundSession)?.definition ?: support?.definition
            val payload = FluidCloudBatteryExtractor.extract(entries, definition)
            var decision = policy.decide(state, payload)
            while (decision is FluidCloudDecision.Delay) {
                delay(decision.delayMs)
                decision = policy.decide(state, payload)
            }
            val mode = when (decision) {
                is FluidCloudDecision.Show -> P.MODE_SHOW
                is FluidCloudDecision.Update -> P.MODE_UPDATE
                else -> return@collectLatest
            }
            runCatching {
                val config = app.overrides.state.value[mac.uppercase()]
                if (config?.mode == com.Fusion.Btremix.device.registry.OverrideMode.EXCLUDED) return@collectLatest
                val model = config?.customName ?: definition?.manifest?.displayName ?: support?.name ?: mac
                val intent = Intent(P.ACTION_CAPSULE).setPackage(P.TARGET_PACKAGE)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    .putExtra(P.EXTRA_MAC, mac)
                    .putExtra(P.EXTRA_MODEL, model)
                    .putExtra(P.EXTRA_NAME, config?.customName ?: support?.name ?: session.device.name ?: model)
                    .putExtra(P.EXTRA_MODE, mode)
                    .putExtra(P.EXTRA_BATTERY, payload!!.battery)
                    .putExtra(P.EXTRA_OVER_EAR, payload.overEar)
                    .putExtra(P.EXTRA_URI, MelodyArtworkContract.buildUriString(mac))
                runCatching { definition?.id?.let { app.artwork.iconBytes(mac, it) } }.getOrNull()
                    ?.takeIf { it.size <= P.MAX_INLINE_ICON_BYTES }
                    ?.let { intent.putExtra(P.EXTRA_ICON, it) }
                val current = session.lifecycle.value
                if (app.sessions.find(mac) !== session ||
                    (current != DeviceLifecycleState.Ready && current != DeviceLifecycleState.RefreshingState)
                ) return@collectLatest
                app.sendBroadcast(intent, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
                log.event("fluid.capsule.sent", "mac" to mac, "mode" to mode)
            }.onFailure { log.warn("fluid.capsule.failed", it) }
        }
    }
}
