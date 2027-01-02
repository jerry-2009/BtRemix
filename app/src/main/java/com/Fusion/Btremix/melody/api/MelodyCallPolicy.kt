package com.Fusion.Btremix.melody.api

/** Result of a Fail-Closed broadcast sender identity check on API 34+ (`sentFromUid`). */
enum class BroadcastAuthResult {
    ALLOWED,
    NO_IDENTITY,
    UNAUTHORIZED_SENDER,
}

/**
 * Who may talk to [com.Fusion.Btremix.melody.bridge.IMelodyBridge] (MELODY_BRIDGE_SPEC §8).
 *
 * The service is exported but carries no `android:permission`, because `com.oplus.melody` cannot
 * request a permission owned by BtRemix. The security boundary is therefore the calling UID:
 * `Binder.getCallingUid()` cannot be forged, and the service resolves the packages owned by that UID
 * before allowing a call. This class is the pure decision function so the allow/deny matrix is covered
 * by JVM tests rather than only by a manual device check.
 *
 * BtRemix itself is allowed as well: the app process holds the same binder for instrumentation tests
 * and in-process diagnostics, and `Binder.getCallingUid()` equals our own UID for a local call.
 */
object MelodyCallPolicy {

    const val HOST_PACKAGE: String = "com.oplus.melody"

    val DEFAULT_ALLOWED_PACKAGES: Set<String> = setOf(HOST_PACKAGE)

    fun isAuthorized(
        callerPackages: Collection<String>,
        callerUid: Int,
        selfUid: Int,
        hostUid: Int? = null,
        allowedPackages: Set<String> = DEFAULT_ALLOWED_PACKAGES,
    ): Boolean =
        callerUid == selfUid ||
            (hostUid != null && callerUid == hostUid) ||
            callerPackages.any { it in allowedPackages }

    /**
     * Strict Fail-Closed verification for exported broadcasts received by BtRemix.
     * Requires a shared sender UID (`sentFromUid > 0`) whose resolved packages intersect [allowedPackages].
     */
    fun verifyBroadcastSender(
        sentFromUid: Int,
        senderPackages: Collection<String>?,
        allowedPackages: Set<String>,
    ): BroadcastAuthResult {
        if (sentFromUid <= 0) return BroadcastAuthResult.NO_IDENTITY
        if (senderPackages != null && senderPackages.any { it in allowedPackages }) {
            return BroadcastAuthResult.ALLOWED
        }
        return BroadcastAuthResult.UNAUTHORIZED_SENDER
    }

    /**
     * Strict Fail-Closed verification for broadcasts received inside the Melody host process, where
     * package visibility blocks `PackageManager.getPackagesForUid` for BtRemix while AMS still
     * populates `sentFromUid` and `sentFromPackage` when `setShareIdentityEnabled(true)` is set.
     */
    fun verifyHostBroadcastSender(
        sentFromUid: Int,
        sentFromPackage: String?,
        allowedPackages: Set<String>,
    ): BroadcastAuthResult {
        if (sentFromUid <= 0) return BroadcastAuthResult.NO_IDENTITY
        if (sentFromPackage != null && sentFromPackage in allowedPackages) {
            return BroadcastAuthResult.ALLOWED
        }
        return BroadcastAuthResult.UNAUTHORIZED_SENDER
    }
}
