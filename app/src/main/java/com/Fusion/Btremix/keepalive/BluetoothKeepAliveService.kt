package com.Fusion.Btremix.keepalive

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Process
import android.util.Log
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.keepalive.BluetoothKeepAliveProtocol as P
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

data class BluetoothKeepAliveStatus(
    val bound: Boolean = false,
    val lastCallerUid: Int? = null,
    val lastSyncAtMs: Long = 0,
    val lastReason: String? = null,
    val lastResult: Int? = null,
    val lastConnectedMacs: List<String> = emptyList(),
)

internal fun Context.authorized(uid: Int) = BluetoothKeepAliveCallPolicy.isAuthorized(
    uid, Process.myUid(), runCatching { packageManager.getPackagesForUid(uid)?.toList() }.getOrNull().orEmpty(),
)

class BluetoothKeepAliveService : Service() {
    companion object {
        private val state = MutableStateFlow(BluetoothKeepAliveStatus())
        val status = state.asStateFlow()
        fun isBound() = status.value.bound
    }

    private val binder = object : IBluetoothKeepAlive.Stub() {
        override fun syncConnectedDevices(connectedMacs: List<String>?, reason: String?): Int {
            val uid = Binder.getCallingUid()
            if (!authorized(uid)) {
                Log.w("BtRemixAutoSession", "bt.keepalive.rejected uid=$uid")
                return P.RESULT_UNAUTHORIZED
            }
            val macs = connectedMacs.orEmpty().map { it.uppercase() }.distinct()
            val why = reason.orEmpty()
            state.update { it.copy(bound = true, lastCallerUid = uid, lastConnectedMacs = macs, lastReason = why) }
            val token = Binder.clearCallingIdentity()
            val result = try {
                runBlocking {
                    withTimeoutOrNull(4_000L) {
                        (application as BtRemixApplication).handleBluetoothKeepAliveSync(macs, why)
                    }
                } ?: throw android.os.RemoteException("keepalive timeout")
            } finally {
                Binder.restoreCallingIdentity(token)
            }
            state.update { it.copy(lastResult = result, lastSyncAtMs = System.currentTimeMillis()) }
            Log.i("BtRemixAutoSession", "bt.keepalive.sync_result uid=$uid result=$result")
            return result
        }
    }

    override fun onBind(intent: Intent) = binder

    private fun disconnected() {
        state.update { it.copy(bound = false) }
        Log.i("BtRemixAutoSession", "bt.keepalive.unbind")
    }

    override fun onUnbind(intent: Intent): Boolean {
        disconnected()
        return false
    }

    override fun onDestroy() {
        disconnected()
        super.onDestroy()
    }
}
