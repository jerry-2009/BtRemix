package com.Fusion.Btremix.melody.bridge

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.ui.UiNodeGateEvaluator
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.StateValue
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks per-MAC gating fingerprints so [MelodyBridgeBinder] only broadcasts `onSupportChanged()`
 * when a session enters `Ready` or a state referenced by UI/ANC gating changes (ignoring high-rate
 * non-gating keys such as battery or RSSI).
 */
internal class MelodyGatingTracker {

    private data class TrackedState(
        val wasReady: Boolean,
        val fingerprint: String,
    )

    private val entries = ConcurrentHashMap<String, TrackedState>()

    fun shouldReproject(
        mac: String,
        definition: LoadedDeviceDefinition?,
        lifecycle: DeviceLifecycleState,
        stateValues: Map<String, StateValue>,
    ): Boolean {
        val isReady = lifecycle is DeviceLifecycleState.Ready
        val fingerprint = if (definition != null) {
            UiNodeGateEvaluator.gatingFingerprint(definition, stateValues)
        } else {
            ""
        }
        val previous = entries[mac]
        entries[mac] = TrackedState(wasReady = isReady, fingerprint = fingerprint)
        if (previous == null) return isReady
        if (!previous.wasReady && isReady) return true
        return previous.fingerprint != fingerprint
    }

    fun forget(mac: String) {
        entries.remove(mac)
    }
}
