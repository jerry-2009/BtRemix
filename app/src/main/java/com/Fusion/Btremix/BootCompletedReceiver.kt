package com.Fusion.Btremix

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.first

/**
 * Restores enabled foreground services after device reboot or app update.
 *
 * Enabled/disabled state is kept in sync with the "开机启动" switch via
 * [BtRemixApplication.syncBootReceiverEnabled]; `BOOT_COMPLETED` re-checks the persisted setting as
 * a second guard before waking the services.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val app = context?.applicationContext as? BtRemixApplication ?: return
        val pending = goAsync()
        app.runKeepAliveInBackground(onFinished = { pending.finish() }) {
            if (action == Intent.ACTION_BOOT_COMPLETED) {
                val startOnBoot = runCatching {
                    app.settings.settings.first().startOnBoot
                }.getOrDefault(true)
                if (!startOnBoot) return@runKeepAliveInBackground
            }
            app.ensureBackgroundServicesRunning(action)
        }
    }
}
