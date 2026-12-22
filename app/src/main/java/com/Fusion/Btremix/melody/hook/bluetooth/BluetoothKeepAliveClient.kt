package com.Fusion.Btremix.melody.hook.bluetooth

import android.app.Application
import android.bluetooth.*
import android.content.*
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.Fusion.Btremix.keepalive.*
import com.Fusion.Btremix.keepalive.BluetoothKeepAliveProtocol as P
import com.Fusion.Btremix.melody.hook.MelodyLog
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal class BluetoothKeepAliveClient private constructor(
    private val app: Application,
    private val log: MelodyLog,
) : BroadcastReceiver() {
    companion object {
        private var instance: BluetoothKeepAliveClient? = null

        @Synchronized
        fun start(app: Application, log: MelodyLog) {
            if (instance != null) return
            val client = BluetoothKeepAliveClient(app, log)
            app.registerReceiver(client, IntentFilter().apply {
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            }, Context.RECEIVER_EXPORTED)
            instance = client
            client.main.postDelayed({ client.safe { client.seed() } }, 2_000)
            log.event("bt.keepalive.started")
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "BtRemixBtKeepAlive").apply { isDaemon = true } }
    private val policy = BluetoothKeepAlivePolicy()
    private var connection: Link? = null
    private var remote: IBluetoothKeepAlive? = null
    private var pending: Future<*>? = null
    private var generation = 0L
    private var adapterEpoch = 0L
    private val timeout = Runnable { safe { lost("timeout") } }
    private val retry = Runnable { safe { applyEffect(policy.retry()) } }
    private val debounce = Runnable { safe { applyEffect(policy.debounceExpired()) } }

    private fun safe(block: () -> Unit) {
        runCatching(block).onFailure { runCatching { log.warn("bt.keepalive.error", it) } }
    }

    override fun onReceive(context: Context, intent: Intent) = safe {
        if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> seed()
                BluetoothAdapter.STATE_OFF -> {
                    adapterEpoch++
                    applyEffect(policy.onAdapterOff())
                }
            }
            return@safe
        }
        val mac = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.address ?: return@safe
        if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
            applyEffect(policy.onAclDisconnected(mac))
        } else {
            val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
            if (state != BluetoothProfile.STATE_CONNECTED && state != BluetoothProfile.STATE_DISCONNECTED) return@safe
            val profile = if (intent.action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) BluetoothProfile.A2DP else BluetoothProfile.HEADSET
            applyEffect(policy.onAudioProfileChanged(mac, state == BluetoothProfile.STATE_CONNECTED, profile))
        }
        log.event("bt.keepalive.link", "action" to intent.action, "count" to policy.connectedAudioMacs.size)
    }

    private fun seed() {
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val epoch = adapterEpoch
        for (id in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) safe {
            adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                override fun onServiceDisconnected(profile: Int) = Unit
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) = safe {
                    val addresses = try {
                        proxy.connectedDevices.orEmpty().mapNotNull { it.address }
                    } finally {
                        runCatching { adapter.closeProfileProxy(profile, proxy) }
                    }
                    main.post {
                        safe {
                            if (epoch == adapterEpoch) {
                                applyEffect(policy.onSeedConnected(addresses, profile))
                            }
                        }
                    }
                }
            }, id)
        }
    }

    private fun applyEffect(effect: Effect) {
        if (effect == Effect.None) {
            if (policy.connectedAudioMacs.isNotEmpty()) main.removeCallbacks(debounce)
            return
        }
        main.removeCallbacks(retry)
        main.removeCallbacks(debounce)
        when (effect) {
            is Effect.Bind -> bind(effect.mode)
            is Effect.Debounce -> {
                if (policy.bound) cancelSync()
                main.postDelayed(debounce, effect.delayMs)
            }
            is Effect.Retry -> {
                release()
                main.postDelayed(retry, effect.delayMs)
            }
            Effect.UnbindNow -> release()
            Effect.Sync -> sync()
            Effect.None -> Unit
        }
    }

    private inner class Link : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) = safe {
            if (connection !== this) return@safe
            main.removeCallbacks(timeout)
            remote = IBluetoothKeepAlive.Stub.asInterface(binder)
            log.event("bt.keepalive.bound")
            applyEffect(policy.onBound())
        }

        private fun disconnected(reason: String) = safe { if (connection === this) lost(reason) }
        override fun onServiceDisconnected(name: ComponentName) = disconnected("disconnected")
        override fun onBindingDied(name: ComponentName) = disconnected("died")
        override fun onNullBinding(name: ComponentName) = disconnected("null")
    }

    private fun bind(mode: BindMode) {
        if (mode == BindMode.BROADCAST) {
            safe {
                app.sendBroadcast(Intent(P.WAKE_BROADCAST_ACTION).setPackage(P.SERVICE_PACKAGE)
                    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                    .putStringArrayListExtra(P.EXTRA_CONNECTED_MACS, ArrayList(policy.connectedAudioMacs))
                    .putExtra(P.EXTRA_REASON, "bind_failed"), null,
                    android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
                log.event("bt.keepalive.wake_broadcast")
            }
            applyEffect(policy.failed(mode))
            return
        }
        val link = Link()
        val flags = Context.BIND_AUTO_CREATE or (if (mode == BindMode.IMPORTANT) Context.BIND_IMPORTANT else 0)
        log.event("bt.keepalive.bind_attempt", "mode" to mode)
        val accepted = runCatching {
            app.bindService(Intent().setComponent(ComponentName(P.SERVICE_PACKAGE, P.SERVICE_CLASS)), link, flags)
        }.getOrDefault(false)
        if (accepted) {
            connection = link
            main.postDelayed(timeout, P.SYNC_TIMEOUT_MS)
        } else {
            runCatching { app.unbindService(link) }
            log.event("bt.keepalive.bind_mode_fallback", "mode" to mode)
            applyEffect(policy.failed(mode))
        }
    }

    private fun cancelSync() {
        generation++
        pending?.cancel(true)
        pending = null
        main.removeCallbacks(timeout)
    }

    private fun sync() {
        cancelSync()
        val token = generation
        val service = remote ?: return lost("missing")
        val macs = policy.connectedAudioMacs.toList()
        main.postDelayed(timeout, P.SYNC_TIMEOUT_MS)
        pending = worker.submit {
            safe {
                val result = runCatching { service.syncConnectedDevices(macs, "audio_link") }.getOrDefault(0)
                main.post {
                    safe {
                        if (token == generation) {
                            main.removeCallbacks(timeout)
                            log.event("bt.keepalive.sync_result", "result" to result)
                            applyEffect(policy.onSyncResult(result))
                        }
                    }
                }
            }
        }
    }

    private fun lost(reason: String) {
        log.event("bt.keepalive.binding_lost", "reason" to reason)
        applyEffect(policy.onBindingLost(reason))
    }

    private fun release() {
        cancelSync()
        remote = null
        val old = connection ?: return
        connection = null
        safe { app.unbindService(old) }
        log.event("bt.keepalive.unbind")
    }
}
