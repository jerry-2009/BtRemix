package com.Fusion.Btremix.melody.projection

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.MelodyPanelDefinition
import com.Fusion.Btremix.definition.api.MelodySectionPresentation
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.ui.UiNodeGateEvaluator
import com.Fusion.Btremix.definition.ui.stateLabel
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.MelodyDeepLinkContract
import com.Fusion.Btremix.melody.api.MelodyPanelActionArgs
import com.Fusion.Btremix.melody.api.MelodyPanelArg
import com.Fusion.Btremix.melody.api.MelodyPanelGroup
import com.Fusion.Btremix.melody.api.MelodyPanelRow
import com.Fusion.Btremix.melody.api.MelodyPanelRowKind

/**
 * Routes the Definition's `ui` tree into the self-built「高级功能」group (M4.3c, decision D-8,
 * `HANDOFF_MELODY_M4_PLAN.md` §3 M4.3c).
 *
 * Ownership is decided **per node** from the state/action it is bound to, via
 * [MelodyCapabilityMap.domainOf]; no per-node configuration field is added to the schema. Nodes in a
 * host-native domain (battery -> header, ANC mode/strength -> native `noise` group) are dropped, the
 * rest become [MelodyPanelRow]s. Containers (`Column`, `Section`) are transparent: M4.3c builds a
 * single category, so the group title comes from `panel.sectionTitle` and the node titles are
 * preserved on the rows.
 *
 * The whole function is pure and Definition-driven, which is what lets the routing contract - and
 * each node -> row mapping - be pinned by JVM tests instead of only on a phone. `null` means "the
 * Definition has no non-native control", and the caller then inserts nothing.
 */
object MelodyUiRouting {

    fun advancedGroup(
        definition: LoadedDeviceDefinition,
        sectionTitle: String? = null,
        liveState: Map<String, StateEntry> = emptyMap(),
    ): MelodyPanelGroup? = advancedGroups(definition, sectionTitle, liveState).firstOrNull()

    fun advancedGroups(
        definition: LoadedDeviceDefinition,
        sectionTitle: String? = null,
        liveState: Map<String, StateEntry> = emptyMap(),
    ): List<MelodyPanelGroup> {
        val fallbackTitle = sectionTitle?.takeIf { it.isNotBlank() } ?: definition.manifest.displayName
        val stateValues = if (liveState.isEmpty()) emptyMap() else liveState.mapValues { (_, entry) -> entry.value }
        val usedKeys = HashSet<String>()
        val buckets = mutableListOf<Pair<String?, MutableList<MelodyPanelRow>>>()
        var looseBucket: MutableList<MelodyPanelRow>? = null

        fun ensureLooseBucket(): MutableList<MelodyPanelRow> =
            looseBucket ?: mutableListOf<MelodyPanelRow>().also {
                looseBucket = it
                buckets += (null as String?) to it
            }

        definition.effectiveUi.children.forEach { top ->
            val topEval = UiNodeGateEvaluator.evaluate(top, parentEnabled = true, definition = definition, stateValues = stateValues)
            if (!topEval.visible) return@forEach
            when (top) {
                is UiNode.Section -> when (top.melodyPresentation) {
                    MelodySectionPresentation.HIDDEN -> Unit
                    MelodySectionPresentation.LINK -> {
                        val row = linkRow(
                            title = top.title,
                            subtitleState = null,
                            target = top.linkTarget ?: "device",
                            id = top.id,
                            unavailable = !topEval.enabled,
                        )
                        if (row != null) {
                            ensureLooseBucket() += row.copy(key = uniqueKey(row.key, usedKeys))
                        }
                    }
                    MelodySectionPresentation.INLINE -> {
                        val sectionRows = mutableListOf<MelodyPanelRow>()
                        walk(definition, top.children, sectionRows, usedKeys, stateValues, topEval.enabled)
                        if (sectionRows.isNotEmpty()) {
                            buckets += top.title.takeIf { it.isNotBlank() } to sectionRows
                        }
                    }
                }
                else -> {
                    val out = ensureLooseBucket()
                    walk(definition, listOf(top), out, usedKeys, stateValues, parentEnabled = true)
                }
            }
        }

        val nonEmpty = buckets.filter { it.second.isNotEmpty() }
        if (nonEmpty.isEmpty()) return emptyList()
        if (nonEmpty.size == 1) {
            return listOf(
                MelodyPanelGroup(
                    key = MelodyPanelGroup.ADVANCED_KEY,
                    title = fallbackTitle,
                    rows = nonEmpty.single().second,
                ),
            )
        }

        val result = mutableListOf<MelodyPanelGroup>()
        val overflow = mutableListOf<MelodyPanelRow>()
        nonEmpty.forEachIndexed { index, (bucketTitle, rows) ->
            if (index < MelodyPanelGroup.MAX_GROUPS) {
                val key = if (index == 0) MelodyPanelGroup.ADVANCED_KEY else "${MelodyPanelDefinition.CUSTOM_KEY_PREFIX}group_${index + 1}"
                val title = bucketTitle ?: fallbackTitle
                result += MelodyPanelGroup(key = key, title = title, rows = rows)
            } else {
                overflow += rows
            }
        }
        if (overflow.isNotEmpty()) {
            val last = result.removeAt(result.lastIndex)
            result += last.copy(rows = last.rows + overflow)
        }
        return result
    }

    private fun walk(
        definition: LoadedDeviceDefinition,
        nodes: List<UiNode>,
        rows: MutableList<MelodyPanelRow>,
        usedKeys: MutableSet<String>,
        stateValues: Map<String, StateValue>,
        parentEnabled: Boolean,
    ) {
        for (node in nodes) {
            val gate = UiNodeGateEvaluator.evaluate(node, parentEnabled, definition, stateValues)
            if (!gate.visible) continue
            val nodeEnabled = gate.enabled
            when (node) {
                is UiNode.Column -> walk(definition, node.children, rows, usedKeys, stateValues, nodeEnabled)
                is UiNode.Section -> when (node.melodyPresentation) {
                    MelodySectionPresentation.HIDDEN -> Unit
                    MelodySectionPresentation.LINK -> {
                        linkRow(node.title, null, node.linkTarget ?: "device", node.id, unavailable = !nodeEnabled)
                            ?.let { row -> rows += row.copy(key = uniqueKey(row.key, usedKeys)) }
                    }
                    MelodySectionPresentation.INLINE ->
                        walk(definition, node.children, rows, usedKeys, stateValues, nodeEnabled)
                }
                else -> rowOf(definition, node, nodeEnabled, gate.allowedOptions)?.let { row ->
                    rows += row.copy(key = uniqueKey(row.key, usedKeys))
                }
            }
        }
    }

    private fun rowOf(
        definition: LoadedDeviceDefinition,
        node: UiNode,
        nodeEnabled: Boolean,
        allowedOptions: List<String>,
    ): MelodyPanelRow? = when (node) {
        is UiNode.Switch -> rowOf(definition, MelodyPanelRowKind.SWITCH, node.id, node.state, node.action, extraUnavailable = !nodeEnabled)
        is UiNode.Segmented -> rowOf(
            definition,
            MelodyPanelRowKind.SEGMENTED,
            node.id,
            node.state,
            node.action,
            options = allowedOptions,
            extraUnavailable = !nodeEnabled,
        )
        is UiNode.Equalizer -> linkRow("均衡器", null, "eq", node.id, unavailable = !nodeEnabled)
        is UiNode.Slider -> rowOf(definition, MelodyPanelRowKind.SLIDER, node.id, node.state, node.action, extraUnavailable = !nodeEnabled)
        is UiNode.Value -> rowOf(definition, MelodyPanelRowKind.VALUE, node.id, node.state, action = null, extraUnavailable = !nodeEnabled)
        is UiNode.Text -> rowOf(
            definition,
            MelodyPanelRowKind.TEXT,
            node.id,
            node.state,
            action = null,
            title = node.text,
            extraUnavailable = !nodeEnabled,
        )
        is UiNode.Progress -> rowOf(definition, MelodyPanelRowKind.PROGRESS, node.id, node.state, action = null, extraUnavailable = !nodeEnabled)
        is UiNode.Link -> linkRow(node.title, node.subtitleState, node.target, node.id, unavailable = !nodeEnabled)
        is UiNode.Button -> {
            val typed = LinkedHashMap<String, MelodyPanelArg>(node.args.size)
            var argsOk = true
            for ((name, value) in node.args) {
                val arg = MelodyPanelActionArgs.argOf(value)
                if (arg == null) {
                    argsOk = false
                    break
                }
                typed[name] = arg
            }
            rowOf(
                definition,
                MelodyPanelRowKind.BUTTON,
                node.id,
                state = null,
                action = node.action,
                title = node.label,
                args = if (argsOk) typed else emptyMap(),
                extraUnavailable = !argsOk || !nodeEnabled,
            )
        }
        // Containers never reach here: `walk` expands them in place.
        is UiNode.Column, is UiNode.Section -> null
    }

    private fun linkRow(
        title: String,
        subtitleState: String?,
        target: String,
        id: String?,
        unavailable: Boolean,
    ): MelodyPanelRow? {
        val safeTarget = MelodyDeepLinkContract.sanitizeTarget(target) ?: return null
        val resolvedTitle = title.takeIf { it.isNotBlank() } ?: return null
        return MelodyPanelRow(
            kind = MelodyPanelRowKind.LINK,
            key = keyFor(id, subtitleState, safeTarget, resolvedTitle),
            title = resolvedTitle,
            state = subtitleState,
            unavailable = unavailable,
            target = safeTarget,
        )
    }

    private fun rowOf(
        definition: LoadedDeviceDefinition,
        kind: MelodyPanelRowKind,
        id: String?,
        state: String?,
        action: String?,
        title: String? = null,
        options: List<String> = emptyList(),
        args: Map<String, MelodyPanelArg> = emptyMap(),
        extraUnavailable: Boolean = false,
    ): MelodyPanelRow? {
        // Native domains are provided by the host; M4.3c must not duplicate them.
        if (MelodyCapabilityMap.domainOf(definition, state, action) != MelodyUiDomain.ADVANCED) return null
        val stateDefinition = state?.let { definition.states[it] }
        val actionKnown = action == null || definition.actions.containsKey(action)
        // A node whose state/action the Definition does not declare is still shown (its position in the
        // panel is useful), but greyed so the user cannot mistake it for a working control.
        val unavailable = (state != null && stateDefinition == null) || !actionKnown || extraUnavailable
        val resolvedTitle = title?.takeIf { it.isNotBlank() }
            ?: state?.let { definition.stateLabel(it) }
            ?: action
            ?: return null
        val optionLabels = options.map { option ->
            stateDefinition?.effectiveEnumValues(definition.enums)?.get(option)?.takeIf { it.isNotBlank() } ?: option
        }
        // M4.4: the execute argument name for the single-value kinds (`Switch`/`Segmented`/`Slider`).
        // Mirrors `DefinitionRenderer.actionParameter`: the action's first declared parameter, else
        // "value". Read-only nodes (no action) carry no param.
        val param = action
            ?.takeIf { it.isNotBlank() }
            ?.let { actionId ->
                MelodyPanelActionArgs.paramName(definition.actions[actionId]?.parameters?.firstOrNull()?.name)
            }
        return MelodyPanelRow(
            kind = kind,
            key = keyFor(id, state, action, resolvedTitle),
            title = resolvedTitle,
            state = state,
            action = action,
            param = param,
            valueType = stateDefinition?.type?.name?.lowercase(),
            args = args,
            options = options,
            optionLabels = optionLabels,
            min = stateDefinition?.min,
            max = stateDefinition?.max,
            step = stateDefinition?.step,
            unit = stateDefinition?.unit,
            unavailable = unavailable,
        )
    }

    /** `melody_bridge_<slug>`; the id/state/action keeps it stable across panel rebuilds. */
    private fun keyFor(id: String?, state: String?, action: String?, title: String): String {
        val base = id?.takeIf { it.isNotBlank() }
            ?: state?.takeIf { it.isNotBlank() }
            ?: action?.takeIf { it.isNotBlank() }
            ?: title
        val slug = base.map { if (it.isLetterOrDigit()) it else '_' }.joinToString("")
        return MelodyPanelDefinition.CUSTOM_KEY_PREFIX + slug
    }

    /** Two nodes may resolve to the same slug; the second (and later) get a deterministic suffix. */
    private fun uniqueKey(candidate: String, used: MutableSet<String>): String {
        if (used.add(candidate)) return candidate
        var index = 2
        while (!used.add(candidate + "_" + index)) index++
        return candidate + "_" + index
    }

}
