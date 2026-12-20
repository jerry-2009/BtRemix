package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.json.JsonValue
import java.security.MessageDigest

enum class DriverRole(val wireName: String) {
    STANDALONE("standalone"),
    OVERLAY("overlay"),
    ;

    companion object {
        fun fromWireName(name: String): DriverRole? = entries.firstOrNull { it.wireName == name }
    }
}

/**
 * The only executable content allowed in `.drpkg` or format 2/3 `.dcpkg`.
 * The digest covers the exact UTF-8 bytes.
 */
class PackageDriver internal constructor(
    val entry: String,
    bytes: ByteArray,
    val role: DriverRole = DriverRole.STANDALONE,
) {
    private val source = bytes.copyOf()
    val sha256: String = MessageDigest.getInstance("SHA-256").digest(source).toHexString()
    val bytes: ByteArray get() = source.copyOf()

    init {
        if (!isDriverPath(entry)) invalidDriver("invalid driver entry", "entry")
        val maxSize = if (role == DriverRole.OVERLAY) MAX_OVERLAY_BYTES else MAX_BYTES
        if (source.size > maxSize) {
            throw PackageException(PackageError.SizeLimitExceeded("driver exceeds $maxSize byte limit", entry))
        }
        try {
            source.decodeToString(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            invalidDriver("expected UTF-8 source", "entry")
        }
    }

    internal fun withRole(role: DriverRole): PackageDriver =
        if (this.role == role) this else PackageDriver(entry, source, role)

    companion object {
        const val RUNTIME = "quickjs-v1"
        const val DEFAULT_ENTRY = "driver/driver.js"
        const val DEFAULT_OVERLAY_ENTRY = "driver/overlay.js"
        const val MAX_BYTES = 256 * 1024
        const val MAX_OVERLAY_BYTES = 64 * 1024

        fun fromBytes(
            bytes: ByteArray,
            entry: String = DEFAULT_ENTRY,
            role: DriverRole = DriverRole.STANDALONE,
        ): PackageDriver = PackageDriver(entry, bytes, role)
    }
}

private val driverPath = Regex("""driver/[A-Za-z0-9._-]+\.js""")
internal fun isDriverPath(path: String) = ".." !in path && driverPath.matches(path)

private fun invalidDriver(message: String, field: String? = null): Nothing =
    throw PackageException(PackageError.UnsupportedFormat(message, listOfNotNull("package.json.driver", field).joinToString(".")))

internal fun verifyDriverObject(
    driverObj: JsonValue.Object,
    driver: PackageDriver?,
    allowRole: Boolean = true,
): DriverRole {
    val spec = driverObj.values
    if (spec["runtime"] != JsonValue.StringValue(PackageDriver.RUNTIME)) invalidDriver("unsupported runtime", "runtime")
    val entry = (spec["entry"] as? JsonValue.StringValue)?.value ?: invalidDriver("missing entry", "entry")
    if (!isDriverPath(entry)) invalidDriver("unsafe driver path", "entry")
    if (driver == null) throw PackageException(PackageError.MissingEntry(entry, "package.json.driver.entry"))
    if (entry != driver.entry) invalidDriver("undeclared script", "entry")
    val digest = (spec["sha256"] as? JsonValue.StringValue)?.value
    if (digest == null || !Regex("[a-fA-F0-9]{64}").matches(digest) || !driver.sha256.equals(digest, true)) {
        throw PackageException(PackageError.MetadataMismatch("driver digest mismatch", "package.json.driver.sha256"))
    }
    val roleField = spec["role"]
    val role = when {
        roleField == null -> DriverRole.STANDALONE
        !allowRole -> invalidDriver("driver role is not supported here", "role")
        roleField is JsonValue.StringValue -> DriverRole.fromWireName(roleField.value)
            ?: invalidDriver("unsupported driver role '${roleField.value}'", "role")
        else -> invalidDriver("driver role must be a string", "role")
    }
    if (role == DriverRole.OVERLAY && driver.bytes.size > PackageDriver.MAX_OVERLAY_BYTES) {
        throw PackageException(
            PackageError.SizeLimitExceeded(
                "overlay driver exceeds ${PackageDriver.MAX_OVERLAY_BYTES} bytes",
                driver.entry,
            ),
        )
    }
    return role
}

internal fun verifyDriver(metadata: JsonValue.Object, driver: PackageDriver?): DriverRole? {
    val fields = metadata.values
    if ("driver" !in fields && driver == null) return null
    if ((fields["packageFormat"] as? JsonValue.NumberValue)?.raw != "2") invalidDriver("driver requires format 2")
    val driverObj = (fields["driver"] as? JsonValue.Object) ?: invalidDriver("expected driver object")
    return verifyDriverObject(driverObj, driver, allowRole = true)
}
