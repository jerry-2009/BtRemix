package com.Fusion.Btremix.melody.bridge

import android.content.Context

/** Feature flag controlling whether the v2 `IMelodyTransport` binder is offered on the doorbell. */
object MelodyTransportPrefs {
    const val FILE: String = MelodyDiagnosticsPrefs.FILE
    const val KEY_TRANSPORT_V2_ENABLED: String = "ipc_transport_v2_enabled"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_TRANSPORT_V2_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TRANSPORT_V2_ENABLED, enabled)
            .apply()
    }
}
