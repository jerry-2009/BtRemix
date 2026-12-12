package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.json.JsonValue
import java.nio.file.Files
import java.nio.file.Path

/**
 * Expands `.btdsl.json5` build-time inheritance (`$extends`), composition (`$mixins`),
 * typed parameters (`$params`), and deterministic array/object merge directives
 * (`$append`, `$prepend`, `$remove`).
 */
object TemplateExpander {
    private val DIRECTIVE_ROOT_KEYS = setOf("\$extends", "\$mixins", "\$params")
    private val ARRAY_DIRECTIVE_KEYS = setOf("\$append", "\$prepend", "\$remove")
    private val PARAM_PATTERN = Regex("\\$(?:\\{([A-Za-z_][A-Za-z0-9_]*)\\}|([A-Za-z_][A-Za-z0-9_]*)|(\\$))")
    private val EXACT_PARAM_PATTERN = Regex("^\\$(?:\\{([A-Za-z_][A-Za-z0-9_]*)\\}|([A-Za-z_][A-Za-z0-9_]*))$")

    fun expandFile(entryFile: Path): JsonValue.Object {
        val normalized = entryFile.toAbsolutePath().normalize()
        val state = expandRecursive(normalized, linkedSetOf())
        val substituted = substituteNode(state.body, state.params, normalized.toString())
        val finalized = finalizeArrayDirectives(substituted, normalized.toString())
        return finalized as? JsonValue.Object
            ?: throw BtxcException("Expanded root definition must be a JSON object", SourceSpan(normalized.toString(), 1, 1))
    }

    private data class ExpandedLayer(
        val body: JsonValue.Object,
        val params: Map<String, JsonValue>,
    )

    private fun expandRecursive(file: Path, stack: LinkedHashSet<Path>): ExpandedLayer {
        val normalized = file.toAbsolutePath().normalize()
        if (!stack.add(normalized)) {
            val cycle = (stack + normalized).joinToString(" -> ") { it.fileName.toString() }
            throw BtxcException("Cyclic template inheritance: $cycle", SourceSpan(normalized.toString(), 1, 1))
        }
        try {
            if (!Files.isRegularFile(normalized)) {
                throw BtxcException("Template or definition file does not exist: $normalized")
            }
            val text = Files.readString(normalized)
            val parsed = Json5Parser.parse(text, normalized.toString())
            val obj = parsed as? JsonValue.Object
                ?: throw BtxcException(
                    "Root of .btdsl.json5 must be an object",
                    SourceSpan(normalized.toString(), 1, 1),
                )

            val ownParams = parseParams(obj.values["\$params"], normalized.toString())
            val mergedParams = linkedMapOf<String, JsonValue>()
            var mergedBody = JsonValue.Object(emptyMap())

            obj.values["\$extends"]?.let { extendsVal ->
                val relPath = (extendsVal as? JsonValue.StringValue)?.value
                    ?: throw BtxcException("\$extends must be a string path", SourceSpan(normalized.toString(), 1, 1))
                val parentPath = normalized.parent.resolve(relPath).normalize()
                val parent = expandRecursive(parentPath, stack)
                mergedParams.putAll(parent.params)
                mergedBody = mergeObjects(mergedBody, parent.body, normalized.toString())
            }

            obj.values["\$mixins"]?.let { mixinsVal ->
                val array = mixinsVal as? JsonValue.Array
                    ?: throw BtxcException("\$mixins must be an array of paths", SourceSpan(normalized.toString(), 1, 1))
                array.values.forEachIndexed { index, item ->
                    val relPath = (item as? JsonValue.StringValue)?.value
                        ?: throw BtxcException("\$mixins[$index] must be a string path", SourceSpan(normalized.toString(), 1, 1))
                    val mixinPath = normalized.parent.resolve(relPath).normalize()
                    val mixin = expandRecursive(mixinPath, stack)
                    mergedParams.putAll(mixin.params)
                    mergedBody = mergeObjects(mergedBody, mixin.body, normalized.toString())
                }
            }

            mergedParams.putAll(ownParams)
            val ownBody = JsonValue.Object(obj.values.filterKeys { it !in DIRECTIVE_ROOT_KEYS })
            mergedBody = mergeObjects(mergedBody, ownBody, normalized.toString())
            return ExpandedLayer(body = mergedBody, params = mergedParams)
        } finally {
            stack.remove(normalized)
        }
    }

    private fun parseParams(value: JsonValue?, fileName: String): Map<String, JsonValue> {
        if (value == null || value == JsonValue.NullValue) return emptyMap()
        val obj = value as? JsonValue.Object
            ?: throw BtxcException("\$params must be an object", SourceSpan(fileName, 1, 1))
        return obj.values
    }

    private fun mergeObjects(
        base: JsonValue.Object,
        overlay: JsonValue.Object,
        fileName: String,
    ): JsonValue.Object {
        val result = linkedMapOf<String, JsonValue>()
        result.putAll(base.values)
        overlay.values.forEach { (key, overlayVal) ->
            val existing = result[key]
            result[key] = mergeValues(existing, overlayVal, fileName, key)
        }
        return JsonValue.Object(result)
    }

    private fun mergeValues(
        baseVal: JsonValue?,
        overlayVal: JsonValue,
        fileName: String,
        key: String,
    ): JsonValue {
        if (overlayVal is JsonValue.Object && hasArrayDirectives(overlayVal)) {
            if (overlayVal.values.keys.any { it !in ARRAY_DIRECTIVE_KEYS }) {
                throw BtxcException(
                    "Object at '$key' cannot mix array directives (\$append/\$prepend/\$remove) with normal keys",
                    SourceSpan(fileName, 1, 1),
                )
            }
            return when (baseVal) {
                null -> overlayVal
                is JsonValue.Array -> applyArrayDirectives(baseVal.values, overlayVal, fileName, key)
                is JsonValue.Object if hasArrayDirectives(baseVal) ->
                    mergeDirectiveObjects(baseVal, overlayVal, fileName, key)
                else -> throw BtxcException(
                    "Array directive at '$key' requires an array base value",
                    SourceSpan(fileName, 1, 1),
                )
            }
        }
        if (baseVal is JsonValue.Object && overlayVal is JsonValue.Object) {
            return mergeObjects(baseVal, overlayVal, fileName)
        }
        return overlayVal
    }

    private fun hasArrayDirectives(obj: JsonValue.Object): Boolean =
        obj.values.keys.any { it in ARRAY_DIRECTIVE_KEYS }

    private fun mergeDirectiveObjects(
        base: JsonValue.Object,
        overlay: JsonValue.Object,
        fileName: String,
        key: String,
    ): JsonValue.Object {
        val mergedRemove = combineDirectiveArray(base.values["\$remove"], overlay.values["\$remove"], fileName, "$key.\$remove")
        val mergedPrepend = combineDirectiveArray(overlay.values["\$prepend"], base.values["\$prepend"], fileName, "$key.\$prepend")
        val mergedAppend = combineDirectiveArray(base.values["\$append"], overlay.values["\$append"], fileName, "$key.\$append")
        val out = linkedMapOf<String, JsonValue>()
        mergedRemove?.let { out["\$remove"] = it }
        mergedPrepend?.let { out["\$prepend"] = it }
        mergedAppend?.let { out["\$append"] = it }
        return JsonValue.Object(out)
    }

    private fun combineDirectiveArray(
        first: JsonValue?,
        second: JsonValue?,
        fileName: String,
        path: String,
    ): JsonValue.Array? {
        if (first == null && second == null) return null
        val a = (first as? JsonValue.Array)?.values ?: if (first != null) {
            throw BtxcException("Directive '$path' must be an array", SourceSpan(fileName, 1, 1))
        } else {
            emptyList()
        }
        val b = (second as? JsonValue.Array)?.values ?: if (second != null) {
            throw BtxcException("Directive '$path' must be an array", SourceSpan(fileName, 1, 1))
        } else {
            emptyList()
        }
        return JsonValue.Array(a + b)
    }

    private fun finalizeArrayDirectives(node: JsonValue, fileName: String, path: String = "$"): JsonValue = when (node) {
        is JsonValue.Object -> if (hasArrayDirectives(node)) {
            if (node.values.keys.any { it !in ARRAY_DIRECTIVE_KEYS }) {
                throw BtxcException(
                    "Object at '$path' cannot mix array directives (\$append/\$prepend/\$remove) with normal keys",
                    SourceSpan(fileName, 1, 1),
                )
            }
            applyArrayDirectives(emptyList(), node, fileName, path)
        } else {
            JsonValue.Object(node.values.mapValues { (k, v) -> finalizeArrayDirectives(v, fileName, "$path.$k") })
        }
        is JsonValue.Array -> JsonValue.Array(node.values.mapIndexed { idx, v -> finalizeArrayDirectives(v, fileName, "$path[$idx]") })
        else -> node
    }

    private fun applyArrayDirectives(
        baseItems: List<JsonValue>,
        directives: JsonValue.Object,
        fileName: String,
        key: String,
    ): JsonValue.Array {
        val current = baseItems.toMutableList()
        directives.values["\$remove"]?.let { removeVal ->
            val arr = removeVal as? JsonValue.Array
                ?: throw BtxcException("\$remove at '$key' must be an array", SourceSpan(fileName, 1, 1))
            val toRemove = arr.values
            current.removeAll { item -> toRemove.any { it == item } }
        }
        directives.values["\$prepend"]?.let { prependVal ->
            val arr = prependVal as? JsonValue.Array
                ?: throw BtxcException("\$prepend at '$key' must be an array", SourceSpan(fileName, 1, 1))
            current.addAll(0, arr.values)
        }
        directives.values["\$append"]?.let { appendVal ->
            val arr = appendVal as? JsonValue.Array
                ?: throw BtxcException("\$append at '$key' must be an array", SourceSpan(fileName, 1, 1))
            current.addAll(arr.values)
        }
        return JsonValue.Array(current)
    }

    private fun substituteNode(
        node: JsonValue,
        params: Map<String, JsonValue>,
        fileName: String,
    ): JsonValue = when (node) {
        is JsonValue.Object -> JsonValue.Object(
            node.values.mapValues { (_, v) -> substituteNode(v, params, fileName) },
        )
        is JsonValue.Array -> JsonValue.Array(
            node.values.map { v -> substituteNode(v, params, fileName) },
        )
        is JsonValue.StringValue -> substituteString(node.value, params, fileName)
        else -> node
    }

    private fun substituteString(
        raw: String,
        params: Map<String, JsonValue>,
        fileName: String,
    ): JsonValue {
        val exactMatch = EXACT_PARAM_PATTERN.matchEntire(raw)
        if (exactMatch != null) {
            val name = exactMatch.groupValues[1].ifEmpty { exactMatch.groupValues[2] }
            val resolved = params[name]
                ?: throw BtxcException("Unresolved template parameter '\$$name'", SourceSpan(fileName, 1, 1))
            return substituteNode(resolved, params, fileName)
        }
        if ('$' !in raw) return JsonValue.StringValue(raw)
        val replaced = PARAM_PATTERN.replace(raw) { match ->
            if (match.groupValues[3].isNotEmpty()) {
                "$"
            } else {
                val name = match.groupValues[1].ifEmpty { match.groupValues[2] }
                val resolved = params[name]
                    ?: throw BtxcException("Unresolved template parameter '\$$name'", SourceSpan(fileName, 1, 1))
                stringifyParam(resolved, name, fileName)
            }
        }
        return JsonValue.StringValue(replaced)
    }

    private fun stringifyParam(value: JsonValue, name: String, fileName: String): String = when (value) {
        is JsonValue.StringValue -> value.value
        is JsonValue.NumberValue -> value.raw
        is JsonValue.BooleanValue -> value.value.toString()
        else -> throw BtxcException(
            "Parameter '\$$name' has non-scalar type and cannot be interpolated inside a string",
            SourceSpan(fileName, 1, 1),
        )
    }
}
