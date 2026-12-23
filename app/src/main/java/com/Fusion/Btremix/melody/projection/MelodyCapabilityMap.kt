package com.Fusion.Btremix.melody.projection

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.MelodyAncDefinition
import com.Fusion.Btremix.definition.api.MelodyAncStrengthDefinition
import com.Fusion.Btremix.definition.api.MelodyAncStrengthLevel
import com.Fusion.Btremix.definition.api.MelodyAncMode
import com.Fusion.Btremix.definition.api.MelodyBindingsDefinition
import com.Fusion.Btremix.definition.api.StandardCapabilityCatalog
import com.Fusion.Btremix.definition.api.StateDefinition
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.UiSchema
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.ui.UiNodeGateEvaluator
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.MelodyBindingsPolicy

/**
 * One entry of the Definition-capability -> official `WhitelistConfigDTO$Function` switch table.
 *
 * [valueOf] answers both "does this Definition actually implement the capability?" (`null` = no, the
 * switch stays neutral) and "what value should the host read?". Most switches are a constant; the
 * ANC ones are derived per Definition (M4.3b). Keeping the predicate here (instead of a hard-coded
 * name list in the builder) is what lets M4 add rows by extending the table only.
 */
class MelodyCapabilityRule(
    val functionKey: String,
    val valueOf: (LoadedDeviceDefinition) -> JsonValue?,
)

/**
 * Definition capability -> `WhitelistConfigDTO$Function` switch (MELODY_BRIDGE_SPEC §5.4 item 3,
 * HANDOFF_MELODY_M3_PLAN.md §4 M3.2, decision M3-D7).
 *
 * D4 minimizes the official UI by starting from the neutral template and turning on only switches the
 * Definition can really serve, so the host never renders an official row whose action BtRemix cannot
 * execute. The table below is deliberately restricted to switches whose value a Definition can
 * express: the remaining cloud-side switches (`equalizerMode` / `control` / `callControl` / ...) are
 * cloud-side mode tables with protocol indices a Definition cannot express, so they have no rule and
 * stay at the template's neutral value forever (M4 delivers their rows as `melody_bridge_*` custom
 * entries instead). `noiseReductionMode` used to be in that group; M4.3b (D-7/D-11/D-12) added a rule
 * that derives the host's native noise-reduction table from `melody.anc`.
 *
 * [ENABLED_IN_M3] is still **empty** (the M3-D7 contract, kept so the neutral envelope stays testable);
 * M4 ships [ENABLED_IN_M4], which the projection builder now uses by default: the `spatialTypes` list
 * of [SPATIAL_TYPES] (M4.1) plus the `noiseReductionMode` / `noiseReductionUIVersion` pair (M4.3b).
 * The ANC strength is not a separate switch: it rides along as the `childrenMode` list of the
 * `noiseReductionMode` entry (M4.3b D-15).
 */
object MelodyCapabilityMap {

    /** How the host encodes "this switch is on" for the scalar capability bits. */
    private val SWITCH_ON: JsonValue = JsonValue.NumberValue("1")

    /** Scalar capability switches a Definition can back today. */
    val rules: List<MelodyCapabilityRule> = listOf(
        MelodyCapabilityRule("batteryInfo") { definition -> SWITCH_ON.takeIf { providesBattery(definition) } },
        MelodyCapabilityRule(SPATIAL_TYPES) { definition ->
            spatialTypesValue().takeIf { providesSpatialPanel(definition) }
        },
        MelodyCapabilityRule(NOISE_REDUCTION_MODE) { definition ->
            ancPlan(definition).takeUnless { it.isEmpty }?.let(::noiseReductionModeValue)
        },
        MelodyCapabilityRule(NOISE_REDUCTION_UI_VERSION) { definition ->
            ancPlan(definition).takeUnless { it.isEmpty }
                ?.let { JsonValue.NumberValue(it.uiVersion.toString()) }
        },
    )

    /** Capability switches this milestone is allowed to turn on. Empty is the M3-D7 contract. */
    val ENABLED_IN_M3: Set<String> = emptySet()

    /**
     * M4's frozen switch set: M4.1's one field for「音质音效 + 空间音频」plus M4.3b's native ANC pair
     * (HANDOFF_MELODY_M4_PLAN.md §3 M4.1 / §3 M4.3b).
     */
    val ENABLED_IN_M4: Set<String> = setOf(SPATIAL_TYPES, NOISE_REDUCTION_MODE, NOISE_REDUCTION_UI_VERSION)

    /** `WhitelistConfigDTO$Function.spatialTypes`; a *list*, non-null is what the host checks. */
    const val SPATIAL_TYPES: String = "spatialTypes"

    /** `WhitelistConfigDTO$Function.noiseReductionMode`; the native ANC mode table (M4.3b). */
    const val NOISE_REDUCTION_MODE: String = "noiseReductionMode"

    /** `WhitelistConfigDTO$Function.noiseReductionUIVersion`; selects the host's render order. */
    const val NOISE_REDUCTION_UI_VERSION: String = "noiseReductionUIVersion"

    /**
     * Definition state key the ANC mode is read from. The frozen `melody.anc` node (D-12) carries the
     * mode *values*, not the state key, so both the derivation and the host-side index projection use
     * this shared convention (`docs/melody-capability-map.md` §7.1).
     */
    const val ANC_STATE_KEY: String = "ancMode"

    /** Definition state key the ANC strength is read from (conventional, M4.3b D-14). */
    const val LEVEL_STATE_KEY: String = "ancLevel"

    /** Definition namespace the battery domain lives in (`battery.left`, `battery.refresh`, ...). */
    const val BATTERY_NAMESPACE: String = "battery"

    /** Definition namespace the native ANC domain lives in (`ancMode`, `anc.setLevel`, ...). */
    const val ANC_NAMESPACE: String = "anc"

    /** Definition `manifest.capabilities` token that opts into the official sound group (M4.1). */
    const val CAPABILITY_SPATIAL: String = "spatial"

    /** Host child `modeType`s the derived「降噪效果」table uses (Low / Moderate / High). */
    private const val LOW_MODE_TYPE: Int = 3
    private const val MODERATE_MODE_TYPE: Int = 8
    private const val HIGH_MODE_TYPE: Int = 4
    private const val AUTO_MODE_TYPE: Int = 7

    /** First `protocolIndex` the derived child table reserves; declared tables pick their own. */
    private const val DERIVED_CHILD_INDEX_BASE: Int = 100

    /**
     * Host `modeType` vocabulary (17.6.3): the only values `NoiseReductionItem.updateActionView`
     * renders. The host has no "wind" slot, so `wind` maps to the Adaptive (10) slot and relies on
     * the D-12 label hook.
     */
    private val MODE_TYPES: Map<String, Int> = linkedMapOf(
        "off" to 1,
        "anc" to 5,
        "ambient" to 2,
        "wind" to 10,
        "transparency" to 2,
        "adaptive" to 10,
    )

    /** `modeType` the host falls back to when the projected protocol index matches nothing. */
    const val OFF_MODE_TYPE: Int = 1

    /**
     * The `function` overrides for [definition], limited to [enabledKeys].
     *
     * The default ([ENABLED_IN_M4]) is the M4.1 set; passing a key set explicitly is how the JVM tests
     * drive other points of the table (including the empty M3-D7 baseline).
     */
    fun overrides(
        definition: LoadedDeviceDefinition,
        enabledKeys: Set<String> = ENABLED_IN_M4,
        liveState: Map<String, StateEntry> = emptyMap(),
    ): Map<String, JsonValue> = buildMap {
        val dynamicAnc = ancPlan(definition, liveState)
        rules.forEach { rule ->
            if (rule.functionKey !in enabledKeys) return@forEach
            val value = when (rule.functionKey) {
                NOISE_REDUCTION_MODE -> dynamicAnc.takeUnless { it.isEmpty }?.let(::noiseReductionModeValue)
                NOISE_REDUCTION_UI_VERSION -> dynamicAnc.takeUnless { it.isEmpty }
                    ?.let { JsonValue.NumberValue(it.uiVersion.toString()) }
                else -> rule.valueOf(definition)
            }
            value?.let { put(rule.functionKey, it) }
        }
    }

    /** Resolves the D2 explicit binding contract with v4/v5 convention defaults. */
    fun resolveBindings(definition: LoadedDeviceDefinition): MelodyBindingsPolicy {
        val declared = definition.effectiveMelody?.bindings
        val anc = ancPlan(definition)
        val ancStateKey = declared?.anc?.modeState ?: ancStateOf(definition, declared)?.key
            ?: MelodyBindingsPolicy.DEFAULT_ANC_MODE_STATE
        val levelStateKey = declared?.anc?.levelState ?: anc.strength?.state
            ?: MelodyBindingsPolicy.DEFAULT_ANC_LEVEL_STATE
        val levelAction = declared?.anc?.levelAction ?: anc.strength?.action
        val levelParam = declared?.anc?.levelParam ?: anc.strengthParam
        val caseKeys = buildList {
            declared?.battery?.caseState?.let(::add)
            MelodyBindingsPolicy.DEFAULT_BATTERY_CASE_KEYS.forEach { if (it !in this) add(it) }
        }
        val wearKeys = buildList {
            declared?.wear?.bothInEar?.let(::add)
            MelodyBindingsPolicy.DEFAULT_WEAR_KEYS.forEach { if (it !in this) add(it) }
        }
        return MelodyBindingsPolicy(
            batteryLeft = declared?.battery?.left ?: MelodyBindingsPolicy.DEFAULT_BATTERY_LEFT,
            batteryRight = declared?.battery?.right ?: MelodyBindingsPolicy.DEFAULT_BATTERY_RIGHT,
            batteryCaseKeys = caseKeys,
            batteryLeftCharging = declared?.battery?.leftCharging,
            batteryRightCharging = declared?.battery?.rightCharging,
            batteryCaseCharging = declared?.battery?.caseCharging,
            ancModeState = ancStateKey,
            ancModeAction = anc.modeAction,
            ancModeParam = anc.modeParam,
            ancLevelState = levelStateKey,
            ancLevelAction = levelAction,
            ancLevelParam = levelParam,
            wearKeys = wearKeys,
            wearLeft = declared?.wear?.leftInEar,
            wearRight = declared?.wear?.rightInEar,
            nativeRoutedStates = declared?.nativeRoutedStates.orEmpty(),
            nativeRoutedActions = declared?.nativeRoutedActions.orEmpty(),
        )
    }

    fun ancPlan(
        definition: LoadedDeviceDefinition,
        liveState: Map<String, StateEntry> = emptyMap(),
    ): MelodyAncPlan {
        val declared = definition.effectiveMelody?.anc
        val bindings = definition.effectiveMelody?.bindings
        val uiVersion = declared?.uiVersion ?: MelodyAncDefinition.DEFAULT_UI_VERSION
        val declaredModes = declared?.modes.orEmpty()
        val baseModes = if (declaredModes.isNotEmpty()) declaredModes else deriveAncModes(definition, bindings)
        val snapshotValues: Map<String, StateValue> = if (liveState.isEmpty()) {
            emptyMap()
        } else {
            liveState.mapValues { (_, entry) -> entry.value }
        }
        val modes = baseModes.filter { mode ->
            UiNodeGateEvaluator.isVisible(mode.visibleWhen, definition, snapshotValues)
        }
        val state = ancStateOf(definition, bindings)
        val strength = if (declaredModes.isNotEmpty()) declared?.strength else deriveAncStrength(definition, bindings, baseModes)
        val modeAction = bindings?.anc?.modeAction
            ?: state?.key?.let { key -> uiNodeForState(definition.effectiveUi, key) }?.let(::actionOf)
        return MelodyAncPlan(
            uiVersion = uiVersion,
            modes = modes.map { mode ->
                mode.copy(label = mode.label ?: state?.effectiveEnumValues(definition.enums)?.get(mode.state))
            },
            strength = strength,
            modeAction = modeAction,
            modeParam = bindings?.anc?.modeParam
                ?: modeAction?.let { action -> definition.actions[action]?.parameters?.firstOrNull()?.name },
            strengthParam = bindings?.anc?.levelParam
                ?: strength?.action?.let { action -> definition.actions[action]?.parameters?.firstOrNull()?.name },
        )
    }

    /**
     * The interactive `ui` node backing [state] (M5.1): the segmented row is the mode selector on both
     * representative device packages; the slider/switch fallbacks only exist so a differently-shaped
     * package does not silently lose its parent mapping. `null` when no interactive row reads [state].
     */
    private fun uiNodeForState(schema: UiSchema, state: String): UiNode? {
        val nodes = mutableListOf<UiNode>()
        fun collect(children: List<UiNode>) {
            children.forEach { node ->
                nodes += node
                when (node) {
                    is UiNode.Column -> collect(node.children)
                    is UiNode.Section -> collect(node.children)
                    else -> Unit
                }
            }
        }
        collect(schema.children)
        nodes.filterIsInstance<UiNode.Equalizer>().flatMap { it.bands }.find { it.state == state }?.let {
            return UiNode.Slider(it.state, it.action)
        }
        val matches = nodes.filter { stateOf(it) == state }
        return matches.firstOrNull { it is UiNode.Segmented }
            ?: matches.firstOrNull { it is UiNode.Slider }
            ?: matches.firstOrNull { it is UiNode.Switch }
    }

    private fun stateOf(node: UiNode): String? = when (node) {
        is UiNode.Segmented -> node.state
        is UiNode.Slider -> node.state
        is UiNode.Switch -> node.state
        else -> null
    }

    private fun actionOf(node: UiNode?): String? = when (node) {
        is UiNode.Segmented -> node.action
        is UiNode.Slider -> node.action
        is UiNode.Switch -> node.action
        else -> null
    }

    /**
     * The Definition state the host's native ANC mode table is read from (M4.3c routing), i.e. the
     * enum state behind `function.noiseReductionMode`. `null` when the Definition has no ANC table.
     */
    fun ancStateKeyOf(definition: LoadedDeviceDefinition): String? = ancStateOf(definition)?.key

    /**
     * Which destination one `ui` node belongs to (M4.3c, D-8): the plan's routing table, expressed as
     * a pure function so the whole split is JVM tested instead of only observable on a phone.
     *
     * The "native" domains are the ones the host already provides, so a node backed by them must not
     * be re-inserted as a custom row:
     *  - [MelodyUiDomain.BATTERY] -> the M4.3a header (`battery*` states and `battery*` actions);
     *  - [MelodyUiDomain.ANC_MODE] -> the native `noise` group's mode cells;
     *  - [MelodyUiDomain.ANC_STRENGTH] -> the native「降噪效果」row (`melody.anc.strength`);
     *  - everything else -> the self-built「高级功能」group ([MelodyUiDomain.ADVANCED]).
     *
     * The ANC domains only exist when the Definition actually declares a mode table: a Definition
     * with no `melody.anc` (or no ANC state) has no native ANC group, so its `anc*` nodes route to
     * [MelodyUiDomain.ADVANCED] like any other control (fail-open; the row is then greyed if the
     * state does not exist either).
     */
    fun domainOf(
        definition: LoadedDeviceDefinition,
        state: String? = null,
        action: String? = null,
    ): MelodyUiDomain {
        val stateDomain = state?.let { stateDomainOf(definition, it) } ?: MelodyUiDomain.ADVANCED
        val actionDomain = action?.let { actionDomainOf(definition, it) } ?: MelodyUiDomain.ADVANCED
        return when {
            stateDomain == MelodyUiDomain.BATTERY || actionDomain == MelodyUiDomain.BATTERY ->
                MelodyUiDomain.BATTERY
            // The node's own state is the most specific answer; the action only refines when the state
            // is missing (a `Button` has no state) or itself non-native.
            stateDomain != MelodyUiDomain.ADVANCED -> stateDomain
            actionDomain != MelodyUiDomain.ADVANCED -> actionDomain
            else -> MelodyUiDomain.ADVANCED
        }
    }

    private fun stateDomainOf(definition: LoadedDeviceDefinition, key: String): MelodyUiDomain {
        val bindings = definition.effectiveMelody?.bindings
        val battery = bindings?.battery
        val isBoundBattery = key == battery?.left ||
            key == battery?.right ||
            key == battery?.caseState ||
            key == battery?.leftCharging ||
            key == battery?.rightCharging ||
            key == battery?.caseCharging
        if (isBoundBattery || key.startsWith(BATTERY_NAMESPACE, ignoreCase = true)) {
            return MelodyUiDomain.BATTERY
        }
        val wear = bindings?.wear
        if (key == wear?.bothInEar || key == wear?.leftInEar || key == wear?.rightInEar ||
            key in bindings?.nativeRoutedStates.orEmpty()
        ) {
            return MelodyUiDomain.ANC_MODE
        }
        val anc = ancPlan(definition)
        if (anc.isEmpty) return MelodyUiDomain.ADVANCED
        return when {
            key == ancStateKeyOf(definition) -> MelodyUiDomain.ANC_MODE
            key == anc.strength?.state -> MelodyUiDomain.ANC_STRENGTH
            key == bindings?.anc?.levelState -> MelodyUiDomain.ADVANCED
            // Any other state the package keeps in the ANC namespace still belongs to the native group.
            key.substringBefore('.').equals(ANC_NAMESPACE, ignoreCase = true) -> MelodyUiDomain.ANC_MODE
            else -> MelodyUiDomain.ADVANCED
        }
    }

    private fun actionDomainOf(definition: LoadedDeviceDefinition, id: String): MelodyUiDomain {
        val bindings = definition.effectiveMelody?.bindings
        if (id.startsWith(BATTERY_NAMESPACE, ignoreCase = true)) return MelodyUiDomain.BATTERY
        if (id in bindings?.nativeRoutedActions.orEmpty()) return MelodyUiDomain.ANC_MODE
        val anc = ancPlan(definition)
        if (anc.isEmpty) return MelodyUiDomain.ADVANCED
        if (id == anc.strength?.action) return MelodyUiDomain.ANC_STRENGTH
        if (id == bindings?.anc?.levelAction || id == "anc.setLevel") return MelodyUiDomain.ADVANCED
        if (id == bindings?.anc?.modeAction || id == anc.modeAction) return MelodyUiDomain.ANC_MODE
        definition.actions[id]?.resultState?.let { result ->
            val byState = stateDomainOf(definition, result)
            if (byState != MelodyUiDomain.ADVANCED) return byState
        }
        // `anc.refresh`-style actions (no result state, ANC namespace) are part of the native group.
        if (id.substringBefore('.').equals(ANC_NAMESPACE, ignoreCase = true)) return MelodyUiDomain.ANC_MODE
        return MelodyUiDomain.ADVANCED
    }

    private fun deriveAncStrength(
        definition: LoadedDeviceDefinition,
        bindings: MelodyBindingsDefinition?,
        modes: List<MelodyAncMode>,
    ): MelodyAncStrengthDefinition? {
        val explicitKey = bindings?.anc?.levelState
        val state = definition.states[explicitKey ?: LEVEL_STATE_KEY]
            ?: definition.states.values.firstOrNull { candidate ->
                candidate.type == StateDefinitionType.INTEGER &&
                    candidate.key != (bindings?.anc?.modeState ?: ANC_STATE_KEY) &&
                    candidate.key.contains("anc", ignoreCase = true) &&
                    candidate.min != null && candidate.max != null
            }
            ?: return null
        val actionId = bindings?.anc?.levelAction
            ?: StandardCapabilityCatalog.writer(definition, state, "anc.setLevel")?.id
            ?: definition.actions.values.firstOrNull {
                it.resultState == state.key && (it.parameters.isEmpty() && state.type == StateDefinitionType.INTEGER ||
                    StandardCapabilityCatalog.writer(definition, state, it.id) != null)
            }?.id
            ?: return null
        val reserved = modes.mapTo(mutableSetOf()) { it.protocolIndex }
        var next = DERIVED_CHILD_INDEX_BASE
        fun index(): Int {
            while (next in reserved) next++
            return next++
        }
        val levels: List<MelodyAncStrengthLevel> = when (state.type) {
            StateDefinitionType.ENUM -> {
                val keys = state.effectiveEnumValues(definition.enums).keys
                val types = listOf(LOW_MODE_TYPE, MODERATE_MODE_TYPE, HIGH_MODE_TYPE, AUTO_MODE_TYPE)
                val byType = keys.associateBy { key ->
                    when (key.lowercase()) {
                        "low" -> LOW_MODE_TYPE
                        "medium", "moderate" -> MODERATE_MODE_TYPE
                        "high" -> HIGH_MODE_TYPE
                        "auto" -> AUTO_MODE_TYPE
                        else -> return null
                    }
                }
                if (keys.size != byType.size) return null
                types.mapIndexedNotNull { ordinal, type ->
                    val key = byType[type] ?: return@mapIndexedNotNull null
                    MelodyAncStrengthLevel(type, index(), ordinal, key)
                }
            }
            StateDefinitionType.INTEGER -> {
                val low = (state.min ?: return null).toInt()
                val high = (state.max ?: return null).toInt()
                val step = state.step?.toInt()?.coerceAtLeast(1) ?: 1
                val steps = (high.toLong() - low) / step
                if (steps < 1) return null
                buildList {
                    add(MelodyAncStrengthLevel(LOW_MODE_TYPE, index(), low))
                    if (steps > 1) {
                        add(MelodyAncStrengthLevel(MODERATE_MODE_TYPE, index(), (low + steps / 2 * step).toInt()))
                    }
                    add(MelodyAncStrengthLevel(HIGH_MODE_TYPE, index(), (low + steps * step).toInt()))
                }
            }
            else -> return null
        }
        if (levels.isEmpty()) return null
        return MelodyAncStrengthDefinition(state.key, actionId, levels)
    }

    /** The `noiseReductionMode` array in the shape the host's `NoiseReductionMode` parser expects. */
    private fun noiseReductionModeValue(plan: MelodyAncPlan): JsonValue = JsonValue.Array(
        plan.modes.map { mode ->
            val fields = linkedMapOf<String, JsonValue>(
                "modeType" to JsonValue.NumberValue(mode.modeType.toString()),
                "protocolIndex" to JsonValue.NumberValue(mode.protocolIndex.toString()),
                // `decideByEarDevice=false` makes `isNoiseReductionModeSupported` answer `true`
                // without a `NoiseReductionInfoDTO` (docs/melody-capability-map.md §7.1.2).
                "decideByEarDevice" to JsonValue.BooleanValue(false),
            )
            // M4.3b D-15: the host renders its native「降噪效果」row (NoiseReductionChildModeManager)
            // only for the Noise-cancelling entry when that entry carries a non-empty `childrenMode`.
            if (mode.modeType == MelodyAncStrengthDefinition.HOST_PARENT_MODE_TYPE) {
                plan.strength?.levels?.takeIf { it.isNotEmpty() }?.let { levels ->
                    fields["childrenMode"] = JsonValue.Array(levels.map(::ancStrengthLevel))
                }
            }
            JsonValue.Object(fields)
        },
    )

    /**
     * One `childrenMode` entry in the host's shape. The real whitelist rows carry only
     * `modeType`/`protocolIndex`, and the child `modeType` chooses the host's own title
     * (`Ba.r.b`: 3 Low / 8 Moderate / 4 High / 7 Auto).
     */
    private fun ancStrengthLevel(level: MelodyAncStrengthLevel): JsonValue = JsonValue.Object(
        linkedMapOf(
            "modeType" to JsonValue.NumberValue(level.modeType.toString()),
            "protocolIndex" to JsonValue.NumberValue(level.protocolIndex.toString()),
        ),
    )

    /** The definition's ANC enum state: explicit binding first, else `ancMode`, else ANC-shaped enum. */
    private fun ancStateOf(
        definition: LoadedDeviceDefinition,
        bindings: MelodyBindingsDefinition? = definition.effectiveMelody?.bindings,
    ): StateDefinition? {
        bindings?.anc?.modeState?.let { key ->
            definition.states[key]?.takeIf { it.type == StateDefinitionType.ENUM }?.let { return it }
        }
        definition.states[ANC_STATE_KEY]?.takeIf { it.type == StateDefinitionType.ENUM }?.let { return it }
        // A standard EQ or touch preset named "off" must not become a native ANC selector.
        return definition.states.values.firstOrNull { state ->
            state.type == StateDefinitionType.ENUM &&
                (definition.effectiveUi === definition.ui || StandardCapabilityCatalog.match(state) == null) &&
                state.effectiveEnumValues(definition.enums).keys.any { it.lowercase() in MODE_TYPES }
        }
    }

    private fun deriveAncModes(
        definition: LoadedDeviceDefinition,
        bindings: MelodyBindingsDefinition? = definition.effectiveMelody?.bindings,
    ): List<MelodyAncMode> {
        val state = ancStateOf(definition, bindings) ?: return emptyList()
        return state.effectiveEnumValues(definition.enums).entries.mapIndexedNotNull { index, (value, label) ->
            val modeType = MODE_TYPES[value.lowercase()] ?: return@mapIndexedNotNull null
            MelodyAncMode(modeType = modeType, protocolIndex = index, state = value, label = label)
        }.distinctBy { it.modeType }
    }

    private fun providesBattery(definition: LoadedDeviceDefinition): Boolean {
        val b = definition.effectiveMelody?.bindings?.battery
        val hasBoundBattery = b != null && listOfNotNull(b.left, b.right, b.caseState).any { it in definition.states }
        return hasBoundBattery ||
            definition.manifest.capabilities.any { it.equals("battery", ignoreCase = true) } ||
            definition.states.keys.any { it.startsWith("battery", ignoreCase = true) }
    }

    /**
     * True when the Definition asks for the official sound group. The value is the shape observed on
     * real whitelist entries (44 of 94 models carry `[0,1]`; `[0]` / `[1]` render identically, see
     * `docs/melody-capability-map.md` §3 M4.1), and the host only tests it for `null`.
     */
    private fun providesSpatialPanel(definition: LoadedDeviceDefinition): Boolean =
        definition.manifest.capabilities.any { it.equals(CAPABILITY_SPATIAL, ignoreCase = true) } ||
            "audio.spatial" in definition.states

    private fun spatialTypesValue(): JsonValue = JsonValue.Array(
        listOf(JsonValue.NumberValue("0"), JsonValue.NumberValue("1")),
    )
}

/** The host ANC render plan derived for one Definition (M4.3b D-12); see [MelodyCapabilityMap.ancPlan]. */
data class MelodyAncPlan(
    /** `function.noiseReductionUIVersion`: the host's render order selector (1 or 2). */
    val uiVersion: Int,
    /** `function.noiseReductionMode`: the mode table, in the definition's declaration order. */
    val modes: List<MelodyAncMode>,
    /** The「降噪效果」strength mapping, or `null` when the Definition has none (M4.3b D-15). */
    val strength: MelodyAncStrengthDefinition? = null,
    /** The action that selects a parent mode (M5.1 D-18), or `null` when it cannot be derived. */
    val modeAction: String? = null,
    /** Argument name of [modeAction] as declared by the Definition, or `null`. */
    val modeParam: String? = null,
    /** Argument name of [strength]'s action as declared by the Definition, or `null`. */
    val strengthParam: String? = null,
) {
    val isEmpty: Boolean get() = modes.isEmpty()

    companion object {
        val EMPTY: MelodyAncPlan = MelodyAncPlan(MelodyAncDefinition.DEFAULT_UI_VERSION, emptyList())
    }
}

/**
 * Maps a Definition's integer `support.productType` to the official `WhitelistConfigDTO.type` string
 * (MELODY_BRIDGE_SPEC §4.2, HANDOFF_MELODY_M3_PLAN.md §4 M3.0/M3.2).
 *
 * The M3.-1 export (94 real entries) shows `content.type` is a **form-factor** token, not a numeric
 * code: `N` covers the neckband models (OPPO Enco M3x, OnePlus Bullets Wireless), `O1` the clip/open
 * models (Enco Clip / Buds Clip / Open Buds), and `T1` / `T2` the TWS families. `DeviceInfo.mProductType`
 * is a separate integer field, so the export cannot tell us the numeric -> token mapping; M3 defines the
 * table below and treats every unmapped value as "leave the template neutral" instead of inventing a
 * token. The 1:1 values are provisional and are re-checked against a whitelisted device in M3.5.
 */
object MelodyProductType {

    /** Matches [com.Fusion.Btremix.definition.api.MelodySupportDefinition.DEFAULT_PRODUCT_TYPE]. */
    const val DEFAULT: Int = 1

    const val TWS_FIRST_GEN: Int = 1
    const val TWS_SECOND_GEN: Int = 2
    const val NECKBAND: Int = 3
    const val CLIP_OPEN: Int = 4

    /** Every `content.type` value observed in the M3.-1 export. */
    val OBSERVED_TYPES: Set<String> = setOf("T1", "T2", "N", "O1")

    /** Official form-factor token for [productType], or `null` when M3 has no mapping for it. */
    fun officialType(productType: Int): String? = when (productType) {
        TWS_FIRST_GEN -> "T1"
        TWS_SECOND_GEN -> "T2"
        NECKBAND -> "N"
        CLIP_OPEN -> "O1"
        else -> null
    }
}

/**
 * The destination one Definition `ui` node routes to (M4.3c, `HANDOFF_MELODY_M4_PLAN.md` §3 M4.3c
 * routing table). [BATTERY] / [ANC_MODE] / [ANC_STRENGTH] are the host-native domains and produce no
 * custom row; [ADVANCED] is the self-built「高级功能」group.
 */
enum class MelodyUiDomain {
    BATTERY,
    ANC_MODE,
    ANC_STRENGTH,
    ADVANCED,
}
