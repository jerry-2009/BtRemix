package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.classic.api.ClassicDeviceId
import com.Fusion.Btremix.definition.api.DefinitionRuntimeApi
import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.api.DeviceMatchInput
import com.Fusion.Btremix.definition.api.DeviceMatchRule
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.api.rfcommServiceCandidates
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.session.DefinitionSessionException
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.definition.session.FakeRfcommConnection
import com.Fusion.Btremix.definition.session.ResolvedDriverBundle
import com.Fusion.Btremix.definition.ui.UiNodeGateEvaluator
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.driver.DriverCryptoProvider
import com.Fusion.Btremix.driver.QuickJsVm
import com.Fusion.Btremix.driver.StandardDriverCrypto
import com.Fusion.Btremix.melody.api.MelodyPanelRowKind
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import com.Fusion.Btremix.melody.projection.MelodyTemplateSource
import com.Fusion.Btremix.melody.projection.MelodyUiRouting
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.codec.framed.SegmentedFrameCodec
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.tools.btxc.BtxcCompiler
import com.Fusion.Btremix.tools.btxc.BtxcException
import com.Fusion.Btremix.tools.btxc.BundlePackCompiler
import com.Fusion.Btremix.tools.btxc.DriverPackCompiler
import com.Fusion.Btremix.ui.devices.visibleSection
import com.Fusion.Btremix.ui.renderer.hasVisibleContent
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Xiaomi acceptance: v7 QuickJS MMA/RCSP sandbox driver (MiEarphonePC v2.1.0 aligned) & v6 RCSP. */
class XiaomiPackageTest {
    private val emptyExtensions = ProtocolExtensionRegistry()

    @Test
    fun mmaPackage_isDecoupledFormat3BundleReferencingStandaloneDriverWithStrictDependencyGate() {
        val compiledDriver = compileMmaDriver()
        val driverPkg = DriverPackageValidator().validate(DriverPackageReader().read(compiledDriver.drpkgBytes))
        assertEquals("xiaomi.mma.driver", driverPkg.driverId)

        val compiled = compileMmaPackage()
        assertThrows(BtxcException::class.java) {
            BundlePackCompiler(BtxcCompiler(emptyExtensions)).compile(mmaPackDir(), targetSchema = DefinitionSchema.VERSION_V6)
        }

        val pkg = DevicePackageValidator(emptyExtensions)
            .validate(DevicePackageReader().read(compiled.dcpkgBytes))
        val definition = pkg.primaryDevice.definition

        assertEquals(3, pkg.packageFormat)
        assertEquals(37, pkg.devices.size)
        assertTrue(pkg.devices.all { it.driver == null })
        assertTrue(pkg.devices.all { it.definition.driverRef?.id == "xiaomi.mma.driver" })
        assertEquals("xiaomi.mma", definition.id)
        assertEquals(DefinitionSchema.VERSION_V7, definition.manifest.schemaVersion)
        assertEquals(DefinitionRuntimeApi.V3, definition.manifest.runtimeApi)
        assertTrue(definition.manifest.requiresDriver)
        assertTrue(definition.manifest.extensions.isEmpty())
        assertEquals("rfcomm", definition.protocol.transport?.type?.name?.lowercase())
        assertEquals(
            listOf(
                UUID.fromString("0000FD2D-0000-1000-8000-00805F9B34FB"),
                UUID.fromString("00001101-0000-1000-8000-008584D01810"),
                UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"),
            ),
            definition.protocol.transport?.rfcommServiceCandidates(),
        )

        val tempDir = Files.createTempDirectory("mma-gate-test").toFile()
        try {
            val drvReg = DriverPackageRegistry()
            val devReg = DevicePackageRegistry()
            val drvMgr = DriverPackageManager(
                store = DriverPackageStore(tempDir.resolve("drivers")),
                registry = drvReg,
                referencingDevicePackages = { driverId ->
                    devReg.all().filter { driverId in it.referencedDriverIds }.map { it.packageId }.sorted()
                },
            )
            val devMgr = DevicePackageManager(
                store = DevicePackageStore(tempDir.resolve("devices")),
                validator = DevicePackageValidator(emptyExtensions),
                registry = devReg,
                driverLookup = { id -> drvReg.find(id) },
            )
            val missing = assertThrows(PackageException::class.java) {
                devMgr.install(compiled.dcpkgBytes, "xiaomi.mma.dcpkg")
            }
            assertTrue(missing.error is PackageError.MissingDriverDependency)
            assertTrue(drvMgr.install(compiledDriver.drpkgBytes, "xiaomi.mma.driver.drpkg") is DriverInstallResult.Installed)
            assertTrue(devMgr.install(compiled.dcpkgBytes, "xiaomi.mma.dcpkg") is PackageInstallResult.Installed)
            val inUse = assertThrows(PackageException::class.java) { drvMgr.uninstall("xiaomi.mma.driver") }
            assertEquals(listOf("xiaomi.mma"), (inUse.error as PackageError.DriverInUse).referencingPackageIds)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun xiaomiBundle_containsAll37DevicesWithIconsAndPhoneSpatialAudio() {
        val compiled = compileMmaPackage()
        val pkg = DevicePackageValidator(emptyExtensions)
            .validate(DevicePackageReader().read(compiled.dcpkgBytes))
        assertEquals(37, pkg.devices.size)
        assertTrue("assets/icon.png" in pkg.assets)

        val builder = MelodyProjectionBuilder(MelodyTemplateSource { path ->
            val candidates = listOf(
                Path.of("src/main").resolve(path),
                Path.of("app/src/main").resolve(path),
            )
            candidates.firstOrNull { Files.isRegularFile(it) }?.let { Files.readString(it) }
        })

        val iconEntries = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(compiled.dcpkgBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name.startsWith("assets/") && entry.name.endsWith(".png")) {
                    iconEntries[entry.name] = zip.readBytes()
                }
                zip.closeEntry()
            }
        }
        val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for ((name, bytes) in iconEntries) {
            assertArrayEquals("Invalid PNG magic for $name", pngMagic, bytes.copyOfRange(0, 8))
            val width = ByteBuffer.wrap(bytes, 16, 4).int
            val height = ByteBuffer.wrap(bytes, 20, 4).int
            assertTrue("Expected icon $name >= 48x48, got ${width}x${height}", width >= 48 && height >= 48)
        }

        for (device in pkg.devices) {
            val def = device.definition
            assertTrue("${def.id} missing spatial capability", "spatial" in def.manifest.capabilities)
            val melody = requireNotNull(def.effectiveMelody) { def.id }
            assertFalse("${def.id} hides sound section", "sound" in melody.panel.hideSections)
            val projected = builder.build(MelodyManagedDevice("00:11:22:33:44:55", melody.support.name, def, melody))
            val envelope = JsonParser.parse(projected) as JsonValue.Object
            val whitelist = envelope.values.getValue("whitelist") as JsonValue.Object
            val function = whitelist.values.getValue("function") as JsonValue.Object
            assertEquals(def.id, JsonParser.parse("[0,1]"), function.values["spatialTypes"])

            if (def.id == "xiaomi.mma") {
                assertEquals("assets/icon.png", device.iconPath)
            } else {
                val expectedIcon = "assets/devices/${def.id}/icon.png"
                assertEquals(def.id, expectedIcon, device.iconPath)
                assertTrue("Missing archive icon $expectedIcon", expectedIcon in iconEntries)
            }
        }
    }

    @Test
    fun xiaomiBundle_ancControlsAgreeWithModelCapabilities() {
        val pkg = validatedMmaPackage()
        val nonAncIds = setOf(
            "redmi.buds_4_active",
            "redmi.buds_6_active",
            "redmi.buds_6_play",
            "xiaomi.air4_se",
            "redmi.buds_8_active",
            "xiaomi.openwear_stereo",
            "xiaomi.openwear_stereo_pro",
            "xiaomi.clip",
            "xiaomi.bone_conduction_2",
        )
        val builder = MelodyProjectionBuilder(MelodyTemplateSource { path ->
            val candidates = listOf(
                Path.of("src/main").resolve(path),
                Path.of("app/src/main").resolve(path),
            )
            candidates.firstOrNull { Files.isRegularFile(it) }?.let { Files.readString(it) }
        })

        for (device in pkg.devices) {
            val def = device.definition
            val melody = requireNotNull(def.effectiveMelody) { def.id }
            val projected = builder.build(MelodyManagedDevice("00:11:22:33:44:55", melody.support.name, def, melody))
            val anc = MelodyProviderMerge.ancOf(projected)
            if (def.id in nonAncIds) {
                assertFalse("${def.id} should not declare anc capability", "anc" in def.manifest.capabilities)
                assertFalse("${def.id} should not declare ancMode state", "ancMode" in def.states)
                assertFalse("${def.id} should not declare anc.setMode action", "anc.setMode" in def.actions)
                assertEquals("${def.id} should not project Melody ANC", null, anc)
            } else {
                assertTrue("${def.id} should declare anc capability", "anc" in def.manifest.capabilities)
                assertTrue("${def.id} should declare ancMode state", "ancMode" in def.states)
                assertTrue("${def.id} should declare anc.setMode action", "anc.setMode" in def.actions)
                val modes = requireNotNull(anc) { def.id }.modes
                assertEquals(def.id, listOf("anc", "off", "transparency"), modes.map { it.state })
                assertEquals(def.id, listOf(5, 1, 2), modes.map { it.modeType })
            }
        }
    }

    @Test
    fun xiaomiBundle_matchersDisambiguateAllModelsByNameAndDeviceId() {
        val pkg = validatedMmaPackage()
        val seenVidPids = mutableSetOf<Pair<Int, Int>>()
        for (device in pkg.devices) {
            for (rule in device.definition.manifest.matchers) {
                if (rule is DeviceMatchRule.DeviceId) {
                    val key = rule.vendorId to rule.productId!!
                    assertTrue("Duplicate VID:PID ${key.first}:${key.second} on ${device.definitionId}", seenVidPids.add(key))
                }
            }
        }
        val registry = DevicePackageRegistry()
        registry.register(pkg)

        val cases = listOf(
            // Exact/regex CN & EN disambiguation
            Triple("Xiaomi Buds 3 Pro", null, "xiaomi.buds_3_pro"),
            Triple("Xiaomi Buds 3T Pro", null, "xiaomi.buds_3_pro"),
            Triple("Xiaomi Buds 3", null, "xiaomi.buds_3"),
            Triple("Xiaomi Buds 3 米奇定制版", null, "xiaomi.buds_3_mickey"),
            Triple("Xiaomi Buds 3 星球大战版", null, "xiaomi.buds_3_star_wars"),
            Triple("Xiaomi Buds 4 Pro", null, "xiaomi.buds_4_pro"),
            Triple("Redmi Buds 4 Pro", null, "redmi.buds_4_pro"),
            Triple("Redmi Buds 4", null, "redmi.buds_4"),
            Triple("Redmi Buds 4 哈利波特版", null, "redmi.buds_4_harry_potter"),
            Triple("Xiaomi Buds 4", null, "xiaomi.buds_4"),
            Triple("Redmi Buds 4 活力版", null, "redmi.buds_4_active"),
            Triple("Redmi Buds 4 Active", null, "redmi.buds_4_active"),
            Triple("POCO Pods", null, "redmi.buds_4_active"),
            Triple("Xiaomi 开放式耳机", null, "xiaomi.openwear_stereo"),
            Triple("Xiaomi OpenWear Stereo", null, "xiaomi.openwear_stereo"),
            Triple("Xiaomi 开放式耳机 Pro", null, "xiaomi.openwear_stereo_pro"),
            Triple("Xiaomi OpenWear Stereo Pro", null, "xiaomi.openwear_stereo_pro"),
            Triple("Xiaomi 开放式耳机 Clip", null, "xiaomi.clip"),
            Triple("Xiaomi Clip", null, "xiaomi.clip"),
            Triple("Xiaomi Buds 5", null, "xiaomi.buds_5"),
            Triple("Xiaomi Buds 5 Pro", null, "xiaomi.buds_5_pro"),
            Triple("Xiaomi Buds 5 Pro Wi-Fi", null, "xiaomi.buds_5_pro_wifi"),
            Triple("Redmi Buds 5 Pro", null, "redmi.buds_5_pro"),
            Triple("Redmi Buds 5 Pro 电竞版", null, "redmi.buds_5_pro_gaming"),
            Triple("Redmi Buds 5", null, "redmi.buds_5"),
            Triple("Redmi Buds 5 AAPE", null, "redmi.buds_5_aape"),
            Triple("Redmi Buds 6S", null, "redmi.buds_6s"),
            Triple("Redmi Buds 6 青春版", null, "redmi.buds_6_lite"),
            Triple("Redmi Buds 6 Lite", null, "redmi.buds_6_lite"),
            Triple("Redmi Buds 6 Play", null, "redmi.buds_6_play"),
            Triple("Redmi Buds SE", null, "redmi.buds_6_play"),
            Triple("Redmi Buds 6 活力版", null, "redmi.buds_6_active"),
            Triple("Redmi Buds 6 Active", null, "redmi.buds_6_active"),
            Triple("Redmi Buds 6 Pro", null, "redmi.buds_6_pro"),
            Triple("Redmi Buds 6 Pro 电竞版", null, "redmi.buds_6_pro_gaming"),
            Triple("Redmi Buds 6", null, "redmi.buds_6"),
            Triple("REDMI Buds 7S", null, "redmi.buds_7s"),
            Triple("Xiaomi Air4 SE", null, "xiaomi.air4_se"),
            Triple("REDMI 头戴降噪耳机", null, "redmi.headphones_neo"),
            Triple("REDMI Headphones Neo", null, "redmi.headphones_neo"),
            Triple("Xiaomi 骨传导耳机 2", null, "xiaomi.bone_conduction_2"),
            Triple("Xiaomi Buds 6", null, "xiaomi.buds_6"),
            Triple("REDMI Buds 8 Pro", null, "redmi.buds_8_pro"),
            Triple("REDMI Buds 8", null, "redmi.buds_8"),
            Triple("REDMI Buds 8 青春版", null, "redmi.buds_8_lite"),
            Triple("REDMI Buds 8 活力版", null, "redmi.buds_8_active"),
            // VID:PID wins even with generic name
            Triple("Unknown Headset", ClassicDeviceId(1, 0x2717, 0x506C), "redmi.buds_5_pro"),
            Triple("Unknown Headset", ClassicDeviceId(1, 0x2717, 0x50DB), "xiaomi.clip"),
            Triple("Unknown Headset", ClassicDeviceId(1, 0x2717, 0x50F0), "redmi.headphones_neo"),
            Triple("Unknown Headset", ClassicDeviceId(1, 0x2717, 0x50B5), "xiaomi.bone_conduction_2"),
            // Generic fallbacks
            Triple("FlipBuds Pro", null, "xiaomi.mma"),
            Triple("ZMI PurPods Pro", null, "xiaomi.mma"),
        )
        for ((name, deviceId, expectedId) in cases) {
            val match = registry.match(DeviceMatchInput.Melody("00:11:22:33:44:55", name, deviceId = deviceId))
            assertEquals("Mismatch for name='$name' deviceId=$deviceId", expectedId, match?.device?.definitionId)
        }
    }

    @Test
    fun mmaPackage_projectsIntoMelodyWithBatteryAncSpatialAndAdvancedPanel() {
        val pkg = validatedMmaPackage()
        val definition = pkg.primaryDevice.definition
        val melody = requireNotNull(definition.melody) { "Expected xiaomi.mma to declare melody support" }
        assertEquals("bridge", melody.support.mode)
        assertFalse(melody.support.supportSpp)
        assertTrue(melody.support.suppressMelodyTransport)

        val builder = MelodyProjectionBuilder(MelodyTemplateSource { path ->
            val candidates = listOf(
                Path.of("src/main").resolve(path),
                Path.of("app/src/main").resolve(path),
            )
            candidates.firstOrNull { Files.isRegularFile(it) }?.let { Files.readString(it) }
        })
        val device = MelodyManagedDevice("AA:BB:CC:DD:EE:FF", melody.support.name, definition, melody)
        val envelope = JsonParser.parse(builder.build(device)) as JsonValue.Object
        val whitelist = envelope.values.getValue("whitelist") as JsonValue.Object
        val function = whitelist.values.getValue("function") as JsonValue.Object
        assertEquals(JsonParser.parse("[0,1]"), function.values["spatialTypes"])

        val modes = function.values["noiseReductionMode"] as JsonValue.Array
        assertEquals(3, modes.values.size)
        assertEquals(
            listOf("5", "1", "2"),
            modes.values.map { ((it as JsonValue.Object).values.getValue("modeType") as JsonValue.NumberValue).raw },
        )

        val bindings = envelope.values.getValue("bindings") as JsonValue.Object
        val battery = bindings.values.getValue("battery") as JsonValue.Object
        assertEquals(JsonValue.StringValue("battery.left"), battery.values["left"])
        assertEquals(JsonValue.StringValue("battery.right"), battery.values["right"])
        assertEquals(JsonValue.StringValue("battery.case"), battery.values["case"])
        assertEquals(JsonValue.StringValue("battery.leftCharging"), battery.values["leftCharging"])
        assertEquals(JsonValue.StringValue("battery.rightCharging"), battery.values["rightCharging"])
        assertEquals(JsonValue.StringValue("battery.caseCharging"), battery.values["caseCharging"])

        val anc = bindings.values.getValue("anc") as JsonValue.Object
        assertEquals(JsonValue.StringValue("ancMode"), anc.values["modeState"])
        assertEquals(JsonValue.StringValue("anc.setMode"), anc.values["modeAction"])
        assertEquals(JsonValue.StringValue("value"), anc.values["modeParam"])

        fun rows(mode: String, spatial: Boolean) = MelodyProviderMerge.panelOf(
            builder.build(
                device,
                liveState = mapOf(
                    "ancMode" to StateEntry(StateValue.StringValue(mode), Instant.EPOCH),
                    "audio.spatial" to StateEntry(StateValue.BooleanValue(spatial), Instant.EPOCH),
                ),
            ),
            "高级功能",
        ).effectiveGroups.flatMap { it.rows }

        val home = listOf("均衡器", "空间音频", "低延迟模式", "更多设置", "查找耳机", "设备信息与调试")
        assertEquals(home, rows("off", false).map { it.title })
        val noise = rows("anc", false)
        assertEquals(listOf("降噪强度") + home, noise.map { it.title })
        assertEquals(listOf("轻度", "均衡", "深度"), noise.single { it.state == "ancLevel" }.optionLabels)
        val ambient = rows("transparency", true)
        assertEquals(
            listOf("均衡器", "空间音频", "头部追踪", "低延迟模式", "更多设置", "查找耳机", "设备信息与调试"),
            ambient.map { it.title },
        )
    }

    @Test
    fun mmaPackage_settingsFindAndDiagnosticsOpenSeparateMelodySheets() {
        val definition = validatedMmaPackage().primaryDevice.definition
        val rows = MelodyUiRouting.advancedGroups(definition).flatMap { it.rows }
        val pages = rows.filter { it.kind == MelodyPanelRowKind.LINK }.associate { link ->
            val section = requireNotNull(definition.visibleSection(requireNotNull(link.target), emptyMap()))
            assertEquals(link.title, section.title)
            assertTrue(definition.hasVisibleContent(section.children, emptyMap()))
            link.title to section.children
        }
        val settings = pages.getValue("更多设置").filterIsInstance<UiNode.Section>().flatMap { it.children }
        val transparency = settings.filterIsInstance<UiNode.Segmented>().single { it.state == "anc.transparencyLevel" }
        val labels = definition.states.getValue(transparency.state).effectiveEnumValues(definition.enums)
        assertEquals(listOf("标准", "人声增强", "环境音增强"), transparency.options.map { labels[it] })
        fun visibleIn(mode: String) = UiNodeGateEvaluator.isVisible(
            transparency.visibleWhen, definition, mapOf("ancMode" to StateValue.StringValue(mode)),
        )
        assertTrue(visibleIn("transparency"))
        assertFalse(visibleIn("anc"))
        val switches = settings.filterIsInstance<UiNode.Switch>()
        assertEquals(
            setOf("audio.multipoint", "wear.autoPause", "call.autoAnswer", "anc.adaptive", "anc.personalized", "audio.adaptiveVolume"),
            switches.map { it.state }.toSet(),
        )
        val find = pages.getValue("查找耳机").filterIsInstance<UiNode.Button>()
        assertEquals(
            listOf("device.findLeft", "device.findRight", "device.findBoth", "device.findStop"),
            find.map { it.action },
        )
        val details = pages.getValue("设备信息与调试")
        assertEquals(
            listOf("设备信息", "连接诊断"),
            details.filterIsInstance<UiNode.Section>().map { it.title },
        )
        assertTrue(details.filterIsInstance<UiNode.Button>().any { it.action == "device.refreshAll" })
    }

    @Test
    fun mmaDriver_matchesAllFourRealDeviceVectorsWithBidirectionalReverseAuth() = runBlocking {
        val pkg = validatedMmaPackage()
        OFFICIAL_REAL_DEVICE_VECTORS.forEachIndexed { index, (challengeHex, expectedHex) ->
            val connection = FakeRfcommConnection(name = "Redmi Buds 5 Pro")
            var reverseAnswer: DecodedRcspResponse? = null
            connection.onWrite = { frame ->
                if (isRcspResponse(frame)) {
                    reverseAnswer = decodeRcspResponse(frame)
                } else {
                    val req = decodeRcspRequest(frame)
                    when (req.command) {
                        0x50 -> {
                            assertEquals("0x50 must use APP_AUTH (0xC1)", 0xC1, req.control)
                            if (index == 0) {
                                assertArrayEquals(
                                    hex("FE DC BA C1 50 00 12 90 01") + hex(challengeHex) + hex("EF"),
                                    frame,
                                )
                            }
                            assertArrayEquals(byteArrayOf(0x01) + hex(challengeHex), req.payload)
                            connection.emit(rcspResponse(0x01, 0x50, 0, req.sequence, byteArrayOf(0x01) + hex(expectedHex)))
                        }
                        0x51 -> {
                            assertEquals("0x51 must use APP_AUTH (0xC1)", 0xC1, req.control)
                            assertArrayEquals(hex("01 00"), req.payload)
                            connection.emit(rcspResponse(0x01, 0x51, 0, req.sequence, byteArrayOf(0x01)))
                            // Issue device reverse challenge after host confirms 0x51
                            val revPair = OFFICIAL_REAL_DEVICE_VECTORS[(index + 1) % OFFICIAL_REAL_DEVICE_VECTORS.size]
                            connection.emit(rcspCommand(0xC1, 0x50, 0x55, byteArrayOf(0x01) + hex(revPair.first)))
                        }
                        0x02 -> {
                            assertEquals("0x02 must use APP_AUTH (0xC1)", 0xC1, req.control)
                            assertEquals("0x02 must use sn=0", 0, req.sequence)
                            assertArrayEquals(hex("FF FF FF FF"), req.payload)
                            connection.emit(rcspResponse(0x01, 0x02, 0, req.sequence, hex("04 07 D5 53 45")))
                        }
                        0xF3 -> {
                            assertEquals("0xF3 must use APP_CONFIG (0xC0)", 0xC0, req.control)
                            connection.emit(rcspResponse(0x01, 0xF3, 0, req.sequence, hex("04 00 0B 01 02")))
                        }
                        else -> error("Unexpected MMA command 0x${req.command.toString(16)}")
                    }
                }
            }
            val session = mmaSessionFactory(pkg, seqByte = 0x90, challengeHex = challengeHex).openStream(
                BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 5 Pro"),
                connection,
                pkg.primaryDevice.definition,
            )
            try {
                assertEquals("official vector $index ($challengeHex)", DeviceLifecycleState.Ready, session.lifecycle.value)
                assertEquals(StateValue.BooleanValue(true), session.state.value("authenticated"))
                assertEquals(StateValue.StringValue("framed"), session.state.value("authMode"))
                val revExpected = OFFICIAL_REAL_DEVICE_VECTORS[(index + 1) % OFFICIAL_REAL_DEVICE_VECTORS.size].second
                val rev = requireNotNull(reverseAnswer) { "Expected host reply to device reverse challenge" }
                assertEquals(0x01, rev.control)
                assertEquals(0x50, rev.command)
                assertEquals(0x55, rev.sequence)
                assertArrayEquals(byteArrayOf(0x01) + hex(revExpected), rev.payload)
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun mmaDriver_matchesAllThirtySixLegacyFallbackVectorsAndRejectsBadAuth() = runBlocking {
        val pkg = validatedMmaPackage()
        LEGACY_VECTORS.forEachIndexed { index, (challengeHex, expectedHex) ->
            val connection = FakeRfcommConnection(name = "Redmi Buds 6 Play")
            connection.onWrite = { frame ->
                val req = decodeRcspRequest(frame)
                when (req.command) {
                    0x50 -> {
                        assertEquals(0xC1, req.control)
                        assertArrayEquals(byteArrayOf(0x01) + hex(challengeHex), req.payload)
                        connection.emit(rcspResponse(0x01, 0x50, 0, req.sequence, byteArrayOf(0x01) + hex(expectedHex)))
                    }
                    0x51 -> {
                        assertEquals(0xC1, req.control)
                        assertArrayEquals(hex("01 00"), req.payload)
                        connection.emit(rcspResponse(0x01, 0x51, 0, req.sequence, byteArrayOf(0x01)))
                    }
                    0x02 -> connection.emit(rcspResponse(0x01, 0x02, 0, req.sequence, hex("04 07 D5 53 45")))
                    0xF3 -> connection.emit(rcspResponse(0x01, 0xF3, 0, req.sequence, hex("04 00 0B 01 00")))
                    else -> error("Unexpected MMA command 0x${req.command.toString(16)}")
                }
            }
            val session = mmaSessionFactory(pkg, seqByte = 0x90, challengeHex = challengeHex).openStream(
                BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6 Play"),
                connection,
                pkg.primaryDevice.definition,
            )
            try {
                assertEquals("legacy vector $index ($challengeHex)", DeviceLifecycleState.Ready, session.lifecycle.value)
                assertEquals(StateValue.BooleanValue(true), session.state.value("authenticated"))
            } finally {
                session.close()
            }
            assertTrue(connection.closed)
        }

        // Flip 1 bit of the first official vector's response to verify rejection.
        val (firstChallenge, firstExpected) = OFFICIAL_REAL_DEVICE_VECTORS.first()
        val badResponse = hex(firstExpected).also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        val badConnection = FakeRfcommConnection(name = "Redmi Buds")
        badConnection.onWrite = { frame ->
            val req = decodeRcspRequest(frame)
            if (req.command == 0x50) {
                badConnection.emit(rcspResponse(0x01, 0x50, 0, req.sequence, byteArrayOf(0x01) + badResponse))
            }
        }
        val failure = runCatching {
            mmaSessionFactory(pkg, seqByte = 0x90, challengeHex = firstChallenge).openStream(
                BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds"),
                badConnection,
                pkg.primaryDevice.definition,
            )
        }.exceptionOrNull() as DefinitionSessionException
        assertEquals("driver.fault", failure.error.code)
        assertTrue(failure.error.message.contains("auth.mismatch"))
        assertTrue(badConnection.closed)
    }

    @Test
    fun mmaDriver_rawStreamAuth_handlesProvedKeyDeviceChallengeAndPassToken() = runBlocking {
        val pkg = validatedMmaPackage()
        val (hostChalHex, hostAnsHex) = OFFICIAL_REAL_DEVICE_VECTORS[0]
        val (devChalHex, devAnsHex) = OFFICIAL_REAL_DEVICE_VECTORS[2]

        // 1) Auto mode switches immediately to raw when receiving 0x02 'pass'
        val passConn = FakeRfcommConnection(name = "Xiaomi Buds")
        passConn.onWrite = { frame ->
            val req = decodeRcspRequest(frame)
            when (req.command) {
                0x50 -> passConn.emit(byteArrayOf(0x02, 'p'.code.toByte(), 'a'.code.toByte(), 's'.code.toByte(), 's'.code.toByte()))
                0x02 -> passConn.emit(rcspResponse(0x01, 0x02, 0, req.sequence, hex("04 07 50 50 50")))
                0xF3 -> passConn.emit(rcspResponse(0x01, 0xF3, 0, req.sequence, hex("04 00 0B 00 00")))
            }
        }
        val passSession = mmaSessionFactory(pkg, seqByte = 0x10, challengeHex = hostChalHex).openStream(
            BleDevice("AA:BB:CC:DD:EE:01", "Xiaomi Buds"),
            passConn,
            pkg.primaryDevice.definition,
        )
        try {
            assertEquals(DeviceLifecycleState.Ready, passSession.lifecycle.value)
            assertEquals(StateValue.StringValue("raw"), passSession.state.value("authMode"))
        } finally {
            passSession.close()
        }

        // 2) Auto mode falls back on framed timeout -> sends raw 16B challenge -> receives [0x01][ans] + [0x00][devChal] -> answers [0x01][devAns]
        val rawFallbackConn = FakeRfcommConnection(name = "Xiaomi Buds")
        var rawAnswerSeen: ByteArray? = null
        rawFallbackConn.onWrite = { frame ->
            when {
                frame.size == 16 -> {
                    // Device echoes our encrypted challenge, then issues its own challenge.
                    assertArrayEquals(hex(hostChalHex), frame)
                    rawFallbackConn.emit(byteArrayOf(0x01) + hex(hostAnsHex))
                    rawFallbackConn.emit(byteArrayOf(0x00) + hex(devChalHex))
                }
                frame.size == 17 && frame[0] == 0x01.toByte() -> {
                    rawAnswerSeen = frame.clone()
                }
                frame.isNotEmpty() && frame[0] == 0xFE.toByte() -> {
                    val req = decodeRcspRequest(frame)
                    when (req.command) {
                        0x50 -> Unit // ignore framed 0x50 to trigger timeout fallback to raw
                        0x02 -> rawFallbackConn.emit(rcspResponse(0x01, 0x02, 0, req.sequence, hex("04 07 60 60 60")))
                        0xF3 -> rawFallbackConn.emit(rcspResponse(0x01, 0xF3, 0, req.sequence, hex("04 00 0B 01 02")))
                    }
                }
            }
        }
        val rawSession = mmaSessionFactory(pkg, seqByte = 0x20, challengeHex = hostChalHex, initTimeoutMs = 6_000).openStream(
            BleDevice("AA:BB:CC:DD:EE:02", "Xiaomi Buds"),
            rawFallbackConn,
            pkg.primaryDevice.definition,
        )
        try {
            assertEquals(DeviceLifecycleState.Ready, rawSession.lifecycle.value)
            assertEquals(StateValue.BooleanValue(true), rawSession.state.value("authenticated"))
            assertEquals(StateValue.StringValue("raw"), rawSession.state.value("authMode"))
            assertArrayEquals(byteArrayOf(0x01) + hex(devAnsHex), requireNotNull(rawAnswerSeen))
        } finally {
            rawSession.close()
        }
    }

    @Test
    fun mmaDriver_supportsFullTargetInfoConfigsControlsSingleByteChunksAndNotificationAcks() = runBlocking {
        val pkg = validatedMmaPackage()
        val (challengeHex, expectedHex) = OFFICIAL_REAL_DEVICE_VECTORS[1]
        val connection = FakeRfcommConnection(name = "Redmi Buds 5 Pro")
        var ackedF4 = false
        var acked0E = false
        val writtenConfigs = mutableListOf<ByteArray>()
        var batteryPayload = hex("06 00 52 65 64 6D 69 03 01 23 45 05 03 27 17 50 6C 04 07 D5 53 45")

        connection.onWrite = { frame ->
            if (isRcspResponse(frame)) {
                val rsp = decodeRcspResponse(frame)
                if (rsp.command == 0xF4 && rsp.sequence == 0x42) ackedF4 = true
                if (rsp.command == 0x0E && rsp.sequence == 0x43) acked0E = true
            } else {
                val req = decodeRcspRequest(frame)
                when (req.command) {
                    0x50 -> {
                        val reply = rcspResponse(0x01, 0x50, 0, req.sequence, byteArrayOf(0x01) + hex(expectedHex))
                        reply.forEach { byte -> connection.emit(byteArrayOf(byte)) }
                    }
                    0x51 -> {
                        connection.emit(rcspResponse(0x01, 0x51, 0, req.sequence, byteArrayOf(0x01)))
                    }
                    0x02 -> {
                        assertEquals(0xC1, req.control)
                        assertEquals(0, req.sequence)
                        assertArrayEquals(hex("FF FF FF FF"), req.payload)
                        connection.emit(rcspResponse(0x01, 0x02, 0, req.sequence, batteryPayload))
                    }
                    0xF3 -> {
                        assertEquals(0xC0, req.control)
                        val payload = when {
                            req.payload.contentEquals(hex("00 1E")) -> hex("03 00 1E 02")
                            req.payload.size == 10 -> hex("04 00 0B 01 02 03 00 07 02 03 00 2F 01 03 00 04 01 03 00 25 00")
                            else -> hex("03 00 1E 0B 04 00 36 01 02 03 00 3B 01 03 00 48 00 03 00 03 01 03 00 06 01 05 00 27 53 4E 31")
                        }
                        connection.emit(rcspResponse(0x01, 0xF3, 0, req.sequence, payload))
                    }
                    0xF2 -> {
                        assertEquals(0xC0, req.control)
                        writtenConfigs += req.payload.clone()
                        connection.emit(rcspResponse(0x01, 0xF2, 0, req.sequence, byteArrayOf()))
                    }
                    else -> error("Unexpected MMA command 0x${req.command.toString(16)}")
                }
            }
        }

        val session = mmaSessionFactory(pkg, seqByte = 0xFE, challengeHex = challengeHex).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 5 Pro"),
            connection,
            pkg.primaryDevice.definition,
        )

        assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)
        assertEquals(StateValue.BooleanValue(true), session.state.value("authenticated"))
        assertEquals(StateValue.StringValue("Redmi"), session.state.value("device.name"))
        assertEquals(StateValue.StringValue("Redmi"), session.state.value("device.brand"))
        assertEquals(StateValue.StringValue("Redmi Buds 5 Pro"), session.state.value("device.model"))
        assertEquals(StateValue.StringValue("2.3.4.5"), session.state.value("device.firmwareVersion"))
        assertEquals(StateValue.StringValue("SN1"), session.state.value("device.serialNumber"))
        assertEquals(StateValue.IntValue(85), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(83), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(69), session.state.value("battery.case"))
        assertEquals(StateValue.BooleanValue(true), session.state.value("battery.leftCharging"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("battery.rightCharging"))
        assertEquals(StateValue.StringValue("anc"), session.state.value("ancMode"))
        assertEquals(StateValue.StringValue("deep"), session.state.value("ancLevel"))

        // Switch mode to off, then enable adaptive ANC -> must re-enable ANC first (CFG 11) before CFG 37=1.
        assertTrue(session.execute(DeviceAction("anc.setMode", mapOf("value" to StateValue.StringValue("off")))) is ActionResult.Success)
        assertTrue(session.execute(DeviceAction("anc.setAdaptive", mapOf("enabled" to StateValue.BooleanValue(true)))) is ActionResult.Success)
        assertEquals(StateValue.StringValue("anc"), session.state.value("ancMode"))
        assertEquals(StateValue.BooleanValue(true), session.state.value("anc.adaptive"))

        // Switch to manual mild level -> must clear adaptive ANC (CFG 37=0) before CFG 11=[1,1].
        assertTrue(session.execute(DeviceAction("anc.setLevel", mapOf("value" to StateValue.StringValue("mild")))) is ActionResult.Success)
        assertEquals(StateValue.BooleanValue(false), session.state.value("anc.adaptive"))
        assertEquals(StateValue.StringValue("mild"), session.state.value("ancLevel"))

        assertTrue(session.execute(DeviceAction("eq.setPreset", mapOf("preset" to StateValue.StringValue("bass")))) is ActionResult.Success)
        assertEquals(StateValue.StringValue("bass"), session.state.value("eq.preset"))

        assertTrue(session.execute(DeviceAction("audio.setSpatial", mapOf("enabled" to StateValue.BooleanValue(false)))) is ActionResult.Success)
        assertEquals(StateValue.BooleanValue(false), session.state.value("audio.spatial"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("audio.headTracking"))

        assertTrue(session.execute(DeviceAction("audio.setMultipoint", mapOf("enabled" to StateValue.BooleanValue(false)))) is ActionResult.Success)
        assertTrue(session.execute(DeviceAction("audio.setLowLatency", mapOf("enabled" to StateValue.BooleanValue(false)))) is ActionResult.Success)
        assertTrue(session.execute(DeviceAction("device.findLeft")) is ActionResult.Success)

        val expectedWrites = listOf(
            hex("04 00 0B 00 00"), // anc.setMode off
            hex("04 00 0B 01 02"), // anc.setAdaptive re-enables ANC first
            hex("03 00 25 01"),    // CFG 37 = 1
            hex("03 00 25 00"),    // anc.setLevel clears CFG 37 = 0 first
            hex("04 00 0B 01 01"), // CFG 11 = [1, 1] mild
            hex("03 00 07 05"),    // CFG 7 = bass
            hex("03 00 1D 02"),    // CFG 29 spatial off, pref=1
            hex("03 00 04 00"),    // CFG 4 multipoint off
            hex("03 00 2F 00"),    // CFG 47 lowLatency off
            hex("04 00 09 01 01"), // CFG 9 find left
        )
        assertEquals(expectedWrites.size, writtenConfigs.size)
        expectedWrites.forEachIndexed { idx, expected ->
            assertArrayEquals("write #$idx", expected, writtenConfigs[idx])
        }

        // Verify 0xF4 config notification updates state and is ACKed.
        connection.emit(rcspCommand(0xC0, 0xF4, 0x42, hex("04 00 0B 02 01")))
        withTimeout(1_000) {
            session.state.entries.first { entries ->
                entries["ancMode"]?.value == StateValue.StringValue("transparency") &&
                    entries["anc.transparencyLevel"]?.value == StateValue.StringValue("vocal")
            }
        }
        assertTrue(ackedF4)

        // Verify 0x0E updates battery but does NOT clobber ancMode from attr 0x04.
        connection.emit(rcspCommand(0xC7, 0x0E, 0x43, hex("04 00 40 FF 50 02 04 00")))
        withTimeout(1_000) {
            session.state.entries.first { entries ->
                entries["battery.left"]?.value == StateValue.IntValue(64) &&
                    entries["battery.case"]?.value == StateValue.IntValue(80)
            }
        }
        assertTrue(acked0E)
        assertEquals(StateValue.IntValue(83), session.state.value("battery.right"))
        assertEquals(StateValue.StringValue("transparency"), session.state.value("ancMode"))

        // Verify 0xFF keeps existing slot untouched during refresh.
        batteryPayload = hex("04 07 32 FF 55")
        assertTrue(session.execute(DeviceAction("battery.refresh")) is ActionResult.Success)
        assertEquals(StateValue.IntValue(50), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(83), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(85), session.state.value("battery.case"))

        session.close()
        assertTrue(connection.closed)
    }

    @Test
    fun mmaDriver_rejectsUnacknowledgedCompletionAndClosesTransport() = runBlocking {
        val pkg = validatedMmaPackage()
        val (challengeHex, expectedHex) = OFFICIAL_REAL_DEVICE_VECTORS[1]
        val connection = FakeRfcommConnection(name = "Redmi Buds")
        connection.onWrite = { frame ->
            val req = decodeRcspRequest(frame)
            when (req.command) {
                0x50 -> connection.emit(rcspResponse(0x01, 0x50, 0, req.sequence, byteArrayOf(0x01) + hex(expectedHex)))
                0x51 -> connection.emit(rcspResponse(0x01, 0x51, 0, req.sequence, byteArrayOf(0x00)))
            }
        }

        val failure = runCatching {
            mmaSessionFactory(pkg, seqByte = 0x10, challengeHex = challengeHex).openStream(
                BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds"),
                connection,
                pkg.primaryDevice.definition,
            )
        }.exceptionOrNull() as DefinitionSessionException

        assertEquals("driver.fault", failure.error.code)
        assertTrue(failure.error.message.contains("auth.complete"))
        assertTrue(connection.closed)
    }

    @Test
    fun redmiBuds6Specialization_usesVerifiedRcspTargetInfoWithoutSppAuthentication() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        val peer = FakeRcspPeer(codec, connection)
        connection.onWrite = peer::onWrite

        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        assertEquals("xiaomi.redmi_buds6", definition.id)
        assertEquals("Redmi Buds 6", definition.melody?.support?.name)
        assertTrue(definition.manifest.extensions.isEmpty())
        assertArrayEquals(
            hex("FE DC BA C4 02 00 05 07 00 00 00 80 EF"),
            codec.encodeRequest(Packet(0x02, 0x07, hex("00 00 00 80"))),
        )
        assertEquals(StateValue.IntValue(85), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(83), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(69), session.state.value("battery.case"))

        val result = session.execute(
            DeviceAction("anc.setMode", mapOf("value" to StateValue.StringValue("anc"))),
        )

        assertEquals(ActionResult.Success(StateValue.StringValue("anc")), result)
        assertArrayEquals(hex("02 04 01"), peer.lastSetPayload)
        assertEquals(StateValue.StringValue("anc"), session.state.value("ancMode"))
        session.close()
    }

    @Test
    fun redmiBuds6_batteryMaskParsesTheMeasuredHardwareResponse() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { bytes ->
            val request = codec.decodeRequest(bytes)
            if (request.command == 0x02) {
                require(request.payload.contentEquals(hex("00 00 00 80")))
                connection.emit(
                    rcspResponse(
                        control = RCSP_SPP_TARGET_APP,
                        opcode = 0x02,
                        status = 0,
                        sequence = requireNotNull(request.sequence),
                        payload = hex("04 07 50 FF FF"),
                    ),
                )
            }
        }
        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        assertEquals(StateValue.IntValue(80), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(0), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(0), session.state.value("battery.case"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("battery.leftCharging"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("battery.rightCharging"))
        assertEquals(StateValue.BooleanValue(false), session.state.value("battery.caseCharging"))
        session.close()
    }

    @Test
    fun redmiBuds6_targetInfoProbeTimeoutDoesNotFailTheReadySession() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { }

        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)
        assertTrue(connection.writes.isNotEmpty())
        assertEquals(0, codec.decodeRequest(connection.writes.first()).sequence)
        assertFalse(connection.closed)
        session.close()
    }

    @Test
    fun redmiBuds6_statusNotificationsUseMelodyLinkTlvLayout() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { }
        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        connection.emit(codec.encodeRequest(Packet(0x0E, 0x30, hex("04 00 61 32 FF"))))
        connection.emit(codec.encodeRequest(Packet(0x0E, 0x31, hex("02 04 02"))))
        withTimeout(1_000) {
            session.state.entries.first { entries ->
                entries["ancMode"]?.value == StateValue.StringValue("transparency") &&
                    entries["battery.left"]?.value == StateValue.IntValue(97)
            }
        }

        assertEquals(StateValue.StringValue("transparency"), session.state.value("ancMode"))
        assertEquals(StateValue.IntValue(97), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(50), session.state.value("battery.right"))
        session.close()
    }

    @Test
    fun redmiBuds6_deviceInitiatedC7NotificationUpdatesAncState() = runBlocking {
        val definition = redmiBuds6Definition()
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { }
        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        connection.emit(hex("FE DC BA C7 0E 00 04 31 02 04 01 EF"))
        withTimeout(1_000) {
            session.state.entries.first { entries ->
                entries["ancMode"]?.value == StateValue.StringValue("anc")
            }
        }

        assertEquals(StateValue.StringValue("anc"), session.state.value("ancMode"))
        session.close()
    }

    @Test
    fun redmiBuds6_ancSetResponseIsNotDecodedAsBattery() = runBlocking {
        val definition = redmiBuds6Definition()
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val connection = FakeRfcommConnection(name = "Redmi Buds 6")
        connection.onWrite = { bytes ->
            val request = codec.decodeRequest(bytes)
            val response = when (request.command) {
                0x02 -> hex("04 07 55 53 45")
                0x08 -> hex("04 02 04 01 00")
                else -> error("Unexpected RCSP command 0x${request.command.toString(16)}")
            }
            connection.emit(
                rcspResponse(
                    control = RCSP_SPP_TARGET_APP,
                    opcode = request.command,
                    status = 0,
                    sequence = requireNotNull(request.sequence),
                    payload = response,
                ),
            )
        }
        val session = DefinitionSessionFactory(
            DefaultDeviceRuntime(Clock.systemUTC()),
            Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
        ).openStream(
            BleDevice("AA:BB:CC:DD:EE:FF", "Redmi Buds 6"),
            connection,
            definition,
        )

        val result = session.execute(
            DeviceAction("anc.setMode", mapOf("value" to StateValue.StringValue("anc"))),
        )

        assertEquals(ActionResult.Success(StateValue.StringValue("anc")), result)
        assertEquals(StateValue.IntValue(85), session.state.value("battery.left"))
        assertEquals(StateValue.IntValue(83), session.state.value("battery.right"))
        assertEquals(StateValue.IntValue(69), session.state.value("battery.case"))
        session.close()
    }

    private fun mmaPackDir(): Path = listOf(
        Path.of("packs/xiaomi.mma"),
        Path.of("../packs/xiaomi.mma"),
    ).first { Files.isRegularFile(it.resolve("pack.btdsl.json5")) }

    private fun mmaDriverSourcePath(): Path = listOf(
        Path.of("packs/drivers/xiaomi.mma.driver/driver.btdsl.json5"),
        Path.of("../packs/drivers/xiaomi.mma.driver/driver.btdsl.json5"),
    ).first { Files.isRegularFile(it) }

    private fun compileMmaPackage() = BundlePackCompiler(BtxcCompiler(emptyExtensions)).compile(mmaPackDir())

    private fun compileMmaDriver() = DriverPackCompiler().compile(mmaDriverSourcePath())

    private fun validatedMmaPackage(): DevicePackage =
        DevicePackageValidator(emptyExtensions).validate(DevicePackageReader().read(compileMmaPackage().dcpkgBytes))

    private fun validatedMmaDriver(): DriverPackage =
        DriverPackageValidator().validate(DriverPackageReader().read(compileMmaDriver().drpkgBytes))

    private fun mmaSessionFactory(
        pkg: DevicePackage,
        seqByte: Int,
        challengeHex: String,
        initTimeoutMs: Long = 3_000,
    ): DefinitionSessionFactory {
        val mmaDriver = validatedMmaDriver()
        val fallback = StandardDriverCrypto()
        val crypto = DriverCryptoProvider { operation, data, key, options ->
            if (operation == "randomBytes") {
                when (data.toInt()) {
                    1 -> "%02x".format(seqByte and 0xff)
                    16 -> challengeHex
                    else -> fallback.compute(operation, data, key, options)
                }
            } else {
                fallback.compute(operation, data, key, options)
            }
        }
        return DefinitionSessionFactory(
            runtime = DefaultDeviceRuntime(Clock.systemUTC()),
            dispatcher = Dispatchers.Unconfined,
            extensionRegistry = emptyExtensions,
            driverFactory = { QuickJsVm(crypto) },
            resolveDriverBundle = { ResolvedDriverBundle(base = mmaDriver.driver, overlay = pkg.primaryDevice.driver) },
            driverInitTimeoutMs = initTimeoutMs,
        )
    }

    private fun redmiBuds6Definition(): LoadedDeviceDefinition {
        val file = requireNotNull(redmiBuds6File()) { "Redmi Buds 6 sample package is unavailable" }
        assumeTrue("Redmi Buds 6 sample package is unavailable", file.isFile)
        return DevicePackageValidator(emptyExtensions)
            .validate(DevicePackageReader().read(file))
            .primaryDevice.definition
    }

    private fun redmiBuds6File(): File? = CANDIDATES
        .asSequence()
        .flatMap { directory -> directory.listFiles()?.asSequence() ?: emptySequence() }
        .filter { file -> file.isFile && file.name.startsWith("xiaomi.redmi_buds6-") }
        .maxByOrNull { it.name }

    private data class DecodedRcspRequest(val control: Int, val command: Int, val sequence: Int, val payload: ByteArray)
    private data class DecodedRcspResponse(val control: Int, val command: Int, val status: Int, val sequence: Int, val payload: ByteArray)

    private fun isRcspResponse(frame: ByteArray): Boolean =
        frame.size >= 9 &&
            frame[0] == 0xFE.toByte() &&
            frame[1] == 0xDC.toByte() &&
            frame[2] == 0xBA.toByte() &&
            (frame[3].toInt() and 0x80) == 0

    private fun decodeRcspRequest(frame: ByteArray): DecodedRcspRequest {
        require(frame.size >= 9)
        require(frame[0] == 0xFE.toByte() && frame[1] == 0xDC.toByte() && frame[2] == 0xBA.toByte())
        require((frame[3].toInt() and 0x80) != 0 && frame.last() == 0xEF.toByte())
        val paramLen = ((frame[5].toInt() and 0xff) shl 8) or (frame[6].toInt() and 0xff)
        require(frame.size == 8 + paramLen)
        return DecodedRcspRequest(
            control = frame[3].toInt() and 0xff,
            command = frame[4].toInt() and 0xff,
            sequence = frame[7].toInt() and 0xff,
            payload = frame.copyOfRange(8, frame.size - 1),
        )
    }

    private fun decodeRcspResponse(frame: ByteArray): DecodedRcspResponse {
        require(frame.size >= 10)
        require(isRcspResponse(frame) && frame.last() == 0xEF.toByte())
        val paramLen = ((frame[5].toInt() and 0xff) shl 8) or (frame[6].toInt() and 0xff)
        require(frame.size == 8 + paramLen)
        return DecodedRcspResponse(
            control = frame[3].toInt() and 0xff,
            command = frame[4].toInt() and 0xff,
            status = frame[7].toInt() and 0xff,
            sequence = frame[8].toInt() and 0xff,
            payload = frame.copyOfRange(9, frame.size - 1),
        )
    }

    private fun rcspCommand(
        control: Int,
        opcode: Int,
        sequence: Int,
        payload: ByteArray,
    ): ByteArray {
        val parameter = byteArrayOf(sequence.toByte()) + payload
        return byteArrayOf(
            0xFE.toByte(), 0xDC.toByte(), 0xBA.toByte(),
            control.toByte(), opcode.toByte(),
            (parameter.size ushr 8).toByte(), parameter.size.toByte(),
        ) + parameter + byteArrayOf(0xEF.toByte())
    }

    private fun rcspResponse(
        control: Int,
        opcode: Int,
        status: Int,
        sequence: Int,
        payload: ByteArray,
    ): ByteArray {
        val parameter = byteArrayOf(status.toByte(), sequence.toByte()) + payload
        return byteArrayOf(
            0xFE.toByte(), 0xDC.toByte(), 0xBA.toByte(),
            control.toByte(), opcode.toByte(),
            (parameter.size ushr 8).toByte(), parameter.size.toByte(),
        ) + parameter + byteArrayOf(0xEF.toByte())
    }

    private inner class FakeRcspPeer(
        private val codec: SegmentedFrameCodec,
        private val connection: FakeRfcommConnection,
    ) {
        var lastSetPayload: ByteArray = byteArrayOf()
            private set

        suspend fun onWrite(bytes: ByteArray) {
            val request = codec.decodeRequest(bytes)
            when (request.command) {
                0x02 -> {
                    require(request.payload.contentEquals(hex("00 00 00 80")))
                    connection.emit(
                        rcspResponse(
                            control = RCSP_SPP_TARGET_APP,
                            opcode = 0x02,
                            status = 0,
                            sequence = requireNotNull(request.sequence),
                            payload = hex("04 07 D5 53 45"),
                        ),
                    )
                }
                0x08 -> {
                    lastSetPayload = request.payload.clone()
                    require(request.payload.contentEquals(hex("02 04 01")))
                    connection.emit(
                        rcspResponse(
                            control = RCSP_SPP_TARGET_APP,
                            opcode = 0x08,
                            status = 0,
                            sequence = requireNotNull(request.sequence),
                            payload = byteArrayOf(),
                        ),
                    )
                }
                else -> error("Unexpected RCSP command 0x${request.command.toString(16)}")
            }
        }
    }

    private fun hex(value: String): ByteArray =
        value.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val RCSP_SPP_TARGET_APP = 0x04

        val CANDIDATES = listOf(
            File("../../samples"),
            File("../samples"),
            File("samples"),
        )

        // Official real-device capture vectors from MiEarphonePC/test_core.cpp (kConst6 = 11 22 33 33 22 11).
        val OFFICIAL_REAL_DEVICE_VECTORS = listOf(
            "74a3be2b9b5579c1be7d8e2104baeb0d" to "33623ae7a9915ed6d95577c063d3fd11",
            "35cfe002ca52cc1c268d7848552385f0" to "d7d20f717ef84987847d4bf030d8ccb0",
            "3e911f7b7fb05fd5beaac4ce1461db65" to "ad7418ab8d7d5cc6c5ae835dc1e2c4ba",
            "5afaaf15be6b32e163d6c23445067de5" to "30ddb0e38fa248d47f3663c11437db5c",
        )

        // Legacy fallback vectors from TWS-Pods-PC (seed 06 77 5F 87 91 8D).
        val LEGACY_VECTORS = listOf(
            "00000000000000000000000000000000" to "d7aa553b54d77bb0c9db70fcc959a405",
            "ffffffffffffffffffffffffffffffff" to "95b161c41ab63e5f5a8406154b09f94c",
            "000102030405060708090a0b0c0d0e0f" to "e0cd679c84d5b7204f17a5d923435a68",
            "101112131415161718191a1b1c1d1e1f" to "ea164bd709fe9b971e91acbc86b8822a",
            "202122232425262728292a2b2c2d2e2f" to "2fcca7cafca3a828b5a610f0617aa3f9",
            "303132333435363738393a3b3c3d3e3f" to "ab63a5079d60e8143010fbfdf431e2aa",
            "390c8c7d7247342cd8100f2f6f770d65" to "48bd0be736e8c858faeccf43160d7dc0",
            "d670e58e0351d8ae8e4f6eac342fc231" to "8902760d2eb5e93cd23be9fa60c1fc46",
            "b7b08716eb3fc12896b9622317749428" to "0b3dd06813c12ede49460a0510779478",
            "7733c28ee8ba53bdb56b8824577d53ec" to "a5afef7be4f16cec91f3acf8dd79246d",
            "c28a70a61c7510a1cd89216ca16cffca" to "b4d218f9ccb5251285fe811335783823",
            "ea4987477e86dbccb97046fc2e18384e" to "6f64cd9d17723633882b66fe6954aeed",
            "51d820c5c3ef80053a88ae3996de50e8" to "08a54e38bc3d4fe5c125b370108d7e63",
            "01865b3698654ebf5200a5fa0939b99d" to "f0d3c47b8f32b158ef2eec3ba91984d7",
            "7a1d7b282bf8234041f35487d86c669f" to "a2c4e9dde7b11f830632828411321b16",
            "ccbfe0e73d7e7320ad0a757003241e75" to "25904d4618692f685a9c683d68939a1b",
            "2210a924798ef86d43f27cf2d0613031" to "83e6a1bf9c95f7bc7febc9895325237b",
            "dcb5d8d2ef1b321fcead377f6261e547" to "847a47c16d489e39e5b738d436e72c20",
            "d85d8eec7f26e23219072f7955d0f8f6" to "3c9435e22e8aa3cda5f7543945f1c516",
            "6dcd1e54c201c787e892d8f94f61976f" to "dd72176edb6a0b6d9784ae279fb5c0cd",
            "1d1fa01d19f4501d295f232278ce3d7e" to "44cae4161c193f6eec68bc5f9c486774",
            "1429d6a18568a07a87ca4399eaa12504" to "60ac9c9241e6d54d466b017831bd0541",
            "ea33256d8743b2237dbd9150e09a0499" to "95ccdaa391c9d2f019e19a79b39cfbab",
            "3544873b364f8b906baf6887fa801a2f" to "4eb789d491d060eb07c5ab8f51187dde",
            "d88d1601aa428652e2da0439264c12bd" to "a7018ff908432b597451acae7e8c75d1",
            "4bdc41159dba14b76b7f34b5d04f7953" to "1afb32dd3e04b2febf709cd24437a6fd",
            "5ad30c5baad27f885137c313f07166eb" to "98ddc9f889c7005e8e7d0b4a1393bffe",
            "b39c74720c62cca88e238eb3cca90e3b" to "9b33a150d4c723676b0e826cf27437a6",
            "855b871337deb0a0df3bc5618216df00" to "deb57b24fed97f8e14fda04425c5767e",
            "64badc23a9a03f999ed1a7ce974162d7" to "c04713fe660c746d5f676ff470a5a1d3",
            "c2599acf009b926bdca4eee2e26df256" to "f79b30a64a69148880e6fa506874a491",
            "2b91ab2f789e73654b0c177df325e9d4" to "9dad2e0646376b3adc75d47994d63377",
            "63c4fdcc7c4b0236d9705aed197f3ee9" to "9abc8c7d8446dddb85b642eb5fc07ecf",
            "44eda2e2dae451f3e6847e8df87a8ce1" to "390b1e47232bb0b0924445673b61d1f7",
            "2792788baba329464d76c44e6d20d4d0" to "aca8bcc1a7cf459eab121687beab5ae6",
            "a9eed41f69d7c70ac2f403b498c7d670" to "5757e6b98a402ebe45675b5b73d41f43",
        )
    }
}
