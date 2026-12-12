package com.Fusion.Btremix.scripting.api

import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.api.Endianness
import com.Fusion.Btremix.protocol.api.MAX_COMMAND
import com.Fusion.Btremix.protocol.api.PacketMatcherSpec
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

class ScriptFormatException(val path: String, message: String) : IllegalArgumentException("$path: $message")

/** Compiles JSON data into an allowlisted program; no source code or reflection is evaluated. */
object ScriptCodec {
    private const val MAX_NODES = 256
    private const val MAX_DEPTH = 8
    private const val MAX_BYTES = 4096
    private const val MAX_TIMEOUT_MS = 60_000L

    fun parse(value: JsonValue, path: String): ScriptProgram = ScriptProgram(Parser().steps(value, path, 0))

    /** Parses one expression, used by declarative bindings such as `notify.decode`. */
    fun parseExpression(value: JsonValue, path: String): ScriptExpression = Parser().expression(value, path, 0)

    private class Parser {
        private var nodes = 0

        private fun visit(path: String) {
            if (++nodes > MAX_NODES) throw ScriptFormatException(path, "script exceeds $MAX_NODES nodes")
        }

        fun expression(input: JsonValue, at: String, depth: Int): ScriptExpression {
            visit(at)
            if (depth > MAX_DEPTH) throw ScriptFormatException(at, "expression nesting exceeds $MAX_DEPTH")
            return when (input) {
                is JsonValue.BooleanValue -> ScriptExpression.Literal(StateValue.BooleanValue(input.value))
                is JsonValue.NumberValue -> ScriptExpression.Literal(number(input.raw, at))
                is JsonValue.StringValue -> ScriptExpression.Literal(StateValue.StringValue(input.value))
                is JsonValue.Object -> {
                    if (input.values.size != 1) throw ScriptFormatException(at, "expression requires exactly one operator")
                    val (op, argument) = input.values.entries.single()
                    when (op) {
                        "arg" -> ScriptExpression.Argument(argument.string(at))
                        "var" -> ScriptExpression.Variable(argument.string(at))
                        "state" -> ScriptExpression.State(argument.string(at))
                        "hex" -> ScriptExpression.Literal(StateValue.BytesValue(hex(argument.string(at), at)))
                        "at" -> {
                            val parts = argument.array(at)
                            if (parts.size != 2) throw ScriptFormatException(at, "at requires value and index")
                            ScriptExpression.ByteAt(expression(parts[0], "$at[0]", depth + 1), parts[1].integer("$at[1]").also {
                                if (it < 0 || it >= MAX_BYTES) throw ScriptFormatException("$at[1]", "index out of range")
                            })
                        }
                        "eq" -> {
                            val parts = argument.array(at)
                            if (parts.size != 2) throw ScriptFormatException(at, "eq requires two values")
                            ScriptExpression.Equals(expression(parts[0], "$at[0]", depth + 1), expression(parts[1], "$at[1]", depth + 1))
                        }
                        "bitAnd" -> {
                            val parts = argument.array(at)
                            if (parts.size != 2) throw ScriptFormatException(at, "bitAnd requires two values")
                            ScriptExpression.BitAnd(
                                expression(parts[0], "$at[0]", depth + 1),
                                expression(parts[1], "$at[1]", depth + 1),
                            )
                        }
                        "concat" -> ScriptExpression.Concat(argument.array(at).mapIndexed { index, part -> expression(part, "$at[$index]", depth + 1) })
                        "len" -> ScriptExpression.Length(expression(argument, at, depth + 1))
                        "if" -> {
                            val parts = argument.array(at)
                            if (parts.size != 3) throw ScriptFormatException(at, "if requires condition, then and else")
                            ScriptExpression.Conditional(
                                condition = expression(parts[0], "$at[0]", depth + 1),
                                whenTrue = expression(parts[1], "$at[1]", depth + 1),
                                whenFalse = expression(parts[2], "$at[2]", depth + 1),
                            )
                        }
                        "map" -> {
                            val mapping = argument.obj("$at.value")
                            val tableObj = mapping.values["table"]?.obj("$at.table")
                                ?: throw ScriptFormatException("$at.table", "map requires a table")
                            val table = tableObj.values.mapValues { (key, value) ->
                                parseTableValue(value, "$at.table.$key")
                            }
                            val defaultExpr = mapping.values["default"]?.let {
                                expression(it, "$at.default", depth + 1)
                            }
                            ScriptExpression.Mapping(
                                value = expression(
                                    mapping.values["value"] ?: throw ScriptFormatException("$at.value", "map requires a value"),
                                    "$at.value",
                                    depth + 1,
                                ),
                                table = table,
                                default = defaultExpr,
                            )
                        }
                        "i8" -> readIntExpr(argument, at, depth, width = 1, signed = true, order = Endianness.BIG)
                        "u16le" -> readIntExpr(argument, at, depth, width = 2, signed = false, order = Endianness.LITTLE)
                        "u16be" -> readIntExpr(argument, at, depth, width = 2, signed = false, order = Endianness.BIG)
                        "i16le" -> readIntExpr(argument, at, depth, width = 2, signed = true, order = Endianness.LITTLE)
                        "i16be" -> readIntExpr(argument, at, depth, width = 2, signed = true, order = Endianness.BIG)
                        "u32le" -> readIntExpr(argument, at, depth, width = 4, signed = false, order = Endianness.LITTLE)
                        "u32be" -> readIntExpr(argument, at, depth, width = 4, signed = false, order = Endianness.BIG)
                        "i32le" -> readIntExpr(argument, at, depth, width = 4, signed = true, order = Endianness.LITTLE)
                        "i32be" -> readIntExpr(argument, at, depth, width = 4, signed = true, order = Endianness.BIG)
                        "slice" -> {
                            val parts = argument.array(at)
                            if (parts.size != 3) throw ScriptFormatException(at, "slice requires bytes, offset and length")
                            val offset = parts[1].integer("$at[1]")
                            val length = parts[2].integer("$at[2]")
                            if (offset < 0 || offset >= MAX_BYTES) throw ScriptFormatException("$at[1]", "offset out of range")
                            if (length < 0 || length > MAX_BYTES) throw ScriptFormatException("$at[2]", "length out of range")
                            ScriptExpression.Slice(expression(parts[0], "$at[0]", depth + 1), offset, length)
                        }
                        "shr" -> binary(argument, at, depth, "shr") { l, r -> ScriptExpression.ShiftRight(l, r) }
                        "shl" -> binary(argument, at, depth, "shl") { l, r -> ScriptExpression.ShiftLeft(l, r) }
                        "bitOr" -> binary(argument, at, depth, "bitOr") { l, r -> ScriptExpression.BitOr(l, r) }
                        "bitXor" -> binary(argument, at, depth, "bitXor") { l, r -> ScriptExpression.BitXor(l, r) }
                        "bitNot" -> ScriptExpression.BitNot(expression(argument, at, depth + 1))
                        "ne" -> binary(argument, at, depth, "ne") { l, r -> ScriptExpression.NotEquals(l, r) }
                        "and" -> {
                            val parts = argument.array(at)
                            if (parts.isEmpty()) throw ScriptFormatException(at, "and requires at least one operand")
                            ScriptExpression.And(parts.mapIndexed { i, part -> expression(part, "$at[$i]", depth + 1) })
                        }
                        "or" -> {
                            val parts = argument.array(at)
                            if (parts.isEmpty()) throw ScriptFormatException(at, "or requires at least one operand")
                            ScriptExpression.Or(parts.mapIndexed { i, part -> expression(part, "$at[$i]", depth + 1) })
                        }
                        "not" -> ScriptExpression.Not(expression(argument, at, depth + 1))
                        "lt" -> binary(argument, at, depth, "lt") { l, r -> ScriptExpression.Compare(CompareOp.LT, l, r) }
                        "le" -> binary(argument, at, depth, "le") { l, r -> ScriptExpression.Compare(CompareOp.LE, l, r) }
                        "gt" -> binary(argument, at, depth, "gt") { l, r -> ScriptExpression.Compare(CompareOp.GT, l, r) }
                        "ge" -> binary(argument, at, depth, "ge") { l, r -> ScriptExpression.Compare(CompareOp.GE, l, r) }
                        "add" -> binary(argument, at, depth, "add") { l, r -> ScriptExpression.Arithmetic(ArithmeticOp.ADD, l, r) }
                        "sub" -> binary(argument, at, depth, "sub") { l, r -> ScriptExpression.Arithmetic(ArithmeticOp.SUB, l, r) }
                        "mul" -> binary(argument, at, depth, "mul") { l, r -> ScriptExpression.Arithmetic(ArithmeticOp.MUL, l, r) }
                        "div" -> binary(argument, at, depth, "div") { l, r -> ScriptExpression.Arithmetic(ArithmeticOp.DIV, l, r) }
                        "mod" -> binary(argument, at, depth, "mod") { l, r -> ScriptExpression.Arithmetic(ArithmeticOp.MOD, l, r) }
                        "argOr" -> {
                            val parts = argument.array(at)
                            if (parts.size != 2) throw ScriptFormatException(at, "argOr requires argument name and fallback")
                            ScriptExpression.ArgOrFallback(
                                parts[0].string("$at[0]"),
                                expression(parts[1], "$at[1]", depth + 1),
                            )
                        }
                        "field" -> {
                            val parts = argument.array(at)
                            if (parts.size != 2) throw ScriptFormatException(at, "field requires target and field name")
                            ScriptExpression.FieldAccess(
                                expression(parts[0], "$at[0]", depth + 1),
                                parts[1].string("$at[1]"),
                            )
                        }
                        "tlvHas" -> {
                            val parts = argument.array(at)
                            if (parts.size != 3) throw ScriptFormatException(at, "tlvHas requires bytes, layout and tag")
                            ScriptExpression.TlvHas(
                                expression(parts[0], "$at[0]", depth + 1),
                                parts[1].string("$at[1]"),
                                parts[2].integerToken("$at[2]"),
                            )
                        }
                        "tlvGet" -> {
                            val parts = argument.array(at)
                            if (parts.size != 3) throw ScriptFormatException(at, "tlvGet requires bytes, layout and tag")
                            ScriptExpression.TlvGet(
                                expression(parts[0], "$at[0]", depth + 1),
                                parts[1].string("$at[1]"),
                                parts[2].integerToken("$at[2]"),
                            )
                        }
                        "decodeEnum" -> {
                            val parts = argument.array(at)
                            if (parts.size != 2) throw ScriptFormatException(at, "decodeEnum requires enum name and value")
                            ScriptExpression.DecodeEnum(
                                parts[0].string("$at[0]"),
                                expression(parts[1], "$at[1]", depth + 1),
                            )
                        }
                        "encodeEnum" -> {
                            val parts = argument.array(at)
                            if (parts.size != 2) throw ScriptFormatException(at, "encodeEnum requires enum name and value")
                            ScriptExpression.EncodeEnum(
                                parts[0].string("$at[0]"),
                                expression(parts[1], "$at[1]", depth + 1),
                            )
                        }
                        else -> throw ScriptFormatException(at, "unsupported expression '$op'")
                    }
                }
                else -> throw ScriptFormatException(at, "unsupported expression")
            }
        }

        private inline fun binary(
            argument: JsonValue,
            at: String,
            depth: Int,
            name: String,
            build: (ScriptExpression, ScriptExpression) -> ScriptExpression,
        ): ScriptExpression {
            val parts = argument.array(at)
            if (parts.size != 2) throw ScriptFormatException(at, "$name requires two values")
            return build(
                expression(parts[0], "$at[0]", depth + 1),
                expression(parts[1], "$at[1]", depth + 1),
            )
        }

        private fun readIntExpr(
            argument: JsonValue,
            at: String,
            depth: Int,
            width: Int,
            signed: Boolean,
            order: Endianness,
        ): ScriptExpression.ReadInt {
            val parts = argument.array(at)
            if (parts.size != 2) throw ScriptFormatException(at, "integer reader requires bytes and offset")
            val offset = parts[1].integer("$at[1]").also {
                if (it < 0 || it >= MAX_BYTES) throw ScriptFormatException("$at[1]", "offset out of range")
            }
            return ScriptExpression.ReadInt(
                value = expression(parts[0], "$at[0]", depth + 1),
                offset = offset,
                width = width,
                signed = signed,
                order = order,
            )
        }

        private fun parseTableValue(value: JsonValue, path: String): StateValue = when (value) {
            is JsonValue.StringValue -> StateValue.StringValue(value.value)
            is JsonValue.BooleanValue -> StateValue.BooleanValue(value.value)
            is JsonValue.NumberValue -> number(value.raw, path)
            else -> throw ScriptFormatException(path, "map table value must be a string, number or boolean")
        }

        fun steps(input: JsonValue, at: String, depth: Int): List<ScriptStep> {
            if (depth > MAX_DEPTH) throw ScriptFormatException(at, "step nesting exceeds $MAX_DEPTH")
            return input.array(at).mapIndexed { index, item ->
                visit(at)
                val stepPath = "$at[$index]"
                val fields = item.obj(stepPath)
                val op = fields.requiredString("op", stepPath)
                fun required(name: String) = fields.requiredString(name, stepPath)
                fun value() = expression(fields.required("value", stepPath), "$stepPath.value", 0)
                fun characteristic() = UUID.fromString(required("characteristic")).toString()
                fun service() = UUID.fromString(required("service")).toString()
                fun into() = fields.values["into"]?.string("$stepPath.into")
                fun timeout() = fields.values["timeoutMs"]?.integer("$stepPath.timeoutMs")
                    ?.also {
                        if (it !in 1..MAX_TIMEOUT_MS) {
                            throw ScriptFormatException("$stepPath.timeoutMs", "must be in 1..$MAX_TIMEOUT_MS")
                        }
                    }
                    ?.milliseconds
                fun matcher(): PacketMatcherSpec =
                    parseMatcher(fields.required("matcher", stepPath).obj("$stepPath.matcher"), "$stepPath.matcher")
                fun rejectUnknown(vararg allowed: String) {
                    fields.values.keys.firstOrNull { it !in allowed }?.let { unknown ->
                        throw ScriptFormatException("$stepPath.$unknown", "unknown field for '$op'")
                    }
                }
                try {
                    when (op) {
                        "ble.read" -> {
                            rejectUnknown("op", "service", "characteristic", "into")
                            ScriptStep.Read(service(), characteristic(), required("into"))
                        }
                        "ble.write" -> {
                            rejectUnknown("op", "service", "characteristic", "value", "withResponse")
                            ScriptStep.Write(service(), characteristic(), value(), fields.optionalBoolean("withResponse", stepPath) ?: true)
                        }
                        "ble.subscribe" -> {
                            rejectUnknown("op", "service", "characteristic", "into")
                            ScriptStep.Subscribe(service(), characteristic(), required("into"))
                        }
                        "state.get" -> {
                            rejectUnknown("op", "key", "into")
                            ScriptStep.GetState(required("key"), required("into"))
                        }
                        "state.set" -> {
                            rejectUnknown("op", "key", "value")
                            ScriptStep.SetState(required("key"), value())
                        }
                        "event.emit" -> {
                            rejectUnknown("op", "name", "value")
                            ScriptStep.Emit(required("name"), value())
                        }
                        "let" -> {
                            rejectUnknown("op", "name", "value")
                            ScriptStep.Assign(required("name"), value())
                        }
                        "if" -> {
                            rejectUnknown("op", "condition", "then", "else")
                            ScriptStep.If(
                                expression(fields.required("condition", stepPath), "$stepPath.condition", 0),
                                steps(fields.required("then", stepPath), "$stepPath.then", depth + 1),
                                fields.values["else"]?.let { steps(it, "$stepPath.else", depth + 1) } ?: emptyList(),
                            )
                        }
                        "repeat" -> {
                            rejectUnknown("op", "count", "steps")
                            ScriptStep.Repeat(
                                fields.required("count", stepPath).integer("$stepPath.count").also {
                                    if (it !in 0..32) throw ScriptFormatException("$stepPath.count", "must be 0..32")
                                },
                                steps(fields.required("steps", stepPath), "$stepPath.steps", depth + 1),
                            )
                        }
                        "return" -> {
                            rejectUnknown("op", "value")
                            ScriptStep.Return(value())
                        }
                        "session.send" -> {
                            rejectUnknown("op", "bytes", "channel")
                            val raw = fields.required("bytes", stepPath)
                            val expression = if (raw is JsonValue.StringValue) {
                                ScriptExpression.Literal(StateValue.BytesValue(hex(raw.value, "$stepPath.bytes")))
                            } else {
                                expression(raw, "$stepPath.bytes", 0)
                            }
                            ScriptStep.SessionSend(
                                value = expression,
                                channel = fields.values["channel"]?.string("$stepPath.channel"),
                            )
                        }
                        "session.request" -> {
                            rejectUnknown("op", "request", "transaction", "matcher", "timeoutMs", "into", "intoParsed")
                            if ("request" in fields.values && "transaction" in fields.values) {
                                throw ScriptFormatException(
                                    "$stepPath.transaction",
                                    "cannot be combined with 'request'",
                                )
                            }
                            val endpoint = fields.values["request"]?.string("$stepPath.request")
                                ?: fields.values["transaction"]?.string("$stepPath.transaction")
                                ?: throw ScriptFormatException("$stepPath.request", "required")
                            ScriptStep.SessionRequest(
                                endpoint = endpoint,
                                matcher = if ("matcher" in fields.values) matcher() else null,
                                timeout = timeout(),
                                into = into(),
                                intoParsed = fields.values["intoParsed"]?.string("$stepPath.intoParsed"),
                            )
                        }
                        "session.waitFor" -> {
                            rejectUnknown("op", "matcher", "timeoutMs", "into", "channel")
                            ScriptStep.SessionWaitFor(
                                matcher = matcher(),
                                timeout = requireNotNull(timeout()) {
                                    "session.waitFor requires timeoutMs"
                                },
                                into = into(),
                                channel = fields.values["channel"]?.string("$stepPath.channel"),
                            )
                        }
                        "session.onFrame" -> {
                            rejectUnknown("op", "matcher", "program", "channel")
                            ScriptStep.SessionOnFrame(
                                matcher = matcher(),
                                program = ScriptProgram(
                                    steps(fields.required("program", stepPath), "$stepPath.program", depth + 1),
                                ),
                                channel = fields.values["channel"]?.string("$stepPath.channel"),
                            )
                        }
                        "extension.execute" -> {
                            rejectUnknown("op", "extension", "entry", "input", "timeoutMs", "into", "intoValues")
                            ScriptStep.ExtensionExecute(
                                extensionId = required("extension"),
                                entry = required("entry"),
                                input = expression(fields.required("input", stepPath), "$stepPath.input", 0),
                                timeout = requireNotNull(timeout()) {
                                    "extension.execute requires timeoutMs"
                                },
                                into = into(),
                                intoValues = fields.values["intoValues"]?.string("$stepPath.intoValues"),
                            )
                        }
                        else -> throw ScriptFormatException("$stepPath.op", "unsupported operation '$op'")
                    }
                } catch (error: IllegalArgumentException) {
                    if (error is ScriptFormatException) throw error
                    throw ScriptFormatException(stepPath, error.message ?: "invalid step")
                }
            }
        }

        private fun parseMatcher(obj: JsonValue.Object, path: String): PacketMatcherSpec {
            val known = setOf("command", "commands", "sequence", "payloadPrefix", "payloadType", "payloadTypes", "layoutId", "headers")
            obj.values.keys.firstOrNull { it !in known }?.let { unknown ->
                throw ScriptFormatException("$path.$unknown", "unknown matcher field")
            }
            var matchRequestSequence = false
            var literalSequence: Int? = null
            when (val sequence = obj.values["sequence"]) {
                null -> Unit
                is JsonValue.BooleanValue -> matchRequestSequence = sequence.value
                is JsonValue.NumberValue -> literalSequence = sequence.raw.toIntOrNull()
                    ?: throw ScriptFormatException("$path.sequence", "must be an integer or boolean")
                is JsonValue.StringValue -> when (sequence.value.trim().lowercase()) {
                    "request" -> matchRequestSequence = true
                    else -> throw ScriptFormatException("$path.sequence", "must be 'request', a boolean or an integer")
                }
                else -> throw ScriptFormatException("$path.sequence", "must be 'request', a boolean or an integer")
            }
            val command = obj.values["command"]?.integer("$path.command")
            if (command != null && command !in 0..MAX_COMMAND) {
                throw ScriptFormatException("$path.command", "must fit UInt24")
            }
            val commands = obj.values["commands"]?.array("$path.commands")?.mapIndexed { index, item ->
                item.integer("$path.commands[$index]")
            }?.toSet() ?: emptySet()
            if (commands.any { it !in 0..MAX_COMMAND }) {
                throw ScriptFormatException("$path.commands", "every command must fit UInt24")
            }
            if (literalSequence != null && literalSequence !in 0..0xffff) {
                throw ScriptFormatException("$path.sequence", "must fit UInt16")
            }
            val payloadTypes = buildSet {
                obj.values["payloadType"]?.integer("$path.payloadType")?.let(::add)
                obj.values["payloadTypes"]?.array("$path.payloadTypes")?.forEachIndexed { index, item ->
                    add(item.integer("$path.payloadTypes[$index]"))
                }
            }
            if (payloadTypes.any { it !in 0..0xff }) {
                throw ScriptFormatException("$path.payloadTypes", "every payload type must fit UInt8")
            }
            val headers = obj.values["headers"]?.obj("$path.headers")?.values?.mapValues { (key, value) ->
                value.integerToken("$path.headers.$key")
            } ?: emptyMap()
            return PacketMatcherSpec(
                command = command,
                commands = commands,
                matchRequestSequence = matchRequestSequence,
                sequence = literalSequence,
                payloadPrefix = obj.values["payloadPrefix"]?.string("$path.payloadPrefix")
                    ?.let { hex(it, "$path.payloadPrefix") }
                    ?: ByteArray(0),
                payloadTypes = payloadTypes,
                layoutId = obj.values["layoutId"]?.string("$path.layoutId"),
                headers = headers,
            )
        }
    }

    private fun number(raw: String, path: String): StateValue = raw.toIntOrNull()?.let(StateValue::IntValue)
        ?: raw.toLongOrNull()?.let(StateValue::LongValue)
        ?: raw.toDoubleOrNull()?.takeIf(Double::isFinite)?.let(StateValue::DoubleValue)
        ?: throw ScriptFormatException(path, "invalid number")

    private fun hex(raw: String, path: String): ByteArray {
        val clean = raw.filterNot(Char::isWhitespace)
        if (clean.length % 2 != 0 || clean.length > MAX_BYTES * 2) throw ScriptFormatException(path, "hex length must be even and at most $MAX_BYTES bytes")
        return try { ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }
        catch (_: NumberFormatException) { throw ScriptFormatException(path, "invalid hex") }
    }

    private fun JsonValue.obj(path: String) = this as? JsonValue.Object ?: throw ScriptFormatException(path, "expected object")
    private fun JsonValue.array(path: String) = (this as? JsonValue.Array)?.values ?: throw ScriptFormatException(path, "expected array")
    private fun JsonValue.string(path: String) = (this as? JsonValue.StringValue)?.value?.takeIf(String::isNotBlank) ?: throw ScriptFormatException(path, "expected non-empty string")
    private fun JsonValue.integer(path: String) = (this as? JsonValue.NumberValue)?.raw?.toIntOrNull() ?: throw ScriptFormatException(path, "expected integer")
    private fun JsonValue.integerToken(path: String): Int = when (this) {
        is JsonValue.NumberValue -> raw.toIntOrNull() ?: throw ScriptFormatException(path, "expected integer")
        is JsonValue.StringValue -> {
            val trimmed = value.trim()
            val parsed = if (trimmed.startsWith("0x", ignoreCase = true)) {
                trimmed.substring(2).toIntOrNull(16)
            } else {
                trimmed.toIntOrNull()
            }
            parsed ?: throw ScriptFormatException(path, "expected integer or 0x-prefixed hex")
        }
        else -> throw ScriptFormatException(path, "expected integer or 0x-prefixed hex")
    }
    private fun JsonValue.Object.required(name: String, path: String) = values[name] ?: throw ScriptFormatException("$path.$name", "required")
    private fun JsonValue.Object.requiredString(name: String, path: String) = required(name, path).string("$path.$name")
    private fun JsonValue.Object.optionalBoolean(name: String, path: String) = values[name]?.let { (it as? JsonValue.BooleanValue)?.value ?: throw ScriptFormatException("$path.$name", "expected boolean") }
}
