package com.Fusion.Btremix.melody.api

/** Precomputed, immutable per-device view derived once when a mirror or cold cache snapshot is installed. */
data class DeviceMirrorEntry(
    val mac: String,
    val support: MirrorSupportInfo?,
    val projectionJson: String?,
    val gateAllowed: Boolean,
    val identity: MelodyWhitelistIdentity?,
    val policy: MelodyDevicePolicy,
    val panel: MelodyPanelPolicy?,
    val anc: MelodyAncPolicy,
    val bindings: MelodyBindingsPolicy,
    val spatialTypes: List<Int>,
    val lifecycle: String,
    val iconRevision: Long,
    val rawValues: Map<String, WireValue>,
    val snapshot: MelodyBridgeCache.CachedSnapshot,
    val earphoneProjection: MelodyEarphoneProjection?,
)

/**
 * Atomic, immutable world state read directly by Melody hooks with zero locks and zero IPC.
 *
 * Swapped as a whole via `AtomicReference.set` on the single link worker thread whenever a new
 * `SharedMemory` mirror generation arrives (or on cold-start cache load / legacy v1 fallback).
 */
data class BridgeWorldState(
    val generation: Long,
    val diagnosticsEnabled: Boolean,
    val fromLiveMirror: Boolean,
    val managedMacs: List<String>,
    val managedMacSet: Set<String>,
    val devices: Map<String, DeviceMirrorEntry>,
) {
    companion object {
        const val DEFAULT_PANEL_TITLE: String = "BtRemix"

        val EMPTY = BridgeWorldState(
            generation = 0L,
            diagnosticsEnabled = false,
            fromLiveMirror = false,
            managedMacs = emptyList(),
            managedMacSet = emptySet(),
            devices = emptyMap(),
        )

        fun fromMirror(
            mirror: MirrorSnapshot,
            fallbackPanelTitle: String = DEFAULT_PANEL_TITLE,
            updatedAtMs: Long = System.currentTimeMillis(),
            gateAllows: (mac: String, hostVersions: String?) -> Boolean = { _, _ -> true },
        ): BridgeWorldState {
            val map = LinkedHashMap<String, DeviceMirrorEntry>(mirror.devices.size)
            for (device in mirror.devices) {
                val entry = buildDeviceEntry(
                    mac = device.mac,
                    support = device.support,
                    rawProjectionJson = device.projectionJson,
                    lifecycle = device.lifecycle,
                    iconRevision = device.iconRevision,
                    rawValues = device.states,
                    updatedAtMs = updatedAtMs,
                    fallbackPanelTitle = fallbackPanelTitle,
                    gateAllows = gateAllows,
                )
                map[entry.mac] = entry
            }
            val macs = map.keys.sorted()
            return BridgeWorldState(
                generation = mirror.generation,
                diagnosticsEnabled = mirror.diagnosticsEnabled,
                fromLiveMirror = true,
                managedMacs = macs,
                managedMacSet = macs.toSet(),
                devices = map,
            )
        }

        fun fromColdStore(
            store: MelodyProjectionStore,
            fallbackPanelTitle: String = DEFAULT_PANEL_TITLE,
            updatedAtMs: Long = store.updatedAtMs().takeIf { it > 0L } ?: System.currentTimeMillis(),
            gateAllows: (mac: String, hostVersions: String?) -> Boolean = { _, _ -> true },
        ): BridgeWorldState {
            val managed = store.managedMacs()
            if (managed.isEmpty()) return EMPTY
            val map = LinkedHashMap<String, DeviceMirrorEntry>(managed.size)
            for (rawMac in managed) {
                val mac = MelodyMac.normalize(rawMac)
                val entry = buildDeviceEntry(
                    mac = mac,
                    support = null,
                    rawProjectionJson = store.envelope(mac),
                    lifecycle = MelodyLifecycleWire.DISCONNECTED,
                    iconRevision = 0L,
                    rawValues = emptyMap(),
                    updatedAtMs = updatedAtMs,
                    fallbackPanelTitle = fallbackPanelTitle,
                    gateAllows = gateAllows,
                )
                map[mac] = entry
            }
            val macs = map.keys.sorted()
            return BridgeWorldState(
                generation = 0L,
                diagnosticsEnabled = false,
                fromLiveMirror = false,
                managedMacs = macs,
                managedMacSet = macs.toSet(),
                devices = map,
            )
        }

        fun buildDeviceEntry(
            mac: String,
            support: MirrorSupportInfo?,
            rawProjectionJson: String?,
            lifecycle: String,
            iconRevision: Long,
            rawValues: Map<String, WireValue>,
            updatedAtMs: Long = System.currentTimeMillis(),
            fallbackPanelTitle: String = DEFAULT_PANEL_TITLE,
            gateAllows: (mac: String, hostVersions: String?) -> Boolean = { _, _ -> true },
        ): DeviceMirrorEntry {
            val key = MelodyMac.normalize(mac)
            val gateAllowed = if (rawProjectionJson != null) {
                gateAllows(key, MelodyProviderMerge.hostVersionsOf(rawProjectionJson))
            } else {
                true
            }
            val gatedJson = if (gateAllowed) rawProjectionJson else null
            val identity = gatedJson?.let { MelodyProviderMerge.identityOf(it) }
            val policy = if (gatedJson != null) MelodyProviderMerge.policyOf(gatedJson) else MelodyDevicePolicy.NEUTRAL
            val bindings = if (gatedJson != null) MelodyProviderMerge.bindingsOf(gatedJson) else MelodyBindingsPolicy.DEFAULT
            val anc = if (gatedJson != null) MelodyProviderMerge.ancOf(gatedJson) ?: MelodyAncPolicy.NONE else MelodyAncPolicy.NONE
            val spatialTypes = if (gatedJson != null) MelodyProviderMerge.spatialTypesOf(gatedJson) else emptyList()
            val panel = if (gatedJson != null) {
                MelodyProviderMerge.panelOf(gatedJson, identity?.name ?: fallbackPanelTitle)
            } else {
                null
            }

            val battery = MelodyEarphoneBattery.ofStates(rawValues, bindings)
            val ancMode = MelodyAncStates.ofStates(rawValues, bindings.ancModeState)
            val ancLevel = MelodyAncStates.levelOfStates(rawValues, bindings.ancLevelState, anc.strength)
            val values = LinkedHashMap<String, String>()
            for ((stateKey, wireValue) in rawValues) {
                MelodyStateTexts.textOf(wireValue)?.let { values[stateKey] = it }
            }
            val wearBothInEar = bindings.bothInEar { candidate ->
                val raw = rawValues[candidate] ?: rawValues.entries
                    .firstOrNull { it.key.equals(candidate, ignoreCase = true) }
                    ?.value
                when (raw) {
                    is WireValue.Bool -> raw.value
                    is WireValue.Int32 -> raw.value != 0
                    is WireValue.Int64 -> raw.value != 0L
                    is WireValue.Text -> raw.value.equals("true", ignoreCase = true)
                    else -> null
                }
            }
            val cachedSnapshot = MelodyBridgeCache.CachedSnapshot(
                mac = key,
                lifecycle = lifecycle,
                stateKeys = rawValues.keys.sorted(),
                battery = battery,
                ancMode = ancMode,
                ancLevel = ancLevel,
                values = values,
                updatedAtMs = updatedAtMs,
                rawValues = rawValues,
                wearBothInEar = wearBothInEar,
            )
            val earphoneProjection = if (identity != null) {
                MelodyEarphoneProjection.from(
                    lifecycle = lifecycle,
                    battery = battery,
                    ancMode = ancMode,
                    ancModes = anc.modes,
                    ancLevel = ancLevel,
                    ancStrength = anc.strength,
                )
            } else {
                null
            }
            return DeviceMirrorEntry(
                mac = key,
                support = support,
                projectionJson = gatedJson,
                gateAllowed = gateAllowed,
                identity = identity,
                policy = policy,
                panel = panel,
                anc = anc,
                bindings = bindings,
                spatialTypes = spatialTypes,
                lifecycle = lifecycle,
                iconRevision = iconRevision,
                rawValues = rawValues,
                snapshot = cachedSnapshot,
                earphoneProjection = earphoneProjection,
            )
        }
    }
}
