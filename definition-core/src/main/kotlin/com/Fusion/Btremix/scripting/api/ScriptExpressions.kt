package com.Fusion.Btremix.scripting.api

import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.api.Endianness
import com.Fusion.Btremix.protocol.api.TlvLayoutSpec
import com.Fusion.Btremix.protocol.api.TlvScanner
import java.nio.ByteBuffer

/** Raised when an expression cannot be evaluated against the values supplied by the caller. */
class ScriptEvaluationException(message: String) : IllegalArgumentException(message)

/**
 * Pure read-only lookup callbacks injected by the definition host so `scripting.api` never
 * imports `definition.*`.
 */
interface ExpressionLookupContext {
    fun tlvLayout(name: String): TlvLayoutSpec? = null
    fun decodeEnum(enumName: String, code: Int): String? = null
    fun encodeEnum(enumName: String, key: String): Int? = null

    companion object {
        val EMPTY: ExpressionLookupContext = object : ExpressionLookupContext {}
    }
}

const val DEFAULT_EVAL_BUDGET: Int = 256

/**
 * Evaluates one allowlisted expression against [args] and [variables].
 *
 * This is shared by the full script driver and by declarative bindings (notification decoding).
 * It never touches Android or reflection; [getState] and [lookupContext] are the only external
 * capabilities.
 */
suspend fun evaluateScriptExpression(
    expression: ScriptExpression,
    args: Map<String, StateValue>,
    variables: Map<String, StateValue>,
    maxBytes: Int = 4096,
    getState: suspend (String) -> StateValue? = { null },
    lookupContext: ExpressionLookupContext = ExpressionLookupContext.EMPTY,
    runtimeApi: Int = 1,
    evalBudget: Int = DEFAULT_EVAL_BUDGET,
): StateValue {
    val runner = ExpressionRunner(args, variables, maxBytes, lookupContext, runtimeApi, evalBudget)
    return runner.evalSuspend(expression, getState)
}

/**
 * Synchronous, non-suspending expression evaluator over a frozen [snapshotStates] map.
 * Used by Compose UI gating and Melody live projection without spawning coroutines.
 */
fun evaluateScriptExpressionSync(
    expression: ScriptExpression,
    snapshotStates: Map<String, StateValue>,
    lookupContext: ExpressionLookupContext = ExpressionLookupContext.EMPTY,
    args: Map<String, StateValue> = emptyMap(),
    variables: Map<String, StateValue> = emptyMap(),
    maxBytes: Int = 4096,
    runtimeApi: Int = 2,
    evalBudget: Int = DEFAULT_EVAL_BUDGET,
): StateValue {
    val runner = ExpressionRunner(args, variables, maxBytes, lookupContext, runtimeApi, evalBudget)
    return runner.evalSync(expression, snapshotStates)
}

/** Returns `true` if [this] contains any Runtime API v2 expression node or typed mapping table. */
fun ScriptExpression.usesRuntimeApiV2(): Boolean = when (this) {
    is ScriptExpression.Literal,
    is ScriptExpression.Argument,
    is ScriptExpression.Variable,
    is ScriptExpression.State,
    -> false
    is ScriptExpression.ByteAt -> value.usesRuntimeApiV2()
    is ScriptExpression.Equals -> left.usesRuntimeApiV2() || right.usesRuntimeApiV2()
    is ScriptExpression.BitAnd -> left.usesRuntimeApiV2() || right.usesRuntimeApiV2()
    is ScriptExpression.Concat -> values.any { it.usesRuntimeApiV2() }
    is ScriptExpression.Conditional ->
        condition.usesRuntimeApiV2() || whenTrue.usesRuntimeApiV2() || whenFalse.usesRuntimeApiV2()
    is ScriptExpression.Mapping ->
        default != null ||
            table.values.any { it !is StateValue.StringValue } ||
            value.usesRuntimeApiV2() ||
            (default?.usesRuntimeApiV2() == true)
    is ScriptExpression.Length -> value.usesRuntimeApiV2()
    is ScriptExpression.ReadInt,
    is ScriptExpression.Slice,
    is ScriptExpression.ShiftRight,
    is ScriptExpression.ShiftLeft,
    is ScriptExpression.BitOr,
    is ScriptExpression.BitXor,
    is ScriptExpression.BitNot,
    is ScriptExpression.NotEquals,
    is ScriptExpression.And,
    is ScriptExpression.Or,
    is ScriptExpression.Not,
    is ScriptExpression.Compare,
    is ScriptExpression.Arithmetic,
    is ScriptExpression.ArgOrFallback,
    is ScriptExpression.FieldAccess,
    is ScriptExpression.TlvHas,
    is ScriptExpression.TlvGet,
    is ScriptExpression.DecodeEnum,
    is ScriptExpression.EncodeEnum,
    -> true
}

/** Collects static state keys, TLV layout names, and enum names referenced by [this]. */
data class ExpressionStaticReferences(
    val states: Set<String>,
    val tlvLayouts: Set<String>,
    val enums: Set<String>,
)

fun ScriptExpression.collectStaticReferences(): ExpressionStaticReferences {
    val states = linkedSetOf<String>()
    val tlvLayouts = linkedSetOf<String>()
    val enums = linkedSetOf<String>()

    fun walk(node: ScriptExpression) {
        when (node) {
            is ScriptExpression.Literal,
            is ScriptExpression.Argument,
            is ScriptExpression.Variable,
            -> Unit
            is ScriptExpression.State -> states += node.key
            is ScriptExpression.ByteAt -> walk(node.value)
            is ScriptExpression.Equals -> { walk(node.left); walk(node.right) }
            is ScriptExpression.BitAnd -> { walk(node.left); walk(node.right) }
            is ScriptExpression.Concat -> node.values.forEach(::walk)
            is ScriptExpression.Conditional -> { walk(node.condition); walk(node.whenTrue); walk(node.whenFalse) }
            is ScriptExpression.Mapping -> { walk(node.value); node.default?.let(::walk) }
            is ScriptExpression.Length -> walk(node.value)
            is ScriptExpression.ReadInt -> walk(node.value)
            is ScriptExpression.Slice -> walk(node.value)
            is ScriptExpression.ShiftRight -> { walk(node.value); walk(node.shift) }
            is ScriptExpression.ShiftLeft -> { walk(node.value); walk(node.shift) }
            is ScriptExpression.BitOr -> { walk(node.left); walk(node.right) }
            is ScriptExpression.BitXor -> { walk(node.left); walk(node.right) }
            is ScriptExpression.BitNot -> walk(node.value)
            is ScriptExpression.NotEquals -> { walk(node.left); walk(node.right) }
            is ScriptExpression.And -> node.operands.forEach(::walk)
            is ScriptExpression.Or -> node.operands.forEach(::walk)
            is ScriptExpression.Not -> walk(node.value)
            is ScriptExpression.Compare -> { walk(node.left); walk(node.right) }
            is ScriptExpression.Arithmetic -> { walk(node.left); walk(node.right) }
            is ScriptExpression.ArgOrFallback -> walk(node.fallback)
            is ScriptExpression.FieldAccess -> walk(node.target)
            is ScriptExpression.TlvHas -> { tlvLayouts += node.layout; walk(node.bytes) }
            is ScriptExpression.TlvGet -> { tlvLayouts += node.layout; walk(node.bytes) }
            is ScriptExpression.DecodeEnum -> { enums += node.enumName; walk(node.value) }
            is ScriptExpression.EncodeEnum -> { enums += node.enumName; walk(node.value) }
        }
    }

    walk(this)
    return ExpressionStaticReferences(states, tlvLayouts, enums)
}

private class ExpressionRunner(
    private val args: Map<String, StateValue>,
    private val variables: Map<String, StateValue>,
    private val maxBytes: Int,
    private val lookupContext: ExpressionLookupContext,
    private val runtimeApi: Int,
    initialBudget: Int,
) {
    private var remainingBudget: Int = initialBudget

    private fun consumeBudget() {
        if (--remainingBudget < 0) {
            throw ScriptEvaluationException("expression evaluation budget exceeded")
        }
    }

    suspend fun evalSuspend(
        expression: ScriptExpression,
        getState: suspend (String) -> StateValue?,
    ): StateValue {
        consumeBudget()
        return when (expression) {
            is ScriptExpression.Literal -> expression.value
            is ScriptExpression.Argument -> argValue(expression.name)
            is ScriptExpression.Variable -> varValue(expression.name)
            is ScriptExpression.State -> getState(expression.key)
                ?: throw ScriptEvaluationException("missing state '${expression.key}'")
            is ScriptExpression.ByteAt -> evalByteAt(evalSuspend(expression.value, getState), expression.index)
            is ScriptExpression.Equals -> StateValue.BooleanValue(
                valuesEqual(
                    evalSuspend(expression.left, getState),
                    evalSuspend(expression.right, getState),
                ),
            )
            is ScriptExpression.BitAnd -> evalBitAnd(
                evalSuspend(expression.left, getState),
                evalSuspend(expression.right, getState),
            )
            is ScriptExpression.Concat -> evalConcat(
                expression.values.map { evalSuspend(it, getState) },
            )
            is ScriptExpression.Conditional -> {
                val cond = evalSuspend(expression.condition, getState)
                val branch = selectBranch(cond, expression.whenTrue, expression.whenFalse)
                evalSuspend(branch, getState)
            }
            is ScriptExpression.Mapping -> {
                val input = evalSuspend(expression.value, getState)
                resolveMapping(input, expression) { defaultExpr ->
                    evalSuspend(defaultExpr, getState)
                }
            }
            is ScriptExpression.Length -> evalLength(evalSuspend(expression.value, getState))
            is ScriptExpression.ReadInt -> evalReadInt(evalSuspend(expression.value, getState), expression)
            is ScriptExpression.Slice -> evalSlice(evalSuspend(expression.value, getState), expression)
            is ScriptExpression.ShiftRight -> evalShift(
                evalSuspend(expression.value, getState),
                evalSuspend(expression.shift, getState),
                right = true,
            )
            is ScriptExpression.ShiftLeft -> evalShift(
                evalSuspend(expression.value, getState),
                evalSuspend(expression.shift, getState),
                right = false,
            )
            is ScriptExpression.BitOr -> evalBitOr(
                evalSuspend(expression.left, getState),
                evalSuspend(expression.right, getState),
            )
            is ScriptExpression.BitXor -> evalBitXor(
                evalSuspend(expression.left, getState),
                evalSuspend(expression.right, getState),
            )
            is ScriptExpression.BitNot -> evalBitNot(evalSuspend(expression.value, getState))
            is ScriptExpression.NotEquals -> StateValue.BooleanValue(
                !valuesEqual(
                    evalSuspend(expression.left, getState),
                    evalSuspend(expression.right, getState),
                ),
            )
            is ScriptExpression.And -> {
                var allTrue = true
                for (operand in expression.operands) {
                    if (!requireBoolean(evalSuspend(operand, getState), "and")) {
                        allTrue = false
                        break
                    }
                }
                StateValue.BooleanValue(allTrue)
            }
            is ScriptExpression.Or -> {
                var anyTrue = false
                for (operand in expression.operands) {
                    if (requireBoolean(evalSuspend(operand, getState), "or")) {
                        anyTrue = true
                        break
                    }
                }
                StateValue.BooleanValue(anyTrue)
            }
            is ScriptExpression.Not -> StateValue.BooleanValue(
                !requireBoolean(evalSuspend(expression.value, getState), "not"),
            )
            is ScriptExpression.Compare -> evalCompare(
                expression.op,
                evalSuspend(expression.left, getState),
                evalSuspend(expression.right, getState),
            )
            is ScriptExpression.Arithmetic -> evalArithmetic(
                expression.op,
                evalSuspend(expression.left, getState),
                evalSuspend(expression.right, getState),
            )
            is ScriptExpression.ArgOrFallback -> args[expression.name]
                ?: evalSuspend(expression.fallback, getState)
            is ScriptExpression.FieldAccess -> evalFieldAccess(
                evalSuspend(expression.target, getState),
                expression.field,
            )
            is ScriptExpression.TlvHas -> StateValue.BooleanValue(
                scanTlv(evalSuspend(expression.bytes, getState), expression.layout)
                    .containsKey(expression.tag),
            )
            is ScriptExpression.TlvGet -> {
                val scanned = scanTlv(evalSuspend(expression.bytes, getState), expression.layout)
                val value = scanned[expression.tag]
                    ?: throw ScriptEvaluationException("TLV tag 0x${expression.tag.toString(16)} not found in '${expression.layout}'")
                StateValue.BytesValue(value)
            }
            is ScriptExpression.DecodeEnum -> evalDecodeEnum(
                expression.enumName,
                evalSuspend(expression.value, getState),
            )
            is ScriptExpression.EncodeEnum -> evalEncodeEnum(
                expression.enumName,
                evalSuspend(expression.value, getState),
            )
        }
    }

    fun evalSync(
        expression: ScriptExpression,
        snapshotStates: Map<String, StateValue>,
    ): StateValue {
        consumeBudget()
        return when (expression) {
            is ScriptExpression.Literal -> expression.value
            is ScriptExpression.Argument -> argValue(expression.name)
            is ScriptExpression.Variable -> varValue(expression.name)
            is ScriptExpression.State -> snapshotStates[expression.key]
                ?: throw ScriptEvaluationException("missing state '${expression.key}'")
            is ScriptExpression.ByteAt -> evalByteAt(evalSync(expression.value, snapshotStates), expression.index)
            is ScriptExpression.Equals -> StateValue.BooleanValue(
                valuesEqual(
                    evalSync(expression.left, snapshotStates),
                    evalSync(expression.right, snapshotStates),
                ),
            )
            is ScriptExpression.BitAnd -> evalBitAnd(
                evalSync(expression.left, snapshotStates),
                evalSync(expression.right, snapshotStates),
            )
            is ScriptExpression.Concat -> evalConcat(
                expression.values.map { evalSync(it, snapshotStates) },
            )
            is ScriptExpression.Conditional -> {
                val cond = evalSync(expression.condition, snapshotStates)
                val branch = selectBranch(cond, expression.whenTrue, expression.whenFalse)
                evalSync(branch, snapshotStates)
            }
            is ScriptExpression.Mapping -> {
                val input = evalSync(expression.value, snapshotStates)
                resolveMappingSync(input, expression, snapshotStates)
            }
            is ScriptExpression.Length -> evalLength(evalSync(expression.value, snapshotStates))
            is ScriptExpression.ReadInt -> evalReadInt(evalSync(expression.value, snapshotStates), expression)
            is ScriptExpression.Slice -> evalSlice(evalSync(expression.value, snapshotStates), expression)
            is ScriptExpression.ShiftRight -> evalShift(
                evalSync(expression.value, snapshotStates),
                evalSync(expression.shift, snapshotStates),
                right = true,
            )
            is ScriptExpression.ShiftLeft -> evalShift(
                evalSync(expression.value, snapshotStates),
                evalSync(expression.shift, snapshotStates),
                right = false,
            )
            is ScriptExpression.BitOr -> evalBitOr(
                evalSync(expression.left, snapshotStates),
                evalSync(expression.right, snapshotStates),
            )
            is ScriptExpression.BitXor -> evalBitXor(
                evalSync(expression.left, snapshotStates),
                evalSync(expression.right, snapshotStates),
            )
            is ScriptExpression.BitNot -> evalBitNot(evalSync(expression.value, snapshotStates))
            is ScriptExpression.NotEquals -> StateValue.BooleanValue(
                !valuesEqual(
                    evalSync(expression.left, snapshotStates),
                    evalSync(expression.right, snapshotStates),
                ),
            )
            is ScriptExpression.And -> {
                var allTrue = true
                for (operand in expression.operands) {
                    if (!requireBoolean(evalSync(operand, snapshotStates), "and")) {
                        allTrue = false
                        break
                    }
                }
                StateValue.BooleanValue(allTrue)
            }
            is ScriptExpression.Or -> {
                var anyTrue = false
                for (operand in expression.operands) {
                    if (requireBoolean(evalSync(operand, snapshotStates), "or")) {
                        anyTrue = true
                        break
                    }
                }
                StateValue.BooleanValue(anyTrue)
            }
            is ScriptExpression.Not -> StateValue.BooleanValue(
                !requireBoolean(evalSync(expression.value, snapshotStates), "not"),
            )
            is ScriptExpression.Compare -> evalCompare(
                expression.op,
                evalSync(expression.left, snapshotStates),
                evalSync(expression.right, snapshotStates),
            )
            is ScriptExpression.Arithmetic -> evalArithmetic(
                expression.op,
                evalSync(expression.left, snapshotStates),
                evalSync(expression.right, snapshotStates),
            )
            is ScriptExpression.ArgOrFallback -> args[expression.name]
                ?: evalSync(expression.fallback, snapshotStates)
            is ScriptExpression.FieldAccess -> evalFieldAccess(
                evalSync(expression.target, snapshotStates),
                expression.field,
            )
            is ScriptExpression.TlvHas -> StateValue.BooleanValue(
                scanTlv(evalSync(expression.bytes, snapshotStates), expression.layout)
                    .containsKey(expression.tag),
            )
            is ScriptExpression.TlvGet -> {
                val scanned = scanTlv(evalSync(expression.bytes, snapshotStates), expression.layout)
                val value = scanned[expression.tag]
                    ?: throw ScriptEvaluationException("TLV tag 0x${expression.tag.toString(16)} not found in '${expression.layout}'")
                StateValue.BytesValue(value)
            }
            is ScriptExpression.DecodeEnum -> evalDecodeEnum(
                expression.enumName,
                evalSync(expression.value, snapshotStates),
            )
            is ScriptExpression.EncodeEnum -> evalEncodeEnum(
                expression.enumName,
                evalSync(expression.value, snapshotStates),
            )
        }
    }

    private fun argValue(name: String): StateValue = args[name]
        ?: throw ScriptEvaluationException("missing argument '$name'")

    private fun varValue(name: String): StateValue = variables[name]
        ?: throw ScriptEvaluationException("missing variable '$name'")

    private fun selectBranch(
        condition: StateValue,
        whenTrue: ScriptExpression,
        whenFalse: ScriptExpression,
    ): ScriptExpression = when (condition) {
        is StateValue.BooleanValue -> if (condition.value) whenTrue else whenFalse
        else -> throw ScriptEvaluationException("if requires a boolean condition")
    }

    private suspend inline fun resolveMapping(
        input: StateValue,
        expression: ScriptExpression.Mapping,
        evalDefault: suspend (ScriptExpression) -> StateValue,
    ): StateValue {
        val key = mappingKey(input)
        val mapped = expression.table[key]
        if (runtimeApi < 2) {
            return mapped ?: StateValue.StringValue(key)
        }
        if (mapped != null) return mapped
        expression.default?.let { return evalDefault(it) }
        if (input is StateValue.StringValue) return input
        throw ScriptEvaluationException("map has no entry for '$key'")
    }

    private fun resolveMappingSync(
        input: StateValue,
        expression: ScriptExpression.Mapping,
        snapshotStates: Map<String, StateValue>,
    ): StateValue {
        val key = mappingKey(input)
        val mapped = expression.table[key]
        if (runtimeApi < 2) {
            return mapped ?: StateValue.StringValue(key)
        }
        if (mapped != null) return mapped
        expression.default?.let { return evalSync(it, snapshotStates) }
        if (input is StateValue.StringValue) return input
        throw ScriptEvaluationException("map has no entry for '$key'")
    }

    private fun mappingKey(value: StateValue): String = when (value) {
        is StateValue.IntValue -> value.value.toString()
        is StateValue.LongValue -> value.value.toString()
        is StateValue.StringValue -> value.value
        is StateValue.DoubleValue -> value.value.toString()
        is StateValue.BooleanValue -> if (runtimeApi >= 2) value.value.toString()
        else throw ScriptEvaluationException("map requires a number or a string")
        else -> throw ScriptEvaluationException("map requires a number or a string")
    }

    private fun evalByteAt(target: StateValue, index: Int): StateValue {
        val bytes = (target as? StateValue.BytesValue)?.value
            ?: throw ScriptEvaluationException("at requires bytes")
        if (index < 0 || index >= bytes.size) throw ScriptEvaluationException("byte index out of bounds")
        return StateValue.IntValue(bytes[index].toInt() and 0xff)
    }

    private fun evalLength(target: StateValue): StateValue {
        val bytes = (target as? StateValue.BytesValue)?.value
            ?: throw ScriptEvaluationException("len requires bytes")
        return StateValue.IntValue(bytes.size)
    }

    private fun evalConcat(values: List<StateValue>): StateValue {
        var total = 0
        val parts = values.map { part ->
            val bytes = (part as? StateValue.BytesValue)?.value
                ?: throw ScriptEvaluationException("concat requires bytes")
            total += bytes.size
            if (total > maxBytes) throw ScriptEvaluationException("byte limit exceeded")
            bytes
        }
        val out = ByteArray(total)
        var offset = 0
        parts.forEach { part ->
            part.copyInto(out, offset)
            offset += part.size
        }
        return StateValue.BytesValue(out)
    }

    private fun evalReadInt(target: StateValue, node: ScriptExpression.ReadInt): StateValue {
        val bytes = (target as? StateValue.BytesValue)?.value
            ?: throw ScriptEvaluationException("integer reader requires bytes")
        if (node.offset < 0 || node.offset + node.width > bytes.size) {
            throw ScriptEvaluationException("integer read out of bounds at offset ${node.offset} (width ${node.width}, size ${bytes.size})")
        }
        val order = if (node.order == Endianness.LITTLE) {
            java.nio.ByteOrder.LITTLE_ENDIAN
        } else {
            java.nio.ByteOrder.BIG_ENDIAN
        }
        return when (node.width) {
            1 -> {
                val b = bytes[node.offset]
                StateValue.IntValue(if (node.signed) b.toInt() else (b.toInt() and 0xff))
            }
            2 -> {
                val raw = ByteBuffer.wrap(bytes, node.offset, 2).order(order).short
                StateValue.IntValue(if (node.signed) raw.toInt() else (raw.toInt() and 0xffff))
            }
            4 -> {
                val raw = ByteBuffer.wrap(bytes, node.offset, 4).order(order).int
                if (node.signed) {
                    StateValue.IntValue(raw)
                } else {
                    StateValue.LongValue(raw.toLong() and 0xffffffffL)
                }
            }
            else -> throw ScriptEvaluationException("unsupported integer width ${node.width}")
        }
    }

    private fun evalSlice(target: StateValue, node: ScriptExpression.Slice): StateValue {
        val bytes = (target as? StateValue.BytesValue)?.value
            ?: throw ScriptEvaluationException("slice requires bytes")
        if (node.length > maxBytes) throw ScriptEvaluationException("byte limit exceeded")
        if (node.offset < 0 || node.length < 0 || node.offset + node.length > bytes.size) {
            throw ScriptEvaluationException("slice out of bounds: offset=${node.offset}, length=${node.length}, size=${bytes.size}")
        }
        return StateValue.BytesValue(bytes.copyOfRange(node.offset, node.offset + node.length))
    }

    private fun evalBitAnd(left: StateValue, right: StateValue): StateValue {
        if (runtimeApi < 2) {
            return StateValue.IntValue(left.legacyUnsignedInt("bitAnd") and right.legacyUnsignedInt("bitAnd"))
        }
        return bitwiseBinary(left, right, "bitAnd") { a, b -> a and b }
    }

    private fun evalBitOr(left: StateValue, right: StateValue): StateValue =
        bitwiseBinary(left, right, "bitOr") { a, b -> a or b }

    private fun evalBitXor(left: StateValue, right: StateValue): StateValue =
        bitwiseBinary(left, right, "bitXor") { a, b -> a xor b }

    private fun evalBitNot(target: StateValue): StateValue = when (target) {
        is StateValue.IntValue -> StateValue.IntValue(target.value.inv())
        is StateValue.LongValue -> StateValue.LongValue(target.value.inv())
        else -> throw ScriptEvaluationException("bitNot requires an integer")
    }

    private fun evalShift(target: StateValue, shiftVal: StateValue, right: Boolean): StateValue {
        val shift = when (shiftVal) {
            is StateValue.IntValue -> shiftVal.value
            is StateValue.LongValue -> shiftVal.value.toInt()
            else -> throw ScriptEvaluationException("shift count must be an integer")
        }
        if (shift !in 0..31) throw ScriptEvaluationException("shift count must be in 0..31, got $shift")
        return when (target) {
            is StateValue.IntValue -> StateValue.IntValue(
                if (right) (target.value ushr shift) else (target.value shl shift),
            )
            is StateValue.LongValue -> StateValue.LongValue(
                if (right) (target.value ushr shift) else (target.value shl shift),
            )
            else -> throw ScriptEvaluationException("shift target must be an integer")
        }
    }

    private fun bitwiseBinary(
        left: StateValue,
        right: StateValue,
        opName: String,
        op: (Long, Long) -> Long,
    ): StateValue = when {
        left is StateValue.IntValue && right is StateValue.IntValue ->
            StateValue.IntValue(op(left.value.toLong(), right.value.toLong()).toInt())
        (left is StateValue.IntValue || left is StateValue.LongValue) &&
            (right is StateValue.IntValue || right is StateValue.LongValue) ->
            StateValue.LongValue(op(left.asLong(opName), right.asLong(opName)))
        else -> throw ScriptEvaluationException("$opName requires integers")
    }

    private fun evalCompare(op: CompareOp, left: StateValue, right: StateValue): StateValue {
        val cmp = when {
            isIntLike(left) && isIntLike(right) ->
                left.asLong("compare").compareTo(right.asLong("compare"))
            isNumeric(left) && isNumeric(right) ->
                left.asDouble("compare").compareTo(right.asDouble("compare"))
            else -> throw ScriptEvaluationException("comparison requires numbers")
        }
        val result = when (op) {
            CompareOp.LT -> cmp < 0
            CompareOp.LE -> cmp <= 0
            CompareOp.GT -> cmp > 0
            CompareOp.GE -> cmp >= 0
        }
        return StateValue.BooleanValue(result)
    }

    private fun evalArithmetic(op: ArithmeticOp, left: StateValue, right: StateValue): StateValue {
        if (!isNumeric(left) || !isNumeric(right)) {
            throw ScriptEvaluationException("${op.name.lowercase()} requires numbers")
        }
        if (left is StateValue.FloatValue || left is StateValue.DoubleValue ||
            right is StateValue.FloatValue || right is StateValue.DoubleValue
        ) {
            val a = left.asDouble(op.name)
            val b = right.asDouble(op.name)
            val result = when (op) {
                ArithmeticOp.ADD -> a + b
                ArithmeticOp.SUB -> a - b
                ArithmeticOp.MUL -> a * b
                ArithmeticOp.DIV -> {
                    if (b == 0.0) throw ScriptEvaluationException("division by zero")
                    a / b
                }
                ArithmeticOp.MOD -> {
                    if (b == 0.0) throw ScriptEvaluationException("modulo by zero")
                    a % b
                }
            }
            if (!result.isFinite()) throw ScriptEvaluationException("arithmetic result is not finite")
            return StateValue.DoubleValue(result)
        }
        if (left is StateValue.IntValue && right is StateValue.IntValue) {
            val a = left.value
            val b = right.value
            val result = try {
                when (op) {
                    ArithmeticOp.ADD -> Math.addExact(a, b)
                    ArithmeticOp.SUB -> Math.subtractExact(a, b)
                    ArithmeticOp.MUL -> Math.multiplyExact(a, b)
                    ArithmeticOp.DIV -> {
                        if (b == 0) throw ScriptEvaluationException("division by zero")
                        if (a == Int.MIN_VALUE && b == -1) throw ScriptEvaluationException("integer overflow on div")
                        a / b
                    }
                    ArithmeticOp.MOD -> {
                        if (b == 0) throw ScriptEvaluationException("modulo by zero")
                        a % b
                    }
                }
            } catch (e: ArithmeticException) {
                throw ScriptEvaluationException("integer overflow: ${e.message}")
            }
            return StateValue.IntValue(result)
        }
        val a = left.asLong(op.name)
        val b = right.asLong(op.name)
        val result = try {
            when (op) {
                ArithmeticOp.ADD -> Math.addExact(a, b)
                ArithmeticOp.SUB -> Math.subtractExact(a, b)
                ArithmeticOp.MUL -> Math.multiplyExact(a, b)
                ArithmeticOp.DIV -> {
                    if (b == 0L) throw ScriptEvaluationException("division by zero")
                    if (a == Long.MIN_VALUE && b == -1L) throw ScriptEvaluationException("integer overflow on div")
                    a / b
                }
                ArithmeticOp.MOD -> {
                    if (b == 0L) throw ScriptEvaluationException("modulo by zero")
                    a % b
                }
            }
        } catch (e: ArithmeticException) {
            throw ScriptEvaluationException("integer overflow: ${e.message}")
        }
        return StateValue.LongValue(result)
    }

    private fun evalFieldAccess(target: StateValue, field: String): StateValue {
        val map = (target as? StateValue.MapValue)?.value
            ?: throw ScriptEvaluationException("field '$field' requires a map value")
        return map[field]
            ?: throw ScriptEvaluationException("missing field '$field'")
    }

    private fun scanTlv(bytesVal: StateValue, layoutName: String): Map<Int, ByteArray> {
        val bytes = (bytesVal as? StateValue.BytesValue)?.value
            ?: throw ScriptEvaluationException("TLV expression requires bytes")
        val spec = lookupContext.tlvLayout(layoutName)
            ?: throw ScriptEvaluationException("unknown TLV layout '$layoutName'")
        return try {
            TlvScanner(spec).scan(bytes)
        } catch (error: IllegalArgumentException) {
            throw ScriptEvaluationException(error.message ?: "invalid TLV payload")
        }
    }

    private fun evalDecodeEnum(enumName: String, value: StateValue): StateValue {
        val code = when (value) {
            is StateValue.IntValue -> value.value
            is StateValue.LongValue -> value.value.toInt()
            else -> throw ScriptEvaluationException("decodeEnum requires an integer code")
        }
        val key = lookupContext.decodeEnum(enumName, code)
            ?: throw ScriptEvaluationException("unknown code $code in enum '$enumName'")
        return StateValue.StringValue(key)
    }

    private fun evalEncodeEnum(enumName: String, value: StateValue): StateValue {
        val key = (value as? StateValue.StringValue)?.value
            ?: throw ScriptEvaluationException("encodeEnum requires a string key")
        val code = lookupContext.encodeEnum(enumName, key)
            ?: throw ScriptEvaluationException("unknown key '$key' in enum '$enumName'")
        return StateValue.IntValue(code)
    }

    private fun valuesEqual(left: StateValue, right: StateValue): Boolean {
        if (isIntLike(left) && isIntLike(right)) {
            return left.asLong("eq") == right.asLong("eq")
        }
        return left == right
    }

    private fun requireBoolean(value: StateValue, opName: String): Boolean =
        (value as? StateValue.BooleanValue)?.value
            ?: throw ScriptEvaluationException("$opName requires boolean operands")

    private fun isIntLike(value: StateValue): Boolean =
        value is StateValue.IntValue || value is StateValue.LongValue

    private fun isNumeric(value: StateValue): Boolean =
        value is StateValue.IntValue ||
            value is StateValue.LongValue ||
            value is StateValue.FloatValue ||
            value is StateValue.DoubleValue

    private fun StateValue.asLong(opName: String): Long = when (this) {
        is StateValue.IntValue -> value.toLong()
        is StateValue.LongValue -> value
        else -> throw ScriptEvaluationException("$opName requires an integer")
    }

    private fun StateValue.asDouble(opName: String): Double = when (this) {
        is StateValue.IntValue -> value.toDouble()
        is StateValue.LongValue -> value.toDouble()
        is StateValue.FloatValue -> value.toDouble()
        is StateValue.DoubleValue -> value
        else -> throw ScriptEvaluationException("$opName requires a number")
    }

    private fun StateValue.legacyUnsignedInt(opName: String): Int = when (this) {
        is StateValue.IntValue -> value
        is StateValue.LongValue -> value.takeIf { it <= Int.MAX_VALUE }?.toInt()
            ?: throw ScriptEvaluationException("$opName integer is out of range")
        else -> throw ScriptEvaluationException("$opName requires integers")
    }.also { v ->
        if (v < 0) throw ScriptEvaluationException("$opName requires non-negative integers")
    }
}
