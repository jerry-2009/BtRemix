package com.Fusion.Btremix.melody.hook.injection

import android.app.Application
import android.content.Context
import com.Fusion.Btremix.melody.api.MelodyMac
import com.Fusion.Btremix.melody.api.MelodyWhitelistIdentity
import com.Fusion.Btremix.melody.hook.MelodyAnchorSession
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.Reflect
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClients
import io.github.libxposed.api.XposedInterface
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure matching and DTO synthesis helpers for upstream artwork injection, isolated from Android and
 * Xposed APIs so they can be verified directly by JVM unit tests.
 */
internal object MelodySourceArtworkMatcher {

    /**
     * Matches a host product ID token (decimal, hex, or `0x`-prefixed hex) against a managed device's
     * [MelodyWhitelistIdentity].
     */
    fun matchesProductId(identity: MelodyWhitelistIdentity, productId: String?): Boolean {
        val trimmed = productId?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val token = trimmed.removePrefix("0x").removePrefix("0X").uppercase()
        return token == identity.hexId.uppercase() ||
            trimmed == identity.decimalId ||
            token.toLongOrNull(16)?.toString() == identity.decimalId
    }

    /**
     * Returns the normalized MAC matching [productId] **only** when exactly one managed device
     * matches. Zero or ambiguous (>1) matches return `null` so official or conflicting devices fail open.
     */
    fun resolveUniqueManagedMac(
        identities: List<Pair<String, MelodyWhitelistIdentity>>,
        productId: String?,
    ): String? {
        val trimmed = productId?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val matches = identities
            .filter { (_, identity) -> matchesProductId(identity, trimmed) }
            .map { (mac, _) -> MelodyMac.normalize(mac) }
            .distinct()
        return matches.singleOrNull()
    }

    /**
     * True when the host's own `DetailSourceDTO` already carries a non-blank local media path
     * (static image, animated webp, or 3D model).
     */
    fun hasOfficialMedia(
        dto: Any?,
        getPic: Method?,
        getWebp: Method?,
        getModel: Method?,
    ): Boolean {
        if (dto == null) return false
        return listOfNotNull(getPic, getWebp, getModel).any { getter ->
            val value = runCatching { getter.invoke(dto) as? String }.getOrNull()
            !value.isNullOrBlank()
        }
    }

    /** Constructs a host `DetailSourceDTO` populated with the exact requested `productId` / `colorId`. */
    fun buildDetailSourceDto(
        dtoClass: Class<*>,
        setProductId: Method,
        setColorId: Method,
        setPicFilePath: Method,
        productId: String,
        colorId: Int,
        picFilePath: String,
    ): Any? = runCatching {
        val instance = Reflect.newInstance(dtoClass) ?: return null
        setProductId.invoke(instance, productId)
        setColorId.invoke(instance, colorId)
        setPicFilePath.invoke(instance, picFilePath)
        instance
    }.getOrNull()
}

/**
 * Upstream data-layer product-image injection for `com.oplus.melody`:
 *
 *  - `DetailRepository` (`cached` / `defaultSource` / `modelSource`) -> synthesizes `DetailSourceDTO`
 *    pointing at BtRemix's exported local PNG so `MelodyDetailModelView.e(dto)` paints the image
 *    natively, stops Lottie, and cancels the 5 s `CountDownTimer` without network waits or flashes.
 *  - `DownloadRepository.f(colorId, productId)` -> returns BtRemix's synthetic resource directory
 *    containing `config.json` and `icon.png` so `ZipConfigUtils.e` parses a native `ControlSourceDO`
 *    and `OneSpaceHeaderPreference.i(controlSourceDO)` loads the image natively with `mIsInLoadingState = false`.
 *
 * Strictly official-first and fail-open: non-managed devices, packages without `assets/icon.png`,
 * ambiguous product IDs, and missing anchors always delegate untouched to the host implementation.
 */
internal class MelodySourceArtworkInjection(
    private val module: XposedInterface,
    private val log: MelodyLog,
    private val loader: ClassLoader,
) {

    data class Installed(
        val detailRepository: Boolean,
        val downloadRepository: Boolean,
    )

    @Volatile
    private var hostApp: Application? = null

    private val detailDtos = ConcurrentHashMap<String, Any>()
    private val lastSourceHitLog = ConcurrentHashMap<String, String>()

    fun install(): Installed = Installed(
        detailRepository = hookDetailRepository(),
        downloadRepository = hookDownloadRepository(),
    )

    private fun resolveApp(): Context? {
        hostApp?.let { return it }
        val fromThread = runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            activityThread.getMethod("currentApplication").invoke(null) as? Application
        }.getOrNull()
        if (fromThread != null) {
            hostApp = fromThread
        }
        return fromThread
    }

    private fun resolveIconManagedMac(ctx: Context, productId: String?): String? {
        if (productId.isNullOrBlank()) return null
        val client = runCatching { MelodyBridgeClients.getOrCreate(ctx, log) }.getOrNull() ?: return null
        val macs = runCatching { client.managedMacsFast() }.getOrDefault(emptyList())
        if (macs.isEmpty()) return null
        val iconIdentities = macs.mapNotNull { rawMac ->
            val mac = MelodyMac.normalize(rawMac)
            if (!client.hasIconFast(mac)) return@mapNotNull null
            client.whitelistIdentityFast(mac)?.let { mac to it }
        }
        if (iconIdentities.isEmpty()) return null
        return MelodySourceArtworkMatcher.resolveUniqueManagedMac(iconIdentities, productId)
    }

    private fun logSourceHit(mac: String, via: String, impl: String, target: String) {
        val key = "$mac|$via|$impl"
        if (lastSourceHitLog.put(key, target) != target) {
            log.event(
                "melody.artwork.source_hit",
                "mac" to mac,
                "via" to via,
                "impl" to impl,
                "target" to target,
            )
        }
    }

    private fun hookDetailRepository(): Boolean {
        val dtoClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.DTO_DETAIL_SOURCE, loader)
        val setProductId = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DTO_DETAIL_SOURCE, "setProductId")
        val setColorId = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DTO_DETAIL_SOURCE, "setColorId")
        val setPicFilePath = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DTO_DETAIL_SOURCE, "setPicFilePath")
        val getPicFilePath = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DTO_DETAIL_SOURCE, "getPicFilePath")
        val getWebpFilePath = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DTO_DETAIL_SOURCE, "getWebpFilePath")
        val getModelFilePath = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DTO_DETAIL_SOURCE, "getModelFilePath")
        if (dtoClass == null || setProductId == null || setColorId == null || setPicFilePath == null) {
            log.event("melody.anchor.missing", "hook" to HOOK, "target" to MelodyAnchorCatalog.DTO_DETAIL_SOURCE)
            return false
        }

        fun buildDto(
            mac: String,
            productId: String,
            colorId: Int,
            file: File,
            via: String,
            impl: String,
        ): Any? {
            val cacheKey = "$mac|$productId|$colorId|${file.absolutePath}"
            val dto = detailDtos[cacheKey] ?: MelodySourceArtworkMatcher.buildDetailSourceDto(
                dtoClass = dtoClass,
                setProductId = setProductId,
                setColorId = setColorId,
                setPicFilePath = setPicFilePath,
                productId = productId,
                colorId = colorId,
                picFilePath = file.absolutePath,
            )?.also { detailDtos[cacheKey] = it }
            if (dto != null) {
                logSourceHit(mac, via, impl, file.name)
            }
            return dto
        }

        val repoClasses = MelodyAnchorSession.classes(MelodyAnchorCatalog.DETAIL_REPOSITORY, loader)
        if (repoClasses.isEmpty()) {
            log.event("melody.anchor.missing", "hook" to HOOK, "target" to MelodyAnchorCatalog.DETAIL_REPOSITORY)
            return false
        }

        var anyComplete = false
        for (cls in repoClasses) {
            val cachedMethod = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DETAIL_REPOSITORY, "cached", cls)
            val defaultMethod = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DETAIL_REPOSITORY, "defaultSource", cls)
            val modelMethod = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DETAIL_REPOSITORY, "modelSource", cls)
            val implName = cls.simpleName
            var hookedRoles = 0

            if (cachedMethod != null && dtoClass.isAssignableFrom(cachedMethod.returnType)) {
                module.hook(cachedMethod).intercept(XposedInterface.Hooker { chain ->
                    val official = chain.proceed()
                    if (MelodySourceArtworkMatcher.hasOfficialMedia(official, getPicFilePath, getWebpFilePath, getModelFilePath)) {
                        return@Hooker official
                    }
                    runCatching {
                        val colorId = chain.args.getOrNull(0) as? Int ?: return@runCatching null
                        val productId = chain.args.getOrNull(1) as? String ?: return@runCatching null
                        val ctx = resolveApp() ?: return@runCatching null
                        val mac = resolveIconManagedMac(ctx, productId) ?: return@runCatching null
                        MelodyFileArtworkStore.cachedUriOrWarm(ctx, mac, loader, log)
                        val file = MelodyFileArtworkStore.cachedFileFast(ctx, mac) ?: return@runCatching null
                        buildDto(mac, productId, colorId, file, "detail.cached", implName)
                    }.onFailure { log.warn("melody.artwork.detail_cached_failed", it) }.getOrNull() ?: official
                })
                hookedRoles++
                log.event(
                    "melody.anchor.hooked",
                    "hook" to HOOK,
                    "target" to "detail.cached",
                    "class" to cls.name,
                    "method" to cachedMethod.name,
                )
            }

            for ((role, via, method) in listOf(
                Triple("defaultSource", "detail.defaultSource", defaultMethod),
                Triple("modelSource", "detail.modelSource", modelMethod),
            )) {
                if (method == null || !CompletableFuture::class.java.isAssignableFrom(method.returnType)) continue
                module.hook(method).intercept(XposedInterface.Hooker { chain ->
                    val replacement = runCatching {
                        val colorId = chain.args.getOrNull(0) as? Int ?: return@runCatching null
                        val productId = chain.args.getOrNull(1) as? String ?: return@runCatching null
                        val ctx = resolveApp() ?: return@runCatching null
                        val mac = resolveIconManagedMac(ctx, productId) ?: return@runCatching null
                        MelodyFileArtworkStore.cachedUriOrWarm(ctx, mac, loader, log)
                        val cachedFile = MelodyFileArtworkStore.cachedFileFast(ctx, mac)
                        if (cachedFile != null) {
                            val dto = buildDto(mac, productId, colorId, cachedFile, via, implName)
                                ?: return@runCatching null
                            CompletableFuture.completedFuture(dto)
                        } else {
                            MelodyFileArtworkStore.exportFileAsync(ctx, mac, loader, log)
                                .thenApply { exported ->
                                    if (exported == null) {
                                        null
                                    } else {
                                        buildDto(mac, productId, colorId, exported, via, implName)
                                    }
                                }
                        }
                    }.onFailure { log.warn("melody.artwork.${role}_failed", it) }.getOrNull()
                    replacement ?: chain.proceed()
                })
                hookedRoles++
                log.event(
                    "melody.anchor.hooked",
                    "hook" to HOOK,
                    "target" to via,
                    "class" to cls.name,
                    "method" to method.name,
                )
            }

            if (hookedRoles == 3) {
                anyComplete = true
            }
        }
        return anyComplete
    }

    private fun hookDownloadRepository(): Boolean {
        val controlMethod = MelodyAnchorSession.memberMethod(MelodyAnchorCatalog.DOWNLOAD_REPOSITORY, "controlSource")
        if (controlMethod == null || !CompletableFuture::class.java.isAssignableFrom(controlMethod.returnType)) {
            log.event("melody.anchor.missing", "hook" to HOOK, "target" to MelodyAnchorCatalog.DOWNLOAD_REPOSITORY)
            return false
        }
        val implName = controlMethod.declaringClass.simpleName
        module.hook(controlMethod).intercept(XposedInterface.Hooker { chain ->
            val replacement = runCatching {
                val productId = chain.args.getOrNull(1) as? String ?: return@runCatching null
                val ctx = resolveApp() ?: return@runCatching null
                val mac = resolveIconManagedMac(ctx, productId) ?: return@runCatching null
                MelodyFileArtworkStore.cachedUriOrWarm(ctx, mac, loader, log)
                val cachedDir = MelodyFileArtworkStore.cachedControlDirFast(ctx, mac)
                if (cachedDir != null) {
                    logSourceHit(mac, "download.control", implName, cachedDir.name)
                    CompletableFuture.completedFuture(cachedDir)
                } else {
                    MelodyFileArtworkStore.exportControlDirAsync(ctx, mac, loader, log)
                        .thenApply { exportedDir ->
                            if (exportedDir == null) {
                                throw IllegalStateException("btremix control dir unavailable")
                            }
                            logSourceHit(mac, "download.control", implName, exportedDir.name)
                            exportedDir
                        }
                }
            }.onFailure { log.warn("melody.artwork.download_control_failed", it) }.getOrNull()
            replacement ?: chain.proceed()
        })
        log.event(
            "melody.anchor.hooked",
            "hook" to HOOK,
            "target" to "download.control",
            "class" to controlMethod.declaringClass.name,
            "method" to controlMethod.name,
        )
        return true
    }

    private companion object {
        const val HOOK = "inject.source_artwork"
    }
}
