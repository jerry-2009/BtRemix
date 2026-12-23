package com.Fusion.Btremix.melody.hook.injection

import android.content.ContentProvider
import android.content.ContentResolver
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import com.Fusion.Btremix.melody.api.MelodyControlQueryPolicy
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.Reflect
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClients
import io.github.libxposed.api.XposedInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Phase B: fills `com.oplus.melody.provider.EarphoneControlProvider.query` gaps from the zero-IPC
 * snapshot cache when the official host returns an empty/null cursor.
 */
internal class MelodyControlQueryInjection(
    private val module: XposedInterface,
    private val log: MelodyLog,
    private val loader: ClassLoader,
) {

    private val lastLogged = ConcurrentHashMap<String, String>()

    fun install() {
        val providerClass = Reflect.loadClass(PROVIDER_CLASS, loader)
        if (providerClass == null) {
            log.event("melody.anchor.missing", "hook" to HOOK, "class" to PROVIDER_CLASS)
            return
        }
        val stringArray = emptyArray<String>().javaClass
        val overloads = listOf(
            arrayOf(Uri::class.java, stringArray, String::class.java, stringArray, String::class.java),
            arrayOf(Uri::class.java, stringArray, Bundle::class.java, CancellationSignal::class.java),
        )
        var hooked = 0
        for (params in overloads) {
            val method = Reflect.findHostDeclaredMethod(providerClass, "query", params) ?: continue
            val isBundleQuery = params.size == 4
            module.hook(method).intercept(XposedInterface.Hooker { chain ->
                if (!providerClass.isInstance(chain.thisObject)) return@Hooker chain.proceed()
                val official = chain.proceed() as? Cursor
                val replaced = runCatching {
                    val uri = chain.args.getOrNull(0) as? Uri
                    val selectionArgs = if (isBundleQuery) {
                        (chain.args.getOrNull(2) as? Bundle)
                            ?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)
                    } else {
                        (chain.args.getOrNull(3) as? Array<*>)
                            ?.mapNotNull { it as? String }
                            ?.toTypedArray()
                    }
                    inject(chain.thisObject as? ContentProvider, uri, selectionArgs, official)
                }.onFailure { log.warn("melody.control.query_failed", it) }.getOrNull()
                replaced ?: official
            })
            hooked++
            log.event(
                "melody.anchor.hooked",
                "hook" to HOOK,
                "class" to providerClass.name,
                "method" to "query(${params.size})",
            )
        }
        if (hooked == 0) {
            log.event("melody.anchor.missing", "hook" to HOOK, "class" to PROVIDER_CLASS, "method" to "query")
        }
    }

    private fun inject(
        provider: ContentProvider?,
        uri: Uri?,
        selectionArgs: Array<String>?,
        official: Cursor?,
    ): Cursor? {
        val path = uri?.lastPathSegment ?: return null
        val context = provider?.context ?: return null
        val client = MelodyBridgeClients.getOrCreate(context, log)
        val managedMacs = client.managedMacsFast().toSet()
        val officialCount = runCatching { official?.count ?: 0 }.getOrDefault(0)
        if (official != null && officialCount > 0) {
            val officialAddresses = extractColumnValues(official, "address")
            if (!MelodyControlQueryPolicy.shouldReplaceOfficial(officialAddresses, managedMacs)) {
                noteOnce(
                    key = "$path:official_kept",
                    summary = "official_kept:$officialCount:${officialAddresses.joinToString(",")}",
                    path = path,
                    hit = false,
                    wear = null,
                    officialCount = officialCount,
                    replaced = false,
                    reason = "official_kept",
                )
                return null
            }
        }
        val connectedAudioMacs = if (managedMacs.isNotEmpty()) {
            MelodyConnectedAudioMacs.query(context, managedMacs)
        } else {
            emptySet()
        }
        val phoneSpatialSupported = if (
            path == MelodyControlQueryPolicy.PATH_SPATIAL ||
            path == MelodyControlQueryPolicy.PATH_ACTIVE_DEVICE
        ) {
            MelodyPhoneSpatialBridge.isPhoneSpatialSupported(context)
        } else {
            false
        }
        val currentSpatialType = if (path == MelodyControlQueryPolicy.PATH_SPATIAL && phoneSpatialSupported) {
            MelodyPhoneSpatialBridge.currentSpatialType(context)
        } else {
            0
        }
        val result = MelodyControlQueryPolicy.resolve(
            pathSegment = path,
            queryParameters = queryParameters(uri),
            selectionArgs = selectionArgs,
            managedMacs = managedMacs,
            snapshots = client.allSnapshotsFast(),
            nameOf = client::deviceNameFast,
            ancOf = client::ancFast,
            connectedAudioMacs = connectedAudioMacs,
            spatialTypesOf = client::spatialTypesFast,
            phoneSpatialSupported = phoneSpatialSupported,
            currentSpatialType = currentSpatialType,
        )
        if (result == null) {
            noteOnce(
                key = "$path:miss",
                summary = "miss:$officialCount",
                path = path,
                hit = false,
                wear = null,
                officialCount = officialCount,
                replaced = false,
            )
            return null
        }
        if (path == MelodyControlQueryPolicy.PATH_SPATIAL) {
            MelodyPhoneSpatialBridge.ensureStateListener(context) { client.notifySpatialChanged() }
        }
        if (result.audioFallback) {
            val hitMac = result.rows.firstOrNull()?.getOrNull(1) as? String
            if (hitMac != null) {
                client.ensureControlSync(hitMac, "control_query")
            } else {
                client.requestLink("control_query")
            }
        }
        val cursor = MatrixCursor(result.columns, result.rows.size)
        for (row in result.rows) {
            cursor.addRow(row)
        }
        runCatching { official?.close() }
        val replacedOfficial = officialCount > 0
        val summary = result.rows.firstOrNull()?.joinToString("|") +
            (result.wearFallback?.let { "|$it" } ?: "") +
            "|$officialCount|$replacedOfficial|${result.audioFallback}"
        noteOnce(
            key = "$path:hit",
            summary = summary,
            path = path,
            hit = true,
            wear = result.wearFallback,
            officialCount = officialCount,
            replaced = replacedOfficial,
            audioFallback = result.audioFallback,
        )
        return cursor
    }

    private fun extractColumnValues(cursor: Cursor, columnName: String): List<String> {
        val index = cursor.getColumnIndex(columnName)
        if (index < 0) return listOf("")
        val savedPosition = cursor.position
        return try {
            buildList {
                if (cursor.moveToFirst()) {
                    do {
                        add(cursor.getString(index).orEmpty())
                    } while (cursor.moveToNext())
                }
            }
        } catch (_: Throwable) {
            listOf("")
        } finally {
            runCatching { cursor.moveToPosition(savedPosition) }
        }
    }

    private fun noteOnce(
        key: String,
        summary: String,
        path: String,
        hit: Boolean,
        wear: String?,
        officialCount: Int = 0,
        replaced: Boolean = false,
        reason: String? = null,
        audioFallback: Boolean = false,
    ) {
        if (lastLogged.put(key, summary) == summary) return
        log.event(
            "melody.control.query",
            "path" to path,
            "hit" to hit,
            "official" to officialCount,
            "replaced" to replaced,
            "wear" to wear,
            "reason" to reason,
            "audio_fallback" to audioFallback,
        )
    }

    private fun queryParameters(uri: Uri?): Map<String, String?> {
        if (uri == null) return emptyMap()
        return runCatching {
            uri.queryParameterNames.associateWith { name ->
                runCatching { uri.getQueryParameter(name) }.getOrNull()
            }
        }.getOrDefault(emptyMap())
    }

    private companion object {
        const val HOOK = "control.query"
        const val PROVIDER_CLASS = "com.oplus.melody.provider.EarphoneControlProvider"
    }
}
