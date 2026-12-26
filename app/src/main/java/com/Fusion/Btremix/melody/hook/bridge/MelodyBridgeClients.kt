package com.Fusion.Btremix.melody.hook.bridge

import android.content.Context
import com.Fusion.Btremix.melody.hook.MelodyLog

/**
 * Per-host-process holder for the single [MelodyBridgeClient] (MELODY_BRIDGE_SPEC §7.4).
 *
 * The panel hooks (M4) and the provider hooks (M3) must share one link and one cache; creating a client
 * per hook would open a second binder connection and lose the "same snapshot on both sides" property.
 * The injected process is long-lived, so a plain object is the right lifetime here.
 */
internal object MelodyBridgeClients {

    @Volatile
    private var client: MelodyBridgeClient? = null

    @Volatile
    private var probeStarted = false

    private val readyListeners = ArrayList<(MelodyBridgeClient) -> Unit>()

    fun onClientReady(listener: (MelodyBridgeClient) -> Unit) {
        val existing = synchronized(this) {
            client ?: run {
                readyListeners += listener
                return
            }
        }
        runCatching { listener(existing) }
    }

    fun getOrCreate(context: Context, log: MelodyLog): MelodyBridgeClient {
        val (target, toNotify, createdNow) = synchronized(this) {
            val current = client
            if (current != null) {
                Triple(current, emptyList<(MelodyBridgeClient) -> Unit>(), false)
            } else {
                val created = MelodyBridgeClient(context.applicationContext ?: context, log)
                client = created
                val drained = readyListeners.toList()
                readyListeners.clear()
                Triple(created, drained, true)
            }
        }
        if (createdNow) {
            for (listener in toNotify) {
                runCatching { listener(target) }
            }
            target.start()
        }
        return target
    }

    fun existing(): MelodyBridgeClient? = client

    /** Runs the M2b diagnostic probe at most once per host process. */
    fun probeOnce(client: MelodyBridgeClient, log: MelodyLog, processName: String?) {
        synchronized(this) {
            if (probeStarted) return
            probeStarted = true
        }
        MelodyBridgeProbe(client, log, processName).run()
    }
}
