package com.Fusion.Btremix.definition.ui

import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.MelodyAncBinding
import com.Fusion.Btremix.definition.api.MelodyBatteryBinding
import com.Fusion.Btremix.definition.api.MelodyBindingsDefinition
import com.Fusion.Btremix.definition.api.MelodySectionDefinition
import com.Fusion.Btremix.definition.api.MelodyWearBinding
import com.Fusion.Btremix.definition.api.StandardCapabilityCatalog
import com.Fusion.Btremix.definition.api.UiLayoutMode

object AutoMelodyDeriver {
    private val hiddenSections = listOf("devices", "control", "other", "earphone", "about", "my", "guide")

    fun resolve(definition: LoadedDeviceDefinition): MelodySectionDefinition? {
        val melody = definition.melody ?: return null
        if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_V6) return melody
        val panel = melody.panel
        val automatic = AutoUiDeriver.mode(definition) != UiLayoutMode.EXPLICIT
        return melody.copy(
            bindings = melody.bindings ?: bindings(definition),
            panel = if (!automatic) panel else panel.copy(
                sectionTitle = panel.sectionTitle ?: "高级功能",
                hideSections = if (panel.hasExplicitHideSections) panel.hideSections else hiddenSections,
            ),
        )
    }

    private fun bindings(definition: LoadedDeviceDefinition): MelodyBindingsDefinition? {
        fun state(key: String) = definition.states[key]?.takeIf { StandardCapabilityCatalog.match(it) != null }
        val battery = MelodyBatteryBinding(
            left = state("battery.left")?.key,
            right = state("battery.right")?.key,
            caseState = state("battery.case")?.key,
            leftCharging = state("battery.leftCharging")?.key,
            rightCharging = state("battery.rightCharging")?.key,
            caseCharging = state("battery.caseCharging")?.key,
        )
        val wear = MelodyWearBinding(
            bothInEar = state("wear.both")?.key,
            leftInEar = state("wear.left")?.key,
            rightInEar = state("wear.right")?.key,
        )
        val mode = state("ancMode")
        val level = state("ancLevel")?.takeIf { definition.melody?.anc?.strength == null }
        val modeAction = mode?.let { StandardCapabilityCatalog.writer(definition, it) }
        val levelAction = level?.let { StandardCapabilityCatalog.writer(definition, it) }
        val anc = MelodyAncBinding(
            modeState = mode?.key,
            modeAction = modeAction?.id,
            modeParam = modeAction?.parameters?.first()?.name,
            levelState = level?.key,
            levelAction = levelAction?.id,
            levelParam = levelAction?.parameters?.first()?.name,
        )
        return MelodyBindingsDefinition(
            battery = battery.takeUnless { it == MelodyBatteryBinding() },
            anc = anc.takeUnless { it == MelodyAncBinding() },
            wear = wear.takeUnless { it == MelodyWearBinding() },
        ).takeUnless { it == MelodyBindingsDefinition() }
    }
}
