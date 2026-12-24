package com.Fusion.Btremix.ui.onboarding

enum class OnboardingStep(val title: String) {
    WELCOME("模块检查"),
    PERMISSIONS("授予必要权限"),
    PACKAGES("下载设备包"),
    SETTINGS("调整常用设置"),
    CACHE("重启作用域刷新缓存"),
    BLUETOOTH_REFRESH("开关蓝牙刷新缓存");

    val canGoBack: Boolean get() = ordinal > 0
    val isLast: Boolean get() = ordinal == entries.lastIndex
    fun next() = entries.getOrNull(ordinal + 1) ?: this
    fun previous() = entries.getOrNull(ordinal - 1) ?: this
}

fun shouldAutoOpenOnboarding(completed: Boolean?, initialRoute: String?, checked: Boolean) =
    !checked && completed == false && initialRoute == null

data class ReadinessItem(val title: String, val ready: Boolean)

fun evaluateReadiness(
    moduleActive: Boolean,
    bluetoothGranted: Boolean,
    ignoringBattery: Boolean,
    packageCount: Int,
    autoSession: Boolean,
) = listOf(
    ReadinessItem("模块激活", moduleActive),
    ReadinessItem("蓝牙权限", bluetoothGranted),
    ReadinessItem("忽略电池优化", ignoringBattery),
    ReadinessItem("已安装设备包", packageCount > 0),
    ReadinessItem("自动建立会话", autoSession),
)
