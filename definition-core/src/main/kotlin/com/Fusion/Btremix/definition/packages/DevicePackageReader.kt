package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Reads a `.dcpkg` (ZIP container) into an in-memory [RawDevicePackage].
 *
 * The reader never trusts archive paths: it streams entries into memory, rejecting unsafe names,
 * duplicate entries, disallowed content and anything exceeding [PackageLimits]. It does not
 * register packages and does not validate Definition semantics - that is
 * [DevicePackageValidator]'s job.
 */
class DevicePackageReader(private val limits: PackageLimits = PackageLimits()) {

    /** Pick the import parser for content URIs that lost their extension. The parser still validates the entire archive. */
    fun isDriverArchive(bytes: ByteArray, sourceName: String): Boolean {
        if (sourceName.endsWith("." + DriverPackageStore.PACKAGE_EXTENSION, true)) return true
        if (bytes.size > limits.maxArchiveBytes) return false
        return runCatching {
            ZipInputStream(bytes.inputStream()).use { zip ->
                var remaining = limits.maxTotalUncompressedBytes
                repeat(limits.maxEntries) {
                    val entry = zip.nextEntry ?: return@use false
                    val data = readEntry(zip, entry.name, minOf(remaining, limits.maxSingleFileBytes))
                    remaining -= data.size
                    if (entry.name == "package.json") {
                        val root = JsonParser.parse(data.decodeToString()) as? JsonValue.Object
                        return@use root?.values?.containsKey("driverFormat") == true
                    }
                }
                false
            }
        }.getOrDefault(false)
    }

    fun read(bytes: ByteArray, sourceName: String = "package.dcpkg"): RawDevicePackage {
        if (bytes.size.toLong() > limits.maxArchiveBytes) {
            throw PackageException(
                PackageError.SizeLimitExceeded(
                    detail = "archive is ${bytes.size} bytes, limit is ${limits.maxArchiveBytes} bytes",
                    path = sourceName,
                ),
            )
        }
        return read(bytes.inputStream(), sourceName, bytes.size.toLong())
    }

    fun read(input: InputStream, sourceName: String = "package.dcpkg"): RawDevicePackage =
        input.use { read(readEntry(it, sourceName, limits.maxArchiveBytes), sourceName) }

    fun read(file: File): RawDevicePackage {
        if (!file.isFile) {
            throw PackageException(PackageError.MissingEntry(file.path, path = file.name))
        }
        if (file.length() > limits.maxArchiveBytes) {
            throw PackageException(
                PackageError.SizeLimitExceeded(
                    detail = "archive is ${file.length()} bytes, limit is ${limits.maxArchiveBytes} bytes",
                    path = file.name,
                ),
            )
        }
        return file.inputStream().use { read(it, file.name, file.length()) }
    }

    private fun read(input: InputStream, sourceName: String, declaredSize: Long?): RawDevicePackage {
        val entries = linkedMapOf<String, ByteArray>()
        val drivers = linkedMapOf<String, PackageDriver>()
        var driverBytes = 0L
        val seen = mutableSetOf<String>()
        var totalBytes = 0L
        var entryCount = 0

        try {
            ZipInputStream(input.buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    entryCount++
                    if (entryCount > limits.maxEntries) {
                        throw PackageException(
                            PackageError.SizeLimitExceeded(
                                detail = "archive has more than ${limits.maxEntries} entries",
                                path = sourceName,
                            ),
                        )
                    }
                    if (entry.isDirectory) {
                        requireSafePackagePath(entry.name.removeSuffix("/"), sourceName)
                        readEntry(zip, entry.name, 0)
                    } else {
                        val name = entry.name
                        requireSafePackagePath(name, sourceName)
                        if (!seen.add(name)) {
                            throw PackageException(
                                PackageError.UnsupportedFormat(
                                    detail = "duplicate entry '$name'",
                                    path = name,
                                ),
                            )
                        }
                        val script = isDriverPath(name)
                        if (!script && !isAllowedPackageEntry(name)) {
                            throw PackageException(
                                PackageError.UnsupportedFormat(
                                    detail = "unsupported or duplicate executable entry: '$name'",
                                    path = name,
                                ),
                            )
                        }
                        val limit = if (script) {
                            minOf(limits.maxDriverBytes, limits.maxSingleFileBytes, PackageDriver.MAX_BYTES.toLong())
                        } else limits.maxSingleFileBytes
                        val data = readEntry(zip, name, limit)
                        if (script) {
                            driverBytes += data.size
                            if (driverBytes > limits.maxTotalDriverBytes) {
                                throw PackageException(PackageError.SizeLimitExceeded("total driver size exceeded", name))
                            }
                            drivers[name] = PackageDriver(name, data)
                        }
                        totalBytes += data.size
                        if (totalBytes > limits.maxTotalUncompressedBytes) {
                            throw PackageException(
                                PackageError.SizeLimitExceeded(
                                    detail = "uncompressed content exceeds ${limits.maxTotalUncompressedBytes} bytes",
                                    path = sourceName,
                                ),
                            )
                        }
                        if (!script) entries[name] = data
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } catch (error: PackageException) {
            throw error
        } catch (error: ZipException) {
            throw PackageException(PackageError.InvalidZip(error.message ?: "not a valid ZIP archive", sourceName))
        } catch (error: IOException) {
            throw PackageException(PackageError.InvalidZip(error.message ?: "failed to read archive", sourceName))
        }

        if (entries.isEmpty()) {
            throw PackageException(
                PackageError.InvalidZip(
                    detail = if (declaredSize == 0L) "archive is empty" else "archive contains no readable entries",
                    path = sourceName,
                ),
            )
        }

        val packageJsonBytes = entries["package.json"]
            ?: throw PackageException(PackageError.MissingEntry("package.json", "package.json"))
        val packageJson = String(packageJsonBytes, Charsets.UTF_8)
        val assets = entries.keys.filter { it.startsWith("assets/") }.sorted()
        val index = PackageIndex.parse(packageJson, drivers, assets, limits)
        val devices = index.devices.map { device ->
            val bytes = entries[device.entry]
                ?: throw PackageException(PackageError.MissingEntry(device.entry, "package.json.entry"))
            RawDeviceEntry(device.id, device.entry, bytes.decodeToString(), device.driver, device.icon)
        }
        if (index.format == DevicePackageFormat.MULTI_DEVICE) {
            val declared = devices.mapTo(mutableSetOf("package.json")) { it.entryPath }
            entries.keys.firstOrNull { it.endsWith(".json", true) && it !in declared }?.let {
                throw PackageException(PackageError.UnsupportedFormat("undeclared JSON file", it))
            }
        }
        return RawDevicePackage(sourceName, index.format, packageJson, devices, assets)
    }

    private fun readEntry(zip: InputStream, name: String, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var size = 0L
        while (true) {
            val read = zip.read(buffer)
            if (read < 0) break
            size += read
            if (size > limit) {
                throw PackageException(
                    PackageError.SizeLimitExceeded(
                        detail = "entry '$name' exceeds $limit bytes",
                        path = name,
                    ),
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

}
