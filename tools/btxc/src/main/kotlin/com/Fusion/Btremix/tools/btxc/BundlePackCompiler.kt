package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.packages.BundleDeviceSpec
import com.Fusion.Btremix.definition.packages.DevicePackage
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.PackageDriver
import com.Fusion.Btremix.definition.packages.PackageLimits
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

data class CompiledBundle(
    val devicePackage: DevicePackage,
    val packageJson: String,
    val dcpkgBytes: ByteArray,
    val definitions: Map<String, String>,
    val sources: Map<Path, String>,
) {
    val packageId get() = devicePackage.packageId
    val version get() = devicePackage.version
}

class BundlePackCompiler(private val compiler: BtxcCompiler = BtxcCompiler()) {
    fun compile(input: Path, targetSchema: Int? = null): CompiledBundle {
        val file = input.toAbsolutePath().normalize().let { if (Files.isDirectory(it)) it.resolve(MANIFEST) else it }
        val dir = file.parent
        val root = Json5Parser.parse(Files.readString(file), file.toString()) as? JsonValue.Object
            ?: throw BtxcException("Expected bundle object: $file")
        root.checkKeys("id", "version", "displayName", "author", "description", "homepage", "minRuntime", "defaults", "devices")
        val id = root.required("id")
        val version = root.required("version")
        val displayName = root.required("displayName")
        val author = root.string("author")
        val defaults = root.values["defaults"]?.let {
            it as? JsonValue.Object ?: throw BtxcException("Expected defaults object")
        }
        defaults?.checkKeys("version", "author")
        val inherited = buildMap {
            put("version", JsonValue.StringValue(defaults?.string("version") ?: version))
            (defaults?.string("author") ?: author)?.let { put("author", JsonValue.StringValue(it)) }
        }
        val items = (root.values["devices"] as? JsonValue.Array)?.values.orEmpty()
        if (items.size !in 1..PackageLimits().maxDevicesPerPackage) throw BtxcException("Invalid bundle device count")
        val assets = compiler.collectSiblingAssets(dir).toMutableList()
        val sources = linkedMapOf<Path, String>()
        val specs = items.map { value ->
            val item = value as? JsonValue.Object ?: throw BtxcException("Invalid device entry")
            item.checkKeys("source", "icon", "driver")
            val path = item.required("source")
            val source = dir.resolve(path).normalize()
            if (Path.of(path).isAbsolute || !source.startsWith(dir) || !path.endsWith(".btdsl.json5") || source == file ||
                !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) || !source.toRealPath().startsWith(dir.toRealPath())
            ) throw BtxcException("Unsafe or missing source: $path")
            val shared = when (val driver = item.values["driver"]) {
                null -> null
                is JsonValue.Object -> driver
                is JsonValue.StringValue -> JsonValue.Object(mapOf("entry" to driver))
                else -> throw BtxcException("Invalid shared driver in $path")
            }
            val compiled = compiler.compileDefinition(
                source, targetSchema, defaults = inherited, sharedDriver = shared?.let { dir to it },
            )
            val deviceId = compiled.manifest.id
            if (sources.put(source, deviceId) != null) throw BtxcException("Duplicate source: $path")
            val script = compiled.driver?.let {
                val entry = when {
                    shared != null -> it.entry
                    it.role == DriverRole.OVERLAY -> "driver/$deviceId.overlay.js"
                    else -> "driver/$deviceId.js"
                }
                PackageDriver.fromBytes(it.bytes, entry, it.role)
            }
            if (source.parent != dir) {
                assets += compiler.collectSiblingAssets(source.parent).map { (name, data) -> "devices/$deviceId/$name" to data }
            }
            BundleDeviceSpec(deviceId, "devices/$deviceId/definition.json", compiled.definitionJson, script, item.string("icon"))
        }
        val bytes = DevicePackageWriter.encodeBundle(
            id, version, displayName, specs, author, root.string("description"), root.string("homepage"),
            root.string("minRuntime"), assets, DevicePackageWriter.DETERMINISTIC_MTIME_MILLIS,
        )
        val raw = DevicePackageReader().read(bytes, "$id-$version.dcpkg")
        val pkg = DevicePackageValidator(compiler.extensionRegistry).validate(raw)
        return CompiledBundle(pkg, raw.packageJson, bytes, specs.associate { it.definitionId to it.definitionJson }, sources)
    }

    private fun JsonValue.Object.checkKeys(vararg allowed: String) {
        val unknown = values.keys - allowed.toSet()
        if (unknown.isNotEmpty()) throw BtxcException("Unknown bundle fields: $unknown")
    }

    private fun JsonValue.Object.string(key: String): String? = when (val value = values[key]) {
        null, JsonValue.NullValue -> null
        is JsonValue.StringValue -> value.value
        else -> throw BtxcException("Expected string: $key")
    }

    private fun JsonValue.Object.required(key: String) =
        string(key)?.takeIf { it.isNotBlank() } ?: throw BtxcException("Missing $key")

    companion object {
        const val MANIFEST = "pack.btdsl.json5"

        fun owner(source: Path): Path? = generateSequence(source.parent) { it.parent }
            .map { it.resolve(MANIFEST) }.firstOrNull { Files.isRegularFile(it) }
    }
}
