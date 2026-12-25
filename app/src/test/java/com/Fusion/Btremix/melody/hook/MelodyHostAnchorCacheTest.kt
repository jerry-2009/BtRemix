package com.Fusion.Btremix.melody.hook

import com.Fusion.Btremix.melody.api.MelodyAnchorEntry
import com.Fusion.Btremix.melody.api.MelodyAnchorLevel
import com.Fusion.Btremix.melody.api.MelodyAnchorProcessReport
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorHost
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyHostAnchorCacheTest {

    private val tempDirs = mutableListOf<File>()

    private fun newTempDir(): File = Files.createTempDirectory("btremix-anchor-cache").toFile().also {
        tempDirs += it
    }

    @After
    fun tearDown() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun sampleReport(processName: String = "com.oplus.melody") = MelodyAnchorProcessReport(
        processName = processName,
        anchors = listOf(
            MelodyAnchorEntry("redirect.v0", "com.oplus.melody.model.repository.earphone.J", "v0", MelodyAnchorLevel.Dexkit, mapOf("target" to "Lsample;->v0()V"), 2),
            MelodyAnchorEntry("panel.group_observer", null, null, MelodyAnchorLevel.Missing),
        ),
    )

    @Test
    fun writeAndRead_roundTripsForMatchingInstallAndSignature() {
        val dir = newTempDir()
        val written = MelodyHostAnchorCache.write(
            dataDirs = listOf(dir.absolutePath),
            host = MelodyAnchorHost.Melody,
            installId = "install-a",
            report = sampleReport(),
            signature = "sig-1",
        )
        assertTrue(written)

        val read = MelodyHostAnchorCache.read(
            dataDirs = listOf(dir.absolutePath),
            host = MelodyAnchorHost.Melody,
            processName = "com.oplus.melody",
            installId = "install-a",
            signature = "sig-1",
        )
        assertEquals(sampleReport(), read)
    }

    @Test
    fun read_returnsNullWhenInstallIdOrSignatureChanges() {
        val dir = newTempDir()
        MelodyHostAnchorCache.write(
            dataDirs = listOf(dir.absolutePath),
            host = MelodyAnchorHost.Melody,
            installId = "install-a",
            report = sampleReport(),
            signature = "sig-1",
        )

        assertNull(
            MelodyHostAnchorCache.read(
                dataDirs = listOf(dir.absolutePath),
                host = MelodyAnchorHost.Melody,
                processName = "com.oplus.melody",
                installId = "install-b",
                signature = "sig-1",
            ),
        )
        assertNull(
            MelodyHostAnchorCache.read(
                dataDirs = listOf(dir.absolutePath),
                host = MelodyAnchorHost.Melody,
                processName = "com.oplus.melody",
                installId = "install-a",
                signature = "sig-2",
            ),
        )
    }

    @Test
    fun clearAll_removesAllCachedAnchorFiles() {
        val dir = newTempDir()
        MelodyHostAnchorCache.write(
            dataDirs = listOf(dir.absolutePath),
            host = MelodyAnchorHost.Melody,
            installId = "install-a",
            report = sampleReport("com.oplus.melody"),
            signature = "sig-1",
        )
        MelodyHostAnchorCache.write(
            dataDirs = listOf(dir.absolutePath),
            host = MelodyAnchorHost.Melody,
            installId = "install-a",
            report = sampleReport("com.oplus.melody:fg"),
            signature = "sig-1",
        )

        MelodyHostAnchorCache.clearAll(listOf(dir.absolutePath))

        assertNull(
            MelodyHostAnchorCache.read(
                dataDirs = listOf(dir.absolutePath),
                host = MelodyAnchorHost.Melody,
                processName = "com.oplus.melody",
                installId = "install-a",
                signature = "sig-1",
            ),
        )
        assertNull(
            MelodyHostAnchorCache.read(
                dataDirs = listOf(dir.absolutePath),
                host = MelodyAnchorHost.Melody,
                processName = "com.oplus.melody:fg",
                installId = "install-a",
                signature = "sig-1",
            ),
        )
    }
}
