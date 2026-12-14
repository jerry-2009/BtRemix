package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.protocol.api.SequenceFunction
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.vendor.xiaomi.XiaomiMmaAuthExtension
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StdTemplateLibraryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val root get() = folder.root.toPath()
    private val families = listOf("gatt-tlv", "rfcomm-delimited", "rfcomm-length-prefixed", "l2cap-framed", "xiaomi-rcsp")
    private val mixins = listOf("battery-lrc", "anc-3mode", "anc-strength", "wear-detection", "melody-standard")
    private val validator = DevicePackageValidator(ProtocolExtensionRegistry(listOf(XiaomiMmaAuthExtension())))

    private fun write(name: String, text: String): Path {
        val path = root.resolve(name)
        Files.createDirectories(path.parent)
        return Files.writeString(path, text)
    }

    private fun initArgs(dir: Path, family: String, extras: List<String> = emptyList()) = buildList {
        addAll(listOf("init", "--family", family, "--id", "demo.test", "--name", "Earbuds \$Pro", "--out", dir.toString()))
        if (extras.isNotEmpty()) addAll(listOf("--mixins", extras.joinToString(",")))
    }.toTypedArray()

    private fun read(compiled: CompiledPackage): LoadedDeviceDefinition {
        assertEquals(6, compiled.schemaVersion)
        assertTrue(compiled.warnings.isEmpty())
        assertFalse(compiled.definitionJson.contains("\$requiredParams"))
        val pack = validator.validate(DevicePackageReader().read(compiled.dcpkgBytes))
        assertEquals(1, pack.packageFormat)
        assertEquals(2, pack.definition.manifest.runtimeApi)
        return pack.definition
    }

    @Test
    fun eachFamily_initializesEveryMixinSubsetAndCompilesFromBundledResources() {
        val bundled = StdLibraryResolver(workingDirectory = root)
        val compiler = BtxcCompiler(library = bundled)
        val expected = families.map { "@std/families/$it.base.btdsl.json5" } +
            mixins.map { "@std/mixins/$it.mixin.btdsl.json5" }
        assertEquals(expected.sorted(), bundled.templates())
        assertEquals(0, runCli(arrayOf("list-templates")))
        val selections = mixins.fold(listOf(emptyList<String>())) { sets, mixin ->
            sets + sets.map { it + mixin }
        }
        for (family in families) {
            for ((index, extras) in selections.withIndex()) {
                val dir = root.resolve("$family-$index")
                assertEquals("$family $extras", 0, runCli(initArgs(dir, family, extras)))
                val file = dir.resolve("device.btdsl.json5")
                assertTrue(Files.isDirectory(dir.resolve("fixtures")))
                assertTrue(Files.readAllLines(file).size <= 80)
                val compiled = compiler.compile(file)
                val definition = read(compiled)
                assertEquals("Earbuds \$Pro", definition.manifest.displayName)
                assertEquals("melody-standard" in extras, definition.melody != null)
                assertEquals("battery-lrc" in extras, "battery.refresh" in definition.actions)
                assertEquals("anc-3mode" in extras, "anc.setMode" in definition.actions)
                assertEquals("anc-strength" in extras, "anc.setLevel" in definition.actions)
                assertEquals("wear-detection" in extras, "wear.setAutoPause" in definition.actions)
                if (family == "gatt-tlv") {
                    val protocol = definition.protocol
                    assertEquals(247, protocol.transport?.mtu)
                    assertEquals(1, protocol.tlvLayouts.getValue("records").tagWidth)
                    assertEquals("sum8", protocol.framing?.checksumSpec?.function)
                }
                if (extras == mixins) {
                    assertArrayEquals(compiled.dcpkgBytes, BtxcCompiler().compile(file).dcpkgBytes)
                }
            }
        }
    }

    @Test
    fun cli_keepsExistingSourcesAndProducesIdenticalLegacyAndExplicitArtifacts() {
        val input = root.resolve("device")
        val args = initArgs(input, "gatt-tlv", mixins)
        assertEquals(0, runCli(args))
        val file = input.resolve("device.btdsl.json5")
        val original = Files.readString(file)
        assertTrue(original.contains("Offline example"))
        assertEquals(1, runCli(initArgs(input, "l2cap-framed")))
        assertEquals(original, Files.readString(file))
        write("device/_templates/ignore.btdsl.json5", "not an entry")
        val legacy = root.resolve("legacy")
        val explicit = root.resolve("explicit")
        assertEquals(0, runCli(arrayOf("--input", input.toString(), "--out", legacy.toString())))
        assertEquals(0, runCli(arrayOf("compile", "--input", file.toString(), "--out", explicit.toString(), "--target-schema", "6")))
        for (path in listOf("demo.test-1.0.0.dcpkg", "demo.test/definition.json")) {
            assertArrayEquals(Files.readAllBytes(legacy.resolve(path)), Files.readAllBytes(explicit.resolve(path)))
        }
        val unsupported = arrayOf("compile", "--input", file.toString(), "--out", explicit.toString(), "--target-schema", "8")
        assertEquals(1, runCli(unsupported))
        assertEquals(1, runCli(initArgs(root.resolve("bad"), "gatt-tlv", listOf("unknown"))))
        assertFalse(Files.exists(root.resolve("bad/device.btdsl.json5")))
    }

    @Test
    fun library_resolvesEachEntryFromOverrideThenCheckoutThenClasspath() {
        val relative = "families/l2cap-framed.base.btdsl.json5"
        val ref = "@std/$relative"
        val repo = root.resolve("repo")
        val local = write("repo/packs/std/$relative", "{ \$extends: '../shared/device.btdsl.json5', source: 'repo' }")
        val override = write("repo/local/$relative", "{ \$extends: '../shared/device.btdsl.json5', source: 'override' }")
        val custom = repo.resolve("local")
        val library = StdLibraryResolver(custom, repo.resolve("nested"))
        assertEquals(override.toRealPath().toString(), library.resolve(ref).label)
        assertEquals(local.toRealPath().toString(), StdLibraryResolver(workingDirectory = repo).resolve(ref).label)
        assertEquals("@std/shared/device.btdsl.json5", library.resolve("@std/shared/device.btdsl.json5").label)
        assertEquals(1, library.templates().count { it == ref })
        Files.writeString(override, "{ \$extends: '../shared/device.btdsl.json5', \$params: { version: '2.5' } }")
        val input = repo.resolve("pack")
        assertEquals(0, runCli(initArgs(input, "l2cap-framed") + arrayOf("--std-lib", custom.toString())))
        val out = root.resolve("out")
        assertEquals(0, runCli(arrayOf("--input", input.toString(), "--out", out.toString(), "--std-lib", custom.toString())))
        assertTrue(Files.isRegularFile(out.resolve("demo.test-2.5.dcpkg")))
    }

    @Test
    fun library_rejectsTraversalAndCyclesAcrossClasspathAndOverride() {
        val dir = root.resolve("std")
        write("std/shared/device.btdsl.json5", "{ \$extends: '@std/families/gatt-tlv.base.btdsl.json5' }")
        val library = StdLibraryResolver(dir, root)
        for (path in listOf("@std/../outside", "@std/foo/../bar", "@std//absolute", "@std/C:/absolute", "@std/a\\b")) {
            assertThrows(BtxcException::class.java) { library.resolve(path) }
        }
        write("std/shared/bad.btdsl.json5", "{ \$extends: '../../outside' }")
        assertThrows(BtxcException::class.java) { TemplateExpander.describe("@std/shared/bad.btdsl.json5", library) }
        val cycle = assertThrows(BtxcException::class.java) {
            TemplateExpander.describe("@std/families/gatt-tlv.base.btdsl.json5", library)
        }
        assertTrue(cycle.message!!.contains("Cyclic template inheritance"))
        assertTrue(cycle.message!!.contains("device.btdsl.json5"))
    }

    @Test
    fun library_cannotFollowSymlinksOutsideItsRoot() {
        val target = write("outside.btdsl.json5", "{}")
        val dir = Files.createDirectory(root.resolve("std"))
        try {
            Files.createSymbolicLink(dir.resolve("link.btdsl.json5"), target)
        } catch (error: java.nio.file.FileSystemException) {
            assumeNoException(error)
        } catch (error: UnsupportedOperationException) {
            assumeNoException(error)
        }
        val library = StdLibraryResolver(dir, root)
        assertThrows(BtxcException::class.java) { library.resolve("@std/link.btdsl.json5") }
    }

    @Test
    fun requiredParams_collectsAncestorsAndMixinsAndLocatesTheOffendingSource() {
        val base = write("base", "{\n  \$requiredParams: ['id'],\n  name: '\$id'\n}")
        write("middle", "{ \$extends: 'base' }")
        val mixin = write("mixin", "{\n  \$requiredParams: [\n    { name: 'mtu', type: 'integer' }\n  ], size: '\$mtu' }")
        fun child(params: String) = write("child", "{ \$extends: 'middle', \$mixins: ['mixin'],\n  \$params: { $params } }")
        fun failure(params: String) = assertThrows(BtxcException::class.java) { TemplateExpander.expandFile(child(params)) }
        assertEquals(base.toRealPath().toString(), failure("").span?.file)
        assertEquals(SourceSpan(mixin.toRealPath().toString(), 3, 5), failure("id: 'ok'").span)
        assertEquals(3, failure("id: 'ok', mtu: null").span?.line)
        val type = failure("id: 'ok', mtu: 'bad'")
        assertEquals(2, type.span?.line)
        assertTrue(type.message!!.contains("must be integer"))
        val expanded = TemplateExpander.expandFile(child("id: 'ok', mtu: '\$size', size: 128"))
        assertEquals(setOf("name", "size"), expanded.values.keys)
        assertEquals(JsonValue.NumberValue("128"), expanded.values["size"])
    }

    @Test
    fun interpolation_preservesEscapesAndDetectsCyclesAndUnresolvedReferences() {
        fun expand(text: String) = TemplateExpander.expandFile(write("entry", text))
        val node = expand("{ \$params: { x: 'ok', y: '\$x' }, text: '\$\${x}-\$y' }")
        assertEquals(JsonValue.StringValue("\${x}-ok"), node.values["text"])
        val bad = assertThrows(BtxcException::class.java) {
            expand("{\n  text: 'missing \${unknown}'\n}")
        }
        assertEquals(SourceSpan(root.resolve("entry").toRealPath().toString(), 2, 9), bad.span)
        val cycle = assertThrows(BtxcException::class.java) {
            expand("{ \$params: { a: '\$b', b: '\$a' }, text: '\$a' }")
        }
        assertTrue(cycle.message!!.contains("Cyclic template parameter"))
    }

    @Test
    fun families_applyTransportOverridesAndOptionalAuthentication() {
        fun compile(family: String, params: String, extra: String = "") = read(
            BtxcCompiler().compile(write("entry", """
                {
                  ${'$'}extends: "@std/families/$family.base.btdsl.json5",
                  ${'$'}params: { id: "test.model", displayName: "Test", $params },
                  $extra
                }
            """.trimIndent())),
        )
        val service = "serviceUuid: '00001101-0000-1000-8000-00805f9b34fb'"
        val delimited = compile("rfcomm-delimited", "$service, sequence: 'increment', fallbackChannels: [3, 5]")
        assertEquals(listOf(3, 5), delimited.protocol.transport?.fallbackChannels)
        assertEquals(SequenceFunction.INCREMENT, delimited.protocol.framing?.sequence?.function)
        assertEquals(listOf(12, 14), delimited.protocol.framing?.acknowledgeMessageTypes)
        val crc = compile("rfcomm-length-prefixed", service)
        assertEquals(16, crc.protocol.framing?.checksumSpec?.width)
        assertNull(compile("rfcomm-length-prefixed", "$service, framing: '\$plainFraming'").protocol.framing?.checksumSpec)
        assertEquals(129, compile("l2cap-framed", "").protocol.transport?.psm)
        val handoff = compile(
            "l2cap-framed",
            "transport: '\$handoffTransport', psmState: 'link.psm', channel: 'data', " +
                "bootstrapChannel: { type: 'gatt', service: '64dc2000-803a-438f-bfa7-20c6fcb0f08a', " +
                "characteristic: '64dc2001-803a-438f-bfa7-20c6fcb0f08a' }, levelRequest: 1, levelResponse: 2, levelReport: 3",
            """
                ${'$'}mixins: ["@std/mixins/anc-strength.mixin.btdsl.json5"],
                manifest: { requires: { ${'$'}append: ["transport.dual"] } },
                states: { "link.psm": { type: "integer" } },
                protocol: {
                  transactions: { query: { channel: "bootstrap", requestCommand: 1, expectedCommand: 129 } },
                  initialize: [{ phase: "bootstrap", program: [
                    { op: "session.request", request: "query", into: "reply" },
                    { op: "state.set", key: "link.psm", value: "@expr(vars.reply[0])" },
                  ] }],
                },
            """.trimIndent(),
        )
        assertEquals("link.psm", handoff.protocol.transport?.channels?.get("data")?.dynamicPsmState)
        assertEquals("data", handoff.protocol.transactions.getValue("anc.level").channel)
        assertEquals("data", handoff.protocol.inboundDecoders.getValue("ancLevel").channel)
        assertTrue(compile("xiaomi-rcsp", "").manifest.extensions.isEmpty())
        val auth = compile(
            "xiaomi-rcsp", "ackTimeoutMs: 900",
            "\$mixins: ['@std/shared/xiaomi-mma-auth.btdsl.json5', '@std/mixins/battery-lrc.mixin.btdsl.json5']",
        )
        assertEquals("xiaomi.mma.auth", auth.manifest.extensions.single().id)
        assertTrue(auth.protocol.initialization.single().required)
        assertEquals(900L, auth.protocol.transactions.getValue("battery.get").timeout?.inWholeMilliseconds)
    }
}
