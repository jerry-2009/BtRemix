package com.Fusion.Btremix.definition.loader

import android.content.res.AssetManager
import com.Fusion.Btremix.definition.packages.BuiltInDriverSource
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Reads built-in standalone driver packages from Android APK assets under [directory].
 *
 * Supports either pre-packaged `.drpkg` files or exploded driver folders (`<dir>/package.json`
 * + `driver/<name>.js`), returning canonical archive bytes validated by `DriverPackageBootstrap`.
 */
class AndroidAssetDriverSource(
    private val assets: AssetManager,
    private val directory: String = "drivers",
) : BuiltInDriverSource {

    override fun list(): List<String> = assets.list(directory)
        ?.sorted()
        ?.filter { entry ->
            entry.endsWith(".drpkg", ignoreCase = true) || isExplodedDriverDir("$directory/$entry")
        }
        ?: emptyList()

    override fun read(name: String): ByteArray {
        val fullPath = "$directory/$name"
        if (name.endsWith(".drpkg", ignoreCase = true)) {
            return assets.open(fullPath).use { it.readBytes() }
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("package.json"))
            assets.open("$fullPath/package.json").use { it.copyTo(zip) }
            zip.closeEntry()
            val driverFiles = assets.list("$fullPath/driver")?.sorted().orEmpty()
            driverFiles.forEach { fileName ->
                zip.putNextEntry(ZipEntry("driver/$fileName"))
                assets.open("$fullPath/driver/$fileName").use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun isExplodedDriverDir(path: String): Boolean {
        val children = assets.list(path) ?: return false
        return "package.json" in children
    }
}
