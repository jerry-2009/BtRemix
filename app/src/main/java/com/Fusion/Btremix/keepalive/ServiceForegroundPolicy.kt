package com.Fusion.Btremix.keepalive

object ServiceForegroundPolicy {
    const val EXTRA_FOREGROUND_REQUESTED = "foreground_requested"
    enum class Decision { CONTINUE, STOP, STOP_AND_RESTART }

    fun decide(startedAsForegroundService: Boolean, foregroundSucceeded: Boolean, bluetoothKeepAliveBound: Boolean) =
        when {
            foregroundSucceeded || !startedAsForegroundService -> Decision.CONTINUE
            bluetoothKeepAliveBound -> Decision.STOP_AND_RESTART
            else -> Decision.STOP
        }
}
