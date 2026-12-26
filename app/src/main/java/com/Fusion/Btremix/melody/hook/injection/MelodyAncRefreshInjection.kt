package com.Fusion.Btremix.melody.hook.injection

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.Fusion.Btremix.melody.api.MelodyDeviceInfoProjection
import com.Fusion.Btremix.melody.api.MelodyEarphoneProjection
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.MelodyAnchorSession
import com.Fusion.Btremix.melody.hook.Reflect
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClient
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClients
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * M5.1 follow-up: re-dispatch the host's own ANC view-model after a redirected write.
 *
 * The host builds its native ANC surfaces from a `Ba/z` noise-reduction VO that is produced by a
 * `LiveData` mapping of its own `EarphoneDTO` (`A0/q.apply` -> `new Ba/z(dto)` -> `A9/K.onChanged` ->
 * `NoiseReductionItem.onEarphoneDataChanged`). That LiveData is fed by the host's own btsdk session -
 * which M3.4 suppressed and M5 redirects away - so after a click the page keeps its stale VO and never
 * re-reads our projected `getNoiseReductionModeIndex`. Re-opening the page fixes it, which is exactly
 * the "click works, shown state does not move" report.
 *
 * This hook closes the loop with the host's own refresh entry points:
 *  - the live `NoiseReductionItem` (detail page) is re-dispatched with its own VO whose
 *    `mCurrentNoiseReductionModeIndex` is set to the projected index;
 *  - the live `OneSpaceListFragment` gets the same treatment through its `F` VO field + `z()`
 *    (`updateNoiseMenuCheckState`), which is also where the `mNoiseReductionVO is null!` log came from.
 *
 * It is driven by the bridge's snapshot pushes (the same ones the M4.4 panel already listens to), so it
 * runs in whichever host process owns the page. Everything is fail-open: no bridge, no managed MAC, no
 * live surface or an unwritable VO simply does nothing.
 */
internal class MelodyAncRefreshInjection(
    private val module: XposedInterface,
    private val log: MelodyLog,
    private val loader: ClassLoader,
    /**
     * Extra re-publish step for the device-centre card row, which lives in the SDK repository rather than
     * in the LiveData the rest of this class drives ([MelodyAncCardMenuInjection.republish]).
     */
    private val onProjectionChanged: ((String) -> Boolean)? = null,
) {

    private val handler = Handler(Looper.getMainLooper())

    /** Live detail-page ANC items and OneSpace fragments (weak, pruned on iteration). */
    private val detailItems = Collections.synchronizedList(ArrayList<WeakReference<Any>>())
    private val oneSpaceFragments = Collections.synchronizedList(ArrayList<WeakReference<Any>>())

    /** One coalesced refresh is pending; set on the binder thread, cleared on main. */
    private val pending = AtomicBoolean(false)

    /** One bounded retry for undelivered connected projections is pending. */
    private val retryPending = AtomicBoolean(false)

    @Volatile
    private var listenerRegistered = false

    /** Tracks delivered LiveData fingerprints and bounded cold-start retries per MAC. */
    private val liveDataTracker = MelodyAncRefreshDeliveryTracker()

    /** Last projected state fingerprint successfully republished to the device-centre card per MAC. */
    private val lastCardFingerprintByMac = ConcurrentHashMap<String, String>()

    /** Resolved `LiveData` setters per concrete class (`emptyList` = looked up, nothing matched). */
    private val cachedSetters = ConcurrentHashMap<Class<*>, List<Method>>()

    /** Last copy-skip reason per MAC, so the fall-back to the same instance is logged once. */
    private val lastCopySkip = ConcurrentHashMap<String, String>()

    /** Stamped copies sent during the current [refresh] pass (main thread only). */
    private var stampedThisPass = 0

    @Volatile
    private var dtoClassResolved = false
    private var resolvedDtoClass: Class<*>? = null

    private var voClass: Class<*>? = null

    fun install() {
        voClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.ANC_REFRESH_VO, loader)
        val detail = hookDetailItem()
        val space = hookOneSpace()
        // The card model is built in the main process where neither of the two surfaces above exists, so
        // arming the snapshot listener must not depend on them: every host process participates.
        hookCardProvider()
        MelodyBridgeClients.onClientReady { client ->
            ensureListener(client)
            scheduleRefresh(immediate = true)
        }
        if (voClass == null) {
            log.event("melody.anchor.missing", "hook" to HOOK, "class" to VO_CLASS)
        }
        if (!detail && !space) {
            log.event("melody.anchor.missing", "hook" to HOOK)
        }
    }

    // --- anchors --------------------------------------------------------------------------------

    private fun hookDetailItem(): Boolean {
        val cls = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.ANC_REFRESH_ITEM, loader) ?: return false
        val method = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.ANC_REFRESH_ITEM, "changed") ?: return false
        module.hook(method).intercept(XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            // The host calls this once per data dispatch, which is exactly when the item becomes live.
            runCatching {
                remember(detailItems, chain.thisObject)
                // First tracked surface also arms the snapshot listener (and corrects the index in case
                // the page was built from a stale VO).
                scheduleRefresh(immediate = true)
            }
            result
        })
        Reflect.findMethod(cls, "onDetached", emptyArray())?.let { detach ->
            module.hook(detach).intercept(XposedInterface.Hooker { chain ->
                runCatching { forget(detailItems, chain.thisObject) }
                chain.proceed()
            })
        }
        log.event("melody.anchor.hooked", "hook" to HOOK, "target" to "detail", "class" to cls.name, "method" to method.name)
        return true
    }

    private fun hookOneSpace(): Boolean {
        val cls = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.ANC_REFRESH_ONE_SPACE, loader) ?: return false
        val update = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.ANC_REFRESH_ONE_SPACE, "refresh") ?: return false
        module.hook(update).intercept(XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            runCatching {
                remember(oneSpaceFragments, chain.thisObject)
                scheduleRefresh(immediate = true)
            }
            result
        })
        Reflect.findMethod(cls, "onPause", emptyArray())?.let { pause ->
            module.hook(pause).intercept(XposedInterface.Hooker { chain ->
                runCatching { forget(oneSpaceFragments, chain.thisObject) }
                chain.proceed()
            })
        }
        log.event("melody.anchor.hooked", "hook" to HOOK, "target" to "onespace", "class" to cls.name, "method" to update.name)
        return true
    }

    /**
     * The COUI card framework asks the provider for its per-widget LiveData in `onCardsObserve`; hooking
     * it is only an extra chance to arm this process's snapshot listener (a card that is already on the
     * desktop may not re-observe). The refresh itself stays snapshot-driven.
     */
    private fun hookCardProvider(): Boolean {
        val cls = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.CARD_WIDGET_PROVIDER, loader) ?: return false
        var hooked = false
        for ((name, params) in listOf(
            "onCardsObserve" to arrayOf(Context::class.java, java.util.List::class.java),
            "onCardCreate" to arrayOf(Context::class.java, String::class.java),
        )) {
            val method = Reflect.findMethod(cls, name, params) ?: continue
            module.hook(method).intercept(XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                runCatching {
                    log.event("melody.card.observe", "target" to name, "class" to cls.name)
                    arm()
                }
                result
            })
            hooked = true
        }
        if (hooked) log.event("melody.anchor.hooked", "hook" to HOOK, "target" to "card", "class" to cls.name)
        return hooked
    }

    /**
     * Registers the snapshot listener as soon as this process has a bridge client. The client appears
     * when the bridge installer starts (a doorbell may arrive later), so a short retry window is used;
     * once armed nothing else in this class depends on a UI surface existing.
     */
    private fun arm() {
        val client = MelodyBridgeClients.existing() ?: run {
            val app = runCatching {
                Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication")
                    .invoke(null) as? android.app.Application
            }.getOrNull()
            if (app != null) {
                runCatching { MelodyBridgeClients.getOrCreate(app, log) }.getOrNull()
            } else {
                null
            }
        }
        if (client != null) {
            ensureListener(client)
            scheduleRefresh()
        }
    }

    // --- refresh --------------------------------------------------------------------------------

    private fun scheduleRefresh(immediate: Boolean = false) {
        if (!pending.compareAndSet(false, true)) return
        val task = Runnable {
            pending.set(false)
            runCatching { refresh() }.onFailure { log.warn("melody.anc.refresh_failed", it) }
        }
        if (immediate) handler.post(task) else handler.postDelayed(task, DEBOUNCE_MS)
    }

    private fun scheduleRetry(delayMs: Long) {
        if (!retryPending.compareAndSet(false, true)) return
        handler.postDelayed({
            retryPending.set(false)
            runCatching { refresh() }.onFailure { log.warn("melody.anc.refresh_failed", it) }
        }, delayMs)
    }

    private fun ensureListener(client: MelodyBridgeClient) {
        if (listenerRegistered) return
        listenerRegistered = true
        client.addSnapshotListener { scheduleRefresh() }
        log.event("melody.anchor.hooked", "hook" to HOOK, "target" to "snapshot_listener")
        // Also under the always-on `melody.anc.refresh.*` prefix: without the listener the whole refresh
        // chain (and therefore the device-centre card re-publish) never runs, and that has to be visible
        // even when the host's diagnostics switch reads stale.
        log.event("melody.anc.refresh.armed", "pid" to android.os.Process.myPid())
    }

    /** Runs on the main thread; re-emits the host's own DTO LiveData and nudges each live surface. */
    private fun refresh() {
        val client = MelodyBridgeClients.existing() ?: return
        ensureListener(client)
        stampedThisPass = 0
        val managedSet = runCatching { client.managedMacSetFast() }.getOrDefault(emptySet())
        if (managedSet.isEmpty()) return
        // One line per pass: "the host received a push and reached the refresh" is otherwise
        // indistinguishable from "the push never arrived", and the card row only moves through here.
        log.event("melody.anc.refresh.pass", "managed" to managedSet.size)
        var activeReposted = false
        var minRetryDelayMs: Long? = null
        for (mac in managedSet) {
            val projection = client.earphoneFast(mac) ?: run {
                val previous = liveDataTracker.deliveredFingerprint(mac) ?: continue
                if (!previous.startsWith("${MelodyDeviceInfoProjection.STATE_CONNECTED}|")) continue
                MelodyEarphoneProjection(
                    connectionState = MelodyDeviceInfoProjection.STATE_DISCONNECTED,
                    headsetState = MelodyDeviceInfoProjection.STATE_DISCONNECTED,
                    aclState = MelodyDeviceInfoProjection.STATE_DISCONNECTED,
                    a2dpState = MelodyDeviceInfoProjection.STATE_DISCONNECTED,
                    capabilityReady = null,
                    battery = null,
                    noiseModeIndex = null,
                )
            }
            val fingerprint = melodyProjectionFingerprint(projection)
            var perMac = 0
            var active = 0
            if (liveDataTracker.needsDelivery(mac, fingerprint)) {
                // The main process has no ANC preference of its own, but the card model maps this DTO
                // LiveData, so the re-emit must happen there too - not only where a page is resumed.
                perMac = reemitEarphoneLiveData(mac, projection)
                // The desktop card (`MelodyCardDataSender` -> `n7/f`) and the health modules observe the
                // *active earphone* LiveData `p()`, which is not keyed by MAC and therefore has no
                // `A/L/x(mac)` counterpart. Re-post it once per pass, on the first MAC that moved.
                active = if (activeReposted) {
                    0
                } else {
                    reemitActiveEarphoneLiveData(mac, projection).also { if (it > 0) activeReposted = true }
                }
                val retryDelay = liveDataTracker.recordAttempt(
                    mac = mac,
                    fingerprint = fingerprint,
                    delivered = perMac > 0 || active > 0,
                    retryWhenUndelivered = projection.connected,
                )
                if (retryDelay != null) {
                    minRetryDelayMs = if (minRetryDelayMs == null) retryDelay else minOf(minRetryDelayMs!!, retryDelay)
                }
            }
            var changed = 0
            val index = projection.noiseModeIndex
            if (projection.connected && index != null) {
                for (reference in snapshot(detailItems)) {
                    val item = reference.get() ?: continue
                    if (macFor(item, managedSet) != mac) continue
                    if (runCatching { refreshDetailItem(item, index) }.getOrDefault(false)) changed++
                }
                for (reference in snapshot(oneSpaceFragments)) {
                    val fragment = reference.get() ?: continue
                    if (macFor(fragment, managedSet) != mac) continue
                    if (runCatching { refreshOneSpace(fragment, mac, index) }.getOrDefault(false)) changed++
                }
                // The device-centre card's row is stored in the SDK repository; replay the host's own
                // "restore + publish" path whenever the connected device projects an ANC index.
                if (lastCardFingerprintByMac[mac] != fingerprint) {
                    if (runCatching { onProjectionChanged?.invoke(mac) == true }.getOrDefault(false)) {
                        lastCardFingerprintByMac[mac] = fingerprint
                    }
                }
            } else if (!projection.connected) {
                lastCardFingerprintByMac.remove(mac)
            }
            if (perMac > 0 || active > 0 || changed > 0) {
                log.event(
                    "melody.anc.refreshed",
                    "mac" to mac,
                    "state" to projection.connectionState,
                    "index" to (index ?: -1),
                    "changed" to changed,
                    // Which LiveData actually accepted a re-post. `postValue`/`setValue` are *protected*
                    // on `LiveData`, so a `Class.getMethod` lookup on them always misses; when both are
                    // zero the UI can only be stale no matter how many surfaces are registered.
                    "reemit" to perMac,
                    "active" to active,
                    // How many of those were sent as a *stamped copy* rather than the same instance: without
                    // the copy the host's own dedupe swallows the re-post (see [projectedCopy]).
                    "stamped" to stampedThisPass,
                )
            }
        }
        minRetryDelayMs?.let { scheduleRetry(it) }
    }

    private fun reemitEarphoneLiveData(mac: String, projection: MelodyEarphoneProjection): Int {
        val repoClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.EARPHONE_REPOSITORY, loader) ?: return 0
        val repo = repoInstance(repoClass) ?: return 0
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        var posted = 0
        for (name in LIVE_DATA_METHODS) {
            val method = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.EARPHONE_REPOSITORY, name) ?: continue
            val live = runCatching {
                method.isAccessible = true
                method.invoke(repo, mac)
            }.getOrNull() ?: continue
            if (repost(live, seen, mac, projection)) posted++
        }
        return posted
    }

    private fun reemitActiveEarphoneLiveData(mac: String, projection: MelodyEarphoneProjection): Int {
        val repoClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.EARPHONE_REPOSITORY, loader) ?: return 0
        val repo = repoInstance(repoClass) ?: return 0
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        var posted = 0
        for (name in ACTIVE_LIVE_DATA_METHODS) {
            val method = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.EARPHONE_REPOSITORY, name) ?: continue
            val live = runCatching {
                method.isAccessible = true
                method.invoke(repo)
            }.getOrNull() ?: continue
            if (repost(live, seen, mac, projection, requireMatchingMac = true)) posted++
        }
        return posted
    }

    private fun repost(
        live: Any,
        seen: MutableSet<Any>,
        mac: String,
        projection: MelodyEarphoneProjection,
        requireMatchingMac: Boolean = false,
    ): Boolean {
        if (!seen.add(live)) return false
        val value = currentValue(live) ?: return false
        if (requireMatchingMac) {
            val cls = dtoClass ?: return false
            if (!cls.isInstance(value)) return false
            if (!matchesActiveEarphoneMac(Reflect.callString(value, "getMacAddress"), mac)) return false
        }
        val emitted = projectedCopy(value, mac, projection) ?: value
        val setters = settersOf(live.javaClass) ?: return false
        var posted = false
        for (setter in setters) {
            if (runCatching { setter.invoke(live, emitted) }.isSuccess) posted = true
        }
        if (emitted !== value) stampedThisPass++
        return posted
    }

    private fun projectedCopy(value: Any?, mac: String, projection: MelodyEarphoneProjection): Any? {
        if (value == null) return null
        val cls = dtoClass ?: return null
        if (!cls.isInstance(value)) return null
        val valueMac = Reflect.callString(value, "getMacAddress")?.let(MelodyMac::normalize)
        if (valueMac != mac) return null
        val copy = Reflect.call(value, "clone") ?: return null
        if (copy === value) return null
        var stamped = false
        stamped = stampInt(copy, "setConnectionState", "connectionState", projection.connectionState) || stamped
        stamped = stampInt(copy, "setHeadsetConnectionState", "headsetConnectionState", projection.headsetState) || stamped
        stamped = stampInt(copy, "setAclConnectionState", "aclConnectionState", projection.aclState) || stamped
        stamped = stampInt(copy, "setA2dpConnectionState", "a2dpConnectionState", projection.a2dpState) || stamped
        projection.battery?.let { battery ->
            battery.left?.let { left ->
                stamped = stampInt(copy, "setLeftBattery", "leftBattery", left) || stamped
                stamped = stampInt(copy, "setHeadsetLeftBattery", "headsetLeftBattery", left) || stamped
            }
            battery.right?.let { right ->
                stamped = stampInt(copy, "setRightBattery", "rightBattery", right) || stamped
                stamped = stampInt(copy, "setHeadsetRightBattery", "headsetRightBattery", right) || stamped
            }
            battery.box?.let { box ->
                stamped = stampInt(copy, "setBoxBattery", "boxBattery", box) || stamped
                stamped = stampInt(copy, "setHeadsetBoxBattery", "headsetBoxBattery", box) || stamped
            }
            stamped = stampBoolean(copy, "setBatteryInfoReceived", "batteryInfoReceived", true) || stamped
        }
        projection.capabilityReady?.let { ready ->
            stamped = stampBoolean(copy, "setCapabilityReady", "capabilityReady", ready) || stamped
            stamped = stampBoolean(copy, "setCapabilityReady", "isCapabilityReady", ready) || stamped
        }
        projection.noiseModeIndex?.let { index ->
            stamped = Reflect.writeField(copy, arrayOf(FIELD_NOISE_INDEX), index) || stamped
        }
        if (!stamped) {
            noteCopySkip(mac, "field")
            return null
        }
        return copy
    }

    private fun stampInt(target: Any, setter: String, field: String, value: Int): Boolean =
        Reflect.invokeSingleArg(target, setter, value) || Reflect.writeField(target, arrayOf(field), value)

    private fun stampBoolean(target: Any, setter: String, field: String, value: Boolean): Boolean =
        Reflect.invokeSingleArg(target, setter, value) || Reflect.writeField(target, arrayOf(field), value)

    /** One line per MAC when a stamped copy could not be built, so a silent fallback is visible. */
    private fun noteCopySkip(mac: String, reason: String) {
        if (lastCopySkip.put(mac, reason) == reason) return
        log.event("melody.anc.reemit.skip", "mac" to mac, "reason" to reason)
    }

    /** `LiveData.getValue()` under a renamed host build: the most-derived no-arg `Object` getter. */
    private fun currentValue(live: Any): Any? {
        for (owner in Reflect.hierarchyOf(live.javaClass)) {
            val getter = runCatching { owner.declaredMethods }.getOrNull().orEmpty().firstOrNull {
                !it.isSynthetic && it.parameterTypes.isEmpty() && it.returnType == Any::class.java
            } ?: continue
            return runCatching {
                getter.isAccessible = true
                getter.invoke(live)
            }.getOrNull()
        }
        return null
    }

    /** The host DTO class, resolved once: only its instances may be copied and stamped. */
    private val dtoClass: Class<*>?
        get() {
            if (!dtoClassResolved) {
                resolvedDtoClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.DTO_EARPHONE, loader)
                dtoClassResolved = true
            }
            return resolvedDtoClass
        }

    /**
     * `LiveData.setValue(T)` / `postValue(T)` under a renamed host build: the two `(Object) -> void`
     * methods declared by the same class that also declares the `() -> Object` getter. Both are valid
     * re-emits on the main thread (`setValue` synchronously, `postValue` on the next loop), so calling
     * both is safe and keeps this independent of which obfuscated name is which. Cached per class.
     */
    private fun settersOf(type: Class<*>): List<Method>? {
        cachedSetters[type]?.let { return it.ifEmpty { null } }
        var found: List<Method>? = null
        for (owner in Reflect.hierarchyOf(type)) {
            val declared = runCatching { owner.declaredMethods }.getOrNull().orEmpty()
            val setters = declared.filter {
                !it.isSynthetic && !it.isBridge &&
                    it.returnType == Void.TYPE &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Any::class.java
            }
            if (setters.size != 2) continue
            if (declared.none { !it.isSynthetic && it.parameterTypes.isEmpty() && it.returnType == Any::class.java }) continue
            runCatching { setters.forEach { setter -> setter.isAccessible = true } }
            found = setters
            break
        }
        cachedSetters[type] = found ?: emptyList()
        return found
    }

    private fun repoInstance(repoClass: Class<*>): Any? = runCatching {
        val instance = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.EARPHONE_REPOSITORY, "instance") ?: return null
        instance.isAccessible = true
        instance.invoke(null)
    }.getOrNull()

    /**
     * `NoiseReductionItem.onEarphoneDataChanged` stores the VO and re-runs `updateActionView` plus every
     * child item's `c(vo)`, so mutating the VO's index and re-dispatching is the host's own refresh path.
     */
    private fun refreshDetailItem(item: Any, index: Int): Boolean {
        val vo = MelodyAnchorSession.memberField(MelodyAnchorCatalog.ANC_REFRESH_ITEM, "vo")?.get(item) ?: return false
        if (MelodyAnchorSession.memberField(MelodyAnchorCatalog.ANC_REFRESH_VO, "index")?.getInt(vo) == index) return false
        MelodyAnchorSession.memberField(MelodyAnchorCatalog.ANC_REFRESH_VO, "index")?.setInt(vo, index) ?: return false
        MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.ANC_REFRESH_ITEM, "changed")?.invoke(item, vo)
        return true
    }

    /** Refresh only the matched OneSpace VO and its menu. */
    private fun refreshOneSpace(fragment: Any, mac: String, index: Int): Boolean {
        val existing = MelodyAnchorSession.memberField(MelodyAnchorCatalog.ANC_REFRESH_ONE_SPACE, "vo")?.get(fragment)
        val vo = existing ?: buildVo(mac) ?: run {
            log.event("melody.anc.refresh.onespace", "mac" to mac, "index" to index, "vo" to false)
            return false
        }
        val previous = MelodyAnchorSession.memberField(MelodyAnchorCatalog.ANC_REFRESH_VO, "index")?.getInt(vo)
        if (previous == index && existing != null) return false
        MelodyAnchorSession.memberField(MelodyAnchorCatalog.ANC_REFRESH_VO, "index")?.setInt(vo, index) ?: return false
        MelodyAnchorSession.memberField(MelodyAnchorCatalog.ANC_REFRESH_ONE_SPACE, "vo")?.set(fragment, vo) ?: return false
        // `z()` silently returns when the parent `G` (or its `childrenMode`) is missing, in which case
        // the row would never move; report the pieces so a real device run explains the no-op.
        val parent = MelodyAnchorSession.memberField(MelodyAnchorCatalog.ANC_REFRESH_ONE_SPACE, "mode")?.get(fragment)
        val children = parent?.let { Reflect.call(it, "getChildrenMode") } as? List<*>
        log.event(
            "melody.anc.refresh.onespace",
            "mac" to mac,
            "index" to index,
            "previous" to previous,
            "built" to (existing == null),
            "menu" to (MelodyAnchorSession.memberField(MelodyAnchorCatalog.ANC_REFRESH_ONE_SPACE, "menu")?.get(fragment) != null),
            "parent" to (parent != null),
            "children" to (children?.size ?: -1),
        )
        val update = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.ANC_REFRESH_ONE_SPACE, "refresh") ?: return false
        return runCatching {
            update.isAccessible = true
            update.invoke(fragment)
        }.isSuccess
    }

    /** Builds a `Ba/z` from the repository's current `EarphoneDTO` (its getters carry our projection). */
    private fun buildVo(mac: String): Any? {
        val cls = voClass ?: return null
        val repoClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.EARPHONE_REPOSITORY, loader) ?: return null
        val repo = repoInstance(repoClass) ?: return null
        val dto = runCatching { MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.EARPHONE_REPOSITORY, "current")?.invoke(repo, mac) }.getOrNull() ?: return null
        return Reflect.newInstanceArgs(cls, dto.javaClass to dto)
    }

    /**
     * Which managed device a surface belongs to: a single managed device is used directly, otherwise a
     * bounded field read tries to find the managed MAC on the surface itself (the M4.3b rule: an
     * ambiguous surface is skipped rather than guessed).
     */
    private fun macFor(host: Any, managed: Set<String>): String? {
        if (managed.size == 1) return managed.first()
        return Reflect.readStringFieldWhere(host) { raw -> MelodyMac.normalize(raw) in managed }
            ?.let(MelodyMac::normalize)
    }

    // --- registry -------------------------------------------------------------------------------

    private fun remember(registry: MutableList<WeakReference<Any>>, host: Any?) {
        if (host == null) return
        synchronized(registry) {
            registry.removeAll { it.get() == null }
            if (registry.none { it.get() === host }) registry.add(WeakReference(host))
        }
    }

    private fun forget(registry: MutableList<WeakReference<Any>>, host: Any?) {
        if (host == null) return
        synchronized(registry) { registry.removeAll { it.get() == null || it.get() === host } }
    }

    private fun snapshot(registry: MutableList<WeakReference<Any>>): List<WeakReference<Any>> =
        synchronized(registry) { registry.toList() }

    private companion object {
        const val HOOK = "inject.anc_refresh"
        const val ITEM_CLASS = "com.oplus.melody.ui.component.detail.noisereduction.NoiseReductionItem"
        const val VO_CLASS = "Ba.z"
        const val DTO_CLASS = "com.oplus.melody.model.repository.earphone.EarphoneDTO"
        /** The DTO's own real noise field; [projectedCopy] stamps it so the host's dedupe lets the post through. */
        const val FIELD_NOISE_INDEX = "noiseReductionModeIndex"
        const val CARD_PROVIDER_CLASS = "com.oplus.melody.card.MelodyCardWidgetProvider"

        /** Per-MAC `LiveData` getters recorded for the repository's earphone DTO (17.6.3). */
        val LIVE_DATA_METHODS = listOf("raw", "stream", "derived")

        /**
         * No-argument `LiveData` getters recorded for the *active* earphone (17.6.3): `p()` is what
         * `MelodyCardDataSender` (`n7/e$a`) maps into the desktop card's `n7/f`, and what the health
         * modules and `EarphoneControlProvider` observe. Kept to the one accessor with hard evidence -
         * re-posting an unrelated "command result" LiveData could re-trigger its consumers.
         */
        val ACTIVE_LIVE_DATA_METHODS = listOf("active")

        /** Coalesces a burst of pushes (the host pushes several per write) into one main-thread pass. */
        const val DEBOUNCE_MS = 50L
    }
}

internal fun melodyProjectionFingerprint(projection: MelodyEarphoneProjection): String =
    "${projection.connectionState}|${projection.battery?.left}/${projection.battery?.right}/${projection.battery?.box}|${projection.noiseModeIndex}"

internal fun matchesActiveEarphoneMac(valueMac: String?, targetMac: String): Boolean {
    val normalizedValue = valueMac?.let(MelodyMac::normalize) ?: return false
    return normalizedValue == MelodyMac.normalize(targetMac)
}

/**
 * Tracks delivered LiveData fingerprints and bounded cold-start retries per MAC so early pushes
 * arriving before the host creates its LiveData never poison subsequent refreshes.
 */
internal class MelodyAncRefreshDeliveryTracker(
    private val retryDelaysMs: LongArray = DEFAULT_RETRY_DELAYS_MS,
) {
    private val deliveredFingerprintByMac = ConcurrentHashMap<String, String>()
    private val lastFingerprintByMac = ConcurrentHashMap<String, String>()
    private val retryAttemptsByMac = ConcurrentHashMap<String, Int>()

    fun needsDelivery(mac: String, fingerprint: String): Boolean =
        deliveredFingerprintByMac[mac] != fingerprint

    fun deliveredFingerprint(mac: String): String? = deliveredFingerprintByMac[mac]

    fun recordAttempt(
        mac: String,
        fingerprint: String,
        delivered: Boolean,
        retryWhenUndelivered: Boolean,
    ): Long? {
        if (lastFingerprintByMac.put(mac, fingerprint) != fingerprint) {
            retryAttemptsByMac.remove(mac)
        }
        if (delivered || !retryWhenUndelivered) {
            deliveredFingerprintByMac[mac] = fingerprint
            retryAttemptsByMac.remove(mac)
            return null
        }
        val attempt = retryAttemptsByMac.getOrDefault(mac, 0)
        if (attempt >= retryDelaysMs.size) return null
        retryAttemptsByMac[mac] = attempt + 1
        return retryDelaysMs[attempt]
    }

    companion object {
        val DEFAULT_RETRY_DELAYS_MS = longArrayOf(120L, 250L, 500L, 1_000L)
    }
}
