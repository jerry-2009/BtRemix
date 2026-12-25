package com.Fusion.Btremix.melody.hook

import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.melody.api.MelodyAnchorEntry
import com.Fusion.Btremix.melody.api.MelodyAnchorLevel
import com.Fusion.Btremix.melody.api.MelodyAnchorProcessReport
import com.Fusion.Btremix.melody.api.MelodyAnchorReport
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorHost
import java.io.File
import java.security.MessageDigest

/**
 * Host-local per-process anchor cache stored inside the host app's own data directory.
 *
 * `XposedModule.getRemotePreferences` cannot reliably read `MODE_PRIVATE` preferences written by
 * BtRemix under libxposed API 101, so without a host-local cache every cold start of Melody re-runs
 * DexKit. The cache is keyed by `(installId, hostPackage, processName, catalogSignature)` so either a
 * host update or a BtRemix anchor-catalog change invalidates it automatically.
 */
internal object MelodyHostAnchorCache {

    private const val FILE_PREFIX = "btremix_anchors_"
    private const val FILE_SUFFIX = ".json"
    private const val SUBDIR_PRIMARY = "no_backup"
    private const val SUBDIR_FALLBACK = "cache"
    private const val SIGNATURE_HEX_CHARS = 16

    fun catalogSignature(host: MelodyAnchorHost): String {
        val specs = MelodyAnchorCatalog.forHost(host)
        val digest = MessageDigest.getInstance("SHA-256")
        specs.forEach { spec ->
            val line = buildString {
                append(spec.id).append('|')
                append(spec.baselineClasses.joinToString(",")).append('|')
                append(spec.methodAnchor).append('|')
                append(spec.allowMultiple).append('|')
                append(spec.allowAbstract).append('|')
                append(MelodyAnchorCatalog.roles.getValue(spec.id).sorted()).append('|')
                append(spec.query.toString()).append('\n')
            }
            digest.update(line.toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(SIGNATURE_HEX_CHARS)
    }

    fun read(
        dataDirs: List<String>,
        host: MelodyAnchorHost,
        processName: String,
        installId: String,
        signature: String = catalogSignature(host),
    ): MelodyAnchorProcessReport? = runCatching {
        val fileName = fileNameFor(processName)
        for (dir in candidateSubdirs(dataDirs)) {
            val file = File(dir, fileName)
            if (!file.isFile) continue
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            val decoded = decode(text) ?: continue
            if (decoded.installId == installId &&
                decoded.hostPackage == host.hostPackage &&
                decoded.process.processName == processName &&
                decoded.catalogSignature == signature
            ) {
                return@runCatching decoded.process
            }
        }
        null
    }.getOrNull()

    fun write(
        dataDirs: List<String>,
        host: MelodyAnchorHost,
        installId: String,
        report: MelodyAnchorProcessReport,
        signature: String = catalogSignature(host),
    ): Boolean = runCatching {
        val payload = encode(
            installId = installId,
            hostPackage = host.hostPackage,
            catalogSignature = signature,
            process = report,
        )
        val fileName = fileNameFor(report.processName)
        for (dir in candidateSubdirs(dataDirs)) {
            if (!dir.exists() && !dir.mkdirs()) continue
            val target = File(dir, fileName)
            val tmp = File(dir, "$fileName.tmp")
            val wrote = runCatching {
                tmp.writeText(payload, Charsets.UTF_8)
                if (target.exists() && !tmp.renameTo(target)) {
                    target.delete()
                }
                tmp.renameTo(target)
            }.getOrDefault(false)
            if (wrote) return@runCatching true
            runCatching { tmp.delete() }
        }
        false
    }.getOrDefault(false)

    fun clearAll(dataDirs: List<String>) {
        runCatching {
            for (dir in candidateSubdirs(dataDirs)) {
                dir.listFiles()?.forEach { file ->
                    if (file.name.startsWith(FILE_PREFIX) &&
                        (file.name.endsWith(FILE_SUFFIX) || file.name.endsWith("$FILE_SUFFIX.tmp"))
                    ) {
                        runCatching { file.delete() }
                    }
                }
            }
        }
    }

    internal data class CachedPayload(
        val installId: String,
        val hostPackage: String,
        val catalogSignature: String,
        val process: MelodyAnchorProcessReport,
    )

    internal fun encode(
        installId: String,
        hostPackage: String,
        catalogSignature: String,
        process: MelodyAnchorProcessReport,
    ): String = JsonWriter.write(
        JsonValue.Object(
            linkedMapOf(
                "schema" to JsonValue.NumberValue(MelodyAnchorReport.SCHEMA.toString()),
                "installId" to JsonValue.StringValue(installId),
                "hostPackage" to JsonValue.StringValue(hostPackage),
                "catalogSignature" to JsonValue.StringValue(catalogSignature),
                "process" to JsonValue.StringValue(process.processName),
                "anchors" to JsonValue.Array(
                    process.anchors.map { entry ->
                        JsonValue.Object(
                            linkedMapOf(
                                "id" to JsonValue.StringValue(entry.id),
                                "class" to (entry.className?.let { JsonValue.StringValue(it) } ?: JsonValue.NullValue),
                                "method" to (entry.methodName?.let { JsonValue.StringValue(it) } ?: JsonValue.NullValue),
                                "level" to JsonValue.StringValue(entry.level.wire),
                                "members" to JsonValue.Object(entry.members.mapValues { JsonValue.StringValue(it.value) }.toMap(linkedMapOf())),
                                "candidates" to JsonValue.NumberValue(entry.candidates.toString()),
                            ),
                        )
                    },
                ),
            ),
        ),
    )

    internal fun decode(text: String?): CachedPayload? {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val root = runCatching { JsonParser.parse(trimmed) as? JsonValue.Object }.getOrNull() ?: return null
        val schema = (root.values["schema"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
        if (schema != MelodyAnchorReport.SCHEMA) return null
        val installId = root.string("installId") ?: return null
        val hostPackage = root.string("hostPackage") ?: return null
        val catalogSignature = root.string("catalogSignature") ?: return null
        val processName = root.string("process") ?: return null
        val anchors = (root.values["anchors"] as? JsonValue.Array)?.values.orEmpty().mapNotNull { item ->
            val obj = item as? JsonValue.Object ?: return@mapNotNull null
            val id = obj.string("id") ?: return@mapNotNull null
            val level = MelodyAnchorLevel.fromWire(obj.string("level")) ?: return@mapNotNull null
            MelodyAnchorEntry(
                id = id,
                className = obj.string("class"),
                methodName = obj.string("method"),
                level = level,
                members = (obj.values["members"] as? JsonValue.Object)?.values.orEmpty().mapNotNull { (role, value) ->
                    (value as? JsonValue.StringValue)?.value?.let { role to it }
                }.toMap(),
                candidates = (obj.values["candidates"] as? JsonValue.NumberValue)?.raw?.toIntOrNull() ?: 0,
            )
        }
        if (anchors.isEmpty()) return null
        return CachedPayload(
            installId = installId,
            hostPackage = hostPackage,
            catalogSignature = catalogSignature,
            process = MelodyAnchorProcessReport(processName = processName, anchors = anchors),
        )
    }

    private fun candidateSubdirs(dataDirs: List<String>): List<File> = buildList {
        dataDirs.filter { it.isNotBlank() }.distinct().forEach { root ->
            add(File(root, SUBDIR_PRIMARY))
            add(File(root, SUBDIR_FALLBACK))
        }
    }

    private fun fileNameFor(processName: String): String {
        val sanitized = processName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return "$FILE_PREFIX$sanitized$FILE_SUFFIX"
    }

    private fun JsonValue.Object.string(key: String): String? =
        (values[key] as? JsonValue.StringValue)?.value?.trim()?.ifEmpty { null }
}
