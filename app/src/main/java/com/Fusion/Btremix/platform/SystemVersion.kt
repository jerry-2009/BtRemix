package com.Fusion.Btremix.platform

/** Optional OS release string for diagnostics. Some builds hide these properties. */
internal fun systemVersion(): String {
    for (key in listOf("ro.build.version.oplusrom", "ro.build.version.opporom")) {
        val version = runCatching {
            val process = ProcessBuilder("/system/bin/getprop", key).start()
            try {
                if (process.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.inputStream.bufferedReader().use { it.readLine()?.trim() }
                } else null
            } finally {
                process.destroy()
            }
        }.getOrNull()
        if (!version.isNullOrBlank()) return version
    }
    return android.os.Build.DISPLAY
}
