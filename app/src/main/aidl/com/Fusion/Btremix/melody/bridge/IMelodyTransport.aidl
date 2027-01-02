// Frozen method declaration order: NEVER insert, reorder, or remove methods.
// Future extensions evolve via `command` string + Bundle keys.
package com.Fusion.Btremix.melody.bridge;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import com.Fusion.Btremix.melody.bridge.IMelodyTransportCallback;

interface IMelodyTransport {
    Bundle handshake(int clientProtocolVersion, in String processName, in IMelodyTransportCallback callback);
    oneway void sendCommand(long reqId, in String command, in Bundle payload);
    oneway void detach(in IMelodyTransportCallback callback);
    ParcelFileDescriptor openIcon(in String mac);
}
