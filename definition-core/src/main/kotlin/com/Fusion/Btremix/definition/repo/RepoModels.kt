package com.Fusion.Btremix.definition.repo

import com.Fusion.Btremix.definition.packages.DriverInstallResult
import com.Fusion.Btremix.definition.packages.PackageInstallResult

data class RepoIndex(
    val repoId: String,
    val name: String,
    val updatedAt: String,
    val description: String? = null,
    val homepage: String? = null,
    val drivers: List<RepoDriverEntry> = emptyList(),
    val devices: List<RepoDeviceEntry> = emptyList(),
    val schemaVersion: Int = 1,
)

enum class RepoPackageKind { DRIVER, DEVICE }

sealed interface RepoEntry {
    val kind: RepoPackageKind
    val id: String
    val displayName: String
    val version: String
    val author: String?
    val description: String?
    val url: String
    val sha256: String?
    val sizeBytes: Long
    val minRuntime: String?
}

data class RepoDriverEntry(
    override val id: String,
    override val displayName: String,
    override val version: String,
    override val url: String,
    override val sizeBytes: Long,
    override val sha256: String? = null,
    override val author: String? = null,
    override val description: String? = null,
    override val minRuntime: String? = null,
    val driverFormat: Int = 1,
) : RepoEntry {
    override val kind get() = RepoPackageKind.DRIVER
}

data class RepoBundledDeviceSummary(
    val id: String,
    val displayName: String,
    val deviceType: String? = null,
    val driverRef: String? = null,
    val capabilities: List<String> = emptyList(),
)

data class RepoDeviceEntry(
    override val id: String,
    override val displayName: String,
    override val version: String,
    override val url: String,
    override val sizeBytes: Long,
    val schemaVersion: Int,
    override val sha256: String? = null,
    override val author: String? = null,
    override val description: String? = null,
    override val minRuntime: String? = null,
    val packageFormat: Int = 1,
    val deviceType: String? = null,
    val capabilities: List<String> = emptyList(),
    val driverRef: String? = null,
    val driverRefs: List<String> = emptyList(),
    val deviceCount: Int = 1,
    val devices: List<RepoBundledDeviceSummary> = emptyList(),
) : RepoEntry {
    val effectiveDriverRefs: List<String> get() = driverRefs.ifEmpty { listOfNotNull(driverRef) }
    override val kind get() = RepoPackageKind.DEVICE
}

data class RepoSourceConfig(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val isOfficial: Boolean = false,
    val fallbackUrls: List<String> = emptyList(),
    val addedAt: Long = System.currentTimeMillis(),
)

data class RepoSourceSnapshot(
    val source: RepoSourceConfig,
    val index: RepoIndex? = null,
    val effectiveIndexUrl: String? = null,
    val loading: Boolean = false,
    val error: RepoError? = null,
    val fetchedAt: Long? = null,
)

data class RepoDeviceInstallResult(
    val result: PackageInstallResult,
    val installedDrivers: List<DriverInstallResult.Installed> = emptyList(),
) {
    val installedDriver get() = installedDrivers.singleOrNull()
}

enum class RepoInstallPhase {
    DOWNLOADING_PACKAGE,
    VERIFYING,
    DOWNLOADING_DRIVER,
    INSTALLING_DRIVER,
    INSTALLING,
}

data class RepoInstallProgress(
    val phase: RepoInstallPhase,
    val targetName: String,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
) {
    val fraction: Float?
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null
}

sealed class RepoError(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause) {
    class Network(cause: Throwable) : RepoError("网络请求失败，请检查网络连接", cause)
    class Http(val status: Int) : RepoError("服务器返回 HTTP $status")
    class InvalidIndex(detail: String) : RepoError("仓库索引格式错误：$detail")
    class DigestMismatch : RepoError("SHA-256 校验失败，已停止安装")
    class PackageMismatch : RepoError("包信息与仓库索引不一致，已停止安装")
    class TooLarge(val limit: Long) : RepoError("文件超过 $limit 字节上限")
    class InvalidUrl : RepoError("地址无效，请使用 HTTPS 地址")
    class DuplicateSource : RepoError("该仓库地址已添加")
    class Unavailable : RepoError("此仓库不可用，请启用并刷新后重试")
    class MissingDriver(id: String) : RepoError("缺少驱动 $id，请添加提供该驱动的源")
    class OfficialProtected : RepoError("不能删除官方源")
}

object OfficialRepoDefaults {
    const val ID = "btremix-official"
    const val NAME = "BtRemix 官方仓库"
    const val URL = "https://raw.githubusercontent.com/jerry-2009/BtRemix/master/repo/index.json"
    const val MIRROR = "https://cdn.jsdelivr.net/gh/jerry-2009/BtRemix@master/repo/index.json"
    val source = RepoSourceConfig(ID, NAME, URL, isOfficial = true, fallbackUrls = listOf(MIRROR), addedAt = 0)
}
