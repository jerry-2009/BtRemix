package com.Fusion.Btremix.melody.hook.bridge

import android.app.Application
import com.Fusion.Btremix.BuildConfig
import com.Fusion.Btremix.melody.hook.MelodyLog
import io.github.libxposed.api.XposedInterface

/**
 * Wires the Melody-side client into the host process (MELODY_BRIDGE_SPEC §12 M2b).
 *
 * The client needs a `Context`, and the stable way to get one from inside `com.oplus.melody` is the
 * same anchor M1 uses for its panel scan: `Application.onCreate`. Hooking it also guarantees the
 * service bind happens after the host process is usable, and the whole bootstrap is wrapped so a host
 * update that changes `onCreate` degrades to a `melody.anchor.missing` line rather than a crash.
 */
internal class MelodyBridgeInstaller(
    private val module: XposedInterface,
    private val log: MelodyLog,
    private val processName: String?,
) {

    fun install() {
        val onCreate = runCatching { Application::class.java.getMethod("onCreate") }.getOrNull()
        if (onCreate == null) {
            log.event("melody.anchor.missing", "hook" to "bridge.application")
            return
        }
        module.hook(onCreate).intercept(XposedInterface.Hooker { chain ->
            val app = chain.thisObject as? Application
            runCatching { onApplicationCreated(app) }
                .onFailure { log.warn("melody.bridge.bootstrap_failed", it) }
            val result = chain.proceed()
            if (MelodyBridgeClients.existing() == null) {
                runCatching { onApplicationCreated(app) }
                    .onFailure { log.warn("melody.bridge.bootstrap_failed", it) }
            }
            result
        })
        log.event("melody.anchor.hooked", "hook" to "bridge.application")
    }

    private fun onApplicationCreated(app: Application?) {
        if (app == null) return
        val client = MelodyBridgeClients.getOrCreate(app, log)
        if (BuildConfig.DEBUG) {
            MelodyBridgeClients.probeOnce(client, log, processName)
        }
    }
}
