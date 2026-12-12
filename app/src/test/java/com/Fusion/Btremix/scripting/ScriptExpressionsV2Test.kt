package com.Fusion.Btremix.scripting

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.api.TlvLayoutSpec
import com.Fusion.Btremix.protocol.api.TlvLengthScope
import com.Fusion.Btremix.protocol.api.TlvOrder
import com.Fusion.Btremix.scripting.api.ExpressionLookupContext
import com.Fusion.Btremix.scripting.api.ScriptCodec
import com.Fusion.Btremix.scripting.api.ScriptEvaluationException
import com.Fusion.Btremix.scripting.api.evaluateScriptExpression
import com.Fusion.Btremix.scripting.api.evaluateScriptExpressionSync
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptExpressionsV2Test {
    private val lookup = object : ExpressionLookupContext {
        override fun tlvLayout(name: String): TlvLayoutSpec? = when (name) {
            "rcspLtv" -> TlvLayoutSpec(order = TlvOrder.LTV, lengthScope = TlvLengthScope.TYPE_AND_VALUE)
            else -> null
        }

        override fun decodeEnum(enumName: String, code: Int): String? =
            if (enumName == "ancMode") mapOf(0 to "off", 1 to "anc", 2 to "transparency")[code] else null

        override fun encodeEnum(enumName: String, key: String): Int? =
            if (enumName == "ancMode") mapOf("off" to 0, "anc" to 1, "transparency" to 2)[key] else null
    }

    @Test
    fun readIntAndSlice_supportSignedAndMultiByteEndianness(): Unit = runBlocking {
        val raw = byteArrayOf(
            0xFE.toByte(), // i8 = -2
            0x34, 0x12, // u16le = 0x1234, i16le = 0x1234
            0x80.toByte(), 0x00, // u16be = 32768, i16be = -32768
            0x01, 0x00, 0x00, 0x80.toByte(), // u32le = 0x80000001
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), // i32be = -1
        )
        assertEquals(StateValue.IntValue(-2), eval("""{"i8":[{"var":"raw"},0]}""", raw))
        assertEquals(StateValue.IntValue(0x1234), eval("""{"u16le":[{"var":"raw"},1]}""", raw))
        assertEquals(StateValue.IntValue(32768), eval("""{"u16be":[{"var":"raw"},3]}""", raw))
        assertEquals(StateValue.IntValue(-32768), eval("""{"i16be":[{"var":"raw"},3]}""", raw))
        assertEquals(StateValue.LongValue(0x80000001L), eval("""{"u32le":[{"var":"raw"},5]}""", raw))
        assertEquals(StateValue.IntValue(-1), eval("""{"i32be":[{"var":"raw"},9]}""", raw))
        val sliced = eval("""{"slice":[{"var":"raw"},1,3]}""", raw) as StateValue.BytesValue
        assertArrayEquals(byteArrayOf(0x34, 0x12, 0x80.toByte()), sliced.value)
    }

    @Test
    fun bitwiseShiftsLogicComparisonsAndSafeArithmetic(): Unit = runBlocking {
        val raw = byteArrayOf(0xAB.toByte(), 20)
        assertEquals(StateValue.IntValue(0x0A), eval("""{"shr":[{"at":[{"var":"raw"},0]},4]}""", raw))
        assertEquals(StateValue.IntValue(0xB0), eval("""{"bitAnd":[{"shl":[{"at":[{"var":"raw"},0]},4]},255]}""", raw))
        assertEquals(StateValue.IntValue(0xFF), eval("""{"bitOr":[240,15]}""", raw))
        assertEquals(StateValue.IntValue(0x0F), eval("""{"bitXor":[255,240]}""", raw))
        assertEquals(StateValue.IntValue(0xFF), eval("""{"bitAnd":[{"bitNot":0},255]}""", raw))
        assertEquals(StateValue.IntValue(50), eval("""{"mul":[{"sub":[{"at":[{"var":"raw"},1]},10]},5]}""", raw))
        assertEquals(StateValue.BooleanValue(true), eval("""{"and":[{"ne":[{"at":[{"var":"raw"},0]},255]},{"ge":[{"at":[{"var":"raw"},1]},10]}]}""", raw))
        assertEquals(StateValue.BooleanValue(false), eval("""{"not":{"eq":[{"at":[{"var":"raw"},1]},20]}}""", raw))

        // Short-circuit: missing state on RHS is never evaluated when LHS already short-circuits
        assertEquals(
            StateValue.BooleanValue(false),
            eval("""{"and":[false,{"state":"missing"}]}""", raw),
        )
        assertEquals(
            StateValue.BooleanValue(true),
            eval("""{"or":[true,{"state":"missing"}]}""", raw),
        )

        // Overflow and division by zero fail deterministically
        assertThrows(ScriptEvaluationException::class.java) {
            runBlocking { eval("""{"div":[10,0]}""", raw) }
        }
        assertThrows(ScriptEvaluationException::class.java) {
            runBlocking { eval("""{"add":[2147483647,1]}""", raw) }
        }
        assertThrows(ScriptEvaluationException::class.java) {
            runBlocking { eval("""{"shr":[16,32]}""", raw) }
        }
    }

    @Test
    fun argOrFieldTlvAndBidirectionalEnumOperators(): Unit = runBlocking {
        val msg = StateValue.MapValue(
            mapOf("mode" to StateValue.IntValue(2), "leftRaw" to StateValue.IntValue(85)),
        )
        // Empty args falls back to state; present args override state
        assertEquals(
            StateValue.StringValue("anc"),
            eval(
                """{"argOr":["mode",{"state":"ancMode"}]}""",
                vars = emptyMap(),
                states = mapOf("ancMode" to StateValue.StringValue("anc")),
            ),
        )
        assertEquals(
            StateValue.StringValue("off"),
            eval(
                """{"argOr":["mode",{"state":"ancMode"}]}""",
                args = mapOf("mode" to StateValue.StringValue("off")),
                states = mapOf("ancMode" to StateValue.StringValue("anc")),
            ),
        )
        assertEquals(
            StateValue.StringValue("transparency"),
            eval("""{"decodeEnum":["ancMode",{"field":[{"var":"msg"},"mode"]}]}""", vars = mapOf("msg" to msg)),
        )
        assertEquals(
            StateValue.IntValue(1),
            eval("""{"encodeEnum":["ancMode",{"arg":"v"}]}""", args = mapOf("v" to StateValue.StringValue("anc"))),
        )
        val tlvPayload = byteArrayOf(0x04, 0x07, 80, 75, 100)
        assertEquals(
            StateValue.BooleanValue(true),
            eval("""{"tlvHas":[{"var":"raw"},"rcspLtv",7]}""", raw = tlvPayload),
        )
        assertEquals(
            StateValue.IntValue(75),
            eval("""{"at":[{"tlvGet":[{"var":"raw"},"rcspLtv",7]},1]}""", raw = tlvPayload),
        )
    }

    @Test
    fun mapping_isTypedInRuntimeApi2_andPreservesStringFallbackInRuntimeApi1(): Unit = runBlocking {
        val expr = ScriptCodec.parseExpression(
            JsonParser.parse("""{"map":{"value":{"arg":"on"},"table":{"true":17,"false":0},"default":-1}}"""),
            "test",
        )
        assertEquals(
            StateValue.IntValue(17),
            evaluateScriptExpression(expr, mapOf("on" to StateValue.BooleanValue(true)), emptyMap(), runtimeApi = 2),
        )
        val noDefaultExpr = ScriptCodec.parseExpression(
            JsonParser.parse("""{"map":{"value":{"arg":"code"},"table":{"1":100}}}"""),
            "test",
        )
        assertThrows(ScriptEvaluationException::class.java) {
            runBlocking {
                evaluateScriptExpression(noDefaultExpr, mapOf("code" to StateValue.IntValue(99)), emptyMap(), runtimeApi = 2)
            }
        }
        // runtimeApi = 1 compatibility: returns StringValue key
        val v1Expr = ScriptCodec.parseExpression(
            JsonParser.parse("""{"map":{"value":{"arg":"code"},"table":{"1":"one"}}}"""),
            "test",
        )
        assertEquals(
            StateValue.StringValue("99"),
            evaluateScriptExpression(v1Expr, mapOf("code" to StateValue.IntValue(99)), emptyMap(), runtimeApi = 1),
        )
    }

    @Test
    fun syncEvaluatorAndEvalBudget_andValidatorRejectsV2ExpressionInRuntimeApi1() {
        val expr = ScriptCodec.parseExpression(
            JsonParser.parse("""{"and":[{"state":"cap.wind"},{"ne":[{"state":"ancMode"},"off"]}]}"""),
            "gate",
        )
        val result = evaluateScriptExpressionSync(
            expression = expr,
            snapshotStates = mapOf(
                "cap.wind" to StateValue.BooleanValue(true),
                "ancMode" to StateValue.StringValue("anc"),
            ),
            lookupContext = lookup,
        )
        assertEquals(StateValue.BooleanValue(true), result)

        assertThrows(ScriptEvaluationException::class.java) {
            evaluateScriptExpressionSync(expr, mapOf("cap.wind" to StateValue.BooleanValue(true)), evalBudget = 1)
        }

        // runtimeApi = 1 must reject v2 expressions at definition validation time
        val invalidDef = """
            {
              "manifest": {
                "id": "test.v1expr",
                "displayName": "Test",
                "version": "1.0.0",
                "schemaVersion": 5,
                "runtimeApi": 1,
                "matchers": [{"type": "nameExact", "value": "Test"}]
              },
              "states": {
                "flag": {
                  "type": "boolean",
                  "notify": {
                    "service": "00001800-0000-1000-8000-00805f9b34fb",
                    "characteristic": "00002a00-0000-1000-8000-00805f9b34fb",
                    "decode": {"ne": [{"at": [{"var": "raw"}, 0]}, 0]}
                  }
                }
              }
            }
        """.trimIndent()
        val parsed = DefinitionJsonCodec.decode(invalidDef, validate = false)
        val errors = com.Fusion.Btremix.definition.validator.DefinitionValidator.validate(parsed)
        assertTrue(errors.any { it.path == "states.flag.notify.decode" && it.message.contains("runtimeApi 2") })
    }

    private suspend fun eval(
        json: String,
        raw: ByteArray = byteArrayOf(),
        args: Map<String, StateValue> = emptyMap(),
        vars: Map<String, StateValue> = mapOf("raw" to StateValue.BytesValue(raw)),
        states: Map<String, StateValue> = emptyMap(),
    ): StateValue = evaluateScriptExpression(
        expression = ScriptCodec.parseExpression(JsonParser.parse(json), "test"),
        args = args,
        variables = vars,
        getState = { key -> states[key] },
        lookupContext = lookup,
        runtimeApi = 2,
    )
}
