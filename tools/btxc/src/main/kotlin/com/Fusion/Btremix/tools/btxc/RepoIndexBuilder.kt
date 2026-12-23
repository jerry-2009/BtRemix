package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DriverPackageLimits
import com.Fusion.Btremix.definition.packages.DriverPackageReader
import com.Fusion.Btremix.definition.packages.DriverPackageValidator
import com.Fusion.Btremix.definition.packages.PackageLimits
import com.Fusion.Btremix.definition.repo.RepoBundledDeviceSummary
import com.Fusion.Btremix.definition.repo.RepoDeviceEntry
import com.Fusion.Btremix.definition.repo.RepoDigest
import com.Fusion.Btremix.definition.repo.RepoDriverEntry
import com.Fusion.Btremix.definition.repo.RepoEntry
import com.Fusion.Btremix.definition.repo.RepoIndex
import com.Fusion.Btremix.definition.repo.RepoIndexCodec
import com.Fusion.Btremix.definition.repo.RepoSemVer
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.vendor.testbed.ReferenceChallengeExtension
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.streams.toList

internal object RepoIndexBuilder {
    fun write(root: Path, id: String, name: String, description: String?, homepage: String?) {
        require(Files.isDirectory(root)) { "Missing repository directory: $root" }
        val validator = DevicePackageValidator(ProtocolExtensionRegistry(listOf(ReferenceChallengeExtension())))
        val drivers = scan(root, "drivers", ".drpkg", DriverPackageLimits().maxArchiveBytes) { bytes, url ->
            val raw = DriverPackageReader().read(bytes, url)
            val pkg = DriverPackageValidator().validate(raw)
            val metadata = JsonParser.parse(raw.packageJson) as JsonValue.Object
            RepoDriverEntry(
                id = pkg.driverId, displayName = pkg.displayName, version = pkg.version,
                author = pkg.author, description = pkg.description, driverFormat = pkg.driverFormat,
                minRuntime = (metadata.values["minRuntime"] as? JsonValue.StringValue)?.value,
                url = url, sizeBytes = bytes.size.toLong(), sha256 = RepoDigest.sha256Hex(bytes),
            )
        }
        val devices = scan(root, "devices", ".dcpkg", PackageLimits().maxArchiveBytes) { bytes, url ->
            val pkg = validator.validate(DevicePackageReader().read(bytes, url))
            val refs = pkg.referencedDriverIds.sorted()
            RepoDeviceEntry(
                id = pkg.packageId, displayName = pkg.displayName, version = pkg.version,
                author = pkg.author, description = pkg.description,
                deviceType = pkg.devices.map { it.definition.manifest.deviceType }.distinct().singleOrNull(),
                driverRef = refs.singleOrNull(), driverRefs = refs, capabilities = pkg.capabilities,
                minRuntime = pkg.minRuntime, schemaVersion = pkg.maxSchemaVersion, packageFormat = pkg.packageFormat,
                deviceCount = pkg.devices.size,
                devices = pkg.devices.map {
                    RepoBundledDeviceSummary(
                        it.definitionId, it.displayName, it.definition.manifest.deviceType,
                        it.definition.driverRef?.id, it.capabilities,
                    )
                },
                url = url, sizeBytes = bytes.size.toLong(), sha256 = RepoDigest.sha256Hex(bytes),
            )
        }
        val index = RepoIndex(
            repoId = id, name = name, description = description, homepage = homepage,
            updatedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(),
            drivers = drivers, devices = devices,
        )
        val json = RepoIndexCodec.writePretty(index)
        require(json.toByteArray().size <= RepoIndexCodec.MAX_BYTES) { "Repository index exceeds 2 MiB" }
        RepoIndexCodec.parse(json)
        Files.writeString(root.resolve("index.json"), json)
        if (id == "btremix-official") {
            val readme = root.resolve("../README.md")
            val text = Files.readString(readme)
            val start = "<!-- packages:start -->"
            val end = "<!-- packages:end -->"
            require(start in text && end in text.substringAfter(start))
            val rows = devices.joinToString("\n") { device ->
                val refs = device.effectiveDriverRefs.joinToString("、") { ref ->
                    "`$ref` (${drivers.single { it.id == ref }.version})"
                }
                "| ${device.displayName.replace("|", "&#124;")} | `${device.id}` | `${device.version}` | $refs | ${device.deviceCount} |"
            }
            Files.writeString(readme, text.substringBefore(start) + start +
                "\n| 设备包 | 包 ID | 当前版本 | 依赖驱动 | 型号数 |\n| --- | --- | --- | --- | --- |\n$rows\n" +
                end + text.substringAfter(end))
        }
    }

    private fun <T : RepoEntry> scan(
        root: Path,
        folder: String,
        suffix: String,
        limit: Long,
        read: (ByteArray, String) -> T,
    ): List<T> {
        val dir = root.resolve(folder)
        if (!Files.isDirectory(dir)) return emptyList()
        val entries = Files.walk(dir).use { paths ->
            paths.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(suffix) }
                .sorted().map { file ->
                    require(Files.size(file) <= limit) { "Archive exceeds size limit: $file" }
                    val path = root.relativize(file).joinToString("/")
                    read(Files.readAllBytes(file), URI(null, null, path, null).toASCIIString())
                }.toList()
        }
        return entries.groupBy { it.id }.map { (id, versions) ->
            require(versions.distinctBy { it.version }.size == versions.size) { "Duplicate version for $id" }
            versions.maxWith { a, b -> RepoSemVer.compare(a.version, b.version) }
        }
    }
}
