package com.Fusion.Btremix.keepalive

object BluetoothKeepAliveProtocol {
    const val SERVICE_PACKAGE = "com.Fusion.Btremix"
    const val SERVICE_CLASS = "$SERVICE_PACKAGE.keepalive.BluetoothKeepAliveService"
    const val WAKE_BROADCAST_ACTION = "$SERVICE_PACKAGE.keepalive.BLUETOOTH_WAKE"
    const val EXTRA_CONNECTED_MACS = "connected_macs"
    const val EXTRA_REASON = "reason"
    const val RESULT_KEEP_BOUND = 1
    const val RESULT_UNNEEDED = 2
    const val RESULT_UNAUTHORIZED = -1
    const val UNBIND_DEBOUNCE_MS = 15_000L
    val REBIND_BACKOFF_MS = longArrayOf(1_000L, 3_000L, 10_000L, 30_000L)
    const val SYNC_TIMEOUT_MS = 5_000L
    val BLUETOOTH_PACKAGES = setOf("com.android.bluetooth", "com.google.android.bluetooth")
}
