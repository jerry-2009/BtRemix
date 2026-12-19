package com.Fusion.Btremix.melody.hook.injection

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.Fusion.Btremix.melody.api.MelodyMac

/**
 * Synchronous, zero-permission lookup of currently connected Bluetooth audio output MACs.
 *
 * Used to close the t=0ms connect-time race when SystemUI queries `EarphoneControlProvider`
 * before BtRemix finishes its RFCOMM/protocol handshake.
 */
internal object MelodyConnectedAudioMacs {

    private val BT_OUTPUT_TYPES = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
    )

    fun query(context: Context, managedMacs: Set<String>): Set<String> {
        if (managedMacs.isEmpty()) return emptySet()
        val normalizedManaged = managedMacs.mapTo(HashSet()) { MelodyMac.normalize(it) }
        if (normalizedManaged.isEmpty()) return emptySet()

        val collected = LinkedHashSet<String>()
        var hasRedactedBtOutput = false

        runCatching {
            val audioManager = context.getSystemService(AudioManager::class.java) ?: return@runCatching
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val btOutputs = outputs.filter { it.type in BT_OUTPUT_TYPES }
            for (info in btOutputs) {
                val raw = info.address.trim()
                if (raw.isNotEmpty() && MelodyMac.isMacAddress(raw)) {
                    collected.add(MelodyMac.normalize(raw))
                } else {
                    hasRedactedBtOutput = true
                }
            }
        }

        if (collected.any { it in normalizedManaged }) {
            return collected
        }

        if (hasRedactedBtOutput) {
            collected.addAll(queryRedactedFallback(context, normalizedManaged))
        }

        return collected
    }

    @SuppressLint("MissingPermission")
    private fun queryRedactedFallback(context: Context, normalizedManaged: Set<String>): Set<String> {
        return runCatching {
            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                ?: return@runCatching emptySet()
            val adapter = btManager.adapter ?: return@runCatching emptySet()
            val bonded = adapter.bondedDevices ?: return@runCatching emptySet()
            val isConnectedMethod = runCatching {
                BluetoothDevice::class.java.getMethod("isConnected")
            }.getOrNull() ?: return@runCatching emptySet()

            val result = LinkedHashSet<String>()
            for (device in bonded) {
                val addr = runCatching { device.address }.getOrNull()?.trim() ?: continue
                if (!MelodyMac.isMacAddress(addr)) continue
                val normalized = MelodyMac.normalize(addr)
                if (normalized !in normalizedManaged) continue
                val connected = runCatching {
                    isConnectedMethod.invoke(device) as? Boolean ?: false
                }.getOrDefault(false)
                if (connected) {
                    result.add(normalized)
                }
            }
            result
        }.getOrDefault(emptySet())
    }
}
