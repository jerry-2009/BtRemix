package com.Fusion.Btremix.device.registry

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.Fusion.Btremix.definition.packages.DevicePackage
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.packages.DevicePackageStore
import com.Fusion.Btremix.definition.packages.PackagedDevice
import java.io.File
import java.util.zip.ZipInputStream

/** Artwork is keyed by definition id. A missing icon lets the UI draw a monogram. */
interface DeviceArtworkProvider {
    fun artworkFor(definitionId: String): ImageBitmap?
    fun iconBytes(definitionId: String): ByteArray?
    fun hasIcon(definitionId: String): Boolean = iconBytes(definitionId) != null
}

/** Android implementation: APK assets for built-ins, the `.dcpkg` zip for installed packages. */
class AndroidDeviceArtworkProvider(
    private val overrides: DeviceOverrideStore? = null,
    private val assets: AssetManager,
    private val packageDirectory: File,
    private val registry: DevicePackageRegistry,
) : DeviceArtworkProvider {

    private data class IconKey(val definitionId: String, val packageId: String, val version: String, val path: String?)

    private val bitmaps = HashMap<IconKey, ImageBitmap?>()
    private val bytes = HashMap<IconKey, ByteArray?>()

    private fun key(device: PackagedDevice) =
        IconKey(device.definitionId, device.packageId, device.packageVersion, device.iconPath)

    @Synchronized
    override fun artworkFor(definitionId: String): ImageBitmap? {
        val device = registry.findDevice(definitionId) ?: return null
        val key = key(device)
        if (key !in bitmaps) bitmaps[key] = loadBytes(device)?.let { decode(it) }
        return bitmaps[key]
    }

    @Synchronized
    override fun iconBytes(definitionId: String): ByteArray? = registry.findDevice(definitionId)?.let(::loadBytes)

    @Synchronized
    fun iconBytes(mac: String, definitionId: String): ByteArray? =
        overrides?.bytes(mac) ?: iconBytes(definitionId)

    fun artworkFor(mac: String, definitionId: String): ImageBitmap? =
        overrides?.bytes(mac)?.let(::decode) ?: artworkFor(definitionId)

    fun invalidate() {
        bitmaps.clear()
        bytes.clear()
    }

    private fun loadBytes(device: PackagedDevice): ByteArray? {
        val key = key(device)
        if (key !in bytes) {
            val owner = registry.find(device.packageId) ?: return null
            bytes[key] = runCatching {
                if (owner.isBuiltIn) builtInIcon(owner) else installedIcon(packageDirectory, device)
            }.getOrNull()
        }
        return bytes[key]
    }

    private fun decode(bytes: ByteArray): ImageBitmap? =
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()

    /**
     * Built-in definitions live at `assets/<dir>/<name>.json`; their artwork is looked up at
     * `assets/<dir>/<name>/assets/icon.png`, mirroring the in-package layout.
     */
    private fun builtInIcon(devicePackage: DevicePackage): ByteArray? {
        val dir = devicePackage.sourceName.substringBeforeLast('/', "definitions")
        val base = devicePackage.sourceName.substringAfterLast('/').substringBeforeLast('.')
        val path = "$dir/$base/assets/$ICON_NAME"
        return runCatching { assets.open(path).use { it.readBytes() } }.getOrNull()
    }

    private companion object {
        const val ICON_NAME = "icon.png"
    }
}

/** Read the same local ZIP entries the validator inspected. ZIP order need not match icon priority. */
internal fun installedIcon(directory: File, device: PackagedDevice): ByteArray? {
    val file = File(directory, device.packageId + "." + DevicePackageStore.PACKAGE_EXTENSION)
    if (!file.isFile) return null
    return ZipInputStream(file.inputStream().buffered()).use { zip ->
        var fallback: ByteArray? = null
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.name == device.iconPath) return@use zip.readBytes()
            if (entry.name == "assets/icon.png") fallback = zip.readBytes()
            zip.closeEntry()
        }
        fallback
    }
}
