package com.Fusion.Btremix.ui.studio

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.json.DefinitionJsonException
import com.Fusion.Btremix.definition.ui.UiNodeGateEvaluator
import com.Fusion.Btremix.definition.validator.DefinitionValidationFinding
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.projection.MelodyCapabilityMap
import com.Fusion.Btremix.melody.projection.MelodyUiRouting
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import java.time.Instant

internal data class StudioValidation(
    val definition: LoadedDeviceDefinition?,
    val findings: List<DefinitionValidationFinding>,
)

internal fun validateStudioDocument(text: String, registry: ProtocolExtensionRegistry): StudioValidation = try {
    val decoded = DefinitionJsonCodec.decodeWithDiagnostics(text)
    val findings = DefinitionValidator.lint(
        decoded.definition,
        registry,
        decoded.unknownKeyPaths,
        decoded.usedLegacyInitializationKey,
    )
    StudioValidation(decoded.definition.takeUnless { findings.any { it.severity == ValidationSeverity.ERROR } }, findings)
} catch (error: IllegalArgumentException) {
    val path = (error as? DefinitionJsonException)?.path ?: "$"
    StudioValidation(null, listOf(DefinitionValidationFinding(path, error.message?.removePrefix("$path: ") ?: "Invalid definition")))
}

data class PreviewGroup(val title: String, val rows: List<PreviewRow>)

data class PreviewRow(
    val title: String,
    val kind: String,
    val target: String?,
    val enabled: Boolean,
    val options: List<String>,
)

data class PanelPreview(val groups: List<PreviewGroup>, val modes: List<String>)

/** Project the exact same immutable snapshot as the renderer, without a host connection. */
internal fun previewPanel(definition: LoadedDeviceDefinition, entries: Map<String, StateEntry>): PanelPreview? {
    val melody = definition.effectiveMelody ?: return null
    val groups = MelodyUiRouting.advancedGroups(definition, melody.panel.sectionTitle, entries)
    val modes = MelodyCapabilityMap.ancPlan(definition, entries).modes
    return PanelPreview(
        groups.map { group ->
            PreviewGroup(
                group.title,
                group.rows.map { PreviewRow(it.title, it.kind.wire, it.target, !it.unavailable, it.options) },
            )
        },
        modes.map { it.label ?: it.state },
    )
}

/** Overrides live only in the editor. Reset always reveals the latest underlying session values. */
data class StudioPreview(
    val definition: LoadedDeviceDefinition,
    val base: Map<String, StateEntry>,
    val overrides: Map<String, StateEntry> = emptyMap(),
) {
    val keys = UiNodeGateEvaluator.collectGatingStateKeys(definition).filter { it in definition.states }
    val allKeys = definition.states.keys.toList()
    val entries = base + overrides
    val panel = previewPanel(definition, entries)

    fun withOverride(key: String, text: String): StudioPreview? {
        val value = parseValue(key, text) ?: return null
        return copy(overrides = overrides + (key to StateEntry(value, Instant.EPOCH)))
    }

    /** Overrides any declared state key (used by Studio v2 full-state playground). */
    fun withStateOverride(key: String, text: String): StudioPreview? {
        val value = parseStateValue(key, text) ?: return null
        return copy(overrides = overrides + (key to StateEntry(value, Instant.EPOCH)))
    }

    internal fun parseValue(key: String, text: String): StateValue? {
        if (key !in keys) return null
        return parseStateValue(key, text)
    }

    internal fun parseStateValue(key: String, text: String): StateValue? {
        val model = definition.states[key] ?: return null
        fun allowed(number: Double) = number.isFinite() &&
            number >= (model.min ?: Double.NEGATIVE_INFINITY) && number <= (model.max ?: Double.POSITIVE_INFINITY)
        return when (model.type) {
            StateDefinitionType.BOOLEAN -> text.toBooleanStrictOrNull()?.let(StateValue::BooleanValue)
            StateDefinitionType.INTEGER -> text.toIntOrNull()?.takeIf { allowed(it.toDouble()) }?.let(StateValue::IntValue)
            StateDefinitionType.NUMBER -> text.toDoubleOrNull()?.takeIf(::allowed)?.let(StateValue::DoubleValue)
            StateDefinitionType.STRING -> StateValue.StringValue(text)
            StateDefinitionType.ENUM -> text.takeIf { it in model.effectiveEnumValues(definition.enums) }
                ?.let(StateValue::StringValue)
            StateDefinitionType.BYTES -> {
                val hex = text.filterNot(Char::isWhitespace)
                if (hex.length % 2 != 0 || hex.any { it.digitToIntOrNull(16) == null }) return null
                StateValue.BytesValue(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            }
        }
    }
}
