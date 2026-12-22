package com.Fusion.Btremix.keepalive

object BluetoothKeepAliveCallPolicy {
    const val BLUETOOTH_UID = 1002

    fun isAuthorized(callerUid: Int, selfUid: Int, callerPackages: Collection<String>) =
        callerUid == selfUid || callerUid == BLUETOOTH_UID ||
            callerPackages.any { it in BluetoothKeepAliveProtocol.BLUETOOTH_PACKAGES }
}
