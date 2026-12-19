package com.Fusion.Btremix.melody.api

/**
 * Pure-Kotlin query resolution policy for `com.oplus.melody.provider.BatteryProvider.query`.
 *
 * Returns only live, non-empty battery levels for managed online devices (never fabricating `0` or
 * `-1`), filling the missing ear with the single reported ear for single-unit/over-ear headsets.
 */
object MelodyBatteryQueryPolicy {

    val DEFAULT_COLUMNS: Array<String> = arrayOf(
        "macAddress",
        "headsetLeftBattery",
        "headsetRightBattery",
    )

    data class BatteryQueryResult(
        val columns: Array<String>,
        val rows: List<Array<Any?>>,
    )

    /**
     * Strict official-first guard matching [MelodyControlQueryPolicy.shouldReplaceOfficial]:
     * returns `true` only when [officialMacs] is empty or every row belongs to [managedMacs].
     */
    fun shouldReplaceOfficial(
        officialMacs: List<String>,
        managedMacs: Set<String>,
    ): Boolean = MelodyControlQueryPolicy.shouldReplaceOfficial(officialMacs, managedMacs)

    fun resolve(
        queryParameters: Map<String, String?>,
        selectionArgs: Array<String>?,
        managedMacs: Set<String>,
        snapshots: List<MelodyBridgeCache.CachedSnapshot>,
    ): BatteryQueryResult? {
        val normalizedManaged = managedMacs.mapTo(HashSet()) { MelodyMac.normalize(it) }
        if (normalizedManaged.isEmpty()) return null

        val reqMac = MelodyControlQueryPolicy.extractReqMac(queryParameters, selectionArgs)
        val rows = snapshots
            .asSequence()
            .map { it to MelodyMac.normalize(it.mac) }
            .filter { (snap, mac) ->
                mac in normalizedManaged &&
                    MelodyControlQueryPolicy.isOnline(snap.lifecycle) &&
                    (reqMac == null || mac == reqMac)
            }
            .sortedByDescending { (snap, _) -> snap.updatedAtMs }
            .mapNotNull { (snap, mac) ->
                val battery = snap.battery ?: return@mapNotNull null
                if (battery.isEmpty) return@mapNotNull null
                val left = battery.left ?: battery.right ?: return@mapNotNull null
                val right = battery.right ?: battery.left ?: return@mapNotNull null
                arrayOf<Any?>(mac, left, right)
            }
            .toList()

        if (rows.isEmpty()) return null
        return BatteryQueryResult(columns = DEFAULT_COLUMNS, rows = rows)
    }
}
