package com.Fusion.Btremix.melody.hook.bluetooth

import android.app.Application
import com.Fusion.Btremix.melody.hook.MelodyLog
import io.github.libxposed.api.XposedInterface

internal class BluetoothKeepAliveInstaller(
    private val module: XposedInterface,
    private val log: MelodyLog,
    private val processName: String?,
) {
    fun install() {
        runCatching {
            module.hook(Application::class.java.getMethod("onCreate")).intercept(XposedInterface.Hooker { chain ->
                val result = runCatching { chain.proceed() }.getOrElse {
                    runCatching { log.warn("bt.keepalive.install_failed", it) }
                    return@Hooker null
                }
                runCatching { BluetoothKeepAliveClient.start(chain.thisObject as Application, log) }
                    .onFailure { runCatching { log.warn("bt.keepalive.install_failed", it) } }
                result
            })
            log.event("bt.keepalive.hooked", "process" to processName)
        }.onFailure { runCatching { log.warn("bt.keepalive.install_failed", it) } }
    }
}
