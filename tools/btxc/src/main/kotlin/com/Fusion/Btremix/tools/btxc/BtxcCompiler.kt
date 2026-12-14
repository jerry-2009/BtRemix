package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.vendor.testbed.ReferenceChallengeExtension
import com.Fusion.Btremix.vendor.xiaomi.XiaomiMmaAuthExtension
import java.nio.file.Files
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
 * 4) Target schema normalization (`--target-schema=5|6`)
 * 5) Strict decode, lint, pretty JSON emission, and deterministic Zip packaging.
 */
class BtxcCompiler(
    private val extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(
        listOf(
            ReferenceChallengeExtension(),
            XiaomiMmaAuthExtension(),
        ),
    ),
    private val library: StdLibraryResolver = StdLibraryResolver(),
) {
    fun compile(
        entryFile: Path,
        targetSchema: Int = DefinitionSchema.VERSION_V6,
        failOnWarnings: Boolean = targetSchema >= DefinitionSchema.VERSION_V6,
    ): CompiledPackage {
        if (targetSchema != DefinitionSchema.VERSION_SEGMENTED && targetSchema != DefinitionSchema.VERSION_V6) {
            throw BtxcException("Unsupported --target-schema=$targetSchema; supported values are 5 or 6")
        }
        val normalizedEntry = entryFile.toAbsolutePath().normalize()
        val fileLabel = normalizedEntry.toString()

        // Stages 1 & 2: JSON5 parse + inheritance/mixins/params expansion
        val expanded = TemplateExpander.expandFile(normalizedEntry, library)

        // Stage 3: @expr(...) lowering & ScriptCodec static parse/budget verification
        val lowered = ExprCompiler.lowerTree(expanded, fileLabel) as? JsonValue.Object
            ?: throw BtxcException("Compiled root must be an object", SourceSpan(fileLabel, 1, 1))

        // Stage 4: Apply target schema convergence
        val targetTree = applyTargetSchema(lowered, targetSchema, fileLabel)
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

        val manifest = decoded.definition.manifest
        val assets = collectSiblingAssets(normalizedEntry.parent)
        val dcpkgBytes = DevicePackageWriter.encode(
            packageId = manifest.id,
            version = manifest.version,
            definitionJson = definitionJson,
            assets = assets,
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
            warnings = warnings.map { "${it.path}: ${it.message}" },
        )
    }

    private fun applyTargetSchema(
        root: JsonValue.Object,
        targetSchema: Int,
        fileLabel: String,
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
        updatedRoot["manifest"] = JsonValue.Object(updatedManifest)
        return JsonValue.Object(updatedRoot)
    }

    private fun collectSiblingAssets(packageDir: Path?): List<Pair<String, ByteArray>> {
        if (packageDir == null) return emptyList()
        val assetsDir = packageDir.resolve("assets")
        if (!Files.isDirectory(assetsDir)) return emptyList()
        val files = Files.walk(assetsDir).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .sorted()
                .toList()
        }
        return files.map { file ->
            val rel = assetsDir.relativize(file).toString().replace('\\', '/')
            rel to Files.readAllBytes(file)
        }
    }
}
