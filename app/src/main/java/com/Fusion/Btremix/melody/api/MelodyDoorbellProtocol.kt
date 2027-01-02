package com.Fusion.Btremix.melody.api

/**
 * Wire contract of the "doorbell" handshake that carries the [com.Fusion.Btremix.melody.bridge.IMelodyBridge]
 * binder into `com.oplus.melody` (MELODY_BRIDGE_TRANSPORT_PLAN.md §4, MELODY_BRIDGE_SPEC §8.1).
 *
 * The original transport ("Melody binds BtRemix's service") is refused by package visibility on ColorOS, and
 * the reverse direction is refused by OEM signature permissions. Binder transactions themselves are not
 * restricted, so the only problem left is *delivering the binder*: BtRemix puts it into a
 * `setPackage("com.oplus.melody")` broadcast's extras and the injected dynamic receiver in the host process
 * takes it out. Everything after that is an ordinary binder call that the service still UID-checks.
 *
 * This object is plain Kotlin with no Android imports on purpose: the idempotence rule and the delivery
 * cadence are the parts that would otherwise only be observable in logcat, so they are pinned by JVM tests
 * while the Android halves (sender/receiver) stay thin.
 */
object MelodyDoorbellProtocol {

    fun reconnectDelays(reason: String): List<Long> =
        if (reason == "binder_died" || reason == "dead_object") listOf(500L, 3_500L) else emptyList()

    /** Broadcast action. The host manifest has no entry for it; delivery relies on the dynamic receiver. */
    const val ACTION: String = "com.Fusion.Btremix.melody.BRIDGE_DOORBELL"

    /**
     * M5.4b (review follow-up 2026-10-05): the reverse nudge. The injected host process sends this to
     * BtRemix when it starts or when a panel page comes up, and BtRemix answers with one immediate
     * doorbell.
     *
     * It exists because the doorbell is the *only* way the binder reaches the host, so a host that
     * cold-starts between two ticks waits for the next broadcast - up to 30 s once the sender left its
     * burst (measured 6.9 s in the 21:02 capture). The hello carries no data and grants nothing: the
     * worst a spoofed hello can do is make BtRemix ring one extra doorbell, because every binder call
     * still checks `Binder.getCallingUid()` on the BtRemix side.
     */
    const val HELLO_ACTION: String = "com.Fusion.Btremix.melody.HOST_ALIVE"

    /** Module package the hello is addressed to (`setPackage` = explicit, no discovery involved). */
    const val MODULE_PACKAGE: String = "com.Fusion.Btremix"

    /** Version of the extras layout below; a receiver ignores a doorbell it does not understand. */
    const val VERSION: Int = 2

    /** Legacy protocol version expected by un-restarted `IMelodyBridge`-only hosts during dex skew. */
    const val LEGACY_COMPAT_VERSION: Int = 1

    /** Minimum spacing between two hello-triggered doorbells, on both sides of the boundary. */
    const val HELLO_MIN_INTERVAL_MS: Long = 1_000L

    /** Minimum spacing between hello-triggered doorbells arriving from distinct host processes. */
    const val CROSS_PROCESS_HELLO_MIN_INTERVAL_MS: Long = 50L

    const val EXTRA_BRIDGE: String = "bridge"
    const val EXTRA_TRANSPORT: String = "transport"
    const val EXTRA_TRANSPORT_PROTOCOL: String = "transport_protocol"
    const val EXTRA_GENERATION: String = "generation"
    const val EXTRA_PROTOCOL: String = "protocol"
    const val EXTRA_SENDER: String = "sender"

    /**
     * Value written to [EXTRA_PROTOCOL]. While [EXTRA_BRIDGE] is still attached during dual-protocol
     * migration, this stays at [LEGACY_COMPAT_VERSION] so un-restarted v1 hosts still accept the
     * doorbell while v2 hosts accept 1..2 and read [EXTRA_TRANSPORT].
     */
    fun wireProtocolVersion(includesLegacyBridge: Boolean): Int =
        if (includesLegacyBridge) LEGACY_COMPAT_VERSION else VERSION

    /** Stop scheduling periodic doorbells once a host client has attached (or the burst completes). */
    const val STOP_AFTER_ATTACHED: Boolean = true

    /** Short initial burst before going idle: immediately, then 2s and 5s. */
    private val BACKOFF_MS: LongArray = longArrayOf(0L, 2_000L, 5_000L)

    /** `false` for a version this build cannot parse (0 = missing extra, `VERSION + n` = newer sender). */
    fun isCompatible(protocolVersion: Int): Boolean = protocolVersion in 1..VERSION

    /**
     * Idempotence rule (plan §4.2-3): a repeated doorbell for the same generation is dropped while the
     * proxy is still alive, because the client already registered on that binder. Anything else is taken -
     * a new generation means a new binder, and a dead link must be replaced even if the generation repeats
     * (a host process that restarts after BtRemix does can legitimately see the same counter again).
     */
    fun accepts(generation: Int, currentGeneration: Int, hasLiveProxy: Boolean): Boolean =
        !(hasLiveProxy && generation == currentGeneration)

    /**
     * Delay before doorbell number [attempt] (1-based), or `null` to stop scheduling.
     *
     * Once a client attaches (when [STOP_AFTER_ATTACHED] is true) or the short initial burst finishes,
     * the sender goes idle instead of emitting periodic foreground broadcasts. Late-starting or sibling
     * host processes request a single immediate doorbell via `HOST_ALIVE` or `requestDoorbell`, and
     * newly opened sessions restart the burst.
     */
    fun nextDelayMs(attempt: Int, clientAttached: Boolean): Long? {
        if (clientAttached && STOP_AFTER_ATTACHED) return null
        if (attempt <= 1) return BACKOFF_MS[0]
        val index = attempt - 1
        if (index >= BACKOFF_MS.size) return null
        return BACKOFF_MS[index]
    }

    /**
     * Host side: send a hello only when there is no link yet (a linked process already has the binder,
     * and its [com.Fusion.Btremix.melody.bridge.IMelodyBridge.requestDoorbell] covers the sibling
     * process), and never more often than [HELLO_MIN_INTERVAL_MS].
     */
    fun shouldGreet(hasLink: Boolean, elapsedSinceLastHelloMs: Long): Boolean =
        !hasLink && elapsedSinceLastHelloMs >= HELLO_MIN_INTERVAL_MS

    /**
     * BtRemix side: honour a hello only while the bridge service is alive (nothing to offer otherwise,
     * and ringing would only wake the app for nothing) and at the same rate limit.
     */
    fun acceptsHello(serviceAlive: Boolean, elapsedSinceLastRingMs: Long): Boolean =
        serviceAlive && elapsedSinceLastRingMs >= HELLO_MIN_INTERVAL_MS

    /** Cold-start retry delays when a host process starts before the doorbell arrives. */
    fun coldStartRetryDelays(): List<Long> = listOf(1_050L, 2_500L)

    /**
     * Delay before ringing in response to a host hello, or `null` when the service is not alive.
     * Distinct senders (e.g. main vs `:fg`) use [CROSS_PROCESS_HELLO_MIN_INTERVAL_MS] and callers
     * coalesce instead of dropping hellos that land inside the throttle window.
     */
    fun helloRingDelayMs(
        serviceAlive: Boolean,
        elapsedSinceLastRingMs: Long,
        sameSender: Boolean,
    ): Long? {
        if (!serviceAlive) return null
        val minInterval = if (sameSender) HELLO_MIN_INTERVAL_MS else CROSS_PROCESS_HELLO_MIN_INTERVAL_MS
        if (elapsedSinceLastRingMs >= minInterval) return 0L
        return (minInterval - elapsedSinceLastRingMs).coerceAtLeast(1L)
    }
}
