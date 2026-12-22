package com.Fusion.Btremix.core.hook

/** Quick restart is restricted to UI hosts, even when callers supply explicit targets. */
object ScopeRestarter {
    // Never force-stop system Bluetooth: doing so tears down all system audio links.
    val DEFAULT_SCOPES: List<String> = listOf(
        "com.oplus.melody",
        "com.oplus.wirelesssettings",
        "com.heytap.mydevices",
    )

    private val PACKAGE_PATTERN = Regex("^[A-Za-z0-9_.]+$")

    /** Returns true when root force-stopped every requested package. Never throws. */
    fun restart(packages: Collection<String> = DEFAULT_SCOPES): Boolean {
        val targets = packages.map(String::trim).filter { it in DEFAULT_SCOPES && PACKAGE_PATTERN.matches(it) }.distinct()
        if (targets.isEmpty()) return false
        return runCatching {
            val command = targets.joinToString("; ") { "am force-stop $it" }
            ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
                .waitFor() == 0
        }.getOrDefault(false)
    }
}
