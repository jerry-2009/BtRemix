package com.Fusion.Btremix.melody.bridge

import android.app.BroadcastOptions
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.Fusion.Btremix.melody.api.MelodyCallPolicy
import com.Fusion.Btremix.melody.api.MelodyDoorbellProtocol

/**
 * BtRemix half of the doorbell (MELODY_BRIDGE_TRANSPORT_PLAN.md §4.3, §7).
 *
 * Keeps re-offering the bridge binder in a package-restricted broadcast while the session service is
 * alive. It cannot know whether a host process is listening, so it uses a burst until the service reports
 * at least one registered listener and a 30s keepalive afterwards - the keepalive is what covers "host
 * process restarted after we did", and it is also what reaches the second host process (the panel's `:fg`
 * runs separately from the provider's main process).
 *
 * The broadcast itself carries no device data: MACs, state and definitions all travel over the binder, and
 * every binder call is still UID-checked, so a third app that somehow catches the doorbell only obtains a
 * proxy that refuses it.
 */
internal class MelodyDoorbellSender(
    private val context: Context,
    private val log: MelodyBridgeLog,
    private val binderProvider: () -> IBinder?,
    private val clientAttached: () -> Boolean,
    private val senderName: String,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val transportProvider: () -> IBinder? = { null },
) {

    @Volatile
    private var running = false

    private var attempt = 0
    private var lastBinder: IBinder? = null
    private var revision = 0

    /**
     * Generation base. A new binder bumps [revision], and the base is derived from device uptime so a
     * restarted BtRemix process does not re-issue the previous process's generation numbers. A collision
     * is harmless (the client only dedupes while the old proxy is still alive), but distinct numbers keep
     * the two-sided logs readable.
     */
    private val base: Int = (SystemClock.elapsedRealtime() and 0x3FFF_FFFFL).toInt()

    private val ring = Runnable { ringDoorbell(forceSend = false) }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        attempt = 0
        log.event(
            "melody.bridge.doorbell_start",
            "protocol" to MelodyDoorbellProtocol.VERSION,
            "sender" to senderName,
        )
        schedule(MelodyDoorbellProtocol.nextDelayMs(attempt = 1, clientAttached = false))
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(ring)
        log.event("melody.bridge.doorbell_stop")
    }

    /**
     * M5.4 D-31: one immediate extra broadcast, requested by a host process that just attached (the
     * `:fg` panel process would otherwise wait) or woke up with `HOST_ALIVE`. Does not restart a
     * periodic keepalive loop once idle.
     */
    @Synchronized
    fun ringNow(reason: String) {
        if (!running) return
        log.event("melody.bridge.doorbell_requested", "reason" to reason, "attempt" to attempt)
        ringDoorbell(forceSend = true)
    }

    /**
     * Restarts the short initial burst when no host client is attached yet (for example, when a
     * session transitions from empty to non-empty).
     */
    @Synchronized
    fun restartBurst(reason: String) {
        if (!running) return
        if (runCatching { clientAttached() }.getOrDefault(false)) return
        attempt = 0
        log.event("melody.bridge.doorbell_burst_restart", "reason" to reason)
        schedule(MelodyDoorbellProtocol.nextDelayMs(attempt = 1, clientAttached = false))
    }

    private fun schedule(delayMs: Long?) {
        handler.removeCallbacks(ring)
        if (delayMs != null) {
            handler.postDelayed(ring, delayMs)
        }
    }

    @Synchronized
    private fun ringDoorbell(forceSend: Boolean) {
        if (!running) return
        val attached = runCatching { clientAttached() }.getOrDefault(false)
        if (!forceSend && attached) {
            handler.removeCallbacks(ring)
            log.event(
                "melody.bridge.doorbell_idle",
                "reason" to "client_attached",
                "attempt" to attempt,
                "client" to true,
            )
            return
        }
        attempt += 1
        val binder = binderProvider()
        if (binder == null) {
            // No binder yet (service still coming up): continue only while the short burst remains.
            log.event("melody.bridge.doorbell_unavailable", "attempt" to attempt)
            val next = MelodyDoorbellProtocol.nextDelayMs(attempt + 1, clientAttached = false)
            if (next != null) {
                schedule(next)
            } else {
                handler.removeCallbacks(ring)
                log.event(
                    "melody.bridge.doorbell_idle",
                    "reason" to "burst_exhausted_no_binder",
                    "attempt" to attempt,
                    "client" to false,
                )
            }
            return
        }
        if (lastBinder !== binder) {
            lastBinder = binder
            revision += 1
        }
        val generation = base + revision
        val transportBinder = runCatching { transportProvider() }.getOrNull()
        val wireProtocol = MelodyDoorbellProtocol.wireProtocolVersion(includesLegacyBridge = true)
        val sent = runCatching {
            // Let the host authenticate the diagnostics callback without package visibility.
            val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true)
            context.sendBroadcast(intent(binder, transportBinder, generation, wireProtocol), null, options.toBundle())
        }
        if (sent.isSuccess) {
            log.event(
                "melody.bridge.doorbell_sent",
                "generation" to generation,
                "protocol" to wireProtocol,
                "transport" to (transportBinder != null),
                "attempt" to attempt,
                "client" to attached,
            )
        } else {
            log.warn("melody.bridge.doorbell_failed", sent.exceptionOrNull())
        }
        val attachedAfter = runCatching { clientAttached() }.getOrDefault(attached)
        val next = MelodyDoorbellProtocol.nextDelayMs(attempt + 1, attachedAfter)
        if (next != null) {
            schedule(next)
        } else {
            handler.removeCallbacks(ring)
            log.event(
                "melody.bridge.doorbell_idle",
                "reason" to if (attachedAfter) "client_attached" else "burst_exhausted",
                "attempt" to attempt,
                "client" to attachedAfter,
            )
        }
    }

    private fun intent(
        binder: IBinder,
        transportBinder: IBinder?,
        generation: Int,
        wireProtocol: Int,
    ): Intent =
        Intent(MelodyDoorbellProtocol.ACTION)
            // setPackage keeps the doorbell out of every other app, including other OEM packages.
            .setPackage(MelodyCallPolicy.HOST_PACKAGE)
            // The host process is typically cached/background; ask for the foreground queue slot so the
            // panel sees the link immediately instead of after the background broadcast delay.
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtras(
                Bundle().apply {
                    putBinder(MelodyDoorbellProtocol.EXTRA_BRIDGE, binder)
                    if (transportBinder != null) {
                        putBinder(MelodyDoorbellProtocol.EXTRA_TRANSPORT, transportBinder)
                    }
                    putInt(MelodyDoorbellProtocol.EXTRA_GENERATION, generation)
                    putInt(MelodyDoorbellProtocol.EXTRA_PROTOCOL, wireProtocol)
                    putInt(MelodyDoorbellProtocol.EXTRA_TRANSPORT_PROTOCOL, MelodyDoorbellProtocol.VERSION)
                    putString(MelodyDoorbellProtocol.EXTRA_SENDER, senderName)
                },
            )
}
