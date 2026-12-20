package com.Fusion.Btremix.device.registry

import com.Fusion.Btremix.definition.packages.BundleDeviceSpec
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.definition.packages.definitionJson
import org.junit.Assert.assertArrayEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeviceArtworkProviderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun usesOwnerArchiveAndFallsBackEvenWhenDefaultAppearsFirst() {
        val file = temp.root.resolve("bundle.dcpkg")
        val entries = listOf("alpha", "beta", "gamma").map { id ->
            BundleDeviceSpec(id, "$id.json", definitionJson(id), iconPath = "assets/z.png".takeIf { id == "gamma" })
        }
        file.writeBytes(DevicePackageWriter.encodeBundle(
            "bundle", "1", "Demo", entries,
            assets = listOf("icon.png" to byteArrayOf(1), "devices/alpha/icon.png" to byteArrayOf(2), "z.png" to byteArrayOf(3)),
        ))
        val (alpha, beta, gamma) = DevicePackageValidator().validate(DevicePackageReader().read(file)).devices
        assertArrayEquals(byteArrayOf(2), installedIcon(temp.root, alpha))
        assertArrayEquals(byteArrayOf(1), installedIcon(temp.root, beta))
        assertArrayEquals(byteArrayOf(3), installedIcon(temp.root, gamma))
        assertArrayEquals(byteArrayOf(1), installedIcon(temp.root, alpha.copy(iconPath = "assets/missing.png")))
    }
}
