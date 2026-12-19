package com.Fusion.Btremix.melody.hook.injection

import android.app.Application
import android.content.ContentProvider
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.Fusion.Btremix.melody.api.MelodyFileArtworkPolicy
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.hook.MelodyAnchorSession
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.Reflect
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClients
import io.github.libxposed.api.XposedInterface
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * Replaces the generic capsule placeholder icon emitted by `com.oplus.melody` (`DeviceResUtils` /
 * `DeviceInfoManager`) with the managed package's `assets/icon.png` exported via
 * `com.oplus.melody.fileProvider/android_asset_export/...`.
 *
 * This covers Device Center (`com.heytap.mydevices`), Control Center Device Card, desktop widgets,
 * OneSpace, and Fluid Cloud capsules inside `com.oplus.melody` without expanding `scope.list`.
 *
 * Fail-open and official-first throughout: non-managed MACs, packages without icons, or missing
 * anchors always proceed untouched.
 */
internal class MelodyDeviceArtworkInjection(
    private val module: XposedInterface,
    private val log: MelodyLog,
    private val loader: ClassLoader,
) {

    private val handler = Handler(Looper.getMainLooper())
    private val syncingRow = ThreadLocal<Boolean>()

    @Volatile
    private var hostApp: Application? = null

    @Volatile
    private var listenerArmed = false

    @Volatile
    private var armAttempts = 0

    @Volatile
    private var lastCardShowSyncAt = 0L

    private val lastResHitLog = ConcurrentHashMap<String, String>()
    private val lastCardIconLog = ConcurrentHashMap<String, String>()
    private val lastSyncedLog = ConcurrentHashMap<String, String>()

    fun install() {
        hookApplication()
        hookDeviceResUtils()
        hookDeviceInfoManager()
        hookMyDeviceProviderCardShow()
        armSnapshotListener()
    }

    private fun resolveApp(fallback: Context? = null): Context? {
        hostApp?.let { return it }
        val fromThread = runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            activityThread.getMethod("currentApplication").invoke(null) as? Application
        }.getOrNull()
        if (fromThread != null) {
            hostApp = fromThread
            return fromThread
        }
        val fromFallback = fallback?.applicationContext
        if (fromFallback is Application) {
            hostApp = fromFallback
            return fromFallback
        }
        return fromFallback ?: fallback
    }

    private fun hookApplication() {
        val onCreate = runCatching { Application::class.java.getMethod("onCreate") }.getOrNull() ?: return
        module.hook(onCreate).intercept(XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            runCatching {
                val app = chain.thisObject as? Application ?: return@runCatching
                if (hostApp == null) {
                    hostApp = app
                }
                armSnapshotListener()
            }
            result
        })
    }

    /**
     * Hooks ONLY the box-image methods (`a`, `b`, `j`) of `DeviceResUtils` (`e9.h`).
     * Do NOT hook `c`, `d`, `k`: they share `(int, String, String)` but return capsule video URIs.
     */
    private fun hookDeviceResUtils() {
        val resClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.DEVICE_RES_UTILS, loader)
        if (resClass == null) {
            log.event("melody.anchor.missing", "hook" to HOOK, "class" to RES_UTILS_CLASS)
            return
        }
        val sig = arrayOf(Int::class.javaPrimitiveType!!, String::class.java, String::class.java)
        var hookedCount = 0

        for (methodName in BOX_IMAGE_STRING_METHODS) {
            val method = runCatching { resClass.getDeclaredMethod(methodName, *sig) }
                .onSuccess { runCatching { it.isAccessible = true } }
                .getOrNull() ?: continue
            if (method.returnType != String::class.java) continue
            module.hook(method).intercept(XposedInterface.Hooker { chain ->
                val replaced = runCatching {
                    val rawMac = chain.args.getOrNull(1) as? String ?: return@runCatching null
                    if (!MelodyMac.isMacAddress(rawMac)) return@runCatching null
                    val ctx = resolveApp() ?: return@runCatching null
                    val mac = MelodyMac.normalize(rawMac)
                    val client = MelodyBridgeClients.getOrCreate(ctx, log)
                    if (client.managedMacsFast().none { MelodyMac.normalize(it) == mac }) return@runCatching null
                    if (!client.hasIconFast(mac)) return@runCatching null

                    val uri = MelodyFileArtworkStore.cachedUriOrWarm(ctx, mac, loader, log) { m, u ->
                        syncDeviceInfoRow(m, u)
                    } ?: return@runCatching null
                    MelodyFileArtworkStore.grantReadPermissions(ctx, uri)
                    if (lastResHitLog.put("$mac:$methodName", uri) != uri) {
                        log.event("melody.artwork.res_hit", "mac" to mac, "method" to methodName, "uri" to uri)
                    }
                    uri
                }.onFailure { log.warn("melody.artwork.res_failed", it) }.getOrNull()
                replaced ?: chain.proceed()
            })
            hookedCount++
            log.event(
                "melody.anchor.hooked",
                "hook" to HOOK,
                "target" to "res.$methodName",
                "class" to resClass.name,
                "method" to method.name,
            )
        }

        val futureMethod = runCatching { resClass.getDeclaredMethod(BOX_IMAGE_FUTURE_METHOD, *sig) }
            .onSuccess { runCatching { it.isAccessible = true } }
            .getOrNull()
        if (futureMethod != null && CompletableFuture::class.java.isAssignableFrom(futureMethod.returnType)) {
            module.hook(futureMethod).intercept(XposedInterface.Hooker { chain ->
                val replaced = runCatching {
                    val rawMac = chain.args.getOrNull(1) as? String ?: return@runCatching null
                    if (!MelodyMac.isMacAddress(rawMac)) return@runCatching null
                    val ctx = resolveApp() ?: return@runCatching null
                    val mac = MelodyMac.normalize(rawMac)
                    val client = MelodyBridgeClients.getOrCreate(ctx, log)
                    if (client.managedMacsFast().none { MelodyMac.normalize(it) == mac }) return@runCatching null
                    if (!client.hasIconFast(mac)) return@runCatching null

                    val cached = MelodyFileArtworkStore.cachedUriOrWarm(ctx, mac, loader, log) { m, u ->
                        syncDeviceInfoRow(m, u)
                    }
                    if (cached != null) {
                        MelodyFileArtworkStore.grantReadPermissions(ctx, cached)
                        if (lastResHitLog.put("$mac:$BOX_IMAGE_FUTURE_METHOD", cached) != cached) {
                            log.event(
                                "melody.artwork.res_hit",
                                "mac" to mac,
                                "method" to BOX_IMAGE_FUTURE_METHOD,
                                "uri" to cached,
                            )
                        }
                        CompletableFuture.completedFuture(cached)
                    } else {
                        MelodyFileArtworkStore.exportAsync(ctx, mac, loader, log) { m, u ->
                            syncDeviceInfoRow(m, u)
                        }.thenApply { it ?: "" }
                    }
                }.onFailure { log.warn("melody.artwork.res_future_failed", it) }.getOrNull()
                replaced ?: chain.proceed()
            })
            hookedCount++
            log.event(
                "melody.anchor.hooked",
                "hook" to HOOK,
                "target" to "res.$BOX_IMAGE_FUTURE_METHOD",
                "class" to resClass.name,
                "method" to futureMethod.name,
            )
        }

        if (hookedCount == 0) {
            log.event("melody.anchor.missing", "hook" to "$HOOK.res", "class" to resClass.name)
        }
    }

    /** Hooks `DeviceInfoManager.b(DeviceInfo)` (insert) and `h(DeviceInfo)` (update). */
    private fun hookDeviceInfoManager() {
        val managerClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.CARD_MENU_SDK_MANAGER, loader)
        if (managerClass == null) {
            log.event("melody.anchor.missing", "hook" to "$HOOK.sdk_manager", "class" to SDK_MANAGER_CLASS)
            return
        }
        val deviceInfoClass = Reflect.loadClass(SDK_DEVICE_INFO_CLASS, loader)
        if (deviceInfoClass == null) {
            log.event("melody.anchor.missing", "hook" to "$HOOK.sdk_device_info", "class" to SDK_DEVICE_INFO_CLASS)
            return
        }
        val params = arrayOf(deviceInfoClass)
        var hooked = 0
        for (methodName in SDK_WRITE_METHODS) {
            val method = Reflect.findHostDeclaredMethod(managerClass, methodName, params) ?: continue
            module.hook(method).intercept(XposedInterface.Hooker { chain ->
                if (syncingRow.get() != true) {
                    runCatching { patchDeviceInfoIcon(chain.args.getOrNull(0)) }
                        .onFailure { log.warn("melody.artwork.card_icon_failed", it) }
                }
                chain.proceed()
            })
            hooked++
            log.event(
                "melody.anchor.hooked",
                "hook" to HOOK,
                "target" to "sdk.$methodName",
                "class" to managerClass.name,
                "method" to method.name,
            )
        }
        if (hooked == 0) {
            log.event("melody.anchor.missing", "hook" to "$HOOK.sdk_write", "class" to managerClass.name)
        }
    }

    private fun patchDeviceInfoIcon(deviceInfo: Any?) {
        if (deviceInfo == null) return
        val rawMac = Reflect.callString(deviceInfo, "getMacAddress") ?: return
        if (!MelodyMac.isMacAddress(rawMac)) return
        val mac = MelodyMac.normalize(rawMac)
        val ctx = resolveApp() ?: return
        val client = MelodyBridgeClients.getOrCreate(ctx, log)
        if (client.managedMacsFast().none { MelodyMac.normalize(it) == mac }) return
        if (!client.hasIconFast(mac)) return

        val targetUri = MelodyFileArtworkStore.cachedUriOrWarm(ctx, mac, loader, log) { m, u ->
            syncDeviceInfoRow(m, u)
        } ?: return
        val currentUri = Reflect.callString(deviceInfo, "getIconUrl")
        if (!MelodyFileArtworkPolicy.shouldReplaceIconUrl(currentUri, targetUri)) return
        if (Reflect.invokeSingleArg(deviceInfo, "setIconUrl", targetUri)) {
            MelodyFileArtworkStore.grantReadPermissions(ctx, targetUri)
            if (lastCardIconLog.put(mac, targetUri) != targetUri) {
                log.event("melody.artwork.card_icon", "mac" to mac, "uri" to targetUri)
            }
        }
    }

    private fun hookMyDeviceProviderCardShow() {
        val providerClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.PROVIDER_MY_DEVICE, loader) ?: return
        val params = arrayOf(String::class.java, String::class.java, String::class.java, Bundle::class.java)
        val method = Reflect.findHostDeclaredMethod(providerClass, "call", params) ?: return
        module.hook(method).intercept(XposedInterface.Hooker { chain ->
            if (!providerClass.isInstance(chain.thisObject)) return@Hooker chain.proceed()
            val result = chain.proceed()
            if (chain.args.getOrNull(1) == CARD_SHOW) {
                val ctx = runCatching { (chain.thisObject as? ContentProvider)?.context }.getOrNull()
                resolveApp(ctx)
                armSnapshotListener()
                val now = SystemClock.elapsedRealtime()
                if (now - lastCardShowSyncAt >= CARD_SHOW_THROTTLE_MS) {
                    lastCardShowSyncAt = now
                    runCatching { warmAndSyncAll() }
                        .onFailure { log.warn("melody.artwork.card_show_sync_failed", it) }
                }
            }
            result
        })
        log.event(
            "melody.anchor.hooked",
            "hook" to "$HOOK.card_show",
            "class" to providerClass.name,
            "method" to method.name,
        )
    }

    private fun armSnapshotListener() {
        if (listenerArmed) return
        val client = MelodyBridgeClients.existing() ?: run {
            val ctx = resolveApp()
            if (ctx != null) {
                runCatching { MelodyBridgeClients.getOrCreate(ctx, log) }.getOrNull()
            } else {
                null
            }
        }
        if (client == null) {
            if (armAttempts < MAX_ARM_ATTEMPTS) {
                armAttempts++
                handler.postDelayed({ runCatching { armSnapshotListener() } }, ARM_RETRY_MS)
            }
            return
        }
        listenerArmed = true
        client.addSnapshotListener { mac ->
            val ctx = resolveApp() ?: return@addSnapshotListener
            if (!MelodyMac.isMacAddress(mac)) return@addSnapshotListener
            val norm = MelodyMac.normalize(mac)
            val currentClient = MelodyBridgeClients.existing() ?: return@addSnapshotListener
            if (currentClient.managedMacsFast().none { MelodyMac.normalize(it) == norm }) return@addSnapshotListener
            if (!currentClient.hasIconFast(norm)) return@addSnapshotListener
            val uri = MelodyFileArtworkStore.cachedUriOrWarm(ctx, norm, loader, log) { m, u ->
                syncDeviceInfoRow(m, u)
            }
            if (uri != null) {
                syncDeviceInfoRow(norm, uri)
            }
        }
        runCatching { warmAndSyncAll() }
    }

    private fun warmAndSyncAll() {
        val ctx = resolveApp() ?: return
        val client = MelodyBridgeClients.existing() ?: return
        val macs = runCatching { client.managedMacsFast() }.getOrDefault(emptyList())
        for (rawMac in macs) {
            if (!MelodyMac.isMacAddress(rawMac)) continue
            val mac = MelodyMac.normalize(rawMac)
            if (!client.hasIconFast(mac)) continue
            val uri = MelodyFileArtworkStore.cachedUriOrWarm(ctx, mac, loader, log) { m, u ->
                syncDeviceInfoRow(m, u)
            }
            if (uri != null) {
                syncDeviceInfoRow(mac, uri)
            }
        }
    }

    private fun syncDeviceInfoRow(mac: String, uri: String) {
        val ctx = resolveApp() ?: return
        val managerClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.CARD_MENU_SDK_MANAGER, loader) ?: return
        val find = Reflect.findHostDeclaredMethod(managerClass, "d", arrayOf(String::class.java)) ?: return
        val row = runCatching { find.invoke(null, mac) }.getOrNull() ?: return
        val current = Reflect.callString(row, "getIconUrl")
        MelodyFileArtworkStore.grantReadPermissions(ctx, uri)
        if (!MelodyFileArtworkPolicy.shouldReplaceIconUrl(current, uri)) return
        if (!Reflect.invokeSingleArg(row, "setIconUrl", uri)) return
        val update = Reflect.findHostDeclaredMethod(managerClass, "h", arrayOf(row.javaClass)) ?: return
        syncingRow.set(true)
        try {
            runCatching { update.invoke(null, row) }
                .onSuccess {
                    if (lastSyncedLog.put(mac, uri) != uri) {
                        log.event("melody.artwork.card_synced", "mac" to mac, "uri" to uri)
                    }
                }
                .onFailure { log.warn("melody.artwork.card_sync_failed", it) }
        } finally {
            syncingRow.set(false)
        }
    }

    private companion object {
        const val HOOK = "inject.device_artwork"
        const val RES_UTILS_CLASS = "e9.h"
        const val SDK_MANAGER_CLASS = "com.oplus.mydevices.sdk.DeviceInfoManager"
        const val SDK_DEVICE_INFO_CLASS = "com.oplus.mydevices.sdk.device.DeviceInfo"
        const val CARD_SHOW = "card_show"
        const val CARD_SHOW_THROTTLE_MS = 2_000L
        const val ARM_RETRY_MS = 1_500L
        const val MAX_ARM_ATTEMPTS = 6

        val BOX_IMAGE_STRING_METHODS = listOf("a", "b")
        const val BOX_IMAGE_FUTURE_METHOD = "j"
        val SDK_WRITE_METHODS = listOf("b", "h")
    }
}
