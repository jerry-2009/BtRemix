package com.Fusion.Btremix.melody.hook.bridge

import android.content.Context
import android.net.Uri
import android.os.Handler
import com.Fusion.Btremix.melody.api.BridgeWorldState
import com.Fusion.Btremix.melody.api.DeviceMirrorEntry
import com.Fusion.Btremix.melody.api.MelodyControlQueryPolicy
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.injection.MelodyPhoneSpatialBridge
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Debounced `EarphoneControlProvider` `ContentResolver.notifyChange` dispatcher driven by world-state diffs. */
internal class MelodyControlNotifier(
    private val context: Context,
    private val mainHandler: Handler,
    private val log: MelodyLog,
    private val worldState: () -> BridgeWorldState,
    private val ensureControlSync: (mac: String, reason: String) -> Unit,
) {
    private val lastFingerprints = ConcurrentHashMap<String, String>()
    private val lastPushedWearFlags = ConcurrentHashMap<String, Int>()
    private val pendingNotify = AtomicBoolean(false)
    private val pendingNoise = AtomicBoolean(false)
    private val pendingSpatial = AtomicBoolean(false)
    private val pendingWearFlags = AtomicInteger(-1)

    private val notifyRunnable = Runnable {
        pendingNotify.set(false)
        val sentNoise = pendingNoise.getAndSet(false)
        val sentSpatial = pendingSpatial.getAndSet(false)
        val wear = pendingWearFlags.getAndSet(-1)
        if (context.packageName != MELODY_PACKAGE) return@Runnable
        if (sentNoise) {
            runCatching {
                context.contentResolver.notifyChange(
                    CONTROL_ROOT_URI,
                    null,
                    MelodyControlQueryPolicy.NOTIFY_FLAG_NOISE_CHANGED,
                )
            }
        }
        if (sentSpatial) {
            runCatching {
                context.contentResolver.notifyChange(
                    CONTROL_ROOT_URI,
                    null,
                    MelodyControlQueryPolicy.NOTIFY_FLAG_SPATIAL_CHANGED,
                )
            }
        }
        if (wear >= 0) {
            runCatching {
                context.contentResolver.notifyChange(CONTROL_ROOT_URI, null, wear)
            }
        }
        if (sentNoise || sentSpatial || wear >= 0) {
            log.event(
                "melody.control.notify",
                "noise" to sentNoise,
                "spatial" to sentSpatial,
                "wearFlags" to wear,
            )
        }
    }

    fun onDeviceUpdated(entry: DeviceMirrorEntry) {
        if (context.packageName != MELODY_PACKAGE) return
        val key = entry.mac
        val online = MelodyControlQueryPolicy.isOnline(entry.lifecycle)
        val hasAnc = !entry.anc.isEmpty
        val hasSpatial = entry.spatialTypes.isNotEmpty()
        val modeType = if (online) {
            entry.anc.modes.firstOrNull { it.state == entry.snapshot.ancMode }?.modeType
        } else {
            null
        }
        val wearFlags = MelodyControlQueryPolicy.wearNotifyFlags(
            online = online,
            wearBothInEar = entry.snapshot.wearBothInEar,
            hasAnc = hasAnc,
        )
        val fingerprint = MelodyControlQueryPolicy.controlNotifyFingerprint(
            online = online,
            modeType = modeType,
            wearBothInEar = entry.snapshot.wearBothInEar,
            wearFlags = wearFlags,
            hasSpatial = hasSpatial,
        )
        if (lastFingerprints.put(key, fingerprint) == fingerprint) return
        pendingNoise.set(true)
        if (hasSpatial) {
            pendingSpatial.set(true)
            if (online) {
                MelodyPhoneSpatialBridge.ensureStateListener(context) { notifySpatialChanged() }
            }
        }
        val hadNonZeroWear = (lastPushedWearFlags[key] ?: 0) > MelodyControlQueryPolicy.NOTIFY_FLAG_WEAR_BASE
        if (wearFlags != null && (online || hadNonZeroWear)) {
            pendingWearFlags.set(wearFlags)
            if (online) {
                lastPushedWearFlags[key] = wearFlags
            } else {
                lastPushedWearFlags.remove(key)
            }
        }
        if (pendingNotify.compareAndSet(false, true)) {
            mainHandler.postDelayed(notifyRunnable, CONTROL_NOTIFY_DEBOUNCE_MS)
        }
    }

    fun notifySpatialChanged() {
        if (context.packageName != MELODY_PACKAGE) return
        pendingSpatial.set(true)
        if (pendingNotify.compareAndSet(false, true)) {
            mainHandler.postDelayed(notifyRunnable, CONTROL_NOTIFY_DEBOUNCE_MS)
        }
    }

    fun pushSpatialNotifyFast(): Boolean {
        if (context.packageName != MELODY_PACKAGE) return false
        return runCatching {
            context.contentResolver.notifyChange(
                CONTROL_ROOT_URI,
                null,
                MelodyControlQueryPolicy.NOTIFY_FLAG_SPATIAL_CHANGED,
            )
            true
        }.onFailure {
            log.warn("melody.control.spatial_notify_failed", it)
        }.getOrDefault(false)
    }

    fun pushWearNotifyFast(mac: String, connectedAudio: Boolean): Int? {
        if (context.packageName != MELODY_PACKAGE) return null
        val key = MelodyMac.normalize(mac)
        val entry = worldState().devices[key] ?: return null
        val snapOnline = MelodyControlQueryPolicy.isOnline(entry.lifecycle)
        if (!snapOnline && !connectedAudio) return null
        val flags = MelodyControlQueryPolicy.wearNotifyFlags(
            online = true,
            wearBothInEar = if (snapOnline) entry.snapshot.wearBothInEar else null,
            hasAnc = !entry.anc.isEmpty,
        ) ?: return null
        runCatching {
            context.contentResolver.notifyChange(CONTROL_ROOT_URI, null, flags)
        }.onFailure {
            log.warn("melody.control.wear_notify_failed", it)
            return null
        }
        lastPushedWearFlags[key] = flags
        if (!snapOnline) {
            ensureControlSync(key, "wear_subscribe")
        }
        return flags
    }

    fun clearPushedWearState(mac: String) {
        lastPushedWearFlags.remove(MelodyMac.normalize(mac))
    }

    private companion object {
        const val MELODY_PACKAGE = "com.oplus.melody"
        const val CONTROL_NOTIFY_DEBOUNCE_MS = 150L
        val CONTROL_ROOT_URI: Uri by lazy {
            Uri.parse("content://com.oplus.melody.provider.EarphoneControlProvider")
        }
    }
}
