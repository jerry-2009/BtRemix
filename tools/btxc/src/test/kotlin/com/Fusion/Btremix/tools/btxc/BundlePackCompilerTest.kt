package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.repo.RepoIndexCodec
import com.Fusion.Btremix.tools.btxc.fixture.BtxcFixtureCommand
import java.nio.file.Path
import java.util.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BundlePackCompilerTest {
    @get:Rule val temp = TemporaryFolder()
    private val input = Path.of("../../packs/examples/multi-device-earbuds")

    @Test
    fun deterministicSingleArchiveInheritsDefaultsAndIndexesBothModels() {
        val out = temp.root.resolve("devices")
        assertEquals(0, runCli(arrayOf("compile", "--input", input.toString(), "--out", out.path)))
        val archive = out.listFiles()!!.single { it.extension == "dcpkg" }
        val bundle = BundlePackCompiler().compile(input.resolve("pack.btdsl.json5"))
        assertArrayEquals(bundle.dcpkgBytes, archive.readBytes())
        val devices = bundle.devicePackage.devices
        assertEquals(listOf("2.0.0", "1.1.0"), devices.map { it.version })
        assertTrue(devices.all { it.definition.manifest.author == "FusionBT" })
        assertEquals(2, devices.map { it.iconPath }.distinct().size)
        assertEquals(2, devices.map { it.definition.driverRef?.config }.distinct().size)
        ZipFile(archive).use { zip ->
            assertEquals("driver/shared.js", zip.entries().asSequence().single { it.name.endsWith(".js") }.name)
        }
        assertEquals(0, runCli(arrayOf("index-repo", "--repo", temp.root.path)))
        val entry = RepoIndexCodec.parse(temp.root.resolve("index.json").readText()).devices.single()
        assertEquals(3, entry.packageFormat)
        assertEquals(2, entry.deviceCount)
        assertEquals(listOf("example.alpha", "example.beta"), entry.devices.map { it.id })
        assertEquals("example.earbuds.driver", entry.driverRef)
        assertEquals(listOf(entry.driverRef), entry.driverRefs)
    }

    @Test
    fun privateScriptsAreNamespacedAndDefaultsCanBeOverridden() {
        val copy = temp.root.resolve("bundle")
        input.toFile().copyRecursively(copy)
        copy.resolve("pack.btdsl.json5").writeText("""
            {
              id: "private.bundle", version: "3", displayName: "Private",
              defaults: { version: "2", author: "Author" },
              devices: [
                { source: "devices/example.alpha/device.btdsl.json5" },
                { source: "devices/example.beta/device.btdsl.json5" },
              ],
            }
        """.trimIndent())
        for (id in listOf("example.alpha", "example.beta")) {
            copy.resolve("driver/shared.js").copyTo(copy.resolve("devices/$id/driver/overlay.js"))
        }
        val devices = BundlePackCompiler().compile(copy.toPath()).devicePackage.devices
        assertEquals(listOf("2", "1.1.0"), devices.map { it.version })
        assertTrue(devices.all { it.definition.manifest.author == "Author" })
        assertEquals(listOf("driver/example.alpha.overlay.js", "driver/example.beta.overlay.js"), devices.map { it.driver?.entry })
    }

    @Test
    fun replaysSharedDriverWithIndependentConfigurationAndFilter() {
        val library = StdLibraryResolver()
        val all = BtxcFixtureCommand.run(input, library)
        assertTrue(all.allPassed)
        assertEquals(2, all.totalCases)
        val beta = BtxcFixtureCommand.run(input.resolve("pack.btdsl.json5"), library, "example.beta/*")
        assertTrue(beta.allPassed)
        assertTrue(beta.reports.single().first.startsWith("example.beta "))
    }
}
