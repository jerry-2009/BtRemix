package com.Fusion.Btremix.melody.hook.injection

import android.content.ContentProvider
import android.content.ContentResolver
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import com.Fusion.Btremix.melody.api.MelodyBatteryQueryPolicy
import com.Fusion.Btremix.melody.hook.MelodyAnchorSession
import com.Fusion.Btremix.melody.hook.MelodyLog
import com.Fusion.Btremix.melody.hook.Reflect
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog
import com.Fusion.Btremix.melody.hook.bridge.MelodyBridgeClients
import io.github.libxposed.api.XposedInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Phase C: fills `com.oplus.melody.provider.BatteryProvider.query` when the official host returns an
 * empty/null cursor, leaving official headset rows untouched.
 */
internal class MelodyBatteryProviderInjection(
    private val module: XposedInterface,
    private val log: MelodyLog,
    private val loader: ClassLoader,
) {

    private val seenSchemas = ConcurrentHashMap.newKeySet<String>()
    private val lastLogged = ConcurrentHashMap<String, String>()

    fun install() {
        val providerClass = MelodyAnchorSession.classOrNull(MelodyAnchorCatalog.PROVIDER_BATTERY, loader)
            ?: Reflect.loadClass(PROVIDER_CLASS, loader)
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
                val projection = (chain.args.getOrNull(1) as? Array<*>)
                    ?.mapNotNull { it as? String }
                    ?.toTypedArray()
                runCatching { recordSchema(projection, official) }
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
                }.onFailure { log.warn("melody.battery.query_failed", it) }.getOrNull()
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

    private fun recordSchema(projection: Array<String>?, official: Cursor?) {
        val proj = projection?.joinToString(",").orEmpty()
        val cols = official?.columnNames?.joinToString(",").orEmpty()
        val key = "$proj|$cols"
        if (seenSchemas.add(key)) {
            log.event("melody.battery.schema", "projection" to proj, "officialColumns" to cols)
        }
    }

    private fun inject(
        provider: ContentProvider?,
        uri: Uri?,
        selectionArgs: Array<String>?,
        official: Cursor?,
    ): Cursor? {
        val context = provider?.context ?: return null
        val client = MelodyBridgeClients.getOrCreate(context, log)
        val managedMacs = client.managedMacsFast().toSet()
        val officialCount = runCatching { official?.count ?: 0 }.getOrDefault(0)
        if (official != null && officialCount > 0) {
            val officialMacs = extractColumnValues(official, "macAddress")
            if (!MelodyBatteryQueryPolicy.shouldReplaceOfficial(officialMacs, managedMacs)) {
                return null
            }
        }
        val result = MelodyBatteryQueryPolicy.resolve(
            queryParameters = queryParameters(uri),
            selectionArgs = selectionArgs,
            managedMacs = managedMacs,
            snapshots = client.allSnapshotsFast(),
        ) ?: run {
            if (managedMacs.isNotEmpty()) {
                client.requestLink("battery_query")
            }
            return null
        }

        val cursor = MatrixCursor(result.columns, result.rows.size)
        for (row in result.rows) {
            cursor.addRow(row)
        }
        runCatching { official?.close() }
        val summary = result.rows.joinToString(";") { it.joinToString("|") } + "|$officialCount"
        if (lastLogged.put("battery", summary) != summary) {
            log.event("melody.battery.query", "rows" to result.rows.size, "official" to officialCount)
        }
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

    private fun queryParameters(uri: Uri?): Map<String, String?> {
        if (uri == null) return emptyMap()
        return runCatching {
            uri.queryParameterNames.associateWith { name ->
                runCatching { uri.getQueryParameter(name) }.getOrNull()
            }
        }.getOrDefault(emptyMap())
    }

    private companion object {
        const val HOOK = "provider.battery"
        const val PROVIDER_CLASS = "com.oplus.melody.provider.BatteryProvider"
    }
}
