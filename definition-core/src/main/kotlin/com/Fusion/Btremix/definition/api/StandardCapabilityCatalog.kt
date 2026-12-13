package com.Fusion.Btremix.definition.api

import com.Fusion.Btremix.definition.api.StateDefinitionType.BOOLEAN
import com.Fusion.Btremix.definition.api.StateDefinitionType.ENUM
import com.Fusion.Btremix.definition.api.StateDefinitionType.INTEGER
import com.Fusion.Btremix.definition.api.StateDefinitionType.STRING

/** Shared vocabulary for presentation. These are semantic keys, not runtime capability tokens. */
object StandardCapabilityCatalog {
    enum class Domain(val id: String, val title: String) {
        BATTERY("std.battery", "电量状态"),
        ANC("std.anc", "声音控制与降噪"),
        WEAR("std.wear", "佩戴与交互"),
        EQ("std.eq", "音效与均衡器"),
        AUDIO("std.audio", "声音质量与空间音效"),
        CONTROLS("std.controls", "触控与按键"),
        DEVICE("std.device", "设备信息与工具"),
    }

    data class Entry(
        val domain: Domain,
        val title: String,
        val types: Set<StateDefinitionType>,
        val action: String? = null,
    )

    private val entries = buildMap {
        fun add(key: String, title: String, domain: Domain, type: StateDefinitionType, action: String? = null) {
            put(key, Entry(domain, title, setOf(type), action))
        }
        for ((side, label) in mapOf("left" to "左耳", "right" to "右耳", "case" to "充电盒")) {
            add("battery.$side", label, Domain.BATTERY, INTEGER)
            add("battery.${side}Charging", "${label}充电中", Domain.BATTERY, BOOLEAN)
        }
        add("ancMode", "降噪模式", Domain.ANC, ENUM, "anc.setMode")
        put("ancLevel", Entry(Domain.ANC, "降噪强度", setOf(INTEGER, ENUM), "anc.setLevel"))
        add("wear.both", "双耳佩戴", Domain.WEAR, BOOLEAN)
        add("wear.left", "左耳佩戴", Domain.WEAR, BOOLEAN)
        add("wear.right", "右耳佩戴", Domain.WEAR, BOOLEAN)
        add("wear.autoPause", "自动暂停", Domain.WEAR, BOOLEAN, "wear.setAutoPause")
        add("eq.preset", "均衡器预设", Domain.EQ, ENUM, "eq.setPreset")
        for ((key, title) in mapOf(
            "spatial" to "空间音效", "lowLatency" to "低延迟",
            "multipoint" to "多设备连接", "upscaling" to "音质增强",
        )) {
            put("audio.$key", Entry(Domain.AUDIO, title, setOf(BOOLEAN, ENUM), "audio.set${key.replaceFirstChar(Char::uppercase)}"))
        }
        add("device.firmwareVersion", "固件版本", Domain.DEVICE, STRING)
        add("device.hardwareVersion", "硬件版本", Domain.DEVICE, STRING)
    }

    val buttons = mapOf(
        "battery.refresh" to (Domain.BATTERY to "刷新电量"),
        "device.findLeft" to (Domain.DEVICE to "查找左耳"),
        "device.findRight" to (Domain.DEVICE to "查找右耳"),
        "device.reboot" to (Domain.DEVICE to "重启设备"),
    )

    fun entry(key: String): Entry? {
        entries[key]?.let { return it }
        if (!key.startsWith("controls.") || key == "controls.") return null
        val name = key.substringAfter('.')
        val label = when (name) {
            "leftTap" -> "左耳轻触"
            "rightTap" -> "右耳轻触"
            "leftLongPress" -> "左耳长按"
            "rightLongPress" -> "右耳长按"
            else -> name
        }
        return Entry(Domain.CONTROLS, label, setOf(ENUM), "controls.set${name.replaceFirstChar(Char::uppercase)}")
    }

    fun match(state: StateDefinition): Entry? = entry(state.key)?.takeIf { state.type in it.types }

    fun states(definition: LoadedDeviceDefinition): List<StateDefinition> =
        entries.keys.mapNotNull(definition.states::get) +
            definition.states.values.filter { it.key.startsWith("controls.") }.sortedBy { it.key }

    fun containsStandardKey(definition: LoadedDeviceDefinition): Boolean =
        definition.states.values.any { match(it) != null } || definition.actions.keys.any { id ->
            id in buttons || id.startsWith("controls.set") || entries.values.any { it.action == id }
        }

    /** Only expose a writer when one value can satisfy the action's contract. */
    fun writer(
        definition: LoadedDeviceDefinition,
        state: StateDefinition,
        id: String? = match(state)?.action,
    ): ActionDefinition? {
        val action = id?.let(definition.actions::get) ?: return null
        val param = action.parameters.firstOrNull() ?: return null
        if (action.parameters.drop(1).any { it.required }) return null
        if (param.type != state.type && !(state.type == ENUM && param.type == STRING)) return null
        if (param.type == ENUM) {
            val allowed = param.effectiveEnumValues(definition.enums).keys
            if (!allowed.containsAll(state.effectiveEnumValues(definition.enums).keys)) return null
        }
        if (param.min != null && (state.min ?: 0.0) < param.min) return null
        if (param.max != null && (state.max ?: 100.0) > param.max) return null
        return action
    }
}
