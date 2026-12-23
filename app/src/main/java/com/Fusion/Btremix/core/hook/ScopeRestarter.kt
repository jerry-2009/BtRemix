package com.Fusion.Btremix.core.hook

data class ScopeTarget(
    val packageName: String,
    val title: String,
    val purpose: String,
    val defaultSelected: Boolean = true,
    val warning: String? = null,
)

object ScopeRestarter {
    val targets = listOf(
        ScopeTarget("com.oplus.melody", "无线耳机（Melody）", "耳机详情卡片、系统面板投影与音量条 ANC 联动"),
        ScopeTarget("com.oplus.wirelesssettings", "无线设置", "蓝牙设备详情页与「耳机功能」入口"),
        ScopeTarget("com.heytap.mydevices", "设备服务", "设备服务与流体云电量胶囊"),
        ScopeTarget("com.android.bluetooth", "系统蓝牙", "蓝牙进程轻量保活", false,
            "重启系统蓝牙会立即断开当前所有蓝牙音频与外设连接"),
    )
    val DEFAULT_SCOPES = targets.filter { it.defaultSelected }.map { it.packageName }
    val ALLOWED_SCOPES = targets.map { it.packageName }.toSet()

    fun restart(packages: Collection<String>): Boolean {
        val targets = packages.distinct()
        if (targets.any { it !in ALLOWED_SCOPES }) return false
        if (targets.isEmpty()) return false
        return runCatching {
            val command = targets.joinToString(" && ") { "am force-stop $it" }
            ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
                .waitFor() == 0
        }.getOrDefault(false)
    }
}
