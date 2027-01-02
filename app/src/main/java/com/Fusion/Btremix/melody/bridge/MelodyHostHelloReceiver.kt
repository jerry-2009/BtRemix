package com.Fusion.Btremix.melody.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.melody.api.BroadcastAuthResult
import com.Fusion.Btremix.melody.api.MelodyCallPolicy
import com.Fusion.Btremix.melody.api.MelodyDoorbellProtocol
import java.util.concurrent.atomic.AtomicLong

/**
 * M5.4b + keep-alive: the injected `com.oplus.melody` process tells us it just came up, so we can
 * answer with one immediate doorbell instead of letting it wait for the next nudge — and, if the
 * bridge service was killed in the background, wake BtRemix and revive enabled foreground services.
 *
 * Strictly Fail-Closed (`minSdk = 35`): the sender must enable `BroadcastOptions.setShareIdentityEnabled(true)`
 * so `sentFromUid` is populated and resolves to `com.oplus.melody` or BtRemix itself. Broadcasts without
 * a shared identity or from any other UID are rejected without ringing or reviving services.
 */
class MelodyHostHelloReceiver : BroadcastReceiver() {

    private val log = MelodyBridgeLog()

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != MelodyDoorbellProtocol.HELLO_ACTION) return
        val protocol = intent.getIntExtra(MelodyDoorbellProtocol.EXTRA_PROTOCOL, 0)
        if (!MelodyDoorbellProtocol.isCompatible(protocol)) return
        val uid = runCatching { sentFromUid }.getOrDefault(-1)
        val pkgs = if (uid > 0) {
            runCatching { context.packageManager.getPackagesForUid(uid)?.toList() }.getOrNull()
        } else {
            null
        }
        val auth = MelodyCallPolicy.verifyBroadcastSender(
            sentFromUid = uid,
            senderPackages = pkgs,
            allowedPackages = setOf(MelodyCallPolicy.HOST_PACKAGE, context.packageName),
        )
        if (auth != BroadcastAuthResult.ALLOWED) {
            if (shouldLogRejection()) {
                log.event(
                    "melody.bridge.hello_rejected",
                    "reason" to if (auth == BroadcastAuthResult.NO_IDENTITY) "no_identity" else "unauthorized_sender",
                    "sent_from_uid" to uid,
                )
            }
            return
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
            val app = context.applicationContext as? BtRemixApplication ?: return
            val pending = goAsync()
            app.runKeepAliveInBackground(onFinished = { pending.finish() }) {
                app.ensureBackgroundServicesRunning("host_hello")
            }
        }
    }

    private fun shouldLogRejection(): Boolean {
        val now = SystemClock.elapsedRealtime()
        val last = lastRejectLogMs.get()
        if (last != 0L && now - last < REJECT_LOG_INTERVAL_MS) return false
        return lastRejectLogMs.compareAndSet(last, now)
    }

    private companion object {
        const val REJECT_LOG_INTERVAL_MS = 5_000L
        val lastRejectLogMs = AtomicLong(0L)
    }
}
