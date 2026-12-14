package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.json.JsonValue
import java.math.BigInteger

/**
 * Pure-Kotlin JSON5 parser producing [JsonValue] trees for `:tools:btxc`.
 *
 * Supports `//` and `/* ... */` comments, trailing commas, unquoted identifier keys,
 * single-quoted and double-quoted strings, and `0x`/`0X` hex integer literals.
 */
object Json5Parser {
    fun parse(
        text: String,
        fileName: String = "<input>",
        spans: MutableMap<JsonValue, SourceSpan>? = null,
    ): JsonValue {
        val reader = Reader(text, fileName, spans)
        reader.skipWhitespaceAndComments()
        val value = reader.readValue()
        reader.skipWhitespaceAndComments()
        if (!reader.eof()) {
            reader.error("Unexpected trailing content '${reader.peek()}'")
        }
        return value
    }

    private class Reader(
        private val text: String,
        private val fileName: String,
        private val spans: MutableMap<JsonValue, SourceSpan>?,
    ) {
        private var index = 0
        private var line = 1
        private var column = 1

        fun eof(): Boolean = index >= text.length

        fun peek(offset: Int = 0): Char = text[index + offset]

        fun has(count: Int = 1): Boolean = index + count <= text.length

        fun span(): SourceSpan = SourceSpan(fileName, line, column)

        fun error(message: String, at: SourceSpan = span()): Nothing =
            throw BtxcException(message, at)

        private fun advance(): Char {
            val ch = text[index++]
            if (ch == '\n') {
                line++
                column = 1
            } else {
                column++
            }
            return ch
        }

        fun skipWhitespaceAndComments() {
            while (!eof()) {
                val ch = peek()
                when {
                    isJson5Whitespace(ch) -> advance()
                    ch == '/' && has(2) && peek(1) == '/' -> {
                        advance()
                        advance()
                        while (!eof() && peek() != '\n' && peek() != '\r') {
                            advance()
                        }
                    }
                    ch == '/' && has(2) && peek(1) == '*' -> {
                        val commentStart = span()
                        advance()
                        advance()
                        var closed = false
                        while (!eof()) {
                            if (peek() == '*' && has(2) && peek(1) == '/') {
                                advance()
                                advance()
                                closed = true
                                break
                            }
                            advance()
                        }
                        if (!closed) {
                            error("Unterminated block comment", commentStart)
                        }
                    }
                    else -> return
                }
            }
        }

        fun readValue(): JsonValue {
            skipWhitespaceAndComments()
            if (eof()) error("Unexpected end of input")
            val start = span()
            return when (val ch = peek()) {
                '{' -> readObject()
                '[' -> readArray()
                '"', '\'' -> JsonValue.StringValue(readString())
                't' -> {
                    expectKeyword("true")
                    JsonValue.BooleanValue(true)
                }
                'f' -> {
                    expectKeyword("false")
                    JsonValue.BooleanValue(false)
                }
                'n' -> {
                    expectKeyword("null")
                    JsonValue.NullValue
                }
                '+', '-', '.' -> readNumber()
                in '0'..'9' -> readNumber()
                else -> error("Unexpected character '$ch'")
            }.also { spans?.put(it, start) }
        }

        private fun readObject(): JsonValue.Object {
            advance() // '{'
            val entries = linkedMapOf<String, JsonValue>()
            skipWhitespaceAndComments()
            while (!eof() && peek() != '}') {
                val keySpan = span()
                val key = when (peek()) {
                    '"', '\'' -> readString()
                    else -> readIdentifierKey()
                }
                if (key in entries) {
                    error("Duplicate object key '$key'", keySpan)
                }
                skipWhitespaceAndComments()
                if (eof() || peek() != ':') {
                    error("Expected ':' after object key '$key'")
                }
                advance()
                val value = readValue()
                entries[key] = value
                skipWhitespaceAndComments()
                if (eof()) error("Unterminated object")
                when (peek()) {
                    ',' -> {
                        advance()
                        skipWhitespaceAndComments()
                    }
                    '}' -> Unit
                    else -> error("Expected ',' or '}' in object, found '${peek()}'")
                }
            }
            if (eof() || peek() != '}') error("Unterminated object")
            advance()
            return JsonValue.Object(entries)
        }

        private fun readArray(): JsonValue.Array {
            advance() // '['
            val items = mutableListOf<JsonValue>()
            skipWhitespaceAndComments()
            while (!eof() && peek() != ']') {
                items += readValue()
                skipWhitespaceAndComments()
                if (eof()) error("Unterminated array")
                when (peek()) {
                    ',' -> {
                        advance()
                        skipWhitespaceAndComments()
                    }
                    ']' -> Unit
                    else -> error("Expected ',' or ']' in array, found '${peek()}'")
                }
            }
            if (eof() || peek() != ']') error("Unterminated array")
            advance()
            return JsonValue.Array(items)
        }

        private fun readIdentifierKey(): String {
            val startSpan = span()
            if (eof() || !isIdentifierStart(peek())) {
                error("Expected object key", startSpan)
            }
            val sb = StringBuilder()
            while (!eof() && isIdentifierPart(peek())) {
                sb.append(advance())
            }
            return sb.toString()
        }

        private fun readString(): String {
            val quote = advance()
            val startSpan = span()
            val sb = StringBuilder()
            while (!eof()) {
                val ch = advance()
                when {
                    ch == quote -> return sb.toString()
                    ch == '\\' -> {
                        if (eof()) error("Unterminated escape sequence in string", startSpan)
                        when (val esc = advance()) {
                            '"', '\'', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'v' -> sb.append('\u000B')
                            '0' -> {
                                if (!eof() && peek() in '0'..'9') {
                                    error("Octal escape sequences are not allowed in JSON5")
                                }
                                sb.append('\u0000')
                            }
                            '\r' -> {
                                if (!eof() && peek() == '\n') advance()
                            }
                            '\n', '\u2028', '\u2029' -> Unit // line continuation
                            'x' -> sb.append(readHexEscape(2))
                            'u' -> sb.append(readHexEscape(4))
                            in '1'..'9' -> error("Octal/decimal escape '\\$esc' is not allowed")
                            else -> sb.append(esc)
                        }
                    }
                    ch == '\n' || ch == '\r' -> error("Unescaped newline in string", startSpan)
                    ch.code < 0x20 -> error("Unescaped control character 0x${ch.code.toString(16)} in string")
                    else -> sb.append(ch)
                }
            }
            error("Unterminated string literal", startSpan)
        }

        private fun readHexEscape(digits: Int): Char {
            val hexSpan = span()
            var code = 0
            repeat(digits) {
                if (eof()) error("Incomplete hex escape", hexSpan)
                val d = Character.digit(advance(), 16)
                if (d < 0) error("Invalid hex digit in escape", hexSpan)
                code = (code shl 4) or d
            }
            return code.toChar()
        }

        private fun expectKeyword(keyword: String) {
            val kwSpan = span()
            for (expected in keyword) {
                if (eof() || advance() != expected) {
                    error("Expected '$keyword'", kwSpan)
                }
            }
        }

        private fun readNumber(): JsonValue.NumberValue {
            val startSpan = span()
            var sign = 1
            if (peek() == '+' || peek() == '-') {
                if (advance() == '-') sign = -1
            }
            if (eof()) error("Invalid number literal", startSpan)

            if (peek() == '0' && has(2) && (peek(1) == 'x' || peek(1) == 'X')) {
                advance()
                advance()
                val digits = StringBuilder()
                while (!eof() && isHexDigit(peek())) {
                    digits.append(advance())
                }
                if (digits.isEmpty()) error("Hex literal requires at least one digit", startSpan)
                if (!eof() && isIdentifierPart(peek())) {
                    error("Unexpected character '${peek()}' after hex literal", startSpan)
                }
                val value = BigInteger(digits.toString(), 16)
                val normalized = if (sign < 0 && value != BigInteger.ZERO) "-$value" else value.toString()
                return JsonValue.NumberValue(normalized)
            }

            val intPart = StringBuilder()
            while (!eof() && peek() in '0'..'9') {
                intPart.append(advance())
            }
            var hasFraction = false
            val fracPart = StringBuilder()
            if (!eof() && peek() == '.') {
                hasFraction = true
                advance()
                while (!eof() && peek() in '0'..'9') {
                    fracPart.append(advance())
                }
            }
            if (intPart.isEmpty() && (!hasFraction || fracPart.isEmpty())) {
                error("Invalid number literal", startSpan)
            }
            val expPart = StringBuilder()
            if (!eof() && (peek() == 'e' || peek() == 'E')) {
                expPart.append(advance())
                if (!eof() && (peek() == '+' || peek() == '-')) {
                    expPart.append(advance())
                }
                val expDigitsStart = expPart.length
                while (!eof() && peek() in '0'..'9') {
                    expPart.append(advance())
                }
                if (expPart.length == expDigitsStart) {
                    error("Exponent requires digits", startSpan)
                }
            }
            val normalizedInt = if (intPart.isEmpty()) "0" else intPart.toString()
            val normalizedFrac = if (hasFraction) {
                "." + if (fracPart.isEmpty()) "0" else fracPart.toString()
            } else {
                ""
            }
            val prefix = if (sign < 0) "-" else ""
            return JsonValue.NumberValue("$prefix$normalizedInt$normalizedFrac$expPart")
        }

        private fun isJson5Whitespace(ch: Char): Boolean =
            ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n' ||
                ch == '\u000B' || ch == '\u000C' || ch == '\u00A0' ||
                ch == '\uFEFF' || ch.category == CharCategory.SPACE_SEPARATOR

        private fun isIdentifierStart(ch: Char): Boolean =
            ch == '$' || ch == '_' || ch.isLetter()

        private fun isIdentifierPart(ch: Char): Boolean =
            isIdentifierStart(ch) || ch.isDigit()

        private fun isHexDigit(ch: Char): Boolean =
            ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
    }
}
