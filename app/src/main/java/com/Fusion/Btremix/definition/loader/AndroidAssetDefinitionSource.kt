package com.Fusion.Btremix.definition.loader

import android.content.res.AssetManager
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition

class AndroidAssetDefinitionSource(private val assets: AssetManager) : DefinitionSource {
    override fun read(path: String): String = assets.open(path).bufferedReader().use { it.readText() }

    fun paths(directory: String = "definitions"): List<String> = assets.list(directory)
        ?.filter { it.endsWith(".json", ignoreCase = true) }
        ?.sorted()
        ?: emptyList()
}

fun DefinitionLoader.loadAssets(
    source: AndroidAssetDefinitionSource,
    directory: String = "definitions",
): List<LoadedDeviceDefinition> = source.paths(directory).map { load(source, "$directory/$it") }
