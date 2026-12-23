package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.packages.DriverPackageWriter
import com.Fusion.Btremix.definition.repo.RepoIndexCodec
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RepoIndexBuilderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun cliBuildsIndexFromValidatedArchivesAndSelectsHighestVersion() {
        val repo = temp.newFolder("repo")
        val drivers = repo.resolve("drivers/example.earbuds.driver")
        val devices = repo.resolve("devices/example.overlay-earbuds")
        fun compile(command: String, input: String, out: File) {
            assertEquals(0, runCli(arrayOf(command, "--input", "../../packs/$input", "--out", out.absolutePath)))
        }
        compile("compile-driver", "drivers/example.earbuds.driver", drivers)
        compile("compile", "examples/overlay-earbuds", devices)
        drivers.resolve("old.drpkg").writeBytes(
            DriverPackageWriter.encode("example.earbuds.driver", "1.0.0-beta.1", "Old", "var x = 1;".toByteArray()),
        )
        val args = arrayOf(
            "index-repo", "--repo", repo.absolutePath, "--repo-id", "local", "--name", "测试仓库",
            "--description", "test", "--homepage", "https://host/",
        )
        assertEquals(0, runCli(args))
        val output = repo.resolve("index.json")
        val index = RepoIndexCodec.parse(output.readText())
        assertEquals("local", index.repoId)
        assertEquals("测试仓库", index.name)
        val driver = index.drivers.single()
        val device = index.devices.single()
        assertEquals("1.0.0", driver.version)
        assertEquals(driver.id, device.driverRef)
        assertEquals(7, device.schemaVersion)
        assertEquals(2, device.packageFormat)
        listOf(driver, device).forEach {
            val file = repo.resolve(it.url)
            assertTrue(file.isFile)
            assertEquals(file.length(), it.sizeBytes)
            val sha = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            assertEquals(sha.joinToString("") { byte -> "%02x".format(byte) }, it.sha256)
        }
        val readme = temp.root.resolve("README.md")
        readme.writeText("before<!-- packages:start -->old<!-- packages:end -->after")
        RepoIndexBuilder.write(repo.toPath(), "btremix-official", "Test", null, null)
        assertTrue(readme.readText().contains("`${device.id}` | `${device.version}`"))
        assertTrue(readme.readText().contains("`${driver.id}` (${driver.version})"))
        output.writeText(RepoIndexCodec.writePretty(index))
        drivers.resolve("bad.drpkg").writeText("invalid")
        assertEquals(1, runCli(args))
        assertEquals(index, RepoIndexCodec.parse(output.readText()))
    }
}
