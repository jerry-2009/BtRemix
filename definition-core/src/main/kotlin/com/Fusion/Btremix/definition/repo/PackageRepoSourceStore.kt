package com.Fusion.Btremix.definition.repo

import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

class PackageRepoSourceStore(
    private val file: File,
    private val allowCleartextHttp: Boolean = false,
    private val official: RepoSourceConfig = OfficialRepoDefaults.source,
) {
    private var configs: List<RepoSourceConfig>? = null

    @Synchronized
    fun read(): List<RepoSourceConfig> {
        configs?.let { return it }
        val saved = if (file.isFile) file.readText() else ""
        val rows = runCatching { JsonParser.parse(saved) as? JsonValue.Array }.getOrNull()?.values.orEmpty()
        var enabled = true
        val urls = (official.fallbackUrls + official.url).toMutableSet()
        val ids = mutableSetOf<String>()
        val custom = rows.mapNotNull { row ->
            val fields = (row as? JsonValue.Object)?.values ?: return@mapNotNull null
            fun string(key: String) = (fields[key] as? JsonValue.StringValue)?.value
            val id = string("id")?.takeIf { it.isNotBlank() && ids.add(it) } ?: return@mapNotNull null
            val active = (fields["enabled"] as? JsonValue.BooleanValue)?.value ?: true
            if (id == official.id) {
                enabled = active
                return@mapNotNull null
            }
            val url = try {
                RepoUrls.normalizeIndexUrl(string("url").orEmpty(), allowCleartextHttp)
            } catch (_: RepoError.InvalidUrl) {
                return@mapNotNull null
            }
            if (!urls.add(url)) return@mapNotNull null
            val addedAt = (fields["addedAt"] as? JsonValue.NumberValue)?.raw?.toLongOrNull() ?: 0L
            RepoSourceConfig(id, string("name").orEmpty(), url, active, addedAt = addedAt)
        }
        val sources = listOf(official.copy(enabled = enabled)) + custom
        if (encode(sources) != saved) write(sources) else configs = sources
        return sources
    }

    @Synchronized
    fun addCustomSource(rawUrl: String, customName: String? = null): RepoSourceConfig {
        val url = RepoUrls.normalizeIndexUrl(rawUrl, allowCleartextHttp)
        if (read().any { it.url == url || url in it.fallbackUrls }) throw RepoError.DuplicateSource()
        val config = RepoSourceConfig(UUID.randomUUID().toString(), customName.orEmpty().trim(), url)
        write(read() + config)
        return config
    }

    @Synchronized
    fun setSourceEnabled(id: String, enabled: Boolean) {
        write(read().map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    @Synchronized
    fun updateName(id: String, name: String) {
        write(read().map { if (it.id == id && !it.isOfficial) it.copy(name = name.trim()) else it })
    }

    @Synchronized
    fun removeCustomSource(id: String) {
        if (id == official.id) throw RepoError.OfficialProtected()
        write(read().filterNot { it.id == id })
    }

    private fun encode(sources: List<RepoSourceConfig>) = JsonWriter.writePretty(JsonValue.Array(sources.map {
        JsonValue.Object(
            linkedMapOf(
                "id" to jsonString(it.id),
                "name" to jsonString(it.name),
                "url" to jsonString(it.url),
                "enabled" to JsonValue.BooleanValue(it.enabled),
                "isOfficial" to JsonValue.BooleanValue(it.isOfficial),
                "fallbackUrls" to JsonValue.Array(it.fallbackUrls.map(::jsonString)),
                "addedAt" to jsonNumber(it.addedAt),
            ),
        )
    }))

    private fun write(sources: List<RepoSourceConfig>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(encode(sources))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        configs = sources
    }

    companion object {
        const val FILE_NAME = "package-repo-sources.json"
    }
}
