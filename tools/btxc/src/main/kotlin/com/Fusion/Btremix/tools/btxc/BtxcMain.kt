package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.definition.packages.PackageException
import com.Fusion.Btremix.tools.btxc.fixture.BtxcFixtureCommand
import com.Fusion.Btremix.tools.btxc.snoop.BtsnoopReader
import com.Fusion.Btremix.tools.btxc.snoop.HciL2capDecoder
import com.Fusion.Btremix.tools.btxc.snoop.ProtocolDiffAnalyzer
import com.Fusion.Btremix.tools.btxc.snoop.SnoopDraftExporter
import com.Fusion.Btremix.tools.btxc.snoop.TimeSegmentSpec
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList
import kotlin.system.exitProcess

private const val USAGE = """Usage:
  btxc [compile] --input <file-or-dir> --out <dir> [--target-schema 5|6|7] [--std-lib <dir>]
  btxc compile-driver --input <file-or-dir> --out <dir>
  btxc index-repo --repo <dir> [--repo-id <id>] [--name <name>] [--description <desc>] [--homepage <url>]
  btxc list-templates [--std-lib <dir>]
  btxc init --family <name> --id <pkg.id> --name <displayName> [--mixins <m1,m2>] --out <dir> [--std-lib <dir>]
  btxc test --input <pack-dir-or-root> [--driver-lib <dir> ...] [--filter <glob>] [--std-lib <dir>]
  btxc snoop-inspect --file <btsnoop_hci.log> [--mac <MAC>] [--channel <ch>] [--segment <name=start..end> ...] --out <dir>"""

fun main(args: Array<String>) {
    val exitCode = runCli(args)
    if (exitCode != 0) exitProcess(exitCode)
}

internal fun runCli(args: Array<String>): Int {
    if (args.any { it == "--help" || it == "-h" }) {
        println(USAGE)
        return 0
    }
    return try {
        val command = args.firstOrNull()?.takeUnless { it.startsWith("-") }
        val allowed = when (command) {
            null, "compile" -> setOf("--input", "--out", "--target-schema")
            "compile-driver" -> setOf("--input", "--out")
            "index-repo" -> setOf("--repo", "--repo-id", "--name", "--description", "--homepage")
            "list-templates" -> emptySet()
            "init" -> setOf("--family", "--id", "--name", "--mixins", "--out")
            "test" -> setOf("--input", "--filter", "--driver-lib")
            "snoop-inspect" -> setOf("--file", "--mac", "--channel", "--segment", "--out")
            else -> throw BtxcException("Unknown command '$command'\n$USAGE")
        }
        val options = mutableMapOf<String, String>()
        val repeatable = mutableMapOf<String, MutableList<String>>()
        var i = if (command == null) 0 else 1
        while (i < args.size) {
            val flag = args[i++]
            if (flag != "--std-lib" && flag !in allowed) throw BtxcException("Unknown argument '$flag'\n$USAGE")
            val value = args.getOrNull(i++)?.takeUnless { it.startsWith("--") || it.isBlank() }
                ?: throw BtxcException("Missing value for $flag")
            if (flag == "--segment" || flag == "--driver-lib") {
                repeatable.getOrPut(flag) { mutableListOf() }.add(value)
            } else {
                options[flag] = value
            }
        }
        fun required(key: String) = options[key] ?: throw BtxcException("Missing required $key\n$USAGE")
        val library = StdLibraryResolver(options["--std-lib"]?.let { Path.of(it) })
        when (command) {
            "compile-driver" -> compileDrivers(
                Path.of(required("--input")).toAbsolutePath().normalize(),
                Path.of(required("--out")).toAbsolutePath().normalize(),
            )
            "index-repo" -> {
                val repo = Path.of(required("--repo")).toAbsolutePath().normalize()
                RepoIndexBuilder.write(
                    repo, options["--repo-id"] ?: repo.fileName.toString(),
                    options["--name"] ?: repo.fileName.toString(), options["--description"], options["--homepage"],
                )
                println("Generated ${repo.resolve("index.json")}")
            }
            "list-templates" -> listTemplates(library)
            "init" -> initialize(
                library, Path.of(required("--out")), required("--id"), required("--name"),
                required("--family"), options["--mixins"]?.split(',')?.map { it.trim() }.orEmpty(),
            )
            "test" -> {
                val summary = BtxcFixtureCommand.run(
                    inputPath = Path.of(required("--input")),
                    library = library,
                    filterGlob = options["--filter"],
                    driverLibs = repeatable["--driver-lib"].orEmpty().map { Path.of(it) },
                )
                return if (summary.allPassed) 0 else 1
            }
            "snoop-inspect" -> {
                val snoopFile = Path.of(required("--file")).toAbsolutePath().normalize()
                val outDir = Path.of(required("--out")).toAbsolutePath().normalize()
                val segments = repeatable["--segment"].orEmpty().map(TimeSegmentSpec::parse)
                val packets = BtsnoopReader.read(snoopFile)
                val trace = HciL2capDecoder.decode(
                    packets = packets,
                    macFilter = options["--mac"],
                    channelFilter = options["--channel"],
                )
                val analysis = ProtocolDiffAnalyzer.analyze(trace, segments)
                val outputs = SnoopDraftExporter.export(
                    outDir = outDir,
                    sourceFile = snoopFile,
                    trace = trace,
                    analysis = analysis,
                    segments = segments,
                )
                println(
                    "Inspected ${trace.frames.size} app frame(s) across ${analysis.channelStats.size} channel(s) -> " +
                        "${outputs.reportMarkdown.fileName}, ${outputs.capturedFixture.fileName}, ${outputs.draftDefinition.fileName}",
                )
            }
            else -> compilePackages(
                library, Path.of(required("--input")).toAbsolutePath().normalize(),
                Path.of(required("--out")).toAbsolutePath().normalize(),
                options["--target-schema"]?.let {
                    it.toIntOrNull() ?: throw BtxcException("Invalid --target-schema '$it'")
                },
            )
        }
        0
    } catch (error: IllegalArgumentException) {
        System.err.println("btxc error: ${error.message}")
        1
    } catch (error: PackageException) {
        System.err.println("btxc package error: ${error.message}")
        1
    } catch (error: IOException) {
        System.err.println("btxc I/O error: ${error.message}")
        1
    }
}

private fun listTemplates(library: StdLibraryResolver) {
    for (ref in library.templates()) {
        val layer = TemplateExpander.describe(ref, library)
        println(ref)
        for (param in layer.required.distinctBy { it.name }) {
            val type = param.type?.let { " ($it)" }.orEmpty()
            val desc = param.description?.let { " — $it" }.orEmpty()
            println("  ${param.name}$type$desc")
        }
        if (layer.params.isNotEmpty()) println("  defaults: ${layer.params.keys.joinToString()}")
    }
}

private fun initialize(
    library: StdLibraryResolver,
    out: Path,
    id: String,
    name: String,
    family: String,
    mixins: List<String>,
) {
    val available = library.templates()
    fun select(input: String, group: String, suffix: String): String {
        val ref = if (input.startsWith("@std/")) input else "@std/$group/$input.$suffix.btdsl.json5"
        if (ref !in available || !ref.startsWith("@std/$group/")) {
            throw BtxcException("Unknown $group template '$input'. Run btxc list-templates.")
        }
        return ref
    }
    val base = select(family, "families", "base")
    val extras = mixins.map { select(it, "mixins", "mixin") }.distinct()
    val layers = (listOf(base) + extras).map { TemplateExpander.describe(it, library) }
    // CLI arguments are literal data even when they contain template placeholders.
    fun literal(value: String) = JsonValue.StringValue(value.replace("$", "\$\$"))
    val params = linkedMapOf<String, JsonValue>(
        "id" to literal(id),
        "displayName" to literal(name),
    )
    for (param in layers.flatMap { it.required }) {
        if (param.name in params || layers.any { param.name in it.params }) continue
        params[param.name] = param.example
            ?: throw BtxcException("Missing scaffold example for '${param.name}'", param.span)
    }
    val source = JsonValue.Object(buildMap {
        put("\$extends", JsonValue.StringValue(base))
        if (extras.isNotEmpty()) put("\$mixins", JsonValue.Array(extras.map { JsonValue.StringValue(it) }))
        put("\$params", JsonValue.Object(params))
    })
    val entry = out.resolve("device.btdsl.json5")
    if (Files.exists(entry)) throw BtxcException("Refusing to overwrite $entry")
    Files.createDirectories(out)
    val draft = Files.createTempFile(out, ".btxc-", ".json5")
    try {
        val notice = "// Offline example only. Verify UUIDs, commands, payloads and bridge IDs before device use."
        Files.writeString(draft, "$notice\n" + JsonWriter.writePretty(source) + "\n")
        BtxcCompiler(library = library).compile(draft)
        Files.createDirectories(out.resolve("fixtures"))
        Files.move(draft, entry)
        println("Created $entry")
    } finally {
        Files.deleteIfExists(draft)
    }
}

private fun compileDrivers(inputPath: Path, outDir: Path) {
    if (!Files.exists(inputPath)) throw BtxcException("Input path does not exist: $inputPath")
    val inputs = if (Files.isDirectory(inputPath)) {
        Files.walk(inputPath).use { stream ->
            stream.filter {
                Files.isRegularFile(it) && it.fileName.toString() == DriverPackCompiler.DRIVER_MANIFEST_FILENAME
            }
                .sorted()
                .toList()
        }
    } else {
        listOf(inputPath)
    }
    if (inputs.isEmpty()) {
        throw BtxcException("No ${DriverPackCompiler.DRIVER_MANIFEST_FILENAME} files found under $inputPath")
    }
    Files.createDirectories(outDir)
    val compiler = DriverPackCompiler()
    for (file in inputs) {
        val compiled = compiler.compile(file)
        if (compiled.version.any { it == '/' || it == '\\' }) {
            throw BtxcException("Invalid output filename for version '${compiled.version}' in $file")
        }
        val drpkgPath = outDir.resolve("${compiled.driverId}-${compiled.version}.drpkg")
        val jsonDir = outDir.resolve(compiled.driverId)
        Files.createDirectories(jsonDir)
        Files.write(drpkgPath, compiled.drpkgBytes)
        Files.writeString(jsonDir.resolve("package.json"), compiled.packageJson)
        println("Compiled driver ${compiled.driverId} (${compiled.version}) -> ${drpkgPath.fileName}")
    }
}

private fun compilePackages(library: StdLibraryResolver, inputPath: Path, outDir: Path, targetSchema: Int?) {
    if (!Files.exists(inputPath)) throw BtxcException("Input path does not exist: $inputPath")
    if (Files.isRegularFile(inputPath) && inputPath.fileName.toString() == DriverPackCompiler.DRIVER_MANIFEST_FILENAME) {
        compileDrivers(inputPath, outDir)
        return
    }
    val inputs = if (Files.isDirectory(inputPath)) {
        Files.walk(inputPath).use { stream ->
            stream.filter {
                Files.isRegularFile(it) &&
                    it.fileName.toString().endsWith(".btdsl.json5") &&
                    it.fileName.toString() != DriverPackCompiler.DRIVER_MANIFEST_FILENAME
            }
                .filter { file -> file.none { it.toString() == "_templates" } && !library.contains(file) }
                .sorted()
                .toList()
        }
    } else {
        listOf(inputPath)
    }
    if (inputs.isEmpty()) {
        if (Files.isDirectory(inputPath)) {
            val hasDrivers = Files.walk(inputPath).use { stream ->
                stream.anyMatch { Files.isRegularFile(it) && it.fileName.toString() == DriverPackCompiler.DRIVER_MANIFEST_FILENAME }
            }
            if (hasDrivers) {
                compileDrivers(inputPath, outDir)
                return
            }
        }
        throw BtxcException("No *.btdsl.json5 files found under $inputPath")
    }
    Files.createDirectories(outDir)
    val compiler = BtxcCompiler(library = library)
    val bundleRoots = inputs.filter { it.fileName.toString() == BundlePackCompiler.MANIFEST }.map { it.parent }.toSet()
    for (file in inputs) {
        if (bundleRoots.any { file.startsWith(it) && file != it.resolve(BundlePackCompiler.MANIFEST) }) continue
        if (file.fileName.toString() == BundlePackCompiler.MANIFEST) {
            val bundle = BundlePackCompiler(compiler).compile(file, targetSchema)
            require(bundle.version.none { it == '/' || it == '\\' }) { "Invalid bundle version" }
            val archive = outDir.resolve(bundle.packageId + "-" + bundle.version + ".dcpkg")
            val jsonDir = Files.createDirectories(outDir.resolve(bundle.packageId))
            Files.write(archive, bundle.dcpkgBytes)
            Files.writeString(jsonDir.resolve("package.json"), bundle.packageJson)
            bundle.definitions.forEach { (id, json) -> Files.writeString(jsonDir.resolve("$id.definition.json"), json) }
            println("Compiled bundle $archive")
            continue
        }
        val compiled = compiler.compile(file, targetSchema = targetSchema)
        if (compiled.version.any { it == '/' || it == '\\' }) {
            throw BtxcException("Invalid output filename for version '${compiled.version}' in $file")
        }
        val dcpkgPath = outDir.resolve("${compiled.packageId}-${compiled.version}.dcpkg")
        val jsonDir = outDir.resolve(compiled.packageId)
        Files.createDirectories(jsonDir)
        Files.write(dcpkgPath, compiled.dcpkgBytes)
        Files.writeString(jsonDir.resolve("definition.json"), compiled.definitionJson)
        println("Compiled ${compiled.packageId} (${compiled.version}, schema v${compiled.schemaVersion}) -> ${dcpkgPath.fileName}")
    }
}
