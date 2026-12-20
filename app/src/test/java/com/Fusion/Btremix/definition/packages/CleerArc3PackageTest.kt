package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.MelodyPanelRowKind
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import com.Fusion.Btremix.melody.projection.MelodyTemplateSource
import com.Fusion.Btremix.tools.btxc.BtxcCompiler
import com.Fusion.Btremix.ui.devices.visibleSection
import com.Fusion.Btremix.ui.renderer.hasVisibleContent
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.zip.ZipInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CleerArc3PackageTest {
    private val compiled = BtxcCompiler().compile(Path.of("../packs/cleer.arc3/device.btdsl.json5"))
    private val pkg = DevicePackageValidator().validate(DevicePackageReader().read(compiled.dcpkgBytes))
    private val definition = pkg.primaryDevice.definition
    private val device = MelodyManagedDevice(
        "00:11:22:33:44:55", definition.manifest.displayName, definition, requireNotNull(definition.melody),
    )
    private val builder = MelodyProjectionBuilder(MelodyTemplateSource { Files.readString(Path.of("src/main").resolve(it)) })

    private fun projection(spatial: Boolean) = builder.build(
        device,
        liveState = mapOf("audio.spatial" to StateEntry(StateValue.BooleanValue(spatial), Instant.EPOCH)),
    )

    private fun rows(envelope: String) =
        MelodyProviderMerge.panelOf(envelope, "高级功能").effectiveGroups.flatMap { it.rows }

    @Test
    fun melody_keepsNativeControlsAndShowsDolbyOptionsOnlyWhenEnabled() {
        val off = projection(false)
        assertEquals("battery.left", MelodyProviderMerge.bindingsOf(off).batteryLeft)
        val anc = requireNotNull(MelodyProviderMerge.ancOf(off))
        assertEquals("anc.setMode", anc.modeAction)
        assertEquals("anc.setLevel", anc.strength?.action)
        assertEquals(listOf("降噪", "关闭"), anc.modes.map { it.label })
        assertEquals(
            listOf("均衡器", "杜比空间音频", "LDAC 高清音频", "更多设置", "设备信息与调试"),
            rows(off).map { it.title },
        )
        val on = rows(projection(true))
        assertEquals(
            listOf("均衡器", "杜比空间音频", "头部追踪", "杜比场景", "LDAC 高清音频", "更多设置", "设备信息与调试"),
            on.map { it.title },
        )
        assertEquals(listOf("电影", "音乐"), on.single { it.state == "audio.dolbyMode" }.optionLabels)
        assertTrue(on.first().optionLabels.all { label -> label.any { it in '一'..'龥' } })
    }

    @Test
    fun melody_linksResolveToSeparateSettingsAndDiagnosticsSheets() {
        val links = rows(projection(false)).filter { it.kind == MelodyPanelRowKind.LINK }
        val pages = links.associate { link ->
            val section = requireNotNull(definition.visibleSection(requireNotNull(link.target), emptyMap()))
            assertEquals(link.title, section.title)
            assertTrue(definition.hasVisibleContent(section.children, emptyMap()))
            link.title to section.children
        }
        val settings = pages.getValue("更多设置")
        assertEquals(
            listOf("智能语音控制", "听力保护", "防丢提醒"),
            settings.filterIsInstance<UiNode.Switch>().map { definition.states.getValue(it.state).displayName },
        )
        val diagnosticKeys = definition.states.keys.filter { it.startsWith("protocol.") || it.startsWith("raw.") }
        val details = pages.getValue("设备信息与调试").filterIsInstance<UiNode.Section>().flatMap { it.children }
        assertTrue(details.filterIsInstance<UiNode.Value>().map { it.state }.containsAll(diagnosticKeys))
    }

    @Test
    fun package_embedsMatchingProductIconPng() {
        assertEquals(listOf("assets/icon.png"), pkg.assets)
        assertEquals("assets/icon.png", pkg.primaryDevice.iconPath)
        val expectedBytes = Files.readAllBytes(Path.of("../packs/cleer.arc3/assets/icon.png"))
        var entryBytes: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(compiled.dcpkgBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "assets/icon.png") {
                    entryBytes = zip.readBytes()
                    break
                }
                zip.closeEntry()
            }
        }
        val actualBytes = requireNotNull(entryBytes) { "Missing assets/icon.png in cleer.arc3 .dcpkg" }
        assertArrayEquals(expectedBytes, actualBytes)
        val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertArrayEquals(pngMagic, actualBytes.copyOfRange(0, 8))
        val width = ByteBuffer.wrap(actualBytes, 16, 4).int
        val height = ByteBuffer.wrap(actualBytes, 20, 4).int
        assertTrue("Expected icon >= 48x48, got ${width}x${height}", width >= 48 && height >= 48)
    }
}
