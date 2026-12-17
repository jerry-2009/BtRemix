package com.Fusion.Btremix.definition.fixture

import com.Fusion.Btremix.definition.json.JsonValue

enum class FixtureTransport {
    GATT,
    RFCOMM,
    L2CAP,
    DUAL,
    ;

    companion object {
        fun parse(raw: String): FixtureTransport = when (raw.trim().lowercase()) {
            "gatt" -> GATT
            "rfcomm" -> RFCOMM
            "l2cap" -> L2CAP
            "dual" -> DUAL
            else -> throw IllegalArgumentException("Unsupported fixture transport '$raw' (expected gatt, rfcomm, l2cap, dual)")
        }
    }
}

/**
 * Byte sequence pattern where `null` represents a single-byte wildcard (`??`).
 */
data class HexPattern(
    val raw: String,
    val bytes: List<Int?>,
) {
    val size: Int get() = bytes.size

    fun matches(actual: ByteArray): Boolean {
        if (actual.size != bytes.size) return false
        for (i in bytes.indices) {
            val expected = bytes[i] ?: continue
            if ((actual[i].toInt() and 0xff) != expected) return false
        }
        return true
    }

    fun formatExpected(): String =
        bytes.joinToString(" ") { b -> b?.let { "%02X".format(it) } ?: "??" }

    companion object {
        fun parse(raw: String): HexPattern {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return HexPattern(raw, emptyList())
            val hasSeparators = trimmed.any { it.isWhitespace() || it == ',' || it == ':' || it == '-' }
            val tokens = if (hasSeparators) {
                trimmed.split(Regex("[\\s,:-]+")).filter { it.isNotEmpty() }
            } else {
                require(trimmed.length % 2 == 0) {
                    "Continuous hex string '$raw' must have an even number of characters"
                }
                trimmed.chunked(2)
            }
            val parsed = tokens.map { token ->
                val clean = if (token.startsWith("0x", ignoreCase = true) && token.length == 4) {
                    token.substring(2)
                } else {
                    token
                }
                if (clean == "??") {
                    null
                } else {
                    require(clean.length == 2) {
                        "Invalid hex byte token '$token' in '$raw' (expected 2 hex digits or '??')"
                    }
                    clean.toIntOrNull(16)
                        ?: throw IllegalArgumentException("Invalid hex byte token '$token' in '$raw'")
                }
            }
            return HexPattern(raw, parsed)
        }

        fun parseConcreteBytes(raw: String): ByteArray {
            val pattern = parse(raw)
            require(pattern.bytes.none { it == null }) {
                "Wildcard '??' is not allowed in RX byte payload: '$raw'"
            }
            return ByteArray(pattern.bytes.size) { idx -> pattern.bytes[idx]!!.toByte() }
        }
    }
}

sealed interface FixtureStep {
    val line: Int?

    data class Connect(override val line: Int? = null) : FixtureStep

    data class AwaitReady(
        val expect: String = "ready",
        override val line: Int? = null,
    ) : FixtureStep

    data class AssertTx(
        val channel: String = "default",
        val hex: HexPattern,
        override val line: Int? = null,
    ) : FixtureStep

    data class AssertNoTx(
        val channel: String = "default",
        override val line: Int? = null,
    ) : FixtureStep

    data class Rx(
        val channel: String = "default",
        val chunks: List<ByteArray>,
        override val line: Int? = null,
    ) : FixtureStep

    data class AssertState(
        val key: String,
        val equals: JsonValue,
        override val line: Int? = null,
    ) : FixtureStep

    data class Action(
        val id: String,
        val params: Map<String, JsonValue> = emptyMap(),
        val expect: String = "success",
        override val line: Int? = null,
    ) : FixtureStep

    data class AwaitAction(
        val expect: String? = null,
        override val line: Int? = null,
    ) : FixtureStep

    data class AdvanceTimeMs(
        val ms: Long,
        override val line: Int? = null,
    ) : FixtureStep

    data class AssertLifecycle(
        val equals: String,
        override val line: Int? = null,
    ) : FixtureStep

    data class Disconnect(override val line: Int? = null) : FixtureStep
}

data class FixtureCase(
    val name: String,
    val steps: List<FixtureStep>,
)

data class FixtureSuite(
    val name: String,
    val transport: FixtureTransport? = null,
    val deviceName: String? = null,
    val cases: List<FixtureCase>,
)

data class FixtureStepFailure(
    val caseName: String,
    val stepIndex: Int,
    val opName: String,
    val message: String,
    val detail: String? = null,
)

data class FixtureCaseResult(
    val name: String,
    val passed: Boolean,
    val stepsExecuted: Int,
    val failure: FixtureStepFailure? = null,
)

data class FixtureReport(
    val suiteName: String,
    val cases: List<FixtureCaseResult>,
) {
    val allPassed: Boolean get() = cases.all { it.passed }
    val passedCount: Int get() = cases.count { it.passed }
    val totalCount: Int get() = cases.size

    fun formatSummary(): String = buildString {
        appendLine("Fixture suite: $suiteName ($passedCount/$totalCount passed)")
        cases.forEach { result ->
            if (result.passed) {
                appendLine("  PASS  ${result.name} (${result.stepsExecuted} steps)")
            } else {
                val f = result.failure!!
                appendLine("  FAIL  ${result.name} at step #${f.stepIndex} (${f.opName}): ${f.message}")
                if (!f.detail.isNullOrBlank()) {
                    f.detail.lines().forEach { line -> appendLine("        $line") }
                }
            }
        }
    }
}

object FixtureDiffFormatter {
    fun formatByteDiff(expected: HexPattern, actual: ByteArray): String {
        val expTokens = expected.bytes.map { b -> b?.let { "%02X".format(it) } ?: "??" }
        val actTokens = actual.map { b -> "%02X".format(b.toInt() and 0xff) }
        val maxLen = maxOf(expTokens.size, actTokens.size)
        val expPadded = (0 until maxLen).map { idx -> expTokens.getOrElse(idx) { "--" } }
        val actPadded = (0 until maxLen).map { idx -> actTokens.getOrElse(idx) { "--" } }
        val markers = (0 until maxLen).map { idx ->
            val exp = expected.bytes.getOrNull(idx)
            val act = actual.getOrNull(idx)?.let { it.toInt() and 0xff }
            when {
                idx >= expected.bytes.size || idx >= actual.size -> "^^"
                exp == null -> "  "
                exp != act -> "^^"
                else -> "  "
            }
        }
        return buildString {
            appendLine("expected (${expected.size}B): ${expPadded.joinToString(" ")}")
            appendLine("actual   (${actual.size}B): ${actPadded.joinToString(" ")}")
            append("diff          : ${markers.joinToString(" ")}")
        }
    }
}
