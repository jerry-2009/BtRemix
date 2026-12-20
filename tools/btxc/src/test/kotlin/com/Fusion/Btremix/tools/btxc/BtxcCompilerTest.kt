package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.vendor.testbed.ReferenceChallengeExtension
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BtxcCompilerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun json5Parser_supportsCommentsTrailingCommasUnquotedKeysSingleQuotesAndHex() {
        val parsed = Json5Parser.parse(
            """
            // leading comment
            {
              /* block comment */
              unquoted_key: 'hello\nworld',
              hexByte: 0xEF,
              negHex: -0x10,
              leadingDot: .5,
              trailingDot: 5.,
              plusNum: +42,
              arr: [1, 2, 0x0A,],
            }
            """.trimIndent(),
            fileName = "test.json5",
        ) as JsonValue.Object

        assertEquals(JsonValue.StringValue("hello\nworld"), parsed.values["unquoted_key"])
        assertEquals(JsonValue.NumberValue("239"), parsed.values["hexByte"])
        assertEquals(JsonValue.NumberValue("-16"), parsed.values["negHex"])
        assertEquals(JsonValue.NumberValue("0.5"), parsed.values["leadingDot"])
        assertEquals(JsonValue.NumberValue("5.0"), parsed.values["trailingDot"])
        assertEquals(JsonValue.NumberValue("42"), parsed.values["plusNum"])
        val arr = parsed.values["arr"] as JsonValue.Array
        assertEquals(3, arr.values.size)
        assertEquals(JsonValue.NumberValue("10"), arr.values[2])
    }

    @Test
    fun json5Parser_reportsAccurateLineAndColumnOnSyntaxError() {
        val failure = runCatching {
            Json5Parser.parse("{\n  ok: 1,\n  bad: [1, 2,,]\n}", "sample.json5")
        }.exceptionOrNull() as? BtxcException
        val span = failure?.span
        assertEquals("sample.json5", span?.file)
        assertEquals(3, span?.line)
    }

    @Test
    fun templateExpander_supportsExtendsMixinsParamsDirectives_andDetectsCycles() {
        val dir = tempFolder.newFolder("tpl").toPath()
        Files.writeString(
            dir.resolve("base.btdsl.json5"),
            """
            {
              ${'$'}params: { timeout: 1000, tag: "base" },
              name: "device-${'$'}{tag}",
              timeoutMs: "${'$'}timeout",
              items: ["a", "b", "c"],
              nested: { keep: true, overrideMe: 1 },
            }
            """.trimIndent(),
        )
        Files.writeString(
            dir.resolve("mixin.btdsl.json5"),
            """
            {
              items: { ${'$'}remove: ["b"], ${'$'}append: ["d"] },
              nested: { fromMixin: 2 },
            }
            """.trimIndent(),
        )
        val child = dir.resolve("child.btdsl.json5")
        Files.writeString(
            child,
            """
            {
              ${'$'}extends: "base.btdsl.json5",
              ${'$'}mixins: ["mixin.btdsl.json5"],
              ${'$'}params: { timeout: 2500 },
              items: { ${'$'}prepend: ["start"] },
              nested: { overrideMe: 99 },
            }
            """.trimIndent(),
        )

        val expanded = TemplateExpander.expandFile(child)
        assertFalse("\$extends" in expanded.values)
        assertFalse("\$mixins" in expanded.values)
        assertFalse("\$params" in expanded.values)
        assertEquals(JsonValue.StringValue("device-base"), expanded.values["name"])
        assertEquals(JsonValue.NumberValue("2500"), expanded.values["timeoutMs"])
        val items = (expanded.values["items"] as JsonValue.Array).values.map { (it as JsonValue.StringValue).value }
        assertEquals(listOf("start", "a", "c", "d"), items)
        val nested = expanded.values["nested"] as JsonValue.Object
        assertEquals(JsonValue.BooleanValue(true), nested.values["keep"])
        assertEquals(JsonValue.NumberValue("2"), nested.values["fromMixin"])
        assertEquals(JsonValue.NumberValue("99"), nested.values["overrideMe"])

        val cycleA = dir.resolve("cycleA.btdsl.json5")
        val cycleB = dir.resolve("cycleB.btdsl.json5")
        Files.writeString(cycleA, "{ \$extends: 'cycleB.btdsl.json5' }")
        Files.writeString(cycleB, "{ \$extends: 'cycleA.btdsl.json5' }")
        val cycleErr = runCatching { TemplateExpander.expandFile(cycleA) }.exceptionOrNull()
        assertTrue(cycleErr is BtxcException)
        assertTrue(cycleErr!!.message!!.contains("Cyclic template inheritance"))
    }

    @Test
    fun exprCompiler_lowersOperators_andRejectsStaticDepthBudget() {
        val expr = ExprCompiler.compileExpression(
            "((raw[2] & 0x7f) + 1) >= 10 && !state.muted ? decodeEnum('mode', raw[3]) : 'muted'",
            path = "test",
        )
        assertTrue(expr is JsonValue.Object)

        val deeplyNested = "(".repeat(20) + "raw[0]" + ")".repeat(20) // balanced parens don't nest AST; test real nested ternary
        val nestedTernary = (1..10).fold("1") { acc, i -> "raw[$i] == 1 ? ($acc) : 0" }
        val depthErr = runCatching { ExprCompiler.compileExpression(nestedTernary, path = "deep") }.exceptionOrNull()
        assertTrue(depthErr is BtxcException)
        assertTrue(depthErr!!.message!!.contains("nesting exceeds"))
        ExprCompiler.compileExpression(deeplyNested, path = "parens")
    }

    @Test
    fun btxcCompiler_compilesAllFourSamples_deterministically_withZeroWarnings() {
        val samplesRoot = findSamplesDir()
        val v6Samples = listOf(
            samplesRoot.resolve("lab.multifeature/device.btdsl.json5"),
            samplesRoot.resolve("xiaomi.redmi_buds6/device.btdsl.json5"),
            samplesRoot.resolve("sony.wf1000xm3/device.btdsl.json5"),
        )
        val mmaSample = samplesRoot.resolve("xiaomi.mma/device.btdsl.json5")
        val compiler = BtxcCompiler()
        val validator = DevicePackageValidator(
            ProtocolExtensionRegistry(listOf(ReferenceChallengeExtension())),
        )

        v6Samples.forEach { file ->
            val first = compiler.compile(file, targetSchema = DefinitionSchema.VERSION_V6)
            val second = compiler.compile(file, targetSchema = DefinitionSchema.VERSION_V6)
            assertEquals(emptyList<String>(), first.warnings)
            assertEquals(DefinitionSchema.VERSION_V6, first.schemaVersion)
            assertArrayEquals(first.dcpkgBytes, second.dcpkgBytes)
            assertEquals(sha256Hex(first.dcpkgBytes), sha256Hex(second.dcpkgBytes))

            val pkg = validator.validate(DevicePackageReader().read(first.dcpkgBytes))
            assertEquals(first.packageId, pkg.primaryDevice.definition.manifest.id)
        }

        val mmaFirst = compiler.compile(mmaSample, targetSchema = DefinitionSchema.VERSION_V7)
        val mmaSecond = compiler.compile(mmaSample, targetSchema = DefinitionSchema.VERSION_V7)
        assertEquals(emptyList<String>(), mmaFirst.warnings)
        assertEquals(DefinitionSchema.VERSION_V7, mmaFirst.schemaVersion)
        assertArrayEquals(mmaFirst.dcpkgBytes, mmaSecond.dcpkgBytes)
        assertEquals(sha256Hex(mmaFirst.dcpkgBytes), sha256Hex(mmaSecond.dcpkgBytes))
        val mmaPkg = validator.validate(DevicePackageReader().read(mmaFirst.dcpkgBytes))
        assertEquals("xiaomi.mma", mmaPkg.primaryDevice.definition.manifest.id)
        assertEquals(1, mmaPkg.packageFormat)
        assertEquals("xiaomi.mma.driver", mmaPkg.primaryDevice.definition.driverRef?.id)

        val mmaDriverSample = samplesRoot.resolve("drivers/xiaomi.mma.driver/driver.btdsl.json5")
        if (Files.isRegularFile(mmaDriverSample)) {
            val drvCompiler = DriverPackCompiler()
            val drvFirst = drvCompiler.compile(mmaDriverSample)
            val drvSecond = drvCompiler.compile(mmaDriverSample)
            assertArrayEquals(drvFirst.drpkgBytes, drvSecond.drpkgBytes)
            assertEquals("xiaomi.mma.driver", drvFirst.driverId)
        }
    }

    @Test
    fun autoLayout_roundTripPreservesSourceAndExplicitEmptyPanel() {
        val file = tempFolder.newFile("auto.btdsl.json5").toPath()
        Files.writeString(
            file,
            """
            {
              manifest: {
                id: "test.auto", displayName: "Test", version: "1",
                matchers: [{ type: "nameExact", value: "Test" }]
              },
              states: { "battery.left": { type: "integer" } },
              ui: { mode: "auto" },
              melody: { support: { name: "Test" }, panel: { hideSections: [] } }
            }
            """.trimIndent(),
        )
        val compiled = BtxcCompiler().compile(file, targetSchema = 6, failOnWarnings = true)
        val pack = DevicePackageValidator().validate(DevicePackageReader().read(compiled.dcpkgBytes))
        val definition = pack.primaryDevice.definition
        assertEquals("AUTO", definition.ui.mode?.name)
        assertTrue(definition.ui.children.isEmpty())
        assertEquals("std.battery", definition.effectiveUi.children.single().id)
        assertTrue(requireNotNull(definition.effectiveMelody).panel.hideSections.isEmpty())
        assertFalse(compiled.definitionJson.contains("std.battery"))
        assertFalse(compiled.definitionJson.contains("bindings"))
    }

    @Test
    fun btxcCompiler_supportsTargetSchema5_andRejectsIncompatibleRuntimeApi2() {
        val dir = tempFolder.newFolder("compat").toPath()
        val v5Compatible = dir.resolve("compat.btdsl.json5")
        Files.writeString(
            v5Compatible,
            """
            {
              manifest: {
                id: "lab.compat",
                displayName: "Compat",
                version: "1.0.0",
                schemaVersion: 6,
                runtimeApi: 1,
                matchers: [{ type: "nameExact", value: "Compat" }],
              },
              protocol: {
                transport: {
                  type: "gatt",
                  service: "0000FFF0-0000-1000-8000-00805F9B34FB",
                  characteristic: "0000FFF1-0000-1000-8000-00805F9B34FB",
                },
              },
              states: {
                level: { type: "integer", default: 50 },
              },
              actions: {},
              ui: { title: "Compat", children: [{ type: "value", state: "level" }] },
            }
            """.trimIndent(),
        )
        val compiled = BtxcCompiler().compile(v5Compatible, targetSchema = 5, failOnWarnings = true)
        assertEquals(5, compiled.schemaVersion)

        val v6Only = dir.resolve("v6only.btdsl.json5")
        Files.writeString(
            v6Only,
            """
            {
              manifest: {
                id: "lab.v6only",
                displayName: "V6Only",
                version: "1.0.0",
                schemaVersion: 6,
                runtimeApi: 2,
                matchers: [{ type: "nameExact", value: "V6Only" }],
              },
              protocol: {},
              states: {},
              actions: {},
              ui: { title: "V6Only", children: [] },
            }
            """.trimIndent(),
        )
        val err = runCatching {
            BtxcCompiler().compile(v6Only, targetSchema = 5)
        }.exceptionOrNull()
        assertTrue(err is BtxcException)
    }

    private fun findSamplesDir(): Path {
        var cur: Path? = Path.of(".").toAbsolutePath().normalize()
        while (cur != null) {
            val candidate = cur.resolve("samples")
            if (Files.isDirectory(candidate.resolve("_templates"))) return candidate
            val sibling = cur.parent?.resolve("samples")
            if (sibling != null && Files.isDirectory(sibling.resolve("_templates"))) return sibling
            cur = cur.parent
        }
        error("Could not locate samples/_templates directory from ${Path.of(".").toAbsolutePath()}")
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
