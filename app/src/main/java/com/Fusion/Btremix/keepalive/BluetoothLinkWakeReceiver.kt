package com.Fusion.Btremix.keepalive

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.keepalive.BluetoothKeepAliveProtocol as P

class BluetoothLinkWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as BtRemixApplication
        val action = intent.action ?: return
        val macs = runCatching {
            when (action) {
                P.WAKE_BROADCAST_ACTION -> {
                    if (!context.authorized(sentFromUid)) return
                    intent.getStringArrayListExtra(P.EXTRA_CONNECTED_MACS) ?: return
                }
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    if (action != BluetoothDevice.ACTION_ACL_CONNECTED &&
                        intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED
                    ) return
                    listOf(intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.address ?: return)
                }
                else -> return
            }
        }.getOrNull() ?: return
        val pending = goAsync()
        app.runKeepAliveInBackground(onFinished = { pending.finish() }) {
            runCatching { app.handleBluetoothWakeBroadcast(macs, action) }
                .onFailure { android.util.Log.w("BtRemixAutoSession", "bt.keepalive.wake_failed", it) }
        }
    }
}
