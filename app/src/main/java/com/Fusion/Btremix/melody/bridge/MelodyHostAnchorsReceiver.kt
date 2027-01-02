package com.Fusion.Btremix.melody.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.Fusion.Btremix.melody.api.BroadcastAuthResult
import com.Fusion.Btremix.melody.api.MelodyAnchorBroadcast
import com.Fusion.Btremix.melody.api.MelodyAnchorPrefs
import com.Fusion.Btremix.melody.api.MelodyCallPolicy
import java.util.concurrent.atomic.AtomicLong

/**
 * Receives the host's anchor report (M6 §3).
 *
 * Declared `exported="true"` but always enabled (unlike [MelodyHostHelloReceiver], which is disabled
 * unless the bridge runs): the whole point is that a report arrives even when BtRemix is not running, so
 * a Melody update cannot silently degrade the panel until the user happens to open the app. The payload
 * is untrusted and therefore only ever *stored and displayed*; the injected process re-validates every
 * class name by loading it and by the `com.oplus.*` / `com.coui.*` prefix before hooking anything.
 */
class MelodyHostAnchorsReceiver : BroadcastReceiver() {

    private val log = MelodyBridgeLog()

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != MelodyAnchorBroadcast.ACTION) return
        if (!MelodyAnchorBroadcast.isCompatible(intent.getIntExtra(MelodyAnchorBroadcast.EXTRA_PROTOCOL, 0))) {
            log.event("melody.host.anchors_ignored", "reason" to "protocol")
            return
        }
        val hostPackage = intent.getStringExtra(MelodyAnchorBroadcast.EXTRA_HOST_PACKAGE)?.takeIf { it.isNotBlank() }
        val installId = intent.getStringExtra(MelodyAnchorBroadcast.EXTRA_INSTALL_ID)?.takeIf { it.isNotBlank() }
        val processName = intent.getStringExtra(MelodyAnchorBroadcast.EXTRA_PROCESS)?.takeIf { it.isNotBlank() }
        val version = intent.getStringExtra(MelodyAnchorBroadcast.EXTRA_VERSION)
        if (hostPackage == null || installId == null || processName == null ||
            !MelodyAnchorStore.isTrustedHost(hostPackage)
        ) {
            log.event("melody.host.anchors_ignored", "reason" to "payload", "host" to hostPackage)
            return
        }
        val uid = runCatching { sentFromUid }.getOrDefault(-1)
        val auth = verifySender(context, hostPackage, uid)
        if (auth != BroadcastAuthResult.ALLOWED) {
            if (shouldLogRejection()) {
                log.event(
                    "melody.host.anchors_ignored",
                    "reason" to if (auth == BroadcastAuthResult.NO_IDENTITY) "no_identity" else "sender",
                    "host" to hostPackage,
                    "sent_from_uid" to uid,
                )
            }
            return
        }
        MelodyAnchorIngestion.ingest(
            context = context,
            installId = installId,
            hostPackage = hostPackage,
            processName = processName,
            version = version,
            anchorsJson = intent.getStringExtra(MelodyAnchorBroadcast.EXTRA_ANCHORS),
            log = log,
            source = "broadcast",
        )
    }

    /**
     * Strict Fail-Closed sender verification (`minSdk = 35`). Requires `BroadcastOptions.setShareIdentityEnabled(true)`
     * so `sentFromUid` resolves to [hostPackage] or our own package.
     */
    private fun verifySender(context: Context, hostPackage: String, uid: Int): BroadcastAuthResult {
        val packages = if (uid > 0) {
            runCatching { context.packageManager.getPackagesForUid(uid)?.toList() }.getOrNull()
        } else {
            null
        }
        return MelodyCallPolicy.verifyBroadcastSender(
            sentFromUid = uid,
            senderPackages = packages,
            allowedPackages = setOf(hostPackage, context.packageName),
        )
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
