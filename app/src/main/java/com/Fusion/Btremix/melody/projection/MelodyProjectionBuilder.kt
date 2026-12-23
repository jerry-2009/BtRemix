package com.Fusion.Btremix.melody.projection

import com.Fusion.Btremix.definition.api.MelodyProductId
import com.Fusion.Btremix.definition.api.MelodyAncStrengthDefinition
import com.Fusion.Btremix.definition.api.MelodyAncMode
import com.Fusion.Btremix.definition.api.MelodySupportDefinition
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.melody.api.MelodyBindingsPolicy
import com.Fusion.Btremix.melody.api.MelodyPanelGroup
import com.Fusion.Btremix.melody.api.MelodyPanelRow
import com.Fusion.Btremix.melody.config.MelodyManagedDevice

/** Supplies the whitelist template JSON for a Definition-declared path; `null` when unreadable. */
fun interface MelodyTemplateSource {
    fun read(path: String): String?
}

/** Which template the projection was actually composed from (HANDOFF_MELODY_M3_PLAN.md §4 M3.2). */
enum class MelodyTemplateUse {
    /** The Definition's `support.templateWhitelist` (or the default when none was declared). */
    DECLARED,

    /** The declared path was missing/corrupt, so the built-in APK asset was used instead. */
    FALLBACK,

    /** No usable template at all: the Spec §5.4 minimal field set was synthesized. */
    MINIMAL,
}

/**
 * The projection envelope plus the diagnostics the binder logs (`melody.whitelist.template_missing`,
 * and the template source on `melody.projection.built`). Kept separate from the JSON so the caller can
 * report the degradation without re-parsing or guessing.
 */
data class MelodyProjection(
    val json: String,
    val templateUse: MelodyTemplateUse,
) {
    /** A structurally complete template (declared or built-in fallback) was used. */
    val templateFound: Boolean get() = templateUse != MelodyTemplateUse.MINIMAL

    /** The declared path could not be used; the builder fell back and/or degraded. */
    val templateMissing: Boolean get() = templateUse != MelodyTemplateUse.DECLARED

    /** No template at all: the whitelist is the minimal field set (Spec §5.4 item 4). */
    val degraded: Boolean get() = templateUse == MelodyTemplateUse.MINIMAL
}

/**
 * Turns a managed device into the envelope the Melody hook consumes (MELODY_BRIDGE_SPEC §5.4, §12 M3;
 * HANDOFF_MELODY_M3_PLAN.md §2.2 / §4 M3.1 / §4 M3.2).
 *
 * The host's `WhitelistConfigDTO.Function` has 135 fields and inventing them is exactly the risk §5.4
 * calls out, so the neutral template captured in M3.-1 keeps the structure and this builder only
 * overrides the *identity* fields plus the capability switches enabled by [MelodyCapabilityMap].
 *
 * Template handling follows §5.4 item 4 (M3-D4): the Definition points at an APK asset, and when that
 * asset is missing or corrupt the builder falls back to the built-in template and reports
 * [MelodyTemplateUse.FALLBACK]; when even that is unusable it degrades to the minimal field set and
 * reports [MelodyTemplateUse.MINIMAL]. Neither case is silent and neither throws.
 *
 * Resolution order for the product id follows M3-D2: caller-provided instance value, then the
 * Definition's `support.productId`, then the template id, and finally a stable MAC-derived id so a
 * Definition can omit a physical product id without losing the host's required identity.
 */
class MelodyProjectionBuilder(
    private val templates: MelodyTemplateSource,
    /**
     * Capability switches this builder is allowed to turn on. Defaults to
     * [MelodyCapabilityMap.ENABLED_IN_M4] (the M4.1 set); passing [MelodyCapabilityMap.ENABLED_IN_M3]
     * reproduces the neutral M3-D7 envelope, which the JVM tests pin.
     */
    private val enabledCapabilities: Set<String> = MelodyCapabilityMap.ENABLED_IN_M4,
    /**
     * Raw `WhitelistConfigDTO$Function` fields forced on top of the rule table, bypassing
     * `providedBy` gating. **Debug builds only** (M4.1 capability-location experiment,
     * [MelodyCapabilityDebug]); empty in release, where the rule table is the only writer.
     */
    private val capabilityOverrides: Map<String, JsonValue> = emptyMap(),
    /** Optional check for whether a managed package ships a PNG `assets/icon.png` (Phase D). */
    private val hasCustomIcon: (String) -> Boolean = { false },
    private val hasPackageIcon: (String) -> Boolean = { false },
) {

    fun build(
        device: MelodyManagedDevice,
        instanceProductId: String? = null,
        liveState: Map<String, StateEntry> = emptyMap(),
    ): String = project(device, instanceProductId, liveState).json

    fun project(
        device: MelodyManagedDevice,
        instanceProductId: String? = null,
        liveState: Map<String, StateEntry> = emptyMap(),
    ): MelodyProjection {
        val declaredPath =
            device.melody.support.templateWhitelist ?: MelodySupportDefinition.DEFAULT_TEMPLATE_WHITELIST
        val declared = readTemplate(declaredPath)
        val fallback = if (declared == null && declaredPath != MelodySupportDefinition.DEFAULT_TEMPLATE_WHITELIST) {
            readTemplate(MelodySupportDefinition.DEFAULT_TEMPLATE_WHITELIST)
        } else {
            null
        }
        val template = declared ?: fallback
        val templateUse = when {
            declared != null -> MelodyTemplateUse.DECLARED
            fallback != null -> MelodyTemplateUse.FALLBACK
            else -> MelodyTemplateUse.MINIMAL
        }
        val whitelist = template
            ?.let { applyTemplate(it, device, instanceProductId, liveState) }
            ?: minimalWhitelist(device, instanceProductId, liveState)
        val resolvedBindings = MelodyCapabilityMap.resolveBindings(device.definition)
        val envelope = JsonValue.Object(
            linkedMapOf(
                "version" to JsonValue.NumberValue(ENVELOPE_VERSION.toString()),
                "mac" to JsonValue.StringValue(device.mac),
                "definition" to JsonValue.Object(
                    linkedMapOf<String, JsonValue>(
                        "id" to JsonValue.StringValue(device.definition.manifest.id),
                        "version" to JsonValue.StringValue(device.definition.manifest.version),
                        "productType" to JsonValue.NumberValue(device.melody.support.productType.toString()),
                        "suppressTransport" to JsonValue.BooleanValue(device.melody.support.suppressMelodyTransport),
                        "hasIcon" to JsonValue.BooleanValue(hasCustomIcon(device.mac) || hasPackageIcon(device.definition.manifest.id)),
                    ).apply {
                        device.melody.support.hostVersions?.let { put("hostVersions", JsonValue.StringValue(it)) }
                    },
                ),
                "bindings" to bindingsJson(resolvedBindings),
                "whitelist" to whitelist,
                "panel" to panel(device, liveState),
                "anc" to anc(device, liveState),
            ),
        )
        return MelodyProjection(json = JsonWriter.write(envelope), templateUse = templateUse)
    }

    /**
     * A template counts as usable only when it parses to an object that actually carries the
     * `Function` field set: a truncated-but-syntactically-valid file must not silently degrade the
     * capability handling (Spec §5.4 item 4).
     */
    private fun readTemplate(path: String): JsonValue.Object? {
        val parsed = templates.read(path)?.let { text ->
            runCatching { JsonParser.parse(text) as? JsonValue.Object }.getOrNull()
        } ?: return null
        val function = parsed.values["function"] as? JsonValue.Object ?: return null
        return if (function.values.isEmpty()) null else parsed
    }

    private fun applyTemplate(
        template: JsonValue.Object,
        device: MelodyManagedDevice,
        instanceProductId: String?,
        liveState: Map<String, StateEntry>,
    ): JsonValue.Object {
        val fields = LinkedHashMap(template.values)
        val templateId = (template.values["id"] as? JsonValue.StringValue)?.value
        applyIdentity(fields, device, instanceProductId, templateId)
        (template.values["function"] as? JsonValue.Object)?.let { function ->
            val switchable = LinkedHashMap(function.values)
            functionOverrides(device, liveState).forEach { (key, value) ->
                switchable[key] = value
            }
            fields["function"] = JsonValue.Object(switchable)
        }
        return JsonValue.Object(fields)
    }

    private fun functionOverrides(
        device: MelodyManagedDevice,
        liveState: Map<String, StateEntry>,
    ): Map<String, JsonValue> =
        if (capabilityOverrides.isEmpty()) {
            MelodyCapabilityMap.overrides(device.definition, enabledCapabilities, liveState)
        } else {
            LinkedHashMap<String, JsonValue>()
                .apply { putAll(MelodyCapabilityMap.overrides(device.definition, enabledCapabilities, liveState)) }
                .apply { putAll(capabilityOverrides) }
        }

    private fun minimalWhitelist(
        device: MelodyManagedDevice,
        instanceProductId: String?,
        liveState: Map<String, StateEntry>,
    ): JsonValue.Object {
        val fields = linkedMapOf<String, JsonValue>(
            "brand" to JsonValue.NullValue,
            "btDelayReport" to JsonValue.NullValue,
            "children" to JsonValue.NullValue,
            "coreFrom" to JsonValue.NumberValue("0"),
            "defaultColor" to JsonValue.NumberValue("-1"),
            "function" to JsonValue.Object(minimalFunction(device, liveState)),
            "fuzzyMatchName" to JsonValue.BooleanValue(false),
            "id" to JsonValue.NullValue,
            "minRssi" to JsonValue.NumberValue("50"),
            "minVersion" to JsonValue.NumberValue("0"),
            "name" to JsonValue.NullValue,
            "opsPodsVersion" to JsonValue.NumberValue("0"),
            "podsVersion" to JsonValue.NumberValue("0"),
            "protocolType" to JsonValue.NullValue,
            "rssi" to JsonValue.NullValue,
            "supportRlmDeviceFunction" to JsonValue.BooleanValue(false),
            "supportSpp" to JsonValue.BooleanValue(false),
            "type" to JsonValue.NullValue,
            "uuid" to JsonValue.NullValue,
        )
        applyIdentity(fields, device, instanceProductId, templateId = null)
        return JsonValue.Object(fields)
    }

    /** The structural parameters that stay valid even without the capability table (`batteryRadix`). */
    private fun minimalFunction(
        device: MelodyManagedDevice,
        liveState: Map<String, StateEntry>,
    ): Map<String, JsonValue> {
        val function = linkedMapOf<String, JsonValue>("batteryRadix" to JsonValue.NumberValue("10"))
        functionOverrides(device, liveState).forEach { (key, value) ->
            function[key] = value
        }
        return function
    }

    /**
     * Identity overlay shared by the template and minimal paths (Spec §5.4 item 2): `name`, `brand`,
     * `type`, `uuid`, `supportSpp` and the product id. Optional fields only overwrite when the
     * Definition (or the caller's instance value) actually provides them.
     */
    private fun applyIdentity(
        fields: MutableMap<String, JsonValue>,
        device: MelodyManagedDevice,
        instanceProductId: String?,
        templateId: String?,
    ) {
        val support = device.melody.support
        fields["name"] = JsonValue.StringValue(device.customName ?: support.name)
        fields["brand"] = JsonValue.StringValue(support.brand ?: support.name)
        fields["supportSpp"] = JsonValue.BooleanValue(support.supportSpp)
        support.uuid?.let { fields["uuid"] = JsonValue.StringValue(it) }
        MelodyProductType.officialType(support.productType)
            ?.let { fields["type"] = JsonValue.StringValue(it) }
        val productId = resolveHexId(instanceProductId, support.productId, templateId)
            ?: MelodyProductId.derivedHexForMac(device.mac)
        fields["id"] = JsonValue.StringValue(productId)
    }

    /**
     * M3-D2 order: instance value -> Definition `support.productId` -> template id -> MAC-derived id.
     *
     * The final fallback exists because the host cannot represent an absent product id: both its
     * whitelist identity and `DeviceInfo.mProductId` require one. Definitions may omit the field and
     * still receive a stable identity scoped to the paired MAC.
     */
    private fun resolveHexId(instanceProductId: String?, definitionProductId: String?, templateId: String?): String? {
        val candidate = instanceProductId ?: definitionProductId ?: return templateId
        val normalized = MelodyProductId.normalizeOrNull(candidate) ?: return templateId
        return normalized.toLongOrNull()?.let(MelodyProductId::toHexId) ?: templateId
    }

    private fun panel(
        device: MelodyManagedDevice,
        liveState: Map<String, StateEntry>,
    ): JsonValue.Object {
        val panel = device.definition.effectiveMelody?.panel ?: device.melody.panel
        val sectionTitle = panel.sectionTitle ?: device.definition.manifest.displayName
        val fields = linkedMapOf<String, JsonValue>(
            "sectionTitle" to JsonValue.StringValue(sectionTitle),
            "hideSections" to strings(panel.hideSections),
            "hideKeys" to strings(panel.hideKeys),
            "greyKeys" to strings(panel.greyKeys),
        )
        val groups = MelodyUiRouting.advancedGroups(device.definition, sectionTitle, liveState)
        if (groups.isNotEmpty()) {
            fields["group"] = panelGroup(groups.first())
            fields["groups"] = JsonValue.Array(groups.map(::panelGroup))
        }
        return JsonValue.Object(fields)
    }

    private fun bindingsJson(bindings: MelodyBindingsPolicy): JsonValue.Object {
        val battery = linkedMapOf<String, JsonValue>(
            "left" to JsonValue.StringValue(bindings.batteryLeft),
            "right" to JsonValue.StringValue(bindings.batteryRight),
            "case" to JsonValue.StringValue(bindings.batteryCaseKeys.first()),
            "caseKeys" to strings(bindings.batteryCaseKeys),
        ).apply {
            bindings.batteryLeftCharging?.let { put("leftCharging", JsonValue.StringValue(it)) }
            bindings.batteryRightCharging?.let { put("rightCharging", JsonValue.StringValue(it)) }
            bindings.batteryCaseCharging?.let { put("caseCharging", JsonValue.StringValue(it)) }
        }
        val anc = linkedMapOf<String, JsonValue>(
            "modeState" to JsonValue.StringValue(bindings.ancModeState),
            "levelState" to JsonValue.StringValue(bindings.ancLevelState),
        ).apply {
            bindings.ancModeAction?.let { put("modeAction", JsonValue.StringValue(it)) }
            bindings.ancModeParam?.let { put("modeParam", JsonValue.StringValue(it)) }
            bindings.ancLevelAction?.let { put("levelAction", JsonValue.StringValue(it)) }
            bindings.ancLevelParam?.let { put("levelParam", JsonValue.StringValue(it)) }
        }
        val wear = linkedMapOf<String, JsonValue>(
            "bothInEar" to JsonValue.StringValue(bindings.wearKeys.first()),
            "keys" to strings(bindings.wearKeys),
        ).apply {
            bindings.wearLeft?.let { put("leftInEar", JsonValue.StringValue(it)) }
            bindings.wearRight?.let { put("rightInEar", JsonValue.StringValue(it)) }
        }
        return JsonValue.Object(
            linkedMapOf<String, JsonValue>(
                "battery" to JsonValue.Object(battery),
                "anc" to JsonValue.Object(anc),
                "wear" to JsonValue.Object(wear),
            ).apply {
                if (bindings.nativeRoutedStates.isNotEmpty()) {
                    put("nativeRoutedStates", strings(bindings.nativeRoutedStates.sorted()))
                }
                if (bindings.nativeRoutedActions.isNotEmpty()) {
                    put("nativeRoutedActions", strings(bindings.nativeRoutedActions.sorted()))
                }
            },
        )
    }

    /** Serialises the routed「高级功能」group into the envelope `panel.group` node (M4.3c). */
    private fun panelGroup(group: MelodyPanelGroup): JsonValue.Object = JsonValue.Object(
        linkedMapOf(
            "key" to JsonValue.StringValue(group.key),
            "title" to JsonValue.StringValue(group.title),
            "rows" to JsonValue.Array(group.rows.map(::panelRow)),
        ),
    )

    private fun panelRow(row: MelodyPanelRow): JsonValue.Object {
        val fields = linkedMapOf<String, JsonValue>(
            "kind" to JsonValue.StringValue(row.kind.wire),
            "key" to JsonValue.StringValue(row.key),
            "title" to JsonValue.StringValue(row.title),
        )
        row.state?.let { fields["state"] = JsonValue.StringValue(it) }
        row.action?.let { fields["action"] = JsonValue.StringValue(it) }
        // M4.4: the execute argument name + declared state type, so the host can rebuild the exact
        // `DeviceAction` the Compose renderer would send without owning the Definition.
        row.param?.let { fields["param"] = JsonValue.StringValue(it) }
        row.valueType?.let { fields["valueType"] = JsonValue.StringValue(it) }
        if (row.args.isNotEmpty()) {
            // Typed literal args (Button): `{ "<name>": { "type": "...", "value": "..." } }`.
            fields["args"] = JsonValue.Object(
                row.args.mapValues { (_, arg) ->
                    JsonValue.Object(
                        linkedMapOf(
                            "type" to JsonValue.StringValue(arg.type),
                            "value" to JsonValue.StringValue(arg.value),
                        ),
                    )
                },
            )
        }
        if (row.options.isNotEmpty()) {
            fields["options"] = JsonValue.Array(row.options.map(JsonValue::StringValue))
            fields["labels"] = JsonValue.Array(row.optionLabels.map(JsonValue::StringValue))
        }
        row.min?.let { fields["min"] = JsonValue.NumberValue(formatNumber(it)) }
        row.max?.let { fields["max"] = JsonValue.NumberValue(formatNumber(it)) }
        row.step?.let { fields["step"] = JsonValue.NumberValue(formatNumber(it)) }
        row.unit?.let { fields["unit"] = JsonValue.StringValue(it) }
        row.target?.let { fields["target"] = JsonValue.StringValue(it) }
        if (row.unavailable) fields["unavailable"] = JsonValue.BooleanValue(true)
        return JsonValue.Object(fields)
    }

    /** Whole numbers are written without a decimal point so the envelope stays byte-stable. */
    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0 && value.isFinite()) value.toLong().toString() else value.toString()

    /** The `melody.anc` node, resolved to the concrete table the host will render (M4.3b D-12). */
    private fun anc(
        device: MelodyManagedDevice,
        liveState: Map<String, StateEntry>,
    ): JsonValue.Object {
        val plan = MelodyCapabilityMap.ancPlan(device.definition, liveState)
        val fields = linkedMapOf<String, JsonValue>(
            "uiVersion" to JsonValue.NumberValue(plan.uiVersion.toString()),
            "modes" to JsonValue.Array(plan.modes.map(::ancMode)),
        )
        // M4.3b D-15: the「降噪效果」level mapping travels with the table so the host process can
        // project the selected child position without having the Definition.
        plan.strength?.let { fields["strength"] = ancStrength(it) }
        // M5.1 D-18: the redirect mapping's action ids/argument names. Derived by the Definition and
        // carried here so the host hook never has to hard-code a package's action vocabulary.
        plan.modeAction?.let { fields["modeAction"] = JsonValue.StringValue(it) }
        plan.modeParam?.let { fields["modeParam"] = JsonValue.StringValue(it) }
        plan.strengthParam?.let { fields["strengthParam"] = JsonValue.StringValue(it) }
        return JsonValue.Object(fields)
    }

    private fun ancMode(mode: MelodyAncMode): JsonValue.Object {
        val fields = linkedMapOf<String, JsonValue>(
            "modeType" to JsonValue.NumberValue(mode.modeType.toString()),
            "protocolIndex" to JsonValue.NumberValue(mode.protocolIndex.toString()),
            "state" to JsonValue.StringValue(mode.state),
        )
        // A missing label means "the client hook has no text to write"; omit the field rather than
        // travelling a null, so the node stays exactly the D-12 shape.
        mode.label?.let { fields["label"] = JsonValue.StringValue(it) }
        return JsonValue.Object(fields)
    }

    private fun ancStrength(strength: MelodyAncStrengthDefinition): JsonValue.Object {
        val fields = linkedMapOf<String, JsonValue>(
            "state" to JsonValue.StringValue(strength.state),
            "action" to JsonValue.StringValue(strength.action),
            "levels" to JsonValue.Array(
                strength.levels.map { level ->
                    JsonValue.Object(
                        linkedMapOf<String, JsonValue>(
                            "modeType" to JsonValue.NumberValue(level.modeType.toString()),
                            "protocolIndex" to JsonValue.NumberValue(level.protocolIndex.toString()),
                            "level" to JsonValue.NumberValue(level.level.toString()),
                        ).apply {
                            level.enumValue?.let { put("enumValue", JsonValue.StringValue(it)) }
                        },
                    )
                },
            ),
        )
        return JsonValue.Object(fields)
    }

    private fun strings(values: List<String>): JsonValue =
        JsonValue.Array(values.map(JsonValue::StringValue))

    companion object {
        /** Envelope wire version; a bump invalidates any host-side cache (M3 plan §2.2). */
        /**
         * Wire version of the projection envelope. M4.4 bumped it 1 -> 2: `panel.group.rows[]` gained
         * `param`/`valueType` and typed `Button` args, so a persisted v1 envelope must be re-pulled
         * (a stale one cannot wire its rows to `execute`).
         */
        /**
         * M5.1 bumped it 2 -> 3: the `anc` node gained `modeAction` / `modeParam` / `strengthParam`,
         * which the M5 redirect needs. A persisted v2 envelope would silently fail the redirect
         * (`unmapped`) until a re-pull, so the version gate is what makes the new fields land.
         */
        // v5 introduces top-level `bindings`, dynamic feature-gated envelopes, `panel.groups[]`,
        // and `LINK` rows for safe DeepLink routing.
        const val ENVELOPE_VERSION: Int = 5
    }
}
