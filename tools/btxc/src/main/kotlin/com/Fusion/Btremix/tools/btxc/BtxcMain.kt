package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.api.DefinitionSchema
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList
import kotlin.system.exitProcess

/**
 * CLI entrypoint for `:tools:btxc`.
 *
 * Usage: `btxc --input <file-or-dir> --out <output-dir> [--target-schema 5|6]`
 */
fun main(args: Array<String>) {
    val exitCode = runCli(args)
    if (exitCode != 0) exitProcess(exitCode)
}

internal fun runCli(args: Array<String>): Int {
    var inputArg: String? = null
    var outArg: String? = null
    var targetSchema = DefinitionSchema.VERSION_V6
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--input" -> {
                inputArg = args.getOrNull(++i) ?: return usageError("Missing value for --input")
            }
            "--out" -> {
                outArg = args.getOrNull(++i) ?: return usageError("Missing value for --out")
            }
            "--target-schema" -> {
                val raw = args.getOrNull(++i) ?: return usageError("Missing value for --target-schema")
                targetSchema = raw.toIntOrNull() ?: return usageError("Invalid --target-schema '$raw'")
            }
            "--help", "-h" -> {
                println("Usage: btxc --input <file-or-dir> --out <dir> [--target-schema 5|6]")
                return 0
            }
            else -> return usageError("Unknown argument '${args[i]}'")
        }
        i++
    }
    val inputPath = Path.of(inputArg ?: return usageError("Missing required --input"))
        .toAbsolutePath().normalize()
    val outDir = Path.of(outArg ?: return usageError("Missing required --out"))
        .toAbsolutePath().normalize()

    if (!Files.exists(inputPath)) {
        System.err.println("btxc: input path does not exist: $inputPath")
        return 1
    }

    val inputs: List<Path> = if (Files.isDirectory(inputPath)) {
        Files.walk(inputPath).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .filter { it.fileName.toString().endsWith(".btdsl.json5") }
                .filter { !it.toString().contains("/_templates/") && !it.toString().contains("\\_templates\\") }
                .sorted()
                .toList()
        }
    } else {
        listOf(inputPath)
    }

    if (inputs.isEmpty()) {
        System.err.println("btxc: no *.btdsl.json5 files found under $inputPath")
        return 1
    }

    Files.createDirectories(outDir)
    val compiler = BtxcCompiler()
    return try {
        inputs.forEach { file ->
            val compiled = compiler.compile(file, targetSchema = targetSchema)
            val dcpkgPath = outDir.resolve("${compiled.packageId}-${compiled.version}.dcpkg")
            val jsonDir = outDir.resolve(compiled.packageId)
            Files.createDirectories(jsonDir)
            Files.write(dcpkgPath, compiled.dcpkgBytes)
            Files.writeString(jsonDir.resolve("definition.json"), compiled.definitionJson)
            println("Compiled ${compiled.packageId} (${compiled.version}, schema v${compiled.schemaVersion}) -> ${dcpkgPath.fileName}")
        }
        0
    } catch (error: BtxcException) {
        System.err.println("btxc error: ${error.message}")
        1
    }
}

private fun usageError(message: String): Int {
    System.err.println("btxc: $message")
    System.err.println("Usage: btxc --input <file-or-dir> --out <dir> [--target-schema 5|6]")
    return 1
}
