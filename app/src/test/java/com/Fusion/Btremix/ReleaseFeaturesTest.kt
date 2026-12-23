package com.Fusion.Btremix

import com.Fusion.Btremix.core.hook.ScopeRestarter
import com.Fusion.Btremix.device.registry.overrideKey
import com.Fusion.Btremix.ui.definitions.matchesBonded
import com.Fusion.Btremix.ui.melody.redactMac
import com.Fusion.Btremix.ui.renderer.snapGain
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ReleaseFeaturesTest {
    @Test fun scopesMatchModuleAndProtectBluetooth() {
        val scopes = File("src/main/resources/META-INF/xposed/scope.list").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.toSet()
        assertEquals(scopes, ScopeRestarter.ALLOWED_SCOPES)
        assertEquals(scopes - "com.android.bluetooth", ScopeRestarter.DEFAULT_SCOPES.toSet())
        assertFalse(ScopeRestarter.restart(emptyList()))
        assertFalse(ScopeRestarter.restart(listOf("invalid; echo")))
    }

    @Test fun normalizesAndMasksAddresses() {
        assertEquals("AA:BB:CC:11:22:33", overrideKey("aa-bb-cc-11-22-33"))
        assertTrue(runCatching { overrideKey("../icon") }.isFailure)
        listOf("aa:bb:cc:11:22:33", "AA-BB-CC-11-22-33", "aabbcc112233").forEach {
            assertEquals("AA:BB:CC:**:**:**", redactMac(it))
        }
    }

    @Test fun allDiagnosticEntriesAreSanitized() {
        val path = java.nio.file.Files.createTempFile("diagnostics", ".zip").toFile()
        try {
            val names = listOf("summary.json", "anchors.json", "packages.json", "melody_events.log", "app_logs.log")
            com.Fusion.Btremix.ui.melody.writeDiagnostics(path, names.associateWith { "AA:BB:CC:11:22:33" })
            java.util.zip.ZipFile(path).use { zip ->
                assertEquals(names.size, zip.size())
                names.forEach {
                    val content = zip.getInputStream(zip.getEntry(it)).bufferedReader().use { reader -> reader.readText() }
                    assertEquals("AA:BB:CC:**:**:**", content)
                }
            }
        } finally {
            path.delete()
        }
    }

    @Test fun modelNamesIgnoreSeparators() {
        assertTrue(matchesBonded("Home Air-42", "air 42"))
        assertFalse(matchesBonded("ABC", "ABC"))
    }

    @Test fun gainsRespectRangeAndStep() {
        assertEquals(-1.5f, snapGain(-1.4f, -6f..6f, 0.5f))
        assertEquals(6f, snapGain(10f, -6f..6f, 1f))
    }
}
