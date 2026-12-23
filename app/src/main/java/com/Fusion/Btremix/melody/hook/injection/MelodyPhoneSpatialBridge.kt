package com.Fusion.Btremix.melody.hook.injection

import android.content.Context
import android.media.AudioManager
import android.media.Spatializer
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wraps the Android 13+ ColorOS phone-side `Spatializer` and `AudioManager` parameter protocol
 * used by `com.oplus.melody`'s `PhoneSpatialAudioVM` / `EarphoneControlProvider`.
 *
 * Every call is guarded by API level and `runCatching` (fail-open).
 */
internal object MelodyPhoneSpatialBridge {

    private const val HEYTAP_HEADSET_PACKAGE = "com.heytap.headset"

    private const val PARAM_GET_DESIRED_HEAD_TRACKING_MODE =
        "OPLUS_AUDIO_GET_SPATIALIZER_AUDIO;getDesiredHeadTrackingMode"
    private const val PARAM_SET_ENABLED_FALSE =
        "OPLUS_AUDIO_SET_SPATIALIZER_AUDIO;setEnabled;false"
    private const val PARAM_SET_ENABLED_TRUE =
        "OPLUS_AUDIO_SET_SPATIALIZER_AUDIO;setEnabled;true"
    private const val PARAM_SET_DESIRED_HEAD_TRACKING_FIXED =
        "OPLUS_AUDIO_SET_SPATIALIZER_AUDIO;setDesiredHeadTrackingMode;-1"
    private const val PARAM_SET_DESIRED_HEAD_TRACKING_ON =
        "OPLUS_AUDIO_SET_SPATIALIZER_AUDIO;setDesiredHeadTrackingMode;1"

    private val listenerRegistered = AtomicBoolean(false)

    fun isPhoneSpatialSupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (context.packageName == HEYTAP_HEADSET_PACKAGE) return false
        return runCatching {
            val am = context.getSystemService(AudioManager::class.java) ?: return@runCatching false
            val sp = am.spatializer
            sp.isAvailable || sp.immersiveAudioLevel != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE
        }.getOrDefault(false)
    }

    fun currentSpatialType(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return 0
        return runCatching {
            val am = context.getSystemService(AudioManager::class.java) ?: return@runCatching 0
            val sp = am.spatializer
            if (!sp.isEnabled) return@runCatching 0
            if (sp.isHeadTrackerAvailable) {
                val mode = am.getParameters(PARAM_GET_DESIRED_HEAD_TRACKING_MODE)
                    ?.trim()
                    ?.toIntOrNull()
                if (mode == 1) return@runCatching 2
            }
            1
        }.getOrDefault(0)
    }

    fun applySpatialType(context: Context, mac: String, modeType: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return runCatching {
            val am = context.getSystemService(AudioManager::class.java) ?: return@runCatching false
            when (modeType) {
                0 -> {
                    am.setParameters(PARAM_SET_ENABLED_FALSE)
                    am.setParameters("OPLUS_AUDIO_SET_SPATIALIZER_AUDIO;setHeadTrackerEnabled;false;$mac")
                    true
                }
                1 -> {
                    am.setParameters(PARAM_SET_ENABLED_TRUE)
                    am.setParameters("OPLUS_AUDIO_SET_SPATIALIZER_AUDIO;setHeadTrackerEnabled;false;$mac")
                    am.setParameters(PARAM_SET_DESIRED_HEAD_TRACKING_FIXED)
                    true
                }
                2 -> {
                    am.setParameters(PARAM_SET_ENABLED_TRUE)
                    am.setParameters("OPLUS_AUDIO_SET_SPATIALIZER_AUDIO;setHeadTrackerEnabled;true;$mac")
                    am.setParameters(PARAM_SET_DESIRED_HEAD_TRACKING_ON)
                    true
                }
                else -> false
            }
        }.getOrDefault(false)
    }

    fun ensureStateListener(context: Context, onChanged: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (!listenerRegistered.compareAndSet(false, true)) return
        val result = runCatching {
            val am = context.getSystemService(AudioManager::class.java) ?: error("AudioManager unavailable")
            val listener = object : Spatializer.OnSpatializerStateChangedListener {
                override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) {
                    onChanged()
                }

                override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) {
                    onChanged()
                }
            }
            am.spatializer.addOnSpatializerStateChangedListener(context.mainExecutor, listener)
        }
        if (result.isFailure) {
            listenerRegistered.set(false)
        }
    }
}
