package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.scripting.api.ScriptCodec
import com.Fusion.Btremix.scripting.api.ScriptFormatException
import java.math.BigInteger

/**
 * Lowers `@expr(...)` DSL strings into canonical [ScriptCodec] JSON AST nodes and
 * validates static depth/node budgets via [ScriptCodec.parseExpression].
 */
object ExprCompiler {
    private const val PREFIX = "@expr("
    private const val SUFFIX = ")"

    fun lowerTree(root: JsonValue, fileName: String = "<input>"): JsonValue =
        walk(root, "$", fileName)

    private fun walk(node: JsonValue, path: String, fileName: String): JsonValue = when (node) {
        is JsonValue.Object -> JsonValue.Object(
            node.values.mapValues { (k, v) -> walk(v, "$path.$k", fileName) },
        )
        is JsonValue.Array -> JsonValue.Array(
            node.values.mapIndexed { idx, v -> walk(v, "$path[$idx]", fileName) },
        )
        is JsonValue.StringValue -> {
            val raw = node.value.trim()
            if (raw.startsWith(PREFIX) && raw.endsWith(SUFFIX)) {
                val source = raw.substring(PREFIX.length, raw.length - SUFFIX.length)
                compileExpression(source, path, fileName)
            } else {
                node
            }
        }
        else -> node
    }

    fun compileExpression(
        source: String,
        path: String = "expr",
        fileName: String = "<input>",
    ): JsonValue {
        val parser = ExprParser(source, path, fileName)
        val ast = parser.parse()
        try {
            ScriptCodec.parseExpression(ast, path)
        } catch (error: ScriptFormatException) {
            throw BtxcException("Expression invalid at $path: ${error.message}", SourceSpan(fileName, 1, 1), error)
        }
        return ast
    }

    private class ExprParser(
        private val input: String,
        private val path: String,
        private val fileName: String,
    ) {
        private var pos = 0

        fun parse(): JsonValue {
            skipWs()
            if (eof()) error("Empty @expr() body")
            val result = parseTernary()
            skipWs()
            if (!eof()) error("Unexpected token '${input.substring(pos)}'")
            return result
        }

        private fun parseTernary(): JsonValue {
            val cond = parseOr()
            skipWs()
            if (!match('?')) return cond
            val whenTrue = parseTernary()
            skipWs()
            if (!match(':')) error("Expected ':' in ternary expression")
            val whenFalse = parseTernary()
            return op("if", JsonValue.Array(listOf(cond, whenTrue, whenFalse)))
        }

        private fun parseOr(): JsonValue {
            val parts = mutableListOf(parseAnd())
            while (true) {
                skipWs()
                if (!matchStr("||")) break
                parts += parseAnd()
            }
            return if (parts.size == 1) parts.single() else op("or", JsonValue.Array(parts))
        }

        private fun parseAnd(): JsonValue {
            val parts = mutableListOf(parseBitOr())
            while (true) {
                skipWs()
                if (!matchStr("&&")) break
                parts += parseBitOr()
            }
            return if (parts.size == 1) parts.single() else op("and", JsonValue.Array(parts))
        }

        private fun parseBitOr(): JsonValue {
            var left = parseBitXor()
            while (true) {
                skipWs()
                if (peek() == '|' && peek(1) != '|') {
                    pos++
                    left = op("bitOr", pair(left, parseBitXor()))
                } else {
                    break
                }
            }
            return left
        }

        private fun parseBitXor(): JsonValue {
            var left = parseBitAnd()
            while (true) {
                skipWs()
                if (match('^')) {
                    left = op("bitXor", pair(left, parseBitAnd()))
                } else {
                    break
                }
            }
            return left
        }

        private fun parseBitAnd(): JsonValue {
            var left = parseEquality()
            while (true) {
                skipWs()
                if (peek() == '&' && peek(1) != '&') {
                    pos++
                    left = op("bitAnd", pair(left, parseEquality()))
                } else {
                    break
                }
            }
            return left
        }

        private fun parseEquality(): JsonValue {
            var left = parseRelational()
            while (true) {
                skipWs()
                left = when {
                    matchStr("==") -> op("eq", pair(left, parseRelational()))
                    matchStr("!=") -> op("ne", pair(left, parseRelational()))
                    else -> return left
                }
            }
        }

        private fun parseRelational(): JsonValue {
            var left = parseShift()
            while (true) {
                skipWs()
                left = when {
                    matchStr("<=") -> op("le", pair(left, parseShift()))
                    matchStr(">=") -> op("ge", pair(left, parseShift()))
                    peek() == '<' && peek(1) != '<' -> {
                        pos++
                        op("lt", pair(left, parseShift()))
                    }
                    peek() == '>' && peek(1) != '>' -> {
                        pos++
                        op("gt", pair(left, parseShift()))
                    }
                    else -> return left
                }
            }
        }

        private fun parseShift(): JsonValue {
            var left = parseAdditive()
            while (true) {
                skipWs()
                left = when {
                    matchStr("<<") -> op("shl", pair(left, parseAdditive()))
                    matchStr(">>") -> op("shr", pair(left, parseAdditive()))
                    else -> return left
                }
            }
        }

        private fun parseAdditive(): JsonValue {
            var left = parseMultiplicative()
            while (true) {
                skipWs()
                left = when {
                    match('+') -> op("add", pair(left, parseMultiplicative()))
                    match('-') -> op("sub", pair(left, parseMultiplicative()))
                    else -> return left
                }
            }
        }

        private fun parseMultiplicative(): JsonValue {
            var left = parseUnary()
            while (true) {
                skipWs()
                left = when {
                    match('*') -> op("mul", pair(left, parseUnary()))
                    match('/') -> op("div", pair(left, parseUnary()))
                    match('%') -> op("mod", pair(left, parseUnary()))
                    else -> return left
                }
            }
        }

        private fun parseUnary(): JsonValue {
            skipWs()
            if (match('!')) return op("not", parseUnary())
            if (match('~')) return op("bitNot", parseUnary())
            if (match('-')) {
                skipWs()
                val num = parseUnary()
                return if (num is JsonValue.NumberValue && !num.raw.startsWith("-")) {
                    JsonValue.NumberValue("-${num.raw}")
                } else {
                    op("sub", pair(JsonValue.NumberValue("0"), num))
                }
            }
            return parsePostfix()
        }

        private fun parsePostfix(): JsonValue {
            var target = parsePrimary()
            while (true) {
                skipWs()
                when {
                    match('.') -> {
                        val member = readIdentifier()
                        target = op("field", pair(target, JsonValue.StringValue(member)))
                    }
                    match('[') -> {
                        val idxExpr = parseTernary()
                        skipWs()
                        if (!match(']')) error("Expected ']'")
                        val idxNum = idxExpr as? JsonValue.NumberValue
                            ?: error("Index operator [...] requires an integer literal")
                        target = op("at", pair(target, idxNum))
                    }
                    else -> return target
                }
            }
        }

        private fun parsePrimary(): JsonValue {
            skipWs()
            if (eof()) error("Unexpected end of @expr()")
            val ch = peek()
            if (match('(')) {
                val inner = parseTernary()
                skipWs()
                if (!match(')')) error("Expected ')'")
                return inner
            }
            if (ch == '\'' || ch == '"') {
                return JsonValue.StringValue(readString())
            }
            if (ch in '0'..'9') {
                return readNumber()
            }
            if (isIdentStart(ch)) {
                val ident = readIdentifier()
                skipWs()
                if (peek() == '(') {
                    return parseCall(ident)
                }
                return when (ident) {
                    "true" -> JsonValue.BooleanValue(true)
                    "false" -> JsonValue.BooleanValue(false)
                    "payload", "response", "status", "fields", "tlv", "raw", "tlvTag", "tlvValue", "msg" ->
                        op("var", JsonValue.StringValue(ident))
                    "args" -> {
                        if (!match('.')) error("Expected '.<name>' after 'args'")
                        op("arg", JsonValue.StringValue(readIdentifier()))
                    }
                    "vars" -> {
                        if (!match('.')) error("Expected '.<name>' after 'vars'")
                        op("var", JsonValue.StringValue(readIdentifier()))
                    }
                    "state" -> {
                        if (!match('.')) error("Expected '.<key>' or state('key')")
                        op("state", JsonValue.StringValue(readIdentifier()))
                    }
                    else -> error("Unknown identifier '$ident' (use vars.$ident, args.$ident, or state.$ident)")
                }
            }
            error("Unexpected character '$ch' in @expr()")
        }

        private fun parseCall(name: String): JsonValue {
            match('(')
            val args = mutableListOf<JsonValue>()
            skipWs()
            if (!match(')')) {
                while (true) {
                    args += parseTernary()
                    skipWs()
                    if (match(')')) break
                    if (!match(',')) error("Expected ',' or ')' in call '$name(...)'")
                }
            }
            fun expectArgs(count: Int) {
                if (args.size != count) error("'$name' expects $count argument(s), got ${args.size}")
            }
            return when (name) {
                "arg" -> {
                    expectArgs(1)
                    op("arg", expectString(args[0], name))
                }
                "var" -> {
                    expectArgs(1)
                    op("var", expectString(args[0], name))
                }
                "state" -> {
                    expectArgs(1)
                    op("state", expectString(args[0], name))
                }
                "hex" -> {
                    expectArgs(1)
                    op("hex", expectString(args[0], name))
                }
                "len" -> {
                    expectArgs(1)
                    op("len", args[0])
                }
                "concat" -> op("concat", JsonValue.Array(args))
                "at", "u8" -> {
                    expectArgs(2)
                    op("at", pair(args[0], args[1]))
                }
                "i8", "u16le", "u16be", "i16le", "i16be", "u32le", "u32be", "i32le", "i32be" -> {
                    expectArgs(2)
                    op(name, pair(args[0], args[1]))
                }
                "slice" -> {
                    expectArgs(3)
                    op("slice", JsonValue.Array(args))
                }
                "argOr" -> {
                    expectArgs(2)
                    op("argOr", pair(expectString(args[0], name), args[1]))
                }
                "tlvHas", "tlvGet" -> {
                    expectArgs(3)
                    op(name, JsonValue.Array(listOf(args[0], expectString(args[1], name), args[2])))
                }
                "decodeEnum", "encodeEnum" -> {
                    expectArgs(2)
                    op(name, pair(expectString(args[0], name), args[1]))
                }
                "bitNot" -> {
                    expectArgs(1)
                    op("bitNot", args[0])
                }
                else -> error("Unknown @expr function '$name'")
            }
        }

        private fun expectString(value: JsonValue, caller: String): JsonValue.StringValue =
            value as? JsonValue.StringValue
                ?: error("'$caller' requires a string literal argument")

        private fun op(name: String, arg: JsonValue): JsonValue.Object =
            JsonValue.Object(linkedMapOf(name to arg))

        private fun pair(left: JsonValue, right: JsonValue): JsonValue.Array =
            JsonValue.Array(listOf(left, right))

        private fun readString(): String {
            val quote = input[pos++]
            val sb = StringBuilder()
            while (!eof()) {
                val ch = input[pos++]
                when {
                    ch == quote -> return sb.toString()
                    ch == '\\' -> {
                        if (eof()) error("Unterminated escape in string")
                        sb.append(
                            when (val esc = input[pos++]) {
                                'n' -> '\n'
                                'r' -> '\r'
                                't' -> '\t'
                                '\\', '\'', '"' -> esc
                                else -> esc
                            },
                        )
                    }
                    else -> sb.append(ch)
                }
            }
            error("Unterminated string literal")
        }

        private fun readNumber(): JsonValue.NumberValue {
            if (peek() == '0' && (peek(1) == 'x' || peek(1) == 'X')) {
                pos += 2
                val start = pos
                while (!eof() && isHexDigit(peek())) pos++
                if (pos == start) error("Invalid hex literal")
                val decimal = BigInteger(input.substring(start, pos), 16).toString()
                return JsonValue.NumberValue(decimal)
            }
            val start = pos
            while (!eof() && peek() in '0'..'9') pos++
            if (!eof() && peek() == '.') {
                pos++
                if (eof() || peek() !in '0'..'9') error("Invalid floating-point literal")
                while (!eof() && peek() in '0'..'9') pos++
            }
            return JsonValue.NumberValue(input.substring(start, pos))
        }

        private fun readIdentifier(): String {
            if (eof() || !isIdentStart(peek())) error("Expected identifier")
            val start = pos
            while (!eof() && isIdentPart(peek())) pos++
            return input.substring(start, pos)
        }

        private fun skipWs() {
            while (!eof() && input[pos].isWhitespace()) pos++
        }

        private fun eof(): Boolean = pos >= input.length
        private fun peek(offset: Int = 0): Char = if (pos + offset < input.length) input[pos + offset] else '\u0000'
        private fun match(ch: Char): Boolean {
            if (eof() || input[pos] != ch) return false
            pos++
            return true
        }

        private fun matchStr(s: String): Boolean {
            if (!input.regionMatches(pos, s, 0, s.length)) return false
            pos += s.length
            return true
        }

        private fun isIdentStart(ch: Char): Boolean = ch == '_' || ch.isLetter()
        private fun isIdentPart(ch: Char): Boolean = isIdentStart(ch) || ch.isDigit()
        private fun isHexDigit(ch: Char): Boolean = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

        private fun error(message: String): Nothing =
            throw BtxcException("[$path] $message", SourceSpan(fileName, 1, pos + 1))
    }
}
