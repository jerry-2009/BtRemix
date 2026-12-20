package com.Fusion.Btremix.ui.definitions

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.matcher.DefinitionMatcher
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.InstalledPackage
import com.Fusion.Btremix.definition.packages.PackagedDevice
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcEmptyState
import com.Fusion.Btremix.ui.components.DcMonoRow
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.components.DcStatusChip
import com.Fusion.Btremix.ui.components.DcTopBar
import com.Fusion.Btremix.ui.devices.Monogram
import com.Fusion.Btremix.ui.devices.rememberArtwork
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.DcType
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Package detail (DEVICE_CENTER_UI_PLAN §5.5).
 *
 * Everything shown here comes from the loaded definition - matchers, capabilities and optional
 * metadata - so the page stays vendor-neutral.
 */
@Composable
fun PackageDetailScreen(
    packageId: String,
    packages: List<InstalledPackage>,
    onBack: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onUninstall: () -> Unit,
    modifier: Modifier = Modifier,
    drivers: List<DriverItemUi> = emptyList(),
    onToggleDevice: (String, Boolean) -> Unit = { _, _ -> },
    artworkFor: (String) -> ImageBitmap? = { null },
) {
    val pkg = packages.firstOrNull { it.packageId == packageId }
    Column(modifier.fillMaxWidth()) {
        DcTopBar(title = "包详情", onBack = onBack)
        if (pkg == null) {
            DcEmptyState(title = "包已卸载或损坏", description = "返回定义页查看当前已安装的设备包")
            return@Column
        }
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
        ) {
            HeaderCard(pkg)
            val bundle = pkg.devicePackage.isMultiDevice || pkg.disabledDeviceIds.isNotEmpty()
            if (!bundle) {
                DeviceSections(pkg.devicePackage.devices.single(), drivers)
            }
            MetadataSection(pkg)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                if (bundle) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text("启用设备包", Modifier.weight(1f))
                        Switch(checked = pkg.enabled, onCheckedChange = onToggle)
                    }
                } else {
                    FilledTonalButton(
                        onClick = { onToggle(!pkg.enabled) },
                        modifier = Modifier.weight(1f),
                    ) { Text(if (pkg.enabled) "禁用" else "启用") }
                }
                if (!pkg.isBuiltIn) {
                    OutlinedButton(onClick = onUninstall, modifier = if (bundle) Modifier else Modifier.weight(1f)) { Text("卸载") }
                }
            }
            if (bundle) {
                DcSectionHeader(title = "包含的设备配置")
                pkg.devicePackage.devices.forEach { device ->
                    DeviceRow(pkg, device, drivers, onToggleDevice, artworkFor)
                }
            }
            Spacer(Modifier.height(DcSpacing.contentBottomInset))
        }
    }
}

@Composable
private fun HeaderCard(pkg: InstalledPackage) {
    val pack = pkg.devicePackage
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            Text(pkg.devicePackage.displayName, style = MaterialTheme.typography.headlineSmall)
            Text("${pkg.packageId} · v${pkg.devicePackage.version}", style = DcType.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val subtitle = listOfNotNull(
                pack.author,
                pkg.installedAt?.let { INSTALL_FORMAT.format(it.atZone(ZoneId.systemDefault())) + " 安装" },
            ).joinToString(" · ")
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            pack.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                if (pkg.isBuiltIn) DcStatusChip(text = "内置", color = MaterialTheme.colorScheme.primary)
                if (pkg.enabled) {
                    DcStatusChip(text = "已启用", color = MaterialTheme.colorScheme.primary)
                } else {
                    DcStatusChip(text = "已禁用", color = MaterialTheme.colorScheme.outline)
                }
                pack.devices.singleOrNull()?.definition?.manifest?.deviceType?.let { DcStatusChip(text = it, color = MaterialTheme.colorScheme.secondary) }
            }
        }
    }
}

@Composable
private fun DeviceRow(
    pkg: InstalledPackage,
    device: PackagedDevice,
    drivers: List<DriverItemUi>,
    onToggle: (String, Boolean) -> Unit,
    artworkFor: (String) -> ImageBitmap?,
) {
    var expanded by rememberSaveable(device.definitionId) { mutableStateOf(false) }
    DcCard {
        Row(
            modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            val icon = rememberArtwork(artworkFor, device.definitionId, pkg.devicePackage.version)
            if (icon != null) {
                Image(icon, contentDescription = null, modifier = Modifier.size(44.dp))
            } else {
                Monogram(device.displayName)
            }
            Column(Modifier.weight(1f)) {
                Text(device.displayName, style = MaterialTheme.typography.titleMedium)
                Text(device.definitionId, style = DcType.mono)
                Text("v${device.version} · " + if (expanded) "收起详情" else "展开详情", style = MaterialTheme.typography.labelSmall)
            }
            Switch(
                checked = device.definitionId !in pkg.disabledDeviceIds,
                enabled = pkg.enabled,
                onCheckedChange = { onToggle(device.definitionId, it) },
            )
        }
    }
    if (expanded) {
        if (device.driver == null && device.definition.driverRef == null) {
            DcMonoRow(label = "运行模式", value = "纯声明式")
        }
        DeviceSections(device, drivers)
    }
}

@Composable
private fun DeviceSections(device: PackagedDevice, drivers: List<DriverItemUi>) {
    DriverSection(device, drivers)
    CapabilitySection(device)
    MatcherSection(device)
}

@Composable
private fun DriverSection(device: PackagedDevice, drivers: List<DriverItemUi>) {
    val driverRef = device.definition.driverRef
    val pkgDriver = device.driver
    if (driverRef == null && pkgDriver == null) return

    DcSectionHeader(title = "协议驱动")
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            val modeText = when {
                driverRef != null && pkgDriver?.role == DriverRole.OVERLAY -> "外部引用驱动 + 私有覆盖脚本"
                driverRef != null -> "外部引用驱动（零本地脚本）"
                else -> "独立内联驱动"
            }
            DcMonoRow(label = "运行模式", value = modeText)
            driverRef?.let { ref ->
                DcMonoRow(label = "驱动标识", value = ref.id)
                val resolved = drivers.firstOrNull { it.driverId == ref.id }
                DcMonoRow(
                    label = "驱动状态",
                    value = resolved?.let { "已就绪 v${it.version}" } ?: "未加载",
                )
                if (ref.overrideActions.isNotEmpty()) {
                    DcMonoRow(label = "声明接管动作", value = ref.overrideActions.sorted().joinToString(", "))
                }
            }
            pkgDriver?.let { drv ->
                DcMonoRow(label = "脚本入口", value = drv.entry)
                DcMonoRow(label = "SHA-256", value = drv.sha256.take(16))
            }
        }
    }
}

@Composable
private fun CapabilitySection(device: PackagedDevice) {
    DcSectionHeader(title = "提供的功能")
    val capabilities = CapabilityCatalog.describe(device.capabilities)
    if (capabilities.isEmpty()) {
        Text("此包未声明能力", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            capabilities.forEach { capability ->
                Text(capability.label, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun MatcherSection(device: PackagedDevice) {
    DcSectionHeader(title = "支持的设备")
    val matchers = device.definition.manifest.matchers
    if (matchers.isEmpty()) {
        Text("未声明匹配规则", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            matchers.forEach { rule ->
                Text(
                    DefinitionMatcher.label(rule),
                    style = DcType.mono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun MetadataSection(pkg: InstalledPackage) {
    DcSectionHeader(title = "更新信息")
    DcCard {
        Column {
            DcMonoRow(label = "当前版本", value = "v${pkg.devicePackage.version}")
            val pack = pkg.devicePackage
            pack.minRuntime?.let { DcMonoRow(label = "最低运行时", value = it) }
            pack.homepage?.let { DcMonoRow(label = "主页", value = it) }
            DcMonoRow(label = "包格式", value = "v${pkg.devicePackage.packageFormat}")
        }
    }
}

private val INSTALL_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
