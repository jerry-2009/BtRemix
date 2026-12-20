package com.Fusion.Btremix.definition.packages

/**
 * Structured failure model for `.dcpkg` loading, validation and registration.
 *
 * The UI is expected to render [code], [path] and [detail] instead of a raw exception message.
 */
sealed interface PackageError {
    val code: Code
    val path: String?
    val detail: String

    enum class Code {
        INVALID_ZIP,
        MISSING_ENTRY,
        UNSUPPORTED_FORMAT,
        UNSAFE_PATH,
        METADATA_MISMATCH,
        DEFINITION_INVALID,
        PACKAGE_CONFLICT,
        DEFINITION_CONFLICT,
        SIZE_LIMIT_EXCEEDED,
        STORAGE_FAILURE,
        MISSING_DRIVER_DEPENDENCY,
        DRIVER_IN_USE,
    }

    data class InvalidZip(override val detail: String, override val path: String? = null) : PackageError {
        override val code: Code get() = Code.INVALID_ZIP
    }

    data class MissingEntry(val entryName: String, override val path: String? = null) : PackageError {
        override val code: Code get() = Code.MISSING_ENTRY
        override val detail: String get() = "missing required entry '$entryName'"
    }

    data class UnsupportedFormat(override val detail: String, override val path: String? = null) : PackageError {
        override val code: Code get() = Code.UNSUPPORTED_FORMAT
    }

    data class UnsafePath(val entryName: String, override val detail: String, override val path: String? = null) : PackageError {
        override val code: Code get() = Code.UNSAFE_PATH
    }

    data class MetadataMismatch(override val detail: String, override val path: String? = null) : PackageError {
        override val code: Code get() = Code.METADATA_MISMATCH
    }

    data class DefinitionInvalid(override val path: String, override val detail: String) : PackageError {
        override val code: Code get() = Code.DEFINITION_INVALID
    }

    data class PackageConflict(
        val packageId: String,
        override val detail: String,
        override val path: String? = null,
    ) : PackageError {
        override val code: Code get() = Code.PACKAGE_CONFLICT
    }

    data class DefinitionConflict(
        val definitionId: String,
        val existingPackageId: String,
        val candidatePackageId: String,
        override val detail: String = "device '$definitionId' is already provided by package '$existingPackageId'",
        override val path: String? = "package.json.devices",
    ) : PackageError {
        override val code: Code get() = Code.DEFINITION_CONFLICT
    }

    data class SizeLimitExceeded(override val detail: String, override val path: String? = null) : PackageError {
        override val code: Code get() = Code.SIZE_LIMIT_EXCEEDED
    }

    data class StorageFailure(override val detail: String, override val path: String? = null) : PackageError {
        override val code: Code get() = Code.STORAGE_FAILURE
    }

    data class MissingDriverDependency(
        val driverId: String,
        val packageId: String,
        override val detail: String = "missing required driver '$driverId' for package '$packageId'",
        override val path: String? = "driverRef.id",
        val missingDriverIds: List<String> = listOf(driverId),
    ) : PackageError {
        override val code: Code get() = Code.MISSING_DRIVER_DEPENDENCY
    }

    data class DriverInUse(
        val driverId: String,
        val referencingPackageIds: List<String>,
        override val detail: String = "driver '$driverId' is referenced by: ${referencingPackageIds.joinToString(", ")}",
        override val path: String? = null,
    ) : PackageError {
        override val code: Code get() = Code.DRIVER_IN_USE
    }
}

/** Thrown by package loading and registration APIs. Carries a structured [PackageError]. */
class PackageException(val error: PackageError) :
    IllegalStateException("${error.code.name}: ${error.detail}")

fun Throwable.asPackageError(sourceName: String? = null): PackageError = when (this) {
    is PackageException -> error
    else -> PackageError.InvalidZip(
        detail = message ?: (this::class.simpleName ?: "unknown error"),
        path = sourceName,
    )
}
