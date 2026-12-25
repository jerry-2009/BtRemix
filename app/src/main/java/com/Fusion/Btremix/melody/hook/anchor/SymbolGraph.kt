package com.Fusion.Btremix.melody.hook.anchor

import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher

internal fun String.dexType() = "L${replace('.', '/')};"
internal fun String.className() = removePrefix("L").removeSuffix(";").replace('/', '.')
internal val String.owner get() = substringBefore("->").className()
internal val String.memberName get() = substringAfter("->").substringBefore('(').substringBefore(':')
internal val String.prototype get() = substring(indexOf('('))

internal data class MethodFilter(
    val owner: String? = null,
    val name: String? = null,
    val prototype: String? = null,
    val usingStrings: List<String> = emptyList(),
    val usingNumbers: List<Int> = emptyList(),
)

internal interface SymbolGraph {
    fun methods(filter: MethodFilter): List<String>
    fun parent(owner: String): String?
    fun fields(owner: String): List<String>
    fun interfaces(owner: String): List<String>
    fun invokes(method: String): List<String>
    fun callers(method: String): List<String>
    fun usingFields(method: String): List<String>
}

internal class NativeGraph(private val bridge: DexKitBridge) : SymbolGraph {
    override fun methods(filter: MethodFilter): List<String> {
        // Owner-scoped signature checks also need abstract declarations and constructors.
        if (filter.owner != null && filter.usingStrings.isEmpty() && filter.usingNumbers.isEmpty()) {
            return bridge.getClassData(filter.owner)?.methods.orEmpty().map { it.descriptor }.filter {
                (filter.name == null || it.memberName == filter.name) &&
                    (filter.prototype == null || it.prototype == filter.prototype)
            }
        }
        val matcher = MethodMatcher.create()
        filter.owner?.let { matcher.declaredClass(it) }
        filter.name?.let { matcher.name(it) }
        filter.prototype?.let { proto ->
            val types = Regex("\\[*(?:L[^;]+;|[VZBCSIJFD])").findAll(proto).map { match ->
                val type = match.value.trimStart('[')
                val base = when (type) {
                    "V" -> "void"
                    "Z" -> "boolean"
                    "B" -> "byte"
                    "I" -> "int"
                    "J" -> "long"
                    "S" -> "short"
                    "F" -> "float"
                    "D" -> "double"
                    "C" -> "char"
                    else -> type.className()
                }
                base + "[]".repeat(match.value.length - type.length)
            }.toList()
            matcher.paramTypes(types.dropLast(1)).returnType(types.last())
        }
        if (filter.usingStrings.isNotEmpty()) matcher.usingStrings(filter.usingStrings)
        if (filter.usingNumbers.isNotEmpty()) matcher.usingNumbers(filter.usingNumbers)
        return bridge.findMethod(FindMethod.create().matcher(matcher)).map { it.descriptor }.filter {
            (filter.prototype == null || it.prototype == filter.prototype) &&
                (filter.owner == null || it.owner == filter.owner)
        }
    }

    override fun parent(owner: String) = bridge.getClassData(owner)?.superClass?.name
    override fun fields(owner: String) = bridge.getClassData(owner)?.fields.orEmpty().map { it.descriptor }
    override fun interfaces(owner: String) = bridge.getClassData(owner)?.interfaces.orEmpty().map { it.name }
    override fun invokes(method: String) = bridge.getMethodData(method)?.invokes.orEmpty().map { it.descriptor }
    override fun callers(method: String) = bridge.getMethodData(method)?.callers.orEmpty().map { it.descriptor }
    override fun usingFields(method: String) = bridge.getMethodData(method)?.usingFields.orEmpty().map { it.field.descriptor }
}

internal data class SymbolBundle(val className: String, val members: Map<String, String>)
