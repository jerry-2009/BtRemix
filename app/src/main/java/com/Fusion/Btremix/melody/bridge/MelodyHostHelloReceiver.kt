package com.Fusion.Btremix.melody.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.melody.api.MelodyCallPolicy
import com.Fusion.Btremix.melody.api.MelodyDoorbellProtocol

/**
 * M5.4b + keep-alive: the injected `com.oplus.melody` process tells us it just came up, so we can
 * answer with one immediate doorbell instead of letting it wait for the next keepalive — and, if the
 * bridge service was killed in the background, wake BtRemix and revive enabled foreground services.
 *
 * When the sender enables identity sharing on API 34+, `sentFromUid` is checked against the Melody
 * host package and BtRemix itself. A `sentFromUid <= 0` value is allowed because broadcasts without
 * `BroadcastOptions.setShareIdentityEnabled(true)` report `-1`. Every binder call the host makes
 * afterwards is still `Binder.getCallingUid()`-checked on our side.
 */
class MelodyHostHelloReceiver : BroadcastReceiver() {

    private val log = MelodyBridgeLog()

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != MelodyDoorbellProtocol.HELLO_ACTION) return
        val protocol = intent.getIntExtra(MelodyDoorbellProtocol.EXTRA_PROTOCOL, 0)
        if (!MelodyDoorbellProtocol.isCompatible(protocol)) return
        val uid = runCatching { sentFromUid }.getOrDefault(-1)
        if (uid > 0 && context != null) {
            val pkgs = runCatching { context.packageManager.getPackagesForUid(uid) }.getOrNull()
            if (pkgs != null && !pkgs.contains(MelodyCallPolicy.HOST_PACKAGE) && !pkgs.contains(context.packageName)) {
                return
            }
        }
        val sender = intent.getStringExtra(MelodyDoorbellProtocol.EXTRA_SENDER)?.trim()?.ifEmpty { null }
        val rang = MelodySessionService.requestDoorbellFromHost(sender)
        log.event(
            "melody.bridge.hello",
            "protocol" to protocol,
            "ring" to rang,
            "caller_uid" to runCatching { android.os.Binder.getCallingUid() }.getOrNull(),
            "sent_from_uid" to uid,
        )
        if (!rang) {
            val app = context?.applicationContext as? BtRemixApplication ?: return
            val pending = goAsync()
            app.runKeepAliveInBackground(onFinished = { pending.finish() }) {
                app.ensureBackgroundServicesRunning("host_hello")
            }
        }
    }
}
