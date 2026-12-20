package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.json.DefinitionJsonException
import com.Fusion.Btremix.definition.json.JsonParseException
import com.Fusion.Btremix.definition.validator.DefinitionValidationException
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry

/**
 * Validates a [RawDevicePackage]: package structure and metadata first, then the embedded
 * Definition through the existing [DefinitionJsonCodec] and Definition validator.
 *
 * Definition rules are never re-implemented here.
 */
class DevicePackageValidator(
    private val extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
) {

    fun validate(
        raw: RawDevicePackage,
        source: DevicePackageSource = DevicePackageSource.INSTALLED,
    ): DevicePackage {
        val index = PackageIndex.parse(
            raw.packageJson, raw.entries.mapNotNull { it.driver }.associateBy { it.entry }, raw.assets, PackageLimits(),
        )
        if (raw.packageFormat != index.format || raw.entries.size != index.devices.size) {
            throw PackageException(PackageError.MetadataMismatch("inconsistent package index", "package.json"))
        }
        val bundle = index.format == DevicePackageFormat.MULTI_DEVICE
        val devices = raw.entries.zip(index.devices).map { (entry, spec) ->
            if (entry.definitionId != spec.id) {
                throw PackageException(PackageError.MetadataMismatch("definition id mismatch", "manifest.id"))
            }
            if (entry.entryPath != spec.entry || entry.driver?.sha256 != spec.driver?.sha256 ||
                entry.driver?.entry != spec.driver?.entry || entry.driver?.role != spec.driver?.role
            ) {
                throw PackageException(PackageError.MetadataMismatch("inconsistent device entry", spec.entry))
            }
            val definition = validateDevice(entry)
            if (!bundle && index.version != definition.manifest.version) {
                throw PackageException(PackageError.MetadataMismatch("package version mismatch", "manifest.version"))
            }
            PackagedDevice(index.id, spec.id, spec.entry, definition, spec.driver, spec.icon, index.version)
        }
        val single = if (bundle) null else devices.single().definition.manifest
        return DevicePackage(
            packageId = index.id,
            version = index.version,
            displayName = index.displayName ?: checkNotNull(single).displayName,
            author = index.author ?: single?.author,
            description = index.description ?: single?.description,
            homepage = index.homepage ?: single?.homepage,
            minRuntime = index.minRuntime ?: single?.minRuntime,
            sourceName = raw.sourceName,
            devices = devices,
            assets = raw.assets,
            source = source,
            packageFormat = index.format,
        )
    }

    private fun validateDevice(raw: RawDeviceEntry): LoadedDeviceDefinition {
        val definition = decodeDefinition(raw)
        val hasDriver = raw.driver != null
        val hasDriverRef = definition.driverRef != null
        if (definition.manifest.requiresDriver != (hasDriver || hasDriverRef)) {
            throw PackageException(PackageError.MetadataMismatch(
                "driver/driverRef and driver.sandbox.v1 must be declared together", "manifest.requires",
            ))
        }
        raw.driver?.let { pkgDriver ->
            if (pkgDriver.role == DriverRole.STANDALONE && hasDriverRef) {
                throw PackageException(
                    PackageError.MetadataMismatch(
                        detail = "standalone inline driver cannot be combined with driverRef",
                        path = "driverRef",
                    ),
                )
            }
            if (pkgDriver.role == DriverRole.OVERLAY && !hasDriverRef) {
                throw PackageException(
                    PackageError.MetadataMismatch(
                        detail = "overlay driver requires driverRef",
                        path = "package.json.driver.role",
                    ),
                )
            }
            if (pkgDriver.role == DriverRole.OVERLAY && pkgDriver.bytes.size > PackageDriver.MAX_OVERLAY_BYTES) {
                throw PackageException(
                    PackageError.SizeLimitExceeded(
                        detail = "overlay driver exceeds ${PackageDriver.MAX_OVERLAY_BYTES} bytes",
                        path = pkgDriver.entry,
                    ),
                )
            }
        }
        if (raw.definitionId != definition.manifest.id) {
            throw PackageException(
                PackageError.MetadataMismatch(
                    detail = "package id '${raw.definitionId}' does not match manifest.id '${definition.manifest.id}'",
                    path = "manifest.id",
                ),
            )
        }
        return definition
    }

    private fun decodeDefinition(raw: RawDeviceEntry): LoadedDeviceDefinition = try {
        val decoded = DefinitionJsonCodec.decodeWithDiagnostics(raw.definitionJson)
        DefinitionValidator.requireValid(
            definition = decoded.definition,
            extensionRegistry = extensionRegistry,
            unknownKeyPaths = decoded.unknownKeyPaths,
            usedLegacyInitializationKey = decoded.usedLegacyInitializationKey,
        )
    } catch (error: DefinitionValidationException) {
        val first = error.errors.firstOrNull()
        throw PackageException(
            PackageError.DefinitionInvalid(
                path = first?.path ?: "definition",
                detail = error.errors.joinToString("; ") { "${it.path}: ${it.message}" },
            ),
        )
    } catch (error: DefinitionJsonException) {
        throw PackageException(PackageError.DefinitionInvalid(error.path, error.message ?: "invalid definition"))
    } catch (error: JsonParseException) {
        throw PackageException(PackageError.DefinitionInvalid("definition", error.message ?: "invalid JSON"))
    } catch (error: IllegalArgumentException) {
        throw PackageException(PackageError.DefinitionInvalid("definition", error.message ?: "invalid definition"))
    }
}
