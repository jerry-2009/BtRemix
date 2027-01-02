package com.Fusion.Btremix.melody.bridge

import com.Fusion.Btremix.keepalive.BluetoothKeepAliveService
import com.Fusion.Btremix.keepalive.ServiceForegroundPolicy
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.R
import com.Fusion.Btremix.melody.api.MelodyDoorbellProtocol
import com.Fusion.Btremix.melody.api.MelodyTransportProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Process-side host of the Melody bridge (MELODY_BRIDGE_SPEC §6.4, §12 M2b;
 * MELODY_BRIDGE_TRANSPORT_PLAN.md §7).
 *
 * It owns the [MelodyBridgeBinder], which is backed by the process-scoped
 * [com.Fusion.Btremix.device.session.SessionRegistry] the Compose UI already uses. That is what makes "both
 * front-ends share exactly one control channel" true by construction rather than by convention.
 *
 * Transport (§8.1): the host cannot bind to this service (package visibility), so the service no longer
 * waits to be bound. It is started by [BtRemixApplication] as soon as a session exists **or** a paired
 * device is claimed by a `melody` Definition (M3-D6 - support injection answers before any session), announces
 * its binder through [MelodyDoorbellSender], and stops itself once neither remains and no bound client is
 * left. `onBind` is kept as the in-process/same-UID contract used by instrumentation tests and by any future
 * explicit component path.
 *
 * The notification keeps the session alive while the panel is attached. Declaring the `connectedDevice`
 * type and calling `startForeground` can fail on a device state we do not control (permission revoked,
 * background-start restriction), so it is wrapped: the bridge then keeps working as an ordinary service
 * instead of crashing the process.
 */
class MelodySessionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = MelodyBridgeLog()
    private val handler = Handler(Looper.getMainLooper())

    private var bridge: MelodyBridgeBinder? = null
    private var transport: MelodyTransportBinder? = null
    private var statePublisher: MelodyStatePublisher? = null
    private var doorbell: MelodyDoorbellSender? = null
    private var sessionWatch: Job? = null
    private var foregroundStarted = false

    /** Bound clients (onBind/onRebind minus onUnbind); the service may only stop once this reaches 0. */
    private var boundClients = 0

    /** M5.4b: last hello-triggered ring, for [MelodyDoorbellProtocol.helloRingDelayMs]. */
    private val helloLock = Any()
    private var lastHelloRingMs = 0L
    private var lastHelloSender: String? = null
    private var pendingHelloRing: Runnable? = null
    private var pendingHelloAtMs: Long = Long.MAX_VALUE

    private val stopRunnable = Runnable { stopIfIdle(reason = "idle") }

    override fun onCreate() {
        super.onCreate()
        current = this
        watchSessions()
        startDoorbell()
    }

    /**
     * `watchSessions()` + the 5s idle stop already shut the service down when nothing is managed or
     * bound, so `START_STICKY` safely revives the bridge after LMK/process death.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()
        val requested = intent?.getBooleanExtra(ServiceForegroundPolicy.EXTRA_FOREGROUND_REQUESTED, true) ?: false
        val decision = ServiceForegroundPolicy.decide(requested, foregroundStarted, BluetoothKeepAliveService.isBound())
        if (decision != ServiceForegroundPolicy.Decision.CONTINUE) {
            stopSelf()
            if (decision == ServiceForegroundPolicy.Decision.STOP_AND_RESTART) {
                val app = application as BtRemixApplication
                android.os.Handler(mainLooper).post { app.startLocalService(javaClass, ordinary = true) }
            }
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder {
        cancelIdleStop()
        ensureForeground()
        boundClients += 1
        val binder = ensureBridge()
        log.event(
            "melody.bridge.service_bound",
            "sessions" to sessions().managedMacs().size,
            "clients" to boundClients,
        )
        return binder
    }

    /** Called when a client binds again before the idle stop fires; the binder instance is reused. */
    override fun onRebind(intent: Intent?) {
        cancelIdleStop()
        ensureForeground()
        boundClients += 1
        log.event("melody.bridge.service_rebound", "clients" to boundClients)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        boundClients = (boundClients - 1).coerceAtLeast(0)
        log.event("melody.bridge.service_unbound", "clients" to boundClients)
        // Returning true keeps the binder for the next bind so a panel restart does not pay for a new
        // service creation (and does not tear down the doorbell cadence).
        scheduleIdleStop()
        return true
    }

    override fun onDestroy() {
        synchronized(helloLock) {
            pendingHelloRing = null
            pendingHelloAtMs = Long.MAX_VALUE
        }
        handler.removeCallbacksAndMessages(null)
        doorbell?.stop()
        doorbell = null
        sessionWatch?.cancel()
        sessionWatch = null
        statePublisher?.close()
        statePublisher = null
        transport?.close()
        transport = null
        bridge?.close()
        bridge = null
        if (foregroundStarted) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            foregroundStarted = false
        }
        scope.cancel()
        log.event("melody.bridge.service_destroyed")
        current = null
        super.onDestroy()
    }

    /**
     * M5.4b: the injected host asked for a doorbell as soon as it came up. Answering immediately is the
     * whole point - a cold host would otherwise wait for the next keepalive tick (measured 6.9 s).
     * Coalesces hellos arriving inside the rate-limit window instead of dropping them, and uses a shorter
     * gap when the request comes from a different host process (e.g. main vs `:fg`).
     * Returns whether a broadcast was actually queued.
     */
    fun ringDoorbellFromHost(sender: String? = null): Boolean {
        if (doorbell == null) return false
        val normalizedSender = sender?.trim()?.ifEmpty { null }
        synchronized(helloLock) {
            if (doorbell == null) return false
            val now = SystemClock.elapsedRealtime()
            val elapsed = if (lastHelloRingMs == 0L) Long.MAX_VALUE else (now - lastHelloRingMs).coerceAtLeast(0L)
            val sameSender = normalizedSender == null || normalizedSender == lastHelloSender
            val delay = MelodyDoorbellProtocol.helloRingDelayMs(
                serviceAlive = true,
                elapsedSinceLastRingMs = elapsed,
                sameSender = sameSender,
            ) ?: return false
            if (delay == 0L) {
                pendingHelloRing?.let { handler.removeCallbacks(it) }
                pendingHelloRing = null
                pendingHelloAtMs = Long.MAX_VALUE
                lastHelloRingMs = now
                lastHelloSender = normalizedSender
                handler.post { doorbell?.ringNow("host_hello") }
                return true
            }
            val targetAt = now + delay
            val existing = pendingHelloRing
            if (existing == null || targetAt < pendingHelloAtMs) {
                if (existing != null) handler.removeCallbacks(existing)
                val runnable = Runnable {
                    val senderToRing = synchronized(helloLock) {
                        pendingHelloRing = null
                        pendingHelloAtMs = Long.MAX_VALUE
                        lastHelloRingMs = SystemClock.elapsedRealtime()
                        lastHelloSender = normalizedSender
                        doorbell
                    }
                    senderToRing?.ringNow("host_hello_coalesced")
                }
                pendingHelloRing = runnable
                pendingHelloAtMs = targetAt
                handler.postDelayed(runnable, delay)
            }
            return true
        }
    }

    // --- internals ------------------------------------------------------------------------------

    private fun sessions() = (application as BtRemixApplication).sessions

    /**
     * Paired devices claimed by a `melody` Definition. The service has to stay up for them even
     * without a live session, because the host asks the whitelist before BtRemix ever connects
     * (M3-D6).
     */
    private fun melodyRegistry() = (application as BtRemixApplication).melodySupport

    private fun ensureBridge(): MelodyBridgeBinder {
        bridge?.let { return it }
        val app = application as BtRemixApplication
        val binder = MelodyBridgeBinder(
            context = this,
            sessions = sessions(),
            registry = app.melodySupport,
            projection = app.melodyProjection,
            diagnosticsEnabled = app.hookGateway.diagnosticsEnabled,
            // M7: the host paints its detail / OneSpace placeholder from the same `assets/icon.png`
            // the Devices page uses, so both front-ends show the same picture (D-UI-5).
            iconBytes = { packageId -> app.artwork.iconBytes(packageId) },
            log = log,
            scope = scope,
            // M5.4 D-31: a host process that just attached asks for one extra doorbell so the sibling
            // `:fg` process does not wait for the 30 s keepalive.
            onDoorbellRequested = { reason -> handler.post { doorbell?.ringNow(reason) } },
        )
        bridge = binder
        log.event("melody.bridge.service_binder_ready", "sessions" to sessions().managedMacs().size)
        return binder
    }

    private fun ensureTransport(): MelodyTransportBinder {
        transport?.let { return it }
        val app = application as BtRemixApplication
        val iconProvider = MelodyIconFdProvider(
            sessions = sessions(),
            registry = app.melodySupport,
            iconBytes = { mac, packageId -> app.artwork.iconBytes(mac, packageId) },
            scope = scope,
            log = log,
        )
        val binder = MelodyTransportBinder(
            context = this,
            sessions = sessions(),
            diagnosticsEnabled = app.hookGateway.diagnosticsEnabled,
            log = log,
            scope = scope,
            onDoorbellRequested = { reason -> handler.post { doorbell?.ringNow(reason) } },
            onSyncRequested = { reason ->
                statePublisher?.publishNow(reason)
                bridge?.pushAllSnapshots()
            },
            onClientAttached = { callback -> statePublisher?.pushCurrentTo(callback) },
            iconFdProvider = { mac -> iconProvider.openIcon(mac) },
            capabilitiesProvider = {
                listOf(
                    MelodyTransportProtocol.CAPABILITY_CONTROL_V1,
                    MelodyTransportProtocol.CAPABILITY_SHM_MIRROR_V1,
                    MelodyTransportProtocol.CAPABILITY_ICON_FD_V1,
                )
            },
        )
        transport = binder
        statePublisher = MelodyStatePublisher(
            sessions = sessions(),
            registry = app.melodySupport,
            projection = app.melodyProjection,
            diagnosticsEnabled = app.hookGateway.diagnosticsEnabled,
            iconFdProvider = iconProvider,
            log = log,
            scope = scope,
            publishToClients = { gen, shm -> binder.publishMirror(gen, shm) },
        )
        log.event("melody.transport.service_binder_ready", "sessions" to sessions().managedMacs().size)
        return binder
    }

    /** The doorbell exists even before anybody binds: it is how the panel learns the binder exists. */
    private fun startDoorbell() {
        val sender = MelodyDoorbellSender(
            context = this,
            log = log,
            binderProvider = { ensureBridge() },
            clientAttached = { bridge?.hasClients() == true || transport?.hasClients() == true },
            senderName = applicationInfo.processName ?: packageName,
            transportProvider = { if (MelodyTransportPrefs.isEnabled(this)) ensureTransport() else null },
        )
        doorbell = sender
        sender.start()
    }

    /** Pushes `evt.cache_reset` over the v2 control channel when connected. */
    fun notifyCacheReset(reason: String) {
        transport?.notifyCacheReset(reason)
    }

    /**
     * Stops the service once nothing needs it any more. A live session keeps it up (the whole point of the
     * bridge is to serve that session), and so does a bound client.
     */
    private fun watchSessions() {
        sessionWatch = scope.launch {
            var previousLiveCount = 0
            combine(sessions().managedMacsFlow, melodyRegistry().managedMacsFlow) { live, managed ->
                live.size to managed.size
            }.collect { (liveCount, managedCount) ->
                val becameActive = previousLiveCount == 0 && liveCount > 0
                previousLiveCount = liveCount
                val work = liveCount + managedCount
                handler.post {
                    if (work == 0) scheduleIdleStop() else cancelIdleStop()
                    if (becameActive) doorbell?.restartBurst("session_opened")
                }
            }
        }
    }

    private fun scheduleIdleStop() {
        handler.removeCallbacks(stopRunnable)
        handler.postDelayed(stopRunnable, IDLE_STOP_DELAY_MS)
    }

    private fun cancelIdleStop() {
        handler.removeCallbacks(stopRunnable)
    }

    private fun stopIfIdle(reason: String) {
        val live = sessions().managedMacs().size
        val managed = melodyRegistry().managedMacs().size
        if (live > 0 || managed > 0 || boundClients > 0) {
            log.event(
                "melody.bridge.service_idle_keep",
                "reason" to reason,
                "sessions" to live,
                "managed" to managed,
                "clients" to boundClients,
            )
            return
        }
        log.event("melody.bridge.service_idle_stop", "reason" to reason)
        stopSelf()
    }

    private fun ensureForeground() {
        if (foregroundStarted) return
        val result = runCatching {
            createChannel()
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        foregroundStarted = result.isSuccess
        val failure = result.exceptionOrNull() ?: return
        log.warn("melody.bridge.foreground_unavailable", failure)
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.melody_bridge_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.melody_bridge_channel_description)
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.melody_bridge_notification_title))
            .setContentText(getString(R.string.melody_bridge_notification_text))
            .setOngoing(true)
            .build()

    companion object {
        private const val NOTIFICATION_ID = 0x4D45 // "ME"
        private const val CHANNEL_ID = "melody_bridge"
        private const val IDLE_STOP_DELAY_MS = 5_000L

        /** Live service instance (same process as the receiver); `null` while the bridge is stopped. */
        @Volatile
        private var current: MelodySessionService? = null

        fun isRunning(): Boolean = current != null

        /**
         * M5.4b entry point used by [MelodyHostHelloReceiver]. Returns false when the bridge is not
         * running - the hello is then simply dropped, which is correct: there is no binder to hand out.
         */
        fun requestDoorbellFromHost(sender: String? = null): Boolean =
            current?.ringDoorbellFromHost(sender) ?: false

        /** Notifies connected v2 hosts to clear their local anchor cache. */
        fun notifyCacheReset(reason: String) {
            current?.notifyCacheReset(reason)
        }
    }
}
