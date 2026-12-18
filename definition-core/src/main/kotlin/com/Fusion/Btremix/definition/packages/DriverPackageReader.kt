package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.json.JsonParseException
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Reads a `.drpkg` (ZIP container) into an in-memory [RawDriverPackage].
 *
 * Enforces strict path safety, size limits, and allows only `package.json` plus one driver
 * JavaScript entry under `driver/`.
 */
class DriverPackageReader(private val limits: DriverPackageLimits = DriverPackageLimits()) {

    fun read(bytes: ByteArray, sourceName: String = "driver.drpkg"): RawDriverPackage {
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

    fun read(input: InputStream, sourceName: String = "driver.drpkg"): RawDriverPackage =
        read(input, sourceName, null)

    fun read(file: File): RawDriverPackage {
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

    private fun read(input: InputStream, sourceName: String, declaredSize: Long?): RawDriverPackage {
        var packageJsonBytes: ByteArray? = null
        var driver: PackageDriver? = null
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
                    if (!entry.isDirectory) {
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
                        val isMetadata = name == PACKAGE_ENTRY
                        val isScript = isDriverPath(name)
                        if (!isMetadata && !isScript) {
                            throw PackageException(
                                PackageError.UnsupportedFormat(
                                    detail = "driver package contains disallowed entry '$name'",
                                    path = name,
                                ),
                            )
                        }
                        if (isScript && driver != null) {
                            throw PackageException(
                                PackageError.UnsupportedFormat(
                                    detail = "driver package contains multiple script entries: '$name'",
                                    path = name,
                                ),
                            )
                        }
                        val limit = minOf(limits.maxSingleFileBytes, PackageDriver.MAX_BYTES.toLong())
                        val data = readEntry(zip, name, limit)
                        totalBytes += data.size
                        if (totalBytes > limits.maxTotalUncompressedBytes) {
                            throw PackageException(
                                PackageError.SizeLimitExceeded(
                                    detail = "uncompressed content exceeds ${limits.maxTotalUncompressedBytes} bytes",
                                    path = sourceName,
                                ),
                            )
                        }
                        if (isMetadata) {
                            packageJsonBytes = data
                        } else {
                            driver = PackageDriver(name, data)
                        }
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

        if (packageJsonBytes == null && driver == null) {
            throw PackageException(
                PackageError.InvalidZip(
                    detail = if (declaredSize == 0L) "archive is empty" else "archive contains no readable entries",
                    path = sourceName,
                ),
            )
        }

        val metadataBytes = packageJsonBytes
            ?: throw PackageException(PackageError.MissingEntry(PACKAGE_ENTRY, PACKAGE_ENTRY))
        val packageJson = String(metadataBytes, Charsets.UTF_8)
        val parsedDriver = driver
            ?: throw PackageException(PackageError.MissingEntry(PackageDriver.DEFAULT_ENTRY, "package.json.driver.entry"))
        verifyPackageJsonHeader(packageJson, parsedDriver)

        return RawDriverPackage(
            sourceName = sourceName,
            packageJson = packageJson,
            driver = parsedDriver,
        )
    }

    private fun verifyPackageJsonHeader(packageJson: String, driver: PackageDriver) {
        val root = try {
            JsonParser.parse(packageJson)
        } catch (error: JsonParseException) {
            throw PackageException(
                PackageError.UnsupportedFormat(
                    detail = "package.json is not valid JSON: ${error.message}",
                    path = PACKAGE_ENTRY,
                ),
            )
        }
        val obj = root as? JsonValue.Object
            ?: throw PackageException(PackageError.UnsupportedFormat("package.json must be a JSON object", PACKAGE_ENTRY))
        val formatValue = (obj.values["driverFormat"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
        if (formatValue !in DriverPackageFormat.SUPPORTED) {
            throw PackageException(
                PackageError.UnsupportedFormat(
                    detail = "unsupported driverFormat '${obj.values["driverFormat"]}'",
                    path = "package.json.driverFormat",
                ),
            )
        }
        val driverObj = obj.values["driver"] as? JsonValue.Object
            ?: throw PackageException(
                PackageError.UnsupportedFormat("expected driver object", "package.json.driver"),
            )
        verifyDriverObject(driverObj, driver, allowRole = false)
    }

    private fun readEntry(zip: ZipInputStream, name: String, limit: Long): ByteArray {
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

    private companion object {
        const val PACKAGE_ENTRY = "package.json"
    }
}
