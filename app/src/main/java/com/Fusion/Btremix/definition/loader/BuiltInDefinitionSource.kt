package com.Fusion.Btremix.definition.loader

import android.content.res.AssetManager

/** Reads built-in definitions from a directory inside the APK assets. */
class AndroidAssetBuiltInDefinitionSource(
    private val assets: AssetManager,
    private val directory: String = "definitions",
) : BuiltInDefinitionSource {
    override fun list(): List<String> = assets.list(directory)
        ?.filter { it.endsWith(".json", ignoreCase = true) }
        ?.sorted()
        ?: emptyList()

    override fun read(name: String): String = assets.open("$directory/$name").bufferedReader().use { it.readText() }
}
