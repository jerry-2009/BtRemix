package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.json.JsonValue
import java.security.MessageDigest

/** The only executable content allowed in format 2. The digest covers the exact UTF-8 bytes. */
class PackageDriver internal constructor(val entry: String, bytes: ByteArray) {
    private val source = bytes.copyOf()
    val sha256: String = MessageDigest.getInstance("SHA-256").digest(source).toHexString()
    val bytes: ByteArray get() = source.copyOf()

    init {
        if (!isDriverPath(entry)) invalidDriver("invalid driver entry", "entry")
        if (source.size > MAX_BYTES) throw PackageException(PackageError.SizeLimitExceeded("driver exceeds limit", entry))
        try {
            source.decodeToString(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            invalidDriver("expected UTF-8 source", "entry")
        }
    }

    companion object {
        const val RUNTIME = "quickjs-v1"
        const val DEFAULT_ENTRY = "driver/driver.js"
        const val MAX_BYTES = 256 * 1024

        fun fromBytes(bytes: ByteArray, entry: String = DEFAULT_ENTRY): PackageDriver = PackageDriver(entry, bytes)
    }
}

private val driverPath = Regex("""driver/[A-Za-z0-9._-]+\.js""")
internal fun isDriverPath(path: String) = ".." !in path && driverPath.matches(path)

private fun invalidDriver(message: String, field: String? = null): Nothing =
    throw PackageException(PackageError.UnsupportedFormat(message, listOfNotNull("package.json.driver", field).joinToString(".")))

internal fun verifyDriver(metadata: JsonValue.Object, driver: PackageDriver?) {
    val fields = metadata.values
    if ("driver" !in fields && driver == null) return
    if ((fields["packageFormat"] as? JsonValue.NumberValue)?.raw != "2") invalidDriver("driver requires format 2")
    val spec = (fields["driver"] as? JsonValue.Object)?.values ?: invalidDriver("expected driver object")
    if (spec["runtime"] != JsonValue.StringValue(PackageDriver.RUNTIME)) invalidDriver("unsupported runtime", "runtime")
    val entry = (spec["entry"] as? JsonValue.StringValue)?.value ?: invalidDriver("missing entry", "entry")
    if (!isDriverPath(entry)) invalidDriver("unsafe driver path", "entry")
    if (driver == null) throw PackageException(PackageError.MissingEntry(entry, "package.json.driver.entry"))
    if (entry != driver.entry) invalidDriver("undeclared script", "entry")
    val digest = (spec["sha256"] as? JsonValue.StringValue)?.value
    if (digest == null || !Regex("[a-fA-F0-9]{64}").matches(digest) || !driver.sha256.equals(digest, true)) {
        throw PackageException(PackageError.MetadataMismatch("driver digest mismatch", "package.json.driver.sha256"))
    }
}
