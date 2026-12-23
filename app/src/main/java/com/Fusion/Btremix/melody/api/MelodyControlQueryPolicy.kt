package com.Fusion.Btremix.melody.api

/**
 * Pure-Kotlin query resolution policy for `com.oplus.melody.provider.EarphoneControlProvider.query`.
 *
 * Kept free of `android.*` / `XposedInterface` dependencies so every path, column contract, online
 * arbitration rule, and fail-open fallback is covered by fast JVM unit tests.
 */
object MelodyControlQueryPolicy {

    const val PATH_ACTIVE_DEVICE = "melody_method_active_device"
    const val PATH_NOISE_REDUCTION = "melody_method_noise_reduction"
    const val PATH_CONTROL_WEAR = "melody_method_control_wear"
    const val PATH_SPATIAL = "melody_method_spatial"

    /** ColorOS `EarphoneControlProvider` / `EarphoneController` `ContentObserver.onChange` flags. */
    const val NOTIFY_FLAG_SPATIAL_CHANGED = 257 // 0x101 (CODE_METHOD_SPATIAL + 1)
    const val NOTIFY_FLAG_NOISE_CHANGED = 513 // 0x201
    const val NOTIFY_FLAG_WEAR_BASE = 1280 // 0x500
    const val NOTIFY_FLAG_WEAR_LEFT = 16 // 0x10
    const val NOTIFY_FLAG_WEAR_RIGHT = 1 // 0x01
    const val NOTIFY_FLAG_WEAR_BOTH_IN_EAR = 1297 // 0x511

    val COLUMNS_ACTIVE_DEVICE: Array<String> = arrayOf("name", "address")
    val COLUMNS_NOISE_REDUCTION: Array<String> = arrayOf("name", "address", "type", "supports")
    val COLUMNS_CONTROL_WEAR: Array<String> = arrayOf("name", "address", "ear_left", "ear_right")
    val COLUMNS_SPATIAL: Array<String> = arrayOf("name", "address", "type", "supports")

    val ONLINE_LIFECYCLES: Set<String> = setOf("Connected", "Initializing", "Ready", "RefreshingState")

    private val MAC_QUERY_KEYS = listOf("address", "mac", "device_mac")

    data class ControlQueryResult(
        val columns: Array<String>,
        val rows: List<Array<Any?>>,
        val wearFallback: String? = null,
        val audioFallback: Boolean = false,
    )

    fun isOnline(lifecycle: String?): Boolean = lifecycle != null && lifecycle in ONLINE_LIFECYCLES

    fun controlNotifyFingerprint(
        online: Boolean,
        modeType: Int?,
        wearBothInEar: Boolean?,
        wearFlags: Int?,
        hasSpatial: Boolean = false,
    ): String = "$online|$modeType|$wearBothInEar|$wearFlags|$hasSpatial"

    /**
     * Maps live online/wear/ANC state to the ColorOS `ContentObserver.onChange(..., flags)` bitmask
     * consumed by SystemUI's `EarphoneController` (`0x500` base + left `0x10` + right `0x01`).
     */
    fun wearNotifyFlags(
        online: Boolean,
        wearBothInEar: Boolean?,
        hasAnc: Boolean,
    ): Int? {
        if (!online) return NOTIFY_FLAG_WEAR_BASE
        return when (wearBothInEar) {
            true -> NOTIFY_FLAG_WEAR_BOTH_IN_EAR
            false -> NOTIFY_FLAG_WEAR_BASE
            null -> if (hasAnc) NOTIFY_FLAG_WEAR_BOTH_IN_EAR else null
        }
    }

    /**
     * Strict official-first guard: returns `true` when [officialAddresses] is empty (no official
     * row) or every row belongs to our own [managedMacs] (stale/suppressed host entry for a device
     * we own). Any blank, non-MAC, or unmanaged official address returns `false`.
     */
    fun shouldReplaceOfficial(
        officialAddresses: List<String>,
        managedMacs: Set<String>,
    ): Boolean {
        if (officialAddresses.isEmpty()) return true
        val normalizedManaged = managedMacs.mapTo(HashSet()) { MelodyMac.normalize(it) }
        if (normalizedManaged.isEmpty()) return false
        return officialAddresses.all { raw ->
            val trimmed = raw.trim()
            trimmed.isNotEmpty() &&
                MelodyMac.isMacAddress(trimmed) &&
                MelodyMac.normalize(trimmed) in normalizedManaged
        }
    }

    fun extractReqMac(
        queryParameters: Map<String, String?>,
        selectionArgs: Array<String>?,
    ): String? {
        for (key in MAC_QUERY_KEYS) {
            val value = queryParameters[key]?.trim()
            if (!value.isNullOrEmpty() && MelodyMac.isMacAddress(value)) {
                return MelodyMac.normalize(value)
            }
        }
        val fromArgs = selectionArgs
            ?.mapNotNull { it.trim().takeIf(MelodyMac::isMacAddress) }
            ?.firstOrNull()
        return fromArgs?.let(MelodyMac::normalize)
    }

    fun resolve(
        pathSegment: String?,
        queryParameters: Map<String, String?>,
        selectionArgs: Array<String>?,
        managedMacs: Set<String>,
        snapshots: List<MelodyBridgeCache.CachedSnapshot>,
        nameOf: (String) -> String?,
        ancOf: (String) -> MelodyAncPolicy?,
        connectedAudioMacs: Set<String> = emptySet(),
        spatialTypesOf: (String) -> List<Int> = { emptyList() },
        phoneSpatialSupported: Boolean = false,
        currentSpatialType: Int = 0,
    ): ControlQueryResult? {
        val path = pathSegment?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (
            path != PATH_ACTIVE_DEVICE &&
            path != PATH_NOISE_REDUCTION &&
            path != PATH_CONTROL_WEAR &&
            path != PATH_SPATIAL
        ) {
            return null
        }
        val normalizedManaged = managedMacs.mapTo(HashSet()) { MelodyMac.normalize(it) }
        if (normalizedManaged.isEmpty()) return null

        val online = snapshots
            .asSequence()
            .map { it to MelodyMac.normalize(it.mac) }
            .filter { (snap, mac) -> mac in normalizedManaged && isOnline(snap.lifecycle) }
            .sortedByDescending { (snap, _) -> snap.updatedAtMs }
            .toList()

        val reqMac = extractReqMac(queryParameters, selectionArgs)
        val liveMatch = if (reqMac != null) {
            online.firstOrNull { (_, mac) -> mac == reqMac }
        } else {
            online.firstOrNull()
        }

        val snapshot: MelodyBridgeCache.CachedSnapshot?
        val mac: String
        val audioFallback: Boolean
        if (liveMatch != null) {
            snapshot = liveMatch.first
            mac = liveMatch.second
            audioFallback = false
        } else {
            val normalizedAudio = connectedAudioMacs.mapTo(LinkedHashSet()) { MelodyMac.normalize(it) }
            val candidates = if (reqMac != null) {
                if (reqMac in normalizedManaged && reqMac in normalizedAudio) listOf(reqMac) else emptyList()
            } else {
                normalizedAudio.filter { it in normalizedManaged }
            }
            val fallbackMac = candidates.firstOrNull { candidate ->
                val hasAnc = ancOf(candidate).let { it != null && !it.isEmpty }
                val hasSpatial = phoneSpatialSupported && spatialTypesOf(candidate).isNotEmpty()
                when (path) {
                    PATH_NOISE_REDUCTION, PATH_CONTROL_WEAR -> hasAnc
                    PATH_SPATIAL -> hasSpatial
                    PATH_ACTIVE_DEVICE -> hasAnc || hasSpatial
                    else -> false
                }
            } ?: return null
            snapshot = null
            mac = fallbackMac
            audioFallback = true
        }

        val name = nameOf(mac)?.takeIf { it.isNotBlank() } ?: mac

        return when (path) {
            PATH_ACTIVE_DEVICE -> ControlQueryResult(
                columns = COLUMNS_ACTIVE_DEVICE,
                rows = listOf(arrayOf(name, mac)),
                audioFallback = audioFallback,
            )

            PATH_SPATIAL -> {
                if (!phoneSpatialSupported) return null
                val types = spatialTypesOf(mac).distinct()
                if (types.isEmpty()) return null
                val type = when {
                    currentSpatialType in types -> currentSpatialType
                    currentSpatialType == 2 && 1 in types -> 1
                    else -> types.first()
                }
                val supportsJson = types.joinToString(prefix = "[", postfix = "]", separator = ",")
                ControlQueryResult(
                    columns = COLUMNS_SPATIAL,
                    rows = listOf(arrayOf(name, mac, type, supportsJson)),
                    audioFallback = audioFallback,
                )
            }

            PATH_NOISE_REDUCTION -> {
                val anc = ancOf(mac) ?: return null
                if (anc.isEmpty) return null
                val ordered = MelodyAncRenderOrder.of(anc.uiVersion, anc.modes)
                    .ifEmpty { anc.modes.map { it.modeType }.distinct() }
                if (ordered.isEmpty()) return null
                val modeType = snapshot?.ancMode
                    ?.let { mode -> anc.modes.firstOrNull { it.state == mode }?.modeType }
                    ?: anc.modes.first().modeType
                val supportsJson = ordered.joinToString(prefix = "[", postfix = "]", separator = ",")
                ControlQueryResult(
                    columns = COLUMNS_NOISE_REDUCTION,
                    rows = listOf(arrayOf(name, mac, modeType, supportsJson)),
                    audioFallback = audioFallback,
                )
            }

            PATH_CONTROL_WEAR -> {
                when (snapshot?.wearBothInEar) {
                    true -> ControlQueryResult(
                        columns = COLUMNS_CONTROL_WEAR,
                        rows = listOf(arrayOf(name, mac, 1, 1)),
                        audioFallback = audioFallback,
                    )
                    false -> ControlQueryResult(
                        columns = COLUMNS_CONTROL_WEAR,
                        rows = listOf(arrayOf(name, mac, 0, 0)),
                        audioFallback = audioFallback,
                    )
                    null -> {
                        val anc = ancOf(mac)
                        if (anc != null && !anc.isEmpty) {
                            ControlQueryResult(
                                columns = COLUMNS_CONTROL_WEAR,
                                rows = listOf(arrayOf(name, mac, 1, 1)),
                                wearFallback = "assumed_in_ear",
                                audioFallback = audioFallback,
                            )
                        } else {
                            null
                        }
                    }
                }
            }

            else -> null
        }
    }
}
