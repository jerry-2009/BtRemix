package com.Fusion.Btremix.definition.fixture

import com.Fusion.Btremix.definition.api.DEFAULT_TRANSPORT_CHANNEL
import com.Fusion.Btremix.definition.json.JsonValue
import java.math.BigInteger

class FixtureParseException(message: String) : IllegalArgumentException(message)

/**
 * Pure-Kotlin JSON5 parser and validator for `.btfixture.json5` suites.
 */
object FixtureJson5Parser {
    fun parse(text: String, fileName: String = "<fixture>"): FixtureSuite {
        val lines = IdentityHashMapWrapper()
        val root = Reader(text, fileName, lines).parseRoot()
        val obj = root as? JsonValue.Object
            ?: throw FixtureParseException("$fileName: root value must be a JSON5 object")

        val suiteName = obj.optionalString("name", fileName) ?: fileName
        val transport = obj.optionalString("transport", fileName)?.let { raw ->
            runCatching { FixtureTransport.parse(raw) }.getOrElse { err ->
                throw FixtureParseException("$fileName: ${err.message}")
            }
        }
        val deviceName = obj.optionalString("deviceName", fileName)
        val casesArray = obj.values["cases"] as? JsonValue.Array
            ?: throw FixtureParseException("$fileName: missing required array 'cases'")
        if (casesArray.values.isEmpty()) {
            throw FixtureParseException("$fileName: 'cases' must contain at least one test case")
        }

        val cases = casesArray.values.mapIndexed { caseIdx, rawCase ->
            val caseObj = rawCase as? JsonValue.Object
                ?: throw FixtureParseException("$fileName: cases[$caseIdx] must be an object")
            val caseName = caseObj.optionalString("name", "$fileName:cases[$caseIdx]") ?: "case_${caseIdx + 1}"
            val stepsArray = caseObj.values["steps"] as? JsonValue.Array
                ?: throw FixtureParseException("$fileName [$caseName]: missing required array 'steps'")
            val steps = stepsArray.values.mapIndexed { stepIdx, rawStep ->
                val stepObj = rawStep as? JsonValue.Object
                    ?: throw FixtureParseException("$fileName [$caseName] step #${stepIdx + 1}: must be an object")
                parseStep(stepObj, "$fileName [$caseName] step #${stepIdx + 1}", lines.lineOf(stepObj))
            }
            FixtureCase(name = caseName, steps = steps)
        }
        return FixtureSuite(
            name = suiteName,
            transport = transport,
            deviceName = deviceName,
            cases = cases,
        )
    }

    private fun parseStep(obj: JsonValue.Object, ctx: String, line: Int?): FixtureStep {
        val op = obj.requiredString("op", ctx)
        return when (op) {
            "connect" -> FixtureStep.Connect(line)
            "awaitReady" -> {
                val expect = obj.optionalString("expect", ctx)?.lowercase() ?: "ready"
                require(expect in setOf("ready", "failure")) {
                    "$ctx: awaitReady.expect must be 'ready' or 'failure', got '$expect'"
                }
                FixtureStep.AwaitReady(expect = expect, line = line)
            }
            "assertTx" -> {
                val channel = obj.optionalString("channel", ctx) ?: DEFAULT_TRANSPORT_CHANNEL
                val hexRaw = obj.requiredString("hex", ctx)
                val pattern = runCatching { HexPattern.parse(hexRaw) }.getOrElse { err ->
                    throw FixtureParseException("$ctx: ${err.message}")
                }
                FixtureStep.AssertTx(channel = channel, hex = pattern, line = line)
            }
            "assertNoTx" -> {
                val channel = obj.optionalString("channel", ctx) ?: DEFAULT_TRANSPORT_CHANNEL
                FixtureStep.AssertNoTx(channel = channel, line = line)
            }
            "rx" -> {
                val channel = obj.optionalString("channel", ctx) ?: DEFAULT_TRANSPORT_CHANNEL
                val chunksRaw = obj.values["chunks"]
                val hexRaw = obj.values["hex"]
                val chunks = when {
                    chunksRaw != null -> {
                        val arr = chunksRaw as? JsonValue.Array
                            ?: throw FixtureParseException("$ctx: rx.chunks must be an array of hex strings")
                        if (arr.values.isEmpty()) {
                            throw FixtureParseException("$ctx: rx.chunks must not be empty")
                        }
                        arr.values.mapIndexed { idx, item ->
                            val str = (item as? JsonValue.StringValue)?.value
                                ?: throw FixtureParseException("$ctx: rx.chunks[$idx] must be a hex string")
                            runCatching { HexPattern.parseConcreteBytes(str) }.getOrElse { err ->
                                throw FixtureParseException("$ctx: rx.chunks[$idx]: ${err.message}")
                            }
                        }
                    }
                    hexRaw != null -> {
                        val str = (hexRaw as? JsonValue.StringValue)?.value
                            ?: throw FixtureParseException("$ctx: rx.hex must be a string")
                        val bytes = runCatching { HexPattern.parseConcreteBytes(str) }.getOrElse { err ->
                            throw FixtureParseException("$ctx: rx.hex: ${err.message}")
                        }
                        listOf(bytes)
                    }
                    else -> throw FixtureParseException("$ctx: rx step requires 'chunks' or 'hex'")
                }
                FixtureStep.Rx(channel = channel, chunks = chunks, line = line)
            }
            "assertState" -> {
                val key = obj.requiredString("key", ctx)
                val equals = obj.values["equals"]
                    ?: throw FixtureParseException("$ctx: assertState requires 'equals'")
                FixtureStep.AssertState(key = key, equals = equals, line = line)
            }
            "action" -> {
                val id = obj.requiredString("id", ctx)
                val params = when (val rawParams = obj.values["params"]) {
                    null -> emptyMap()
                    is JsonValue.Object -> rawParams.values
                    else -> throw FixtureParseException("$ctx: action.params must be an object")
                }
                val expect = obj.optionalString("expect", ctx)?.lowercase() ?: "success"
                require(expect in setOf("success", "failure")) {
                    "$ctx: action.expect must be 'success' or 'failure', got '$expect'"
                }
                FixtureStep.Action(id = id, params = params, expect = expect, line = line)
            }
            "awaitAction" -> {
                val expect = obj.optionalString("expect", ctx)?.lowercase()
                if (expect != null && expect !in setOf("success", "failure")) {
                    throw FixtureParseException("$ctx: awaitAction.expect must be 'success' or 'failure', got '$expect'")
                }
                FixtureStep.AwaitAction(expect = expect, line = line)
            }
            "advanceTimeMs" -> {
                val num = obj.values["ms"] as? JsonValue.NumberValue
                    ?: throw FixtureParseException("$ctx: advanceTimeMs requires numeric 'ms'")
                val ms = num.raw.toLongOrNull()
                    ?: throw FixtureParseException("$ctx: invalid integer 'ms' = '${num.raw}'")
                if (ms < 0) throw FixtureParseException("$ctx: advanceTimeMs.ms must be >= 0")
                FixtureStep.AdvanceTimeMs(ms = ms, line = line)
            }
            "assertLifecycle" -> {
                val equals = obj.requiredString("equals", ctx)
                FixtureStep.AssertLifecycle(equals = equals, line = line)
            }
            "disconnect" -> FixtureStep.Disconnect(line)
            else -> throw FixtureParseException("$ctx: unknown fixture step op '$op'")
        }
    }

    private fun JsonValue.Object.requiredString(key: String, ctx: String): String {
        val raw = values[key] ?: throw FixtureParseException("$ctx: missing required '$key'")
        return (raw as? JsonValue.StringValue)?.value
            ?: throw FixtureParseException("$ctx: '$key' must be a string")
    }

    private fun JsonValue.Object.optionalString(key: String, ctx: String): String? {
        val raw = values[key] ?: return null
        if (raw is JsonValue.NullValue) return null
        return (raw as? JsonValue.StringValue)?.value
            ?: throw FixtureParseException("$ctx: '$key' must be a string")
    }

    private class IdentityHashMapWrapper {
        private val lines = java.util.IdentityHashMap<JsonValue, Int>()
        fun put(node: JsonValue, line: Int) {
            lines[node] = line
        }
        fun lineOf(node: JsonValue): Int? = lines[node]
    }

    private class Reader(
        private val text: String,
        private val fileName: String,
        private val lines: IdentityHashMapWrapper,
    ) {
        private var index = 0
        private var line = 1

        fun parseRoot(): JsonValue {
            skipWhitespaceAndComments()
            val value = readValue()
            skipWhitespaceAndComments()
            if (index < text.length) error("Unexpected trailing character '${text[index]}'")
            return value
        }

        private fun readValue(): JsonValue {
            skipWhitespaceAndComments()
            if (index >= text.length) error("Unexpected end of file")
            val startLine = line
            val value = when (val ch = text[index]) {
                '{' -> readObject()
                '[' -> readArray()
                '"', '\'' -> JsonValue.StringValue(readString())
                't', 'f' -> readBoolean()
                'n' -> readNull()
                '-', '+', in '0'..'9' -> readNumber()
                else -> error("Unexpected character '$ch'")
            }
            lines.put(value, startLine)
            return value
        }

        private fun readObject(): JsonValue.Object {
            index++ // '{'
            val map = linkedMapOf<String, JsonValue>()
            skipWhitespaceAndComments()
            if (peek() == '}') {
                index++
                return JsonValue.Object(map)
            }
            while (true) {
                skipWhitespaceAndComments()
                val key = when (peek()) {
                    '"', '\'' -> readString()
                    else -> readIdentifier()
                }
                skipWhitespaceAndComments()
                expect(':')
                val value = readValue()
                map[key] = value
                skipWhitespaceAndComments()
                when (peek()) {
                    ',' -> {
                        index++
                        skipWhitespaceAndComments()
                        if (peek() == '}') {
                            index++
                            return JsonValue.Object(map)
                        }
                    }
                    '}' -> {
                        index++
                        return JsonValue.Object(map)
                    }
                    else -> error("Expected ',' or '}' in object")
                }
            }
        }

        private fun readArray(): JsonValue.Array {
            index++ // '['
            val list = mutableListOf<JsonValue>()
            skipWhitespaceAndComments()
            if (peek() == ']') {
                index++
                return JsonValue.Array(list)
            }
            while (true) {
                list += readValue()
                skipWhitespaceAndComments()
                when (peek()) {
                    ',' -> {
                        index++
                        skipWhitespaceAndComments()
                        if (peek() == ']') {
                            index++
                            return JsonValue.Array(list)
                        }
                    }
                    ']' -> {
                        index++
                        return JsonValue.Array(list)
                    }
                    else -> error("Expected ',' or ']' in array")
                }
            }
        }

        private fun readString(): String {
            val quote = text[index++]
            val out = StringBuilder()
            while (index < text.length) {
                val ch = text[index++]
                if (ch == quote) return out.toString()
                if (ch == '\n') line++
                if (ch == '\\') {
                    if (index >= text.length) error("Unterminated escape sequence")
                    when (val esc = text[index++]) {
                        '"', '\'', '\\', '/' -> out.append(esc)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 > text.length) error("Incomplete \\u escape")
                            val code = text.substring(index, index + 4).toIntOrNull(16)
                                ?: error("Invalid \\u escape")
                            out.append(code.toChar())
                            index += 4
                        }
                        '\r' -> {
                            if (index < text.length && text[index] == '\n') index++
                            line++
                        }
                        '\n' -> line++
                        else -> out.append(esc)
                    }
                } else {
                    out.append(ch)
                }
            }
            error("Unterminated string literal")
        }

        private fun readIdentifier(): String {
            val start = index
            if (index >= text.length || (!text[index].isLetter() && text[index] != '_' && text[index] != '$')) {
                error("Expected object key")
            }
            while (index < text.length) {
                val ch = text[index]
                if (ch.isLetterOrDigit() || ch == '_' || ch == '$' || ch == '.') index++ else break
            }
            return text.substring(start, index)
        }

        private fun readBoolean(): JsonValue.BooleanValue {
            return if (text.startsWith("true", index) && !isIdentPart(index + 4)) {
                index += 4
                JsonValue.BooleanValue(true)
            } else if (text.startsWith("false", index) && !isIdentPart(index + 5)) {
                index += 5
                JsonValue.BooleanValue(false)
            } else {
                error("Invalid boolean literal")
            }
        }

        private fun readNull(): JsonValue.NullValue {
            if (text.startsWith("null", index) && !isIdentPart(index + 4)) {
                index += 4
                return JsonValue.NullValue
            }
            error("Invalid null literal")
        }

        private fun readNumber(): JsonValue.NumberValue {
            val start = index
            if (text[index] == '-' || text[index] == '+') index++
            if (index + 1 < text.length && text[index] == '0' && (text[index + 1] == 'x' || text[index + 1] == 'X')) {
                index += 2
                val hexStart = index
                while (index < text.length && text[index].isHexDigit()) index++
                if (index == hexStart) error("Invalid hex integer literal")
                val neg = text[start] == '-'
                val value = BigInteger(text.substring(hexStart, index), 16)
                return JsonValue.NumberValue((if (neg) value.negate() else value).toString())
            }
            while (index < text.length && text[index].isDigit()) index++
            if (index < text.length && text[index] == '.') {
                index++
                while (index < text.length && text[index].isDigit()) index++
            }
            if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
                index++
                if (index < text.length && (text[index] == '+' || text[index] == '-')) index++
                while (index < text.length && text[index].isDigit()) index++
            }
            val raw = text.substring(start, index).trimStart('+')
            if (raw.toDoubleOrNull() == null) error("Invalid number '$raw'")
            return JsonValue.NumberValue(raw)
        }

        private fun skipWhitespaceAndComments() {
            while (index < text.length) {
                val ch = text[index]
                when {
                    ch == '\n' -> {
                        line++
                        index++
                    }
                    ch.isWhitespace() -> index++
                    ch == '/' && index + 1 < text.length && text[index + 1] == '/' -> {
                        index += 2
                        while (index < text.length && text[index] != '\n') index++
                    }
                    ch == '/' && index + 1 < text.length && text[index + 1] == '*' -> {
                        index += 2
                        while (index + 1 < text.length && !(text[index] == '*' && text[index + 1] == '/')) {
                            if (text[index] == '\n') line++
                            index++
                        }
                        if (index + 1 >= text.length) error("Unterminated block comment")
                        index += 2
                    }
                    else -> return
                }
            }
        }

        private fun peek(): Char = if (index < text.length) text[index] else error("Unexpected end of file")

        private fun expect(expected: Char) {
            if (index >= text.length || text[index] != expected) error("Expected '$expected'")
            index++
        }

        private fun isIdentPart(pos: Int): Boolean =
            pos < text.length && (text[pos].isLetterOrDigit() || text[pos] == '_')

        private fun Char.isHexDigit(): Boolean =
            this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

        private fun error(msg: String): Nothing =
            throw FixtureParseException("$fileName:$line: $msg")
    }
}
