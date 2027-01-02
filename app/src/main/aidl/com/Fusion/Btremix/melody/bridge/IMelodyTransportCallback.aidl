// Frozen method declaration order: NEVER insert, reorder, or remove methods.
// Future extensions evolve via `event` string + Bundle keys.
package com.Fusion.Btremix.melody.bridge;

import android.os.Bundle;
import android.os.SharedMemory;

oneway interface IMelodyTransportCallback {
    void onStateUpdated(long generation, in SharedMemory mirror);
    void onEvent(in String event, long reqId, in Bundle payload);
}
