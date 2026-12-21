package com.Fusion.Btremix.melody.bridge

import android.content.Context

/** App-local source of truth. The bridge pushes the gateway's value to registered hosts. */
object MelodyDiagnosticsPrefs {
    const val FILE: String = "melody_bridge"
    const val KEY_ENABLED: String = "diagnostics_enabled"

    fun read(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    /** Persists [enabled] and updates the in-memory mirror the export header reads. */
    fun write(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        MelodyDiagnosticStore.diagnosticsEnabled = enabled
    }
}
