package com.Fusion.Btremix.keepalive

import org.junit.Assert.*
import org.junit.Test

class BluetoothKeepAlivePolicyTest {
    private val policy = BluetoothKeepAlivePolicy()
    private val important = Effect.Bind(BindMode.IMPORTANT)

    @Test fun profilesAndDevicesShareBinding() {
        assertEquals(important, policy.onAudioProfileChanged("aa", true, 1))
        assertEquals(Effect.None, policy.onAudioProfileChanged("AA", true, 2))
        assertEquals(Effect.None, policy.onSeedConnected(listOf("bb")))
        assertEquals(setOf("AA", "BB"), policy.connectedAudioMacs)
        assertEquals(Effect.Sync, policy.onBound())
        assertEquals(Effect.None, policy.onSyncResult(1))
        assertTrue(policy.bound)
        assertEquals(Effect.None, policy.onAudioProfileChanged("aa", false, 1))
        assertEquals(Effect.Sync, policy.onAudioProfileChanged("aa", false, 2))
        assertEquals(Effect.Debounce(15_000), policy.onAclDisconnected("bb"))
        assertEquals(Effect.Sync, policy.onSeedConnected(listOf("bb")))
        assertEquals(Effect.None, policy.debounceExpired())
        policy.onAudioProfileChanged("bb", false)
        assertEquals(Effect.UnbindNow, policy.debounceExpired())
        assertFalse(policy.bound)
    }

    @Test fun suppressionEndsOnlyOnChange() {
        policy.onSeedConnected(listOf("aa"))
        policy.onBound()
        assertEquals(Effect.UnbindNow, policy.onSyncResult(2))
        assertEquals(Effect.None, policy.onSeedConnected(listOf("AA")))
        assertEquals(Effect.None, policy.retry())
        assertEquals(important, policy.onAudioProfileChanged("bb", true))
        assertEquals(Effect.UnbindNow, policy.onAdapterOff())
        assertTrue(policy.connectedAudioMacs.isEmpty())
        assertFalse(policy.bindingInFlight)
    }

    @Test fun retriesAreBoundedAndSuccessResetsBudget() {
        policy.onSeedConnected(listOf("aa"))
        for (delay in listOf(1000L, 3000L, 10000L, 30000L)) {
            assertEquals(Effect.Retry(delay), policy.onBindingLost("died"))
            assertEquals(important, policy.retry())
        }
        assertEquals(Effect.UnbindNow, policy.onBindingLost("null"))
        policy.onSeedConnected(listOf("bb"))
        policy.onSyncResult(0)
        policy.retry()
        policy.onBound()
        policy.onSyncResult(1)
        assertEquals(0, policy.rebindAttempt)
        assertEquals(Effect.UnbindNow, policy.onSyncResult(-1))
        assertEquals(Effect.None, policy.retry())
    }

    @Test fun fallbackOrder() {
        assertEquals(important, policy.onSeedConnected(listOf("a")))
        assertEquals(Effect.Bind(BindMode.AUTO_CREATE), policy.failed(BindMode.IMPORTANT))
        assertEquals(Effect.Bind(BindMode.BROADCAST), policy.failed(BindMode.AUTO_CREATE))
        assertEquals(Effect.Retry(1000), policy.failed(BindMode.BROADCAST))
    }
}
