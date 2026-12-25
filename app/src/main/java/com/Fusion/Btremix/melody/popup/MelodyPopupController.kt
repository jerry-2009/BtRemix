package com.Fusion.Btremix.melody.popup

import android.app.BroadcastOptions
import android.content.Intent
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.device.registry.OverrideMode
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.ProtocolSession
import com.Fusion.Btremix.fluidcloud.FluidCloudBatteryExtractor
import com.Fusion.Btremix.fluidcloud.FluidCloudBatteryPayload
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.bridge.MelodyBridgeLog
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import com.Fusion.Btremix.melody.popup.MelodyPopupProtocol as P
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal class MelodyPopupController(private val app: BtRemixApplication) {
    private val log = MelodyBridgeLog()

    // Keep consumption across toggle changes and cooldown across registry replacements.
    private class Watch {
        val policy = MelodyPopupTriggerPolicy()
        var session = WeakReference<ProtocolSession>(null)
        var job: Job? = null
    }

    fun start(scope: CoroutineScope) = scope.launch {
        val watches = mutableMapOf<String, Watch>()
        app.settings.settings.map { it.melodyConnectedPopup }.distinctUntilChanged().collectLatest { enabled ->
            if (!enabled) return@collectLatest
            coroutineScope {
                app.sessions.sessionRevision.collect {
                    for ((mac, watch) in watches) {
                        if (watch.session.get() !== app.sessions.find(mac)) {
                            watch.job?.cancelAndJoin()
                            watch.policy.disconnect()
                            watch.session.clear()
                        }
                    }
                    for (mac in app.sessions.managedMacs()) {
                        val session = app.sessions.find(mac) ?: continue
                        val watch = watches.getOrPut(mac, ::Watch)
                        if (watch.session.get() === session && watch.job?.isActive == true) continue
                        watch.session = WeakReference(session)
                        watch.job = launch { observe(mac, session, watch.policy) }
                    }
                }
            }
        }
    }

    private suspend fun observe(mac: String, session: ProtocolSession, policy: MelodyPopupTriggerPolicy) = coroutineScope {
        combine(session.lifecycle, session.state.entries, app.melodySupport.managedMacsFlow) { state, entries, _ ->
            val device = app.melodySupport.support(mac)
            Triple(state, device, device?.let { FluidCloudBatteryExtractor.extract(entries, it.definition) })
        }.collectLatest { (state, device, payload) ->
            fun decide() = policy.decide(state, payload) { P.unlocked(app) }
            var decision = decide()
            while (decision is MelodyPopupDecision.Delay) {
                delay(decision.remainingMs)
                decision = decide()
            }
            when (decision) {
                MelodyPopupDecision.SkipLocked -> skipped(mac, "locked")
                is MelodyPopupDecision.Show -> if (device != null) {
                    // A later battery tick may cancel the grace timer, but must not cancel a consumed show.
                    val selected = decision.payload
                    launch {
                        try {
                            send(device, session, selected)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            log.warn("melody.popup.send_failed", error)
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    private suspend fun send(device: MelodyManagedDevice, session: ProtocolSession, payload: FluidCloudBatteryPayload) {
        val mac = device.mac
        val identity = MelodyProviderMerge.identityOf(app.melodyProjection.build(device))
            ?: return skipped(mac, "identity")
        val model = device.definition.manifest.displayName
        val intent = Intent(P.ACTION_SHOW_CONNECTED_POPUP).setPackage(P.TARGET_PACKAGE)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(P.EXTRA_MAC, mac)
            .putExtra(P.EXTRA_MODEL, model)
            .putExtra(P.EXTRA_NAME, device.customName ?: device.name ?: session.device.name ?: identity.name)
            .putExtra(P.EXTRA_PRODUCT_ID, identity.hexId)
            .putExtra(P.EXTRA_PRODUCT_TYPE, identity.type)
            .putExtra(P.EXTRA_COLOR_ID, 0)
            .putExtra(P.EXTRA_BATTERY, payload.battery)
            .putExtra(P.EXTRA_OVER_EAR, payload.overEar)
        runCatching { app.artwork.iconBytes(mac, device.definitionId) }.getOrNull()
            ?.takeIf { it.size in 1..P.MAX_INLINE_ICON_BYTES }?.let { intent.putExtra(P.EXTRA_ICON, it) }

        currentCoroutineContext().ensureActive()
        if (app.overrides.state.value[mac]?.mode == OverrideMode.EXCLUDED) return skipped(mac, "excluded")
        val current = session.lifecycle.value
        if (app.sessions.find(mac) !== session || app.melodySupport.support(mac)?.definitionId != device.definitionId ||
            (current != DeviceLifecycleState.Ready && current != DeviceLifecycleState.RefreshingState)
        ) return skipped(mac, "session_changed")
        if (!P.unlocked(app)) return skipped(mac, "locked")
        app.sendBroadcast(intent, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
        log.event("melody.popup.sent", "mac" to mac)
    }

    private fun skipped(mac: String, reason: String) =
        log.event("melody.popup.skipped", "mac" to mac, "reason" to reason)
}
