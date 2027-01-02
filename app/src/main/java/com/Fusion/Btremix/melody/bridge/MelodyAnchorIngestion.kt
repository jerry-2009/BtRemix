package com.Fusion.Btremix.melody.bridge

import android.content.Context
import com.Fusion.Btremix.melody.api.MelodyAnchorBroadcast
import com.Fusion.Btremix.melody.api.MelodyAnchorPrefs

/** Shared anchor report persistence used by both `MelodyHostAnchorsReceiver` (broadcast) and `cmd.anchor_report`. */
internal object MelodyAnchorIngestion {

    fun ingest(
        context: Context,
        installId: String?,
        hostPackage: String?,
        processName: String?,
        version: String?,
        anchorsJson: String?,
        log: MelodyBridgeLog,
        source: String,
    ): Boolean {
        val normalizedHost = hostPackage?.takeIf { it.isNotBlank() }
        val normalizedInstall = installId?.takeIf { it.isNotBlank() }
        val normalizedProcess = processName?.takeIf { it.isNotBlank() }
        if (normalizedHost == null || normalizedInstall == null || normalizedProcess == null ||
            !MelodyAnchorStore.isTrustedHost(normalizedHost)
        ) {
            log.event("melody.host.anchors_ignored", "reason" to "payload", "host" to hostPackage, "source" to source)
            return false
        }
        val processReport = MelodyAnchorBroadcast.decodeProcess(anchorsJson) ?: run {
            log.event("melody.host.anchors_ignored", "reason" to "anchors", "host" to normalizedHost, "source" to source)
            return false
        }
        if (processReport.processName != normalizedProcess) {
            log.event("melody.host.anchors_ignored", "reason" to "process_mismatch", "host" to normalizedHost, "source" to source)
            return false
        }
        val app = context.applicationContext
        runCatching {
            MelodyAnchorStore.record(
                context = app,
                installId = normalizedInstall,
                hostPackage = normalizedHost,
                version = version,
                processReport = processReport,
            )
            if (normalizedHost == "com.oplus.melody" && version != null) {
                val prefs = app.getSharedPreferences(MelodyAnchorPrefs.GROUP, Context.MODE_PRIVATE)
                val editor = prefs.edit().putString(MelodyAnchorPrefs.REPORT_VERSION, version)
                if (prefs.getString(MelodyAnchorPrefs.SEEN_INSTALL, null) == "") {
                    editor.remove(MelodyAnchorPrefs.SEEN_INSTALL)
                        .putString(MelodyAnchorPrefs.SEEN_VERSION, version)
                }
                editor.apply()
            }
        }.onFailure {
            log.warn("melody.host.anchors_store_failed", it)
            return false
        }
        log.event(
            "melody.host.anchors_received",
            "host" to normalizedHost,
            "process" to normalizedProcess,
            "source" to source,
            "hits" to processReport.hits,
            "total" to processReport.total,
            "misses" to processReport.misses.joinToString(",") { it.id },
        )
        MelodyHostUpdateTracker.onAnchorReport(app)
        return true
    }
}
