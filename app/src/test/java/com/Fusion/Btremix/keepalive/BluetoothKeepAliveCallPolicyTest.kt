package com.Fusion.Btremix.keepalive

import org.junit.Assert.*
import org.junit.Test

class BluetoothKeepAliveCallPolicyTest {
    @Test fun onlySystemSelfOrKnownPackages() {
        fun allowed(uid: Int, vararg packages: String) =
            BluetoothKeepAliveCallPolicy.isAuthorized(uid, 12345, packages.toList())
        assertTrue(allowed(1002))
        assertTrue(allowed(12345))
        assertTrue(allowed(23456, "other", "com.android.bluetooth"))
        assertTrue(allowed(23456, "com.google.android.bluetooth"))
        assertFalse(allowed(23456, "com.android.bluetooth.fake"))
        assertFalse(allowed(23456))
    }
}
