package com.Fusion.Btremix.melody.hook.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.Fusion.Btremix.melody.api.BroadcastAuthResult
import com.Fusion.Btremix.melody.api.MelodyAnchorBroadcast
import com.Fusion.Btremix.melody.api.MelodyCallPolicy
import com.Fusion.Btremix.melody.api.MelodyDoorbellProtocol
import com.Fusion.Btremix.melody.api.MelodyTransportProtocol
import com.Fusion.Btremix.melody.bridge.IMelodyTransport
import com.Fusion.Btremix.melody.hook.MelodyHostAnchorCache
import com.Fusion.Btremix.melody.hook.MelodyLog
import java.io.ByteArrayOutputStream

/**
 * Host-side auxiliary transport helpers (FD icon fetch, diagnostics forwarding, anchor report
 * submission, and anchor-cache reset receiver) kept separate to keep `MelodyBridgeClient` concise.
 */
internal class MelodyHostSideEffects(
    private val context: Context,
    private val log: MelodyLog,
    private val processName: String,
    private val activeTransport: () -> IMelodyTransport?,
    private val nextReqId: () -> Long,
) {
    @Volatile
    private var reportedAnchorInstallId: String? = null
    private var clearCacheReceiver: BroadcastReceiver? = null

    fun fetchIconViaFd(iface: IMelodyTransport, mac: String): ByteArray? = runCatching {
        val pfd = iface.openIcon(mac) ?: return@runCatching null
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() <= MAX_ICON_BYTES) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray().takeIf { it.isNotEmpty() && it.size <= MAX_ICON_BYTES }
        }
    }.onFailure { log.warn("melody.transport.icon_fetch_failed", it) }.getOrNull()

    fun applyDiagnosticsMode(enabled: Boolean, iface: IMelodyTransport) {
        if (!enabled) {
            log.configureDiagnostics(null)
            return
        }
        val ok = log.configureDiagnostics { name, fields ->
            if (activeTransport() !== iface) return@configureDiagnostics
            val bundle = Bundle().apply { for ((k, v) in fields) putString(k, v?.toString()) }
            val payload = Bundle().apply {
                putString(MelodyTransportProtocol.KEY_NAME, name)
                putBundle(MelodyTransportProtocol.KEY_FIELDS, bundle)
            }
            runCatching { iface.sendCommand(0L, MelodyTransportProtocol.CMD_DIAGNOSTICS, payload) }
        }
        if (ok) log.event("melody.diag.connected", "process" to processName, "via" to "transport_v2")
    }

    fun sendAnchorReport(iface: IMelodyTransport) {
        val pending = MelodyBridgeClients.pendingAnchorReport() ?: return
        if (reportedAnchorInstallId == pending.installId) return
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val payload = Bundle().apply {
            putString(MelodyTransportProtocol.KEY_INSTALL_ID, pending.installId)
            putString(MelodyTransportProtocol.KEY_HOST_PACKAGE, pending.hostPackage)
            putString(MelodyTransportProtocol.KEY_PROCESS, pending.report.processName)
            putString(MelodyTransportProtocol.KEY_VERSION, version)
            putString(MelodyTransportProtocol.KEY_ANCHORS_JSON, MelodyAnchorBroadcast.encodeProcess(pending.report))
        }
        runCatching {
            iface.sendCommand(nextReqId(), MelodyTransportProtocol.CMD_ANCHOR_REPORT, payload)
            reportedAnchorInstallId = pending.installId
        }.onFailure { log.warn("melody.host.anchors_send_failed", it) }
    }

    fun registerClearCacheReceiver() {
        if (clearCacheReceiver != null) return
        val impl = object : BroadcastReceiver() {
            override fun onReceive(source: Context?, intent: Intent?) {
                if (intent?.action != MelodyAnchorBroadcast.ACTION_CLEAR_CACHE) return
                if (!MelodyAnchorBroadcast.isCompatible(intent.getIntExtra(MelodyAnchorBroadcast.EXTRA_PROTOCOL, 0))) return
                val uid = runCatching { sentFromUid }.getOrDefault(-1)
                val pkg = runCatching { sentFromPackage }.getOrNull()
                if (MelodyCallPolicy.verifyHostBroadcastSender(uid, pkg, setOf(MelodyDoorbellProtocol.MODULE_PACKAGE)) != BroadcastAuthResult.ALLOWED) return
                clearLocalAnchorCache()
            }
        }
        val ok = runCatching {
            context.registerReceiver(impl, IntentFilter(MelodyAnchorBroadcast.ACTION_CLEAR_CACHE), Context.RECEIVER_EXPORTED)
        }.isSuccess
        if (ok) clearCacheReceiver = impl
    }

    fun unregisterClearCacheReceiver() {
        clearCacheReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        clearCacheReceiver = null
    }

    fun clearLocalAnchorCache() {
        val info = context.applicationInfo
        MelodyHostAnchorCache.clearAll(listOfNotNull(info.dataDir, info.deviceProtectedDataDir).distinct())
        log.event("melody.anchor.cache_cleared", "host" to context.packageName)
    }

    private companion object {
        const val MAX_ICON_BYTES = 512 * 1024
    }
}
