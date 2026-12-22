package com.Fusion.Btremix.keepalive

import com.Fusion.Btremix.keepalive.BluetoothKeepAliveProtocol as Protocol

enum class BindMode { IMPORTANT, AUTO_CREATE, BROADCAST }

sealed interface Effect {
    data class Bind(val mode: BindMode) : Effect
    data class Retry(val delayMs: Long) : Effect
    data class Debounce(val delayMs: Long) : Effect
    data object UnbindNow : Effect
    data object Sync : Effect
    data object None : Effect
}

/** Serialized by the client handler. Each MAC survives until its last audio profile drops. */
class BluetoothKeepAlivePolicy {
    private val profiles = mutableMapOf<String, MutableSet<Int>>()
    val connectedAudioMacs get() = profiles.keys.toSet()
    var bound = false
        private set
    var bindingInFlight = false
        private set
    var rebindAttempt = 0
        private set
    var suppressedForCurrentSet = false
        private set

    fun onAudioProfileChanged(mac: String, connected: Boolean, profile: Int = 0): Effect {
        val key = mac.trim().uppercase()
        val before = connectedAudioMacs
        if (connected) profiles.getOrPut(key) { mutableSetOf() }.add(profile)
        else profiles[key]?.let {
            it.remove(profile)
            if (it.isEmpty()) profiles.remove(key)
        }
        return changed(before)
    }

    fun onSeedConnected(macs: Collection<String>, profile: Int = 0): Effect {
        val before = connectedAudioMacs
        macs.forEach { profiles.getOrPut(it.trim().uppercase()) { mutableSetOf() }.add(profile) }
        return changed(before)
    }

    fun onAclDisconnected(mac: String): Effect {
        val before = connectedAudioMacs
        profiles.remove(mac.trim().uppercase())
        return changed(before)
    }

    fun onAdapterOff(): Effect {
        profiles.clear()
        suppressedForCurrentSet = false
        rebindAttempt = 0
        return release()
    }

    private fun changed(before: Set<String>): Effect {
        if (before == connectedAudioMacs) return Effect.None
        suppressedForCurrentSet = false
        rebindAttempt = 0
        return when {
            profiles.isEmpty() -> Effect.Debounce(Protocol.UNBIND_DEBOUNCE_MS)
            bound -> Effect.Sync
            else -> retry()
        }
    }

    fun retry(): Effect {
        if (bound || bindingInFlight || suppressedForCurrentSet || profiles.isEmpty()) return Effect.None
        bindingInFlight = true
        return Effect.Bind(BindMode.IMPORTANT)
    }

    fun failed(mode: BindMode): Effect = when (mode) {
        BindMode.IMPORTANT -> Effect.Bind(BindMode.AUTO_CREATE)
        BindMode.AUTO_CREATE -> Effect.Bind(BindMode.BROADCAST)
        BindMode.BROADCAST -> onBindingLost("broadcast")
    }

    fun onBound(): Effect {
        bindingInFlight = false
        bound = true
        return if (profiles.isEmpty()) Effect.None else Effect.Sync
    }

    fun debounceExpired() = if (profiles.isEmpty()) release() else Effect.None

    private fun release(): Effect {
        bound = false
        bindingInFlight = false
        return Effect.UnbindNow
    }

    fun onSyncResult(resultCode: Int): Effect = when (resultCode) {
        Protocol.RESULT_KEEP_BOUND -> {
            rebindAttempt = 0
            Effect.None
        }
        Protocol.RESULT_UNNEEDED, Protocol.RESULT_UNAUTHORIZED -> {
            suppressedForCurrentSet = true
            release()
        }
        else -> onBindingLost("sync")
    }

    fun onBindingLost(reason: String): Effect {
        release()
        if (profiles.isEmpty() || suppressedForCurrentSet) return Effect.UnbindNow
        val delay = Protocol.REBIND_BACKOFF_MS.getOrNull(rebindAttempt) ?: return Effect.UnbindNow
        rebindAttempt++
        return Effect.Retry(delay)
    }
}
