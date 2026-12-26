package com.Fusion.Btremix.melody.api

/**
 * Pure resolution for host ANC value objects that carry an index but no address (M5.1 follow-up).
 *
 * The device-centre card is not built from the `EarphoneDTO` the rest of M4/M5 projects into; the host
 * builds its noise menu rows in `i9/c.e(...)` from a `com.oplus.melody.btsdk.api.data.CurrentNoiseModeInfo`
 * and reads `getCurrentNoiseReductionModeIndex()` off it (`docs/melody-capability-map.md` §8.1). That
 * object has no MAC field, so the only honest way to answer it from our projection is when exactly one
 * distinct managed device currently has a projected index (e.g. one online headset among several paired
 * devices) - with two or more active projections the owner of the object is unknown, and guessing would
 * move the *other* device's menu. That keeps the M4.3b rule ("an ambiguous surface is skipped rather than
 * guessed") and stays fail-open: zero or multiple active projections leave the host's own value intact.
 */
internal object MelodyAncNoiseIndex {

    /** A single managed device and the `protocolIndex` the Definition currently projects for it. */
    data class Target(val mac: String, val index: Int)

    /**
     * The index a value object without an address may carry: `null` unless exactly one distinct managed
     * MAC yields a non-null projected index from [indexOf].
     */
    fun resolve(managedMacs: List<String>, indexOf: (String) -> Int?): Target? {
        val candidates = ArrayList<Target>(2)
        for (mac in managedMacs.map(MelodyMac::normalize).distinct()) {
            val index = indexOf(mac) ?: continue
            candidates += Target(mac, index)
            if (candidates.size > 1) return null
        }
        return candidates.singleOrNull()
    }
}
