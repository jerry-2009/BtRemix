package com.Fusion.Btremix.ui.studio

import com.Fusion.Btremix.definition.api.initialState
import com.Fusion.Btremix.definition.ui.UiNodeGateEvaluator
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioPreviewTest {
    private val registry = ProtocolExtensionRegistry()
    private val manifest = """
        { "id":"lab.studio", "version":"1.0.0", "displayName":"Lab", "schemaVersion":6,
          "matchers":[{"type":"nameExact","value":"Lab"}] }
    """.trimIndent()

    @Test
    fun validation_preservesPathsAndBlocksErrorsOnly() {
        val text = """{"manifest":$manifest,"extra":true}"""
        val legacy = validateStudioDocument(text.replace("Version\":6", "Version\":5"), registry)
        assertNotNull(legacy.definition)
        assertEquals("extra", legacy.findings.single().path)
        assertEquals(ValidationSeverity.WARNING, legacy.findings.single().severity)
        val strict = validateStudioDocument(text, registry)
        assertNull(strict.definition)
        assertEquals("extra", strict.findings.single().path)
        assertEquals(ValidationSeverity.ERROR, strict.findings.single().severity)
        assertNull(validateStudioDocument("{", registry).definition)
        assertNull(validateStudioDocument("""{"manifest":false}""", registry).definition)
    }

    @Test
    fun autoLayout_usesProjectedTitleAndGeneratedGates() {
        val result = validateStudioDocument(
            """
            {
              "manifest":$manifest,
              "states":{
                "ancMode":{"type":"enum","enumValues":{"off":"关闭","anc":"降噪"}},
                "ancLevel":{"type":"integer","min":1,"max":3},
                "wear.autoPause":{"type":"boolean"}
              },
              "actions":{"anc.setLevel":{"parameters":[{"name":"value","type":"integer"}]}},
              "melody":{"support":{"name":"Lab"}}
            }
            """.trimIndent(),
            registry,
        )
        val preview = StudioPreview(requireNotNull(result.definition), emptyMap())
        assertEquals(listOf("ancMode"), preview.keys)
        val group = requireNotNull(preview.panel).groups.single()
        assertEquals("高级功能", group.title)
        assertEquals("自动暂停", group.rows.single().title)
        assertNotNull(preview.withOverride("ancMode", "anc"))
    }

    @Test
    fun typedOverrides_rejectInvalidInputsAndPreserveDeclaredTypes() {
        val keys = listOf("gain", "ratio", "mode", "name", "bytes")
        val nodes = keys.joinToString(",") { key ->
            """{"type":"text","text":"$key","visibleWhen":{"eq":[{"state":"$key"},{"state":"$key"}]}}"""
        }
        val result = validateStudioDocument(
            """
            {
              "manifest":$manifest,
              "states":{
                "gain":{"type":"integer","min":-12,"max":12},
                "ratio":{"type":"number","min":0,"max":1},
                "mode":{"type":"enum","enumValues":{"quiet":"Quiet","open":"Open"}},
                "name":{"type":"string"},
                "bytes":{"type":"bytes"}
              },
              "ui":{"children":[$nodes]}
            }
            """.trimIndent(),
            registry,
        )
        val preview = StudioPreview(requireNotNull(result.definition) { result.findings }, emptyMap())
        assertEquals(StateValue.IntValue(-12), preview.parseValue("gain", "-12"))
        assertNull(preview.parseValue("gain", "13"))
        assertEquals(StateValue.DoubleValue(0.75), preview.parseValue("ratio", "0.75"))
        assertNull(preview.parseValue("ratio", "NaN"))
        assertEquals(StateValue.StringValue("quiet"), preview.parseValue("mode", "quiet"))
        assertNull(preview.parseValue("mode", "Quiet"))
        assertEquals(StateValue.StringValue(""), preview.parseValue("name", ""))
        assertEquals(StateValue.BytesValue(byteArrayOf(10, -1)), preview.parseValue("bytes", "0A ff"))
        assertNull(preview.parseValue("bytes", "0A f"))
    }

    @Test
    fun override_doesNotChangeSessionAndResetRevealsLatestSnapshot() {
        val result = validateStudioDocument(
            """
            {
              "manifest":$manifest,
              "states":{
                "show":{"type":"boolean","default":false},
                "unlock":{"type":"boolean","default":false},
                "other":{"type":"boolean","default":true}
              },
              "melody":{"support":{"name":"Lab","productType":2,"supportSpp":false}},
              "ui":{"children":[
                {"type":"section","title":"Equalizer","melodyPresentation":"link","linkTarget":"eq",
                 "visibleWhen":{"state":"show"},"enabledWhen":{"state":"unlock"},
                 "children":[{"type":"text","text":"Gain"}]}
              ]}
            }
            """.trimIndent(),
            registry,
        )
        val definition = requireNotNull(result.definition) { result.findings }
        val base = StudioPreview(definition, definition.initialState())
        assertEquals(listOf("show", "unlock"), base.keys)
        assertNull(base.withOverride("other", "false"))
        assertNull(base.withOverride("show", "1"))
        assertTrue(base.panel!!.groups.isEmpty())
        val visible = base.withOverride("show", "true")!!
        assertEquals(false, visible.panel!!.groups.single().rows.single().enabled)
        val unlocked = visible.withOverride("unlock", "true")!!
        val gate = UiNodeGateEvaluator.evaluate(
            definition.ui.children.single(), true, definition, unlocked.entries.mapValues { it.value.value },
        )
        val row = unlocked.panel!!.groups.single().rows.single()
        assertTrue(gate.visible && gate.enabled && row.enabled)
        assertEquals("eq", row.target)
        val latest = base.base + ("unlock" to StateEntry(StateValue.BooleanValue(true), Instant.now()))
        val reset = unlocked.copy(base = latest).copy(overrides = emptyMap())
        assertEquals(latest, reset.entries)
        assertTrue(reset.panel!!.groups.isEmpty())
        assertEquals(StateValue.BooleanValue(false), base.entries["unlock"]?.value)
    }
}
