package com.Fusion.Btremix.melody.bridge

import com.Fusion.Btremix.melody.api.MelodyDiagnosticPolicy
import com.Fusion.Btremix.melody.api.MelodyEventFormat
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * BtRemix-side ring buffer for the host events forwarded by `IMelodyBridge.reportDiagnostics`
 * (M5.4 D-28/D-29).
 *
 * It is deliberately process-wide and dumb: the binder appends, the "导出 Melody 诊断" screen reads
 * and renders. Nothing here parses or interprets - the export is the logcat line format, so a human
 * reading the shared file and `adb logcat -s BtRemixMelody` see the same thing.
 */
object MelodyDiagnosticStore {

    data class Counts(val buffered: Int = 0, val dropped: Int = 0)

    private val lock = Any()
    private val events = ArrayDeque<String>()
    private val mutableCounts = MutableStateFlow(Counts())
    val counts = mutableCounts.asStateFlow()

    /** App-side copy for the export header, initialized by the gateway. */
    @Volatile
    var diagnosticsEnabled: Boolean = false

    fun record(name: String, fields: List<Pair<String, Any?>>) {
        val line = MelodyEventFormat.line(name, fields)
        synchronized(lock) {
            events.addLast(line)
            var lost = dropped()
            if (events.size > MelodyDiagnosticPolicy.MAX_EVENTS) {
                events.removeFirst()
                lost++
            }
            mutableCounts.value = Counts(events.size, lost)
        }
    }

    fun snapshot(): List<String> = synchronized(lock) { events.toList() }

    fun size(): Int = counts.value.buffered

    /** Events that fell off the front of the ring buffer since the last [clear]. */
    fun dropped(): Int = counts.value.dropped

    fun clear() {
        synchronized(lock) {
            events.clear()
            mutableCounts.value = Counts()
        }
    }

    /** Renders the header block plus every buffered event, newest last. */
    fun render(header: Map<String, String?>): String = buildString {
        appendLine("# BtRemix Melody diagnostics")
        for ((key, value) in header) {
            append("# ").append(key).append(": ").append(value ?: "?").appendLine()
        }
        val (lines, lost) = synchronized(lock) { events.toList() to dropped() }
        append("# events: ").append(lines.size).appendLine()
        append("# dropped: ").append(lost).appendLine()
        appendLine()
        lines.forEach { appendLine(it) }
    }

    /** Best-effort dump to [file]; returns the file when it was written. */
    fun write(file: File, content: String = render(emptyMap())): File? = runCatching {
        file.parentFile?.mkdirs()
        file.writeText(content)
        file
    }.getOrNull()
}
