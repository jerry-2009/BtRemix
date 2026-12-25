package com.Fusion.Btremix.melody.hook.injection

import android.app.ActivityOptions
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.os.UserManager
import com.Fusion.Btremix.melody.api.MelodyDeviceInfoProjection
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.hook.MelodyAnchorSession
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog as C
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClients
import com.Fusion.Btremix.melody.popup.MelodyPopupProtocol as P
import io.github.libxposed.api.XposedInterface
import java.io.File
import java.util.concurrent.Executors

/** The exported receiver exists only in Melody's main process. All extras are read after authentication. */
internal class MelodyPopupDispatchInjection(
    private val module: XposedInterface,
    private val log: MelodyLog,
) {
    private val worker = Executors.newSingleThreadExecutor()
    private var startingUntil = 0L

    private fun manager(role: String) =
        requireNotNull(MelodyAnchorSession.memberMethod(C.DISCOVERY_ACTION_MANAGER, role))

    private fun router(role: String) =
        requireNotNull(MelodyAnchorSession.memberMethod(C.DISCOVERY_ROUTER, role))

    fun install() {
        // Don't launch if the corresponding :fg build cannot render our route.
        for (id in listOf(C.DISCOVERY_ROUTER, C.DISCOVERY_VIEW_MODEL, C.DISCOVERY_CONNECTED_STATE)) {
            if (MelodyAnchorSession.symbol(id) == null) return
        }
        module.hook(manager("applicationCreate")).intercept(XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            runCatching {
                val app = chain.thisObject as Application
                app.registerReceiver(Receiver(app), IntentFilter(P.ACTION_SHOW_CONNECTED_POPUP), Context.RECEIVER_EXPORTED)
            }.onFailure { log.warn("melody.popup.register_failed", it) }
            result
        })
    }

    private inner class Receiver(private val app: Application) : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            runCatching {
                if (intent.action != P.ACTION_SHOW_CONNECTED_POPUP || sentFromPackage != P.MODULE_PACKAGE) return
                val mac = intent.getStringExtra(P.EXTRA_MAC)?.let(MelodyMac::normalize)
                    ?.takeIf(MelodyMac::isMacAddress) ?: return
                if (!P.unlocked(app)) return skipped(mac, "locked")
                val pending = goAsync()
                worker.execute {
                    val extras = runCatching { prepare(app, mac, intent) }
                        .onFailure { log.warn("melody.popup.prepare_failed", it) }.getOrNull()
                    app.mainExecutor.execute {
                        try {
                            if (extras != null) dispatch(app, mac, extras)
                        } catch (error: Throwable) {
                            log.warn("melody.popup.dispatch_failed", error)
                        } finally {
                            pending.finish()
                        }
                    }
                }
            }.onFailure { log.warn("melody.popup.receive_failed", it) }
        }
    }

    private fun prepare(app: Application, mac: String, intent: Intent): Map<String, String>? {
        fun skip(reason: String): Map<String, String>? {
            skipped(mac, reason)
            return null
        }
        val overEar = intent.getBooleanExtra(P.EXTRA_OVER_EAR, false)
        val levels = intent.getIntArrayExtra(P.EXTRA_BATTERY) ?: return skip("battery")
        if (!P.validBattery(levels, overEar)) return skip("battery")
        val client = MelodyBridgeClients.existing() ?: return skip("bridge")
        if (!client.awaitConnected(350) || client.projection(mac) == null) return skip("bridge")
        val identity = client.whitelistIdentityFast(mac) ?: return skip("identity")
        if (identity.mac != mac || identity.hexId != intent.getStringExtra(P.EXTRA_PRODUCT_ID)) {
            return skip("identity")
        }
        val lifecycle = client.snapshot(mac)?.lifecycle
        if (MelodyDeviceInfoProjection.profileStateOf(lifecycle) != MelodyDeviceInfoProjection.STATE_CONNECTED) {
            return skip("disconnected")
        }
        val icon = intent.getByteArrayExtra(P.EXTRA_ICON)?.takeIf { it.size in 1..P.MAX_INLINE_ICON_BYTES }
        val exported = icon != null && runCatching {
            val dir = File(app.filesDir, P.ICON_DIR)
            check(dir.isDirectory || dir.mkdirs())
            val tmp = File.createTempFile("popup", ".tmp", dir)
            try {
                tmp.writeBytes(icon)
                check(tmp.renameTo(File(dir, P.iconName(mac))))
            } finally {
                tmp.delete()
            }
        }.onFailure { log.warn("melody.popup.icon_failed", it) }.isSuccess

        // Routing directly keeps this independent of fastDiscovery and the host's capsule veto.
        return mapOf(
            P.EXTRA_MAC to mac,
            P.EXTRA_PRODUCT_ID to identity.hexId,
            P.EXTRA_NAME to (intent.getStringExtra(P.EXTRA_NAME)?.takeIf { it.isNotBlank() } ?: identity.name),
            P.EXTRA_PRODUCT_TYPE to (intent.getStringExtra(P.EXTRA_PRODUCT_TYPE)?.takeIf { it.isNotBlank() }
                ?: if (overEar) "S" else "T1"),
            P.EXTRA_COLOR_ID to intent.getIntExtra(P.EXTRA_COLOR_ID, 0).toString(),
            "route_from" to P.ROUTE_FROM,
            "route_value" to "0",
            "route_value2" to "false",
            P.EXTRA_BATTERY to levels.joinToString(","),
            P.EXTRA_OVER_EAR to overEar.toString(),
            P.EXTRA_ICON to exported.toString(),
        )
    }

    private fun dispatch(app: Application, mac: String, extras: Map<String, String>) {
        if (!P.unlocked(app)) return skipped(mac, "locked")
        if (app.getSystemService(UserManager::class.java)?.isUserForeground != true) return skipped(mac, "background")
        val instance = manager("instance").invoke(null)
        val showing = manager("isShowing")
        if (!showing.declaringClass.isInstance(instance)) return skipped(mac, "manager")
        if (SystemClock.elapsedRealtime() < startingUntil || showing.invoke(instance, null) != false) {
            return skipped(mac, "already_showing")
        }
        val navigate = router("navigateMethod")
        val route = navigate.declaringClass.getDeclaredConstructor(String::class.java).newInstance("/app/discovery")
        val extra = router("extraMethod")
        for ((key, value) in extras) extra.invoke(route, key, value)
        router("flagMethod").invoke(route, 1)
        requireNotNull(MelodyAnchorSession.memberField(C.DISCOVERY_ROUTER, "optionsField"))
            .set(route, ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle())
        navigate.invoke(route, app)
        // The official count is published asynchronously from :fg.
        startingUntil = SystemClock.elapsedRealtime() + 300L
        log.event("melody.popup.dispatched", "mac" to mac)
    }

    private fun skipped(mac: String, reason: String) =
        log.event("melody.popup.skipped", "mac" to mac, "reason" to reason)
}
