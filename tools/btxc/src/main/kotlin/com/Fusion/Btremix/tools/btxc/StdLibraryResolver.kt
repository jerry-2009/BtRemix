package com.Fusion.Btremix.tools.btxc

import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList

internal data class TemplateSource(
    val label: String,
    val text: String,
    val logicalPath: String? = null,
)

/** Resolve each library entry independently, so a local override can reuse bundled templates. */
class StdLibraryResolver(
    overrideDir: Path? = null,
    workingDirectory: Path = Path.of(""),
) {
    private val roots = buildList {
        if (overrideDir != null) {
            if (!Files.isDirectory(overrideDir)) throw BtxcException("Invalid --std-lib directory: $overrideDir")
            add(overrideDir.toRealPath())
        }
        generateSequence(workingDirectory.toAbsolutePath().normalize()) { it.parent }
            .map { it.resolve("packs/std") }
            .firstOrNull { Files.isDirectory(it) }
            ?.let { add(it.toRealPath()) }
    }.distinct()

    private val bundled by lazy {
        javaClass.getResourceAsStream("/std/std-index.txt")?.bufferedReader()?.use { it.readLines().toSet() }
            ?: throw BtxcException("Missing bundled standard library index")
    }

    internal fun contains(file: Path): Boolean {
        val real = file.toRealPath()
        return roots.any { real.startsWith(it) }
    }

    internal fun templates(): List<String> {
        val paths = bundled.toMutableSet()
        for (root in roots) {
            Files.walk(root).use { files ->
                paths += files.filter { Files.isRegularFile(it) }
                    .map { root.relativize(it).joinToString("/") }.toList()
            }
        }
        return paths.filter {
            (it.startsWith("families/") && it.endsWith(".base.btdsl.json5")) ||
                (it.startsWith("mixins/") && it.endsWith(".mixin.btdsl.json5"))
        }.sorted().map { "@std/$it" }
    }

    internal fun file(path: Path, span: SourceSpan? = null): TemplateSource {
        if (!Files.isRegularFile(path)) throw BtxcException("Template or definition file does not exist: $path", span)
        val real = path.toRealPath()
        return TemplateSource(real.toString(), Files.readString(real))
    }

    internal fun resolve(ref: String, from: TemplateSource? = null, span: SourceSpan? = null): TemplateSource {
        if (ref.isBlank()) throw BtxcException("Empty template reference", span)
        val logical = when {
            ref.startsWith("@std/") -> ref.removePrefix("@std/")
            from?.logicalPath != null -> Path.of(from.logicalPath).resolveSibling(ref).normalize().joinToString("/")
            from != null -> return file(Path.of(from.label).resolveSibling(ref), span)
            else -> throw BtxcException("Expected an @std/ template: $ref")
        }
        if (ref.startsWith('/') || '\\' in ref || ':' in ref ||
            logical.split('/').any { it.isEmpty() || it == "." || it == ".." }
        ) {
            throw BtxcException("Invalid standard template path: $ref", span)
        }
        for (root in roots) {
            val path = root.resolve(logical)
            if (!Files.isRegularFile(path)) continue
            val real = path.toRealPath()
            if (!real.startsWith(root)) throw BtxcException("Template escapes standard library: $ref", span)
            return TemplateSource(real.toString(), Files.readString(real), logical)
        }
        if (logical in bundled) {
            javaClass.getResourceAsStream("/std/$logical")?.bufferedReader()?.use {
                return TemplateSource("@std/$logical", it.readText(), logical)
            }
        }
        throw BtxcException("Unknown standard template: @std/$logical", span)
    }
}
