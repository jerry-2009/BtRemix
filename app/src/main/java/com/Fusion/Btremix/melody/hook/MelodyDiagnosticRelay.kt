package com.Fusion.Btremix.melody.hook

import com.Fusion.Btremix.melody.api.MelodyDiagnosticPolicy

internal typealias DiagnosticSink = (String, List<Pair<String, Any?>>) -> Unit

/** The app's first callback decides whether the host may forward its startup metadata. */
internal class MelodyDiagnosticRelay {
    private val pending = ArrayDeque<Pair<String, List<Pair<String, Any?>>>>()

    @Volatile
    private var awaitingRegistration = true

    @Volatile
    private var sink: DiagnosticSink? = null

    val enabled: Boolean get() = sink != null

    /** Returns true on a transition. Never run a binder call under the queue lock. */
    fun configure(send: DiagnosticSink?): Boolean {
        val startup = synchronized(pending) {
            if (!awaitingRegistration && (send != null) == enabled) return false
            sink = send
            awaitingRegistration = false
            val copy = if (send != null) pending.toList() else emptyList()
            pending.clear()
            copy
        }
        if (send != null) {
            for ((name, fields) in startup) {
                if (sink !== send) break
                runCatching { send(name, fields) }
            }
        }
        return true
    }

    fun forward(name: String, fields: Array<out Pair<String, Any?>>) {
        if (!awaitingRegistration && !enabled) return
        if (!MelodyDiagnosticPolicy.forwardsToBridge(name)) return
        val send = sink ?: synchronized(pending) {
            // Never retain control actions from before opt-in. Only anchor and host metadata
            // must survive onPackageLoaded -> Application.onCreate -> listener registration.
            if (awaitingRegistration && pending.size < PENDING_MAX &&
                (name.startsWith("melody.anchor.") || name == "melody.host.anchors_sent")
            ) {
                pending.addLast(name to fields.take(MelodyDiagnosticPolicy.MAX_FIELDS))
            }
            sink
        } ?: return
        runCatching { send(name, fields.take(MelodyDiagnosticPolicy.MAX_FIELDS)) }
    }

    private companion object {
        const val PENDING_MAX = 200
    }
}
