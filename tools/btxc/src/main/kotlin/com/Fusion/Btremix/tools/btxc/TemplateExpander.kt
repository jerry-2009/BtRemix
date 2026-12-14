package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.json.JsonValue
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Expands `.btdsl.json5` build-time inheritance (`$extends`), composition (`$mixins`),
 * typed parameters (`$params`), and deterministic array/object merge directives
 * (`$append`, `$prepend`, `$remove`).
 */
object TemplateExpander {
    private val DIRECTIVE_ROOT_KEYS = setOf("\$extends", "\$mixins", "\$params", "\$requiredParams")
    private val ARRAY_DIRECTIVE_KEYS = setOf("\$append", "\$prepend", "\$remove")
    private val PARAM_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val PARAM_PATTERN = Regex("\\$(?:\\{([A-Za-z_][A-Za-z0-9_]*)\\}|([A-Za-z_][A-Za-z0-9_]*)|(\\$))")
    private val EXACT_PARAM_PATTERN = Regex("^\\$(?:\\{([A-Za-z_][A-Za-z0-9_]*)\\}|([A-Za-z_][A-Za-z0-9_]*))$")

    fun expandFile(entryFile: Path, library: StdLibraryResolver = StdLibraryResolver()): JsonValue.Object {
        val source = library.file(entryFile)
        val expansion = Expansion(library)
        val layer = expansion.load(source)
        val substituted = Substitution(layer.params, expansion.spans).apply {
            layer.required.forEach { checkRequired(it) }
        }.substituteNode(layer.body)
        return finalizeArrayDirectives(substituted, source.label) as? JsonValue.Object
            ?: throw BtxcException("Expanded root definition must be a JSON object", SourceSpan(source.label, 1, 1))
    }

    internal data class Requirement(
        val name: String,
        val span: SourceSpan,
        val type: String? = null,
        val description: String? = null,
        val example: JsonValue? = null,
    )

    internal data class Layer(
        val body: JsonValue.Object,
        val params: Map<String, JsonValue>,
        val required: List<Requirement>,
    )

    internal fun describe(ref: String, library: StdLibraryResolver): Layer =
        Expansion(library).load(library.resolve(ref))

    private class Expansion(private val library: StdLibraryResolver) {
        // Equal string literals in different templates must retain distinct source locations.
        val spans = IdentityHashMap<JsonValue, SourceSpan>()
        private val stack = linkedSetOf<String>()

        fun load(source: TemplateSource): Layer {
            val file = source.label
            val start = SourceSpan(file, 1, 1)
            if (!stack.add(file)) {
                val cycle = (stack.toList() + file).joinToString(" -> ")
                throw BtxcException("Cyclic template inheritance: $cycle", start)
            }
            try {
                val obj = Json5Parser.parse(source.text, file, spans) as? JsonValue.Object
                    ?: throw BtxcException("Root of .btdsl.json5 must be an object", start)
                val params = linkedMapOf<String, JsonValue>()
                val required = mutableListOf<Requirement>()
                var body = JsonValue.Object(emptyMap())

                fun inherit(item: JsonValue, key: String) {
                    val ref = (item as? JsonValue.StringValue)?.value
                        ?: throw BtxcException("$key must be a string path", spans[item])
                    val parent = load(library.resolve(ref, source, spans[item]))
                    params.putAll(parent.params)
                    required.addAll(parent.required)
                    body = mergeObjects(body, parent.body, file)
                }

                obj.values["\$extends"]?.let { inherit(it, "\$extends") }
                obj.values["\$mixins"]?.let { value ->
                    val array = value as? JsonValue.Array
                        ?: throw BtxcException("\$mixins must be an array of paths", spans[value])
                    array.values.forEachIndexed { index, item -> inherit(item, "\$mixins[$index]") }
                }
                obj.values["\$requiredParams"]?.let { value ->
                    val array = value as? JsonValue.Array
                        ?: throw BtxcException("\$requiredParams must be an array", spans[value])
                    for (item in array.values) {
                        val fields = (item as? JsonValue.Object)?.values.orEmpty()
                        val span = spans.getValue(item)
                        fun string(key: String) = fields[key]?.let {
                            (it as? JsonValue.StringValue)?.value
                                ?: throw BtxcException("Expected a string for '$key'", spans[it])
                        }
                        val name = (item as? JsonValue.StringValue)?.value ?: string("name")
                        if (name == null || !PARAM_NAME.matches(name)) {
                            throw BtxcException("Invalid \$requiredParams entry: expected a parameter name", span)
                        }
                        required += Requirement(name, span, string("type"), string("description"), fields["example"])
                    }
                }
                obj.values["\$params"]?.let { value ->
                    if (value != JsonValue.NullValue) {
                        val defaults = value as? JsonValue.Object
                            ?: throw BtxcException("\$params must be an object", spans[value])
                        params.putAll(defaults.values)
                    }
                }
                val ownBody = JsonValue.Object(obj.values.filterKeys { it !in DIRECTIVE_ROOT_KEYS })
                return Layer(mergeObjects(body, ownBody, file), params, required)
            } finally {
                stack.remove(file)
            }
        }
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

    private class Substitution(
        private val params: Map<String, JsonValue>,
        private val spans: Map<JsonValue, SourceSpan>,
    ) {
        private val resolving = linkedSetOf<String>()
        private val resolved = mutableMapOf<String, JsonValue>()

        fun checkRequired(requirement: Requirement) {
            val name = requirement.name
            if (params[name] == null || params[name] == JsonValue.NullValue) {
                throw BtxcException("Missing required template parameter '$name'", requirement.span)
            }
            val value = resolve(name, requirement.span)
            val valid = when (requirement.type?.lowercase()) {
                "string" -> value is JsonValue.StringValue
                "integer", "int" -> value is JsonValue.NumberValue && value.raw.toLongOrNull() != null
                "number" -> value is JsonValue.NumberValue
                "boolean" -> value is JsonValue.BooleanValue
                "object" -> value is JsonValue.Object
                "array" -> value is JsonValue.Array
                else -> value != JsonValue.NullValue // Other type hints are descriptive.
            }
            if (!valid) {
                throw BtxcException(
                    "Parameter '$name' must be ${requirement.type} (declared at ${requirement.span})",
                    spans[params.getValue(name)] ?: requirement.span,
                )
            }
        }

        private fun resolve(name: String, span: SourceSpan): JsonValue {
            resolved[name]?.let { return it }
            if (!resolving.add(name)) throw BtxcException("Cyclic template parameter '$name'", span)
            val raw = params[name] ?: throw BtxcException("Unresolved template parameter '\$$name'", span)
            val value = substituteNode(raw)
            resolving.remove(name)
            resolved[name] = value
            return value
        }

        fun substituteNode(node: JsonValue): JsonValue = when (node) {
            is JsonValue.Object -> JsonValue.Object(node.values.mapValues { substituteNode(it.value) })
            is JsonValue.Array -> JsonValue.Array(node.values.map(::substituteNode))
            is JsonValue.StringValue -> substituteString(node.value, spans.getValue(node))
            else -> node
        }

        private fun substituteString(raw: String, span: SourceSpan): JsonValue {
            val exact = EXACT_PARAM_PATTERN.matchEntire(raw)
            if (exact != null) return resolve(exact.groupValues[1].ifEmpty { exact.groupValues[2] }, span)
            val replaced = PARAM_PATTERN.replace(raw) { match ->
                if (match.groupValues[3].isNotEmpty()) return@replace "$"
                val name = match.groupValues[1].ifEmpty { match.groupValues[2] }
                when (val value = resolve(name, span)) {
                    is JsonValue.StringValue -> value.value
                    is JsonValue.NumberValue -> value.raw
                    is JsonValue.BooleanValue -> value.value.toString()
                    else -> throw BtxcException("Cannot interpolate non-scalar parameter '\$$name'", span)
                }
            }
            return JsonValue.StringValue(replaced)
        }
    }
}
