package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.api.DefinitionManifest
import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.PackageDriver
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.vendor.testbed.ReferenceChallengeExtension
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.streams.toList

/** Result of compiling a single `.btdsl.json5` entry into static artifacts. */
data class CompiledPackage(
    val packageId: String,
    val version: String,
    val schemaVersion: Int,
    val definitionJson: String,
    val dcpkgBytes: ByteArray,
    val warnings: List<String>,
)

/**
 * 5-stage build-time compiler from `.btdsl.json5` to deterministic `.dcpkg` packages:
 * 1) JSON5 parse
 * 2) Template inheritance (`$extends` / `$mixins` / `$params`) expansion
 * 3) `@expr(...)` AST lowering & static budget check
 * 4) Target schema normalization (`--target-schema=5|6|7`)
 * 5) Strict decode, lint, pretty JSON emission, and deterministic Zip packaging.
 */
class BtxcCompiler(
    internal val extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(
        listOf(
            ReferenceChallengeExtension(),
        ),
    ),
    private val library: StdLibraryResolver = StdLibraryResolver(),
) {
    fun compile(
        entryFile: Path,
        targetSchema: Int? = null,
        failOnWarnings: Boolean = targetSchema != DefinitionSchema.VERSION_SEGMENTED,
    ): CompiledPackage {
        val compiled = compileDefinition(entryFile, targetSchema, failOnWarnings)
        val manifest = compiled.manifest
        val driver = compiled.driver
        val definitionJson = compiled.definitionJson
        val assets = collectSiblingAssets(entryFile.toAbsolutePath().normalize().parent)
        val packageFormat = when {
            driver != null -> 2
            compiled.hasDriverRef -> 1
            manifest.schemaVersion >= DefinitionSchema.VERSION_V7 -> 2
            else -> 1
        }
        val dcpkgBytes = DevicePackageWriter.encode(
            packageId = manifest.id,
            version = manifest.version,
            definitionJson = definitionJson,
            assets = assets,
            packageFormat = packageFormat,
            driverEntry = driver?.entry ?: PackageDriver.DEFAULT_ENTRY,
            driverBytes = driver?.bytes,
            driverRole = driver?.role ?: DriverRole.STANDALONE,
            fixedMtimeMillis = DevicePackageWriter.DETERMINISTIC_MTIME_MILLIS,
        )

        // Round-trip sanity check using the host package reader & validator
        val raw = DevicePackageReader().read(dcpkgBytes, "${manifest.id}-${manifest.version}.dcpkg")
        DevicePackageValidator(extensionRegistry).validate(raw)

        return CompiledPackage(
            packageId = manifest.id,
            version = manifest.version,
            schemaVersion = manifest.schemaVersion,
            definitionJson = definitionJson,
            dcpkgBytes = dcpkgBytes,
            warnings = compiled.warnings,
        )
    }

    internal data class CompiledDefinition(
        val manifest: DefinitionManifest,
        val definitionJson: String,
        val driver: PackageDriver?,
        val hasDriverRef: Boolean,
        val warnings: List<String>,
    )

    internal fun compileDefinition(
        entryFile: Path,
        targetSchema: Int?,
        failOnWarnings: Boolean = targetSchema != DefinitionSchema.VERSION_SEGMENTED,
        defaults: Map<String, JsonValue> = emptyMap(),
        sharedDriver: Pair<Path, JsonValue.Object>? = null,
    ): CompiledDefinition {
        if (targetSchema != null && targetSchema !in 5..7) {
            throw BtxcException("Unsupported --target-schema=$targetSchema; supported values are 5, 6 or 7")
        }
        val normalizedEntry = entryFile.toAbsolutePath().normalize()
        val fileLabel = normalizedEntry.toString()

        // Stages 1 & 2: JSON5 parse + inheritance/mixins/params expansion
        val expanded = TemplateExpander.expandFile(normalizedEntry, library)

        // Stage 3: @expr(...) lowering & ScriptCodec static parse/budget verification
        val tree = ExprCompiler.lowerTree(expanded, fileLabel) as? JsonValue.Object
            ?: throw BtxcException("Compiled root must be an object", SourceSpan(fileLabel, 1, 1))

        // Stage 4: Apply target schema convergence
        val fields = (tree.values["manifest"] as? JsonValue.Object)?.values
            ?: throw BtxcException("Missing manifest in $fileLabel")
        val manifestFields = defaults + fields
        val lowered = JsonValue.Object(tree.values + ("manifest" to JsonValue.Object(manifestFields)))
        val declared = (manifestFields["schemaVersion"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
        val hasDriverRef = lowered.values["driverRef"] != null
        val local = readDriver(normalizedEntry.parent, lowered, hasDriverRef)
        val driver = if (sharedDriver != null) {
            if (local != null) throw BtxcException("Cannot combine local and shared scripts: $fileLabel")
            readDriver(sharedDriver.first, JsonValue.Object(mapOf("driver" to sharedDriver.second)), hasDriverRef)
        } else local
        val needsDriverCapability = driver != null || hasDriverRef
        val needsV7 = needsDriverCapability || declared == DefinitionSchema.VERSION_V7
        val target = targetSchema ?: if (needsV7) DefinitionSchema.VERSION_V7 else DefinitionSchema.VERSION_V6
        if (needsV7 && target < DefinitionSchema.VERSION_V7) throw BtxcException("Cannot downgrade a v7 source: $fileLabel")
        val targetTree = applyTargetSchema(lowered, target, fileLabel, needsDriverCapability)
        val definitionJson = JsonWriter.writePretty(targetTree) + "\n"

        // Stage 5: Strict decode & lint
        val decoded = try {
            DefinitionJsonCodec.decodeWithDiagnostics(definitionJson)
        } catch (error: Exception) {
            throw BtxcException("Failed to decode compiled JSON: ${error.message}", SourceSpan(fileLabel, 1, 1), error)
        }
        val findings = DefinitionValidator.lint(
            definition = decoded.definition,
            extensionRegistry = extensionRegistry,
            unknownKeyPaths = decoded.unknownKeyPaths,
            usedLegacyInitializationKey = decoded.usedLegacyInitializationKey,
        )
        val errors = findings.filter { it.severity == ValidationSeverity.ERROR }
        val warnings = findings.filter { it.severity == ValidationSeverity.WARNING }
        if (errors.isNotEmpty()) {
            val detail = errors.joinToString("\n") { "  [ERROR] ${it.path}: ${it.message}" }
            throw BtxcException("Definition lint failed with ${errors.size} error(s):\n$detail", SourceSpan(fileLabel, 1, 1))
        }
        if (failOnWarnings && warnings.isNotEmpty()) {
            val detail = warnings.joinToString("\n") { "  [WARN] ${it.path}: ${it.message}" }
            throw BtxcException("Strict lint failed with ${warnings.size} warning(s):\n$detail", SourceSpan(fileLabel, 1, 1))
        }

        return CompiledDefinition(
            decoded.definition.manifest, definitionJson, driver, hasDriverRef,
            warnings.map { "${it.path}: ${it.message}" },
        )
    }

    private fun readDriver(dir: Path, root: JsonValue.Object, hasDriverRef: Boolean): PackageDriver? {
        val spec = root.values["driver"]?.let {
            (it as? JsonValue.Object)?.values ?: throw BtxcException("driver must be an object")
        }
        if (spec != null && (spec.keys.any { it !in setOf("entry", "runtime", "role") } ||
                ("runtime" in spec && spec["runtime"] != JsonValue.StringValue(PackageDriver.RUNTIME)))) {
            throw BtxcException("Unsupported driver field or runtime in $dir")
        }
        val explicitRole = spec?.get("role")?.let {
            val raw = (it as? JsonValue.StringValue)?.value ?: throw BtxcException("Invalid driver.role")
            DriverRole.fromWireName(raw) ?: throw BtxcException("Unsupported driver.role '$raw'")
        }
        if (hasDriverRef && explicitRole == DriverRole.STANDALONE) {
            throw BtxcException("Device pack with driverRef cannot declare driver.role='standalone'")
        }
        if (!hasDriverRef && explicitRole == DriverRole.OVERLAY) {
            throw BtxcException("driver.role='overlay' requires driverRef")
        }
        val role = explicitRole ?: if (hasDriverRef) DriverRole.OVERLAY else DriverRole.STANDALONE
        val defaultEntry = if (role == DriverRole.OVERLAY) PackageDriver.DEFAULT_OVERLAY_ENTRY else PackageDriver.DEFAULT_ENTRY
        val entry = spec?.get("entry")?.let {
            (it as? JsonValue.StringValue)?.value ?: throw BtxcException("Invalid driver.entry")
        } ?: defaultEntry
        if (".." in entry || !Regex("""driver/[A-Za-z0-9._-]+\.js""").matches(entry)) {
            throw BtxcException("Invalid driver.entry '$entry'")
        }
        val file = dir.resolve(entry)
        if (spec == null && Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (hasDriverRef) {
                val standaloneFile = dir.resolve(PackageDriver.DEFAULT_ENTRY)
                if (Files.exists(standaloneFile, LinkOption.NOFOLLOW_LINKS)) {
                    throw BtxcException("Device pack with driverRef cannot bundle ${PackageDriver.DEFAULT_ENTRY}; use ${PackageDriver.DEFAULT_OVERLAY_ENTRY} or remove driverRef")
                }
            }
            return null
        }
        if (Files.isSymbolicLink(file.parent) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw BtxcException("Missing or unsafe driver: $file")
        }
        val maxBytes = if (role == DriverRole.OVERLAY) PackageDriver.MAX_OVERLAY_BYTES else PackageDriver.MAX_BYTES
        val bytes = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(maxBytes + 1) }
        if (bytes.size > maxBytes) throw BtxcException("Driver exceeds ${maxBytes / 1024} KiB: $file")
        return PackageDriver.fromBytes(bytes, entry, role)
    }

    private fun applyTargetSchema(
        root: JsonValue.Object,
        targetSchema: Int,
        fileLabel: String,
        hasDriver: Boolean,
    ): JsonValue.Object {
        val manifestObj = root.values["manifest"] as? JsonValue.Object
            ?: throw BtxcException("Missing 'manifest' object", SourceSpan(fileLabel, 1, 1))
        val updatedManifest = linkedMapOf<String, JsonValue>()
        updatedManifest.putAll(manifestObj.values)
        updatedManifest["schemaVersion"] = JsonValue.NumberValue(targetSchema.toString())

        if (targetSchema < DefinitionSchema.VERSION_V6) {
            val runtimeApiNum = (updatedManifest["runtimeApi"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
            if (runtimeApiNum != null && runtimeApiNum > 1) {
                throw BtxcException(
                    "Target schema $targetSchema is incompatible with manifest.runtimeApi $runtimeApiNum",
                    SourceSpan(fileLabel, 1, 1),
                )
            }
        }

        val updatedRoot = linkedMapOf<String, JsonValue>()
        updatedRoot.putAll(root.values)
        updatedRoot.remove("driver")
        if (hasDriver) {
            updatedManifest["runtimeApi"] = JsonValue.NumberValue("3")
            val requires = updatedManifest["requires"]?.let {
                (it as? JsonValue.Array)?.values ?: throw BtxcException("manifest.requires must be an array")
            }.orEmpty()
            val token = JsonValue.StringValue(DefinitionManifest.DRIVER_CAPABILITY)
            updatedManifest["requires"] = JsonValue.Array(if (token in requires) requires else requires + token)
        }
        updatedRoot["manifest"] = JsonValue.Object(updatedManifest)
        return JsonValue.Object(updatedRoot)
    }

    internal fun collectSiblingAssets(packageDir: Path?): List<Pair<String, ByteArray>> {
        if (packageDir == null) return emptyList()
        val assetsDir = packageDir.resolve("assets")
        if (!Files.isDirectory(assetsDir)) return emptyList()
        val files = Files.walk(assetsDir).use { stream ->
            stream.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                .sorted()
                .toList()
        }
        return files.map { file ->
            val rel = assetsDir.relativize(file).toString().replace('\\', '/')
            rel to Files.readAllBytes(file)
        }
    }
}
