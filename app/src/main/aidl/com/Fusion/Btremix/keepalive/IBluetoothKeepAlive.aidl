package com.Fusion.Btremix.keepalive;

interface IBluetoothKeepAlive {
    // Returns KEEP_BOUND (1), UNNEEDED (2), or UNAUTHORIZED (-1).
    int syncConnectedDevices(in List<String> connectedMacs, in String reason);
}
