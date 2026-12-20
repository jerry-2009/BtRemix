package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DriverPackageReader
import com.Fusion.Btremix.definition.packages.DriverPackageValidator
import com.Fusion.Btremix.definition.simulator.DeviceSimulator
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.driver.DriverCryptoProvider
import com.Fusion.Btremix.driver.QuickJsVm
import com.Fusion.Btremix.driver.StandardDriverCrypto
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import com.Fusion.Btremix.melody.projection.MelodyCapabilityMap
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import com.Fusion.Btremix.melody.projection.MelodyTemplateSource
import com.Fusion.Btremix.melody.projection.MelodyUiRouting
import com.Fusion.Btremix.tools.btxc.BtxcCompiler
import com.Fusion.Btremix.tools.btxc.DriverPackCompiler
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleV6GoldenVectorTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-12T00:00:00Z"), ZoneOffset.UTC)
    private val compiler = BtxcCompiler()
    private val validator = DevicePackageValidator()

    @Test
    fun redmiBuds6V6Compiled_decodesBatteryAndAncGoldenFrames(): Unit = runBlocking {
        val definition = compileSample("xiaomi.redmi_buds6")
        val stateStore = mutableMapOf<String, StateValue>()
        val support = DeclarativeProtocolSupport(definition, clock) { stateStore[it] }

        val batteryDecoder = definition.protocol.inboundDecoders.getValue("battery")
        // payload: 04 07 D2 50 FF -> L=82 charging=true, R=80 charging=false, Case=0xFF (skipped)
        val batteryOutcome = support.decodeInbound(
            batteryDecoder,
            byteArrayOf(0x04, 0x07, 0xD2.toByte(), 0x50, 0xFF.toByte()),
        ) as DecodeOutcome.Decoded
        assertEquals(StateValue.IntValue(82), batteryOutcome.values["battery.left"])
        assertEquals(StateValue.BooleanValue(true), batteryOutcome.values["battery.leftCharging"])
        assertEquals(StateValue.IntValue(80), batteryOutcome.values["battery.right"])
        assertEquals(StateValue.BooleanValue(false), batteryOutcome.values["battery.rightCharging"])
        assertTrue("battery.case" !in batteryOutcome.values)
        assertTrue("battery.caseCharging" !in batteryOutcome.values)

        val ancDecoder = definition.protocol.inboundDecoders.getValue("anc")
        val ancOutcome = support.decodeInbound(
            ancDecoder,
            byteArrayOf(0x02, 0x04, 0x01),
        ) as DecodeOutcome.Decoded
        assertEquals(StateValue.StringValue("anc"), ancOutcome.values["ancMode"])
    }

    @Test
    fun xiaomiMmaV7Compiled_decodesBatteryAndNoiseGoldenFrames(): Unit = runBlocking {
        val samplesDir = findSamplesDir()
        val compiled = compiler.compile(samplesDir.resolve("xiaomi.mma/device.btdsl.json5"))
        assertEquals(emptyList<String>(), compiled.warnings)
        val pkg = validator.validate(DevicePackageReader().read(compiled.dcpkgBytes))
        val compiledDriver = DriverPackCompiler().compile(samplesDir.resolve("drivers/xiaomi.mma.driver/driver.btdsl.json5"))
        val mmaDriver = DriverPackageValidator().validate(DriverPackageReader().read(compiledDriver.drpkgBytes))
        val fallback = StandardDriverCrypto()
        val crypto = DriverCryptoProvider { operation, data, key, options ->
            if (operation == "randomBytes") {
                when (data.toInt()) {
                    1 -> "10"
                    16 -> "74a3be2b9b5579c1be7d8e2104baeb0d"
                    else -> fallback.compute(operation, data, key, options)
                }
            } else {
                fallback.compute(operation, data, key, options)
            }
        }
        val expectedChallengeReply = byteArrayOf(0x01) +
            "33623ae7a9915ed6d95577c063d3fd11".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val connection = FakeRfcommConnection(name = "Redmi Buds")
        connection.onWrite = { frame ->
            val command = frame[4].toInt() and 0xff
            val seq = frame[7]
            val payload = when (command) {
                0x50 -> expectedChallengeReply
                0x51 -> byteArrayOf(0x01)
                // TargetInfo TLV attr 0x07: L=85(false), R=80(true), Case=100(false)
                0x02 -> byteArrayOf(0x04, 0x07, 0x55, 0xD0.toByte(), 0x64)
                // CommonConfig CFG 11 = [2 (transparency), 0 (standard)]
                0xF3 -> byteArrayOf(0x04, 0x00, 0x0B, 0x02, 0x00)
                else -> error("Unexpected command 0x${command.toString(16)}")
            }
            val param = byteArrayOf(0x00, seq) + payload
            connection.emit(
                byteArrayOf(
                    0xFE.toByte(), 0xDC.toByte(), 0xBA.toByte(),
                    0x01, command.toByte(),
                    (param.size ushr 8).toByte(), param.size.toByte(),
                ) + param + byteArrayOf(0xEF.toByte()),
            )
        }
        val session = DefinitionSessionFactory(
            runtime = DefaultDeviceRuntime(clock),
            dispatcher = Dispatchers.Unconfined,
            driverFactory = { QuickJsVm(crypto) },
            resolveDriverBundle = { ResolvedDriverBundle(base = mmaDriver.driver, overlay = pkg.primaryDevice.driver) },
        ).openStream(BleDevice("00:11:22:33:44:55", "Redmi Buds"), connection, pkg.primaryDevice.definition)
        try {
            assertEquals(StateValue.BooleanValue(true), session.state.value("authenticated"))
            assertEquals(StateValue.StringValue("framed"), session.state.value("authMode"))
            assertEquals(StateValue.IntValue(85), session.state.value("battery.left"))
            assertEquals(StateValue.BooleanValue(false), session.state.value("battery.leftCharging"))
            assertEquals(StateValue.IntValue(80), session.state.value("battery.right"))
            assertEquals(StateValue.BooleanValue(true), session.state.value("battery.rightCharging"))
            assertEquals(StateValue.IntValue(100), session.state.value("battery.case"))
            assertEquals(StateValue.BooleanValue(false), session.state.value("battery.caseCharging"))
            assertEquals(StateValue.StringValue("transparency"), session.state.value("ancMode"))
        } finally {
            session.close()
        }
    }

    @Test
    fun melodySampleReleases_keepSpatialAudioAcrossSchemaUpgrades() {
        val samples = findSamplesDir()
        val builder = MelodyProjectionBuilder(MelodyTemplateSource { path ->
            Files.readString(Path.of("src/main").resolve(path))
        })
        val series = samples.resolve("sony").toFile()
        val originals = series.listFiles().orEmpty().filter { it.name.endsWith("-1.0.0.dcpkg") }
        assertTrue("Missing device series", originals.isNotEmpty())
        val releases = originals.map { file ->
            series.resolve(file.name.removeSuffix("-1.0.0.dcpkg") + "-1.0.1.dcpkg")
        } + listOf(
            "sony.wf1000xm3-1.4.3.dcpkg",
            "sony.wf1000xm3-1.5.0.dcpkg",
            "xiaomi.redmi_buds6-1.4.3.dcpkg",
        ).map { samples.resolve(it).toFile() }
        val packaged = releases.map { validator.validate(DevicePackageReader().read(it)).primaryDevice.definition }
        val compiled = listOf("sony.wf1000xm3", "xiaomi.redmi_buds6", "lab.multifeature").map(::compileSample)
        for (definition in packaged + compiled) {
            val melody = requireNotNull(definition.melody)
            val device = MelodyManagedDevice("00:11:22:33:44:55", melody.support.name, definition, melody)
            val envelope = JsonParser.parse(builder.build(device)) as JsonValue.Object
            val whitelist = envelope.values.getValue("whitelist") as JsonValue.Object
            val function = whitelist.values.getValue("function") as JsonValue.Object
            val label = "${definition.manifest.id}@${definition.manifest.version}"
            assertEquals(label, JsonParser.parse("[0,1]"), function.values["spatialTypes"])
            assertTrue(label, "sound" !in melody.panel.hideSections)
        }
    }

    @Test
    fun sonyWf1000Xm3V6Compiled_decodesBatteryAncEqAndUpscalingGoldenFrames(): Unit = runBlocking {
        val definition = compileSample("sony.wf1000xm3")
        val stateStore = mutableMapOf<String, StateValue>()
        val support = DeclarativeProtocolSupport(definition, clock) { stateStore[it] }

        val dualOutcome = support.decodeInbound(
            definition.protocol.inboundDecoders.getValue("batteryDual"),
            byteArrayOf(0x11, 0x01, 0x50, 0x00, 0x5A, 0x00),
        ) as DecodeOutcome.Decoded
        assertEquals(StateValue.IntValue(80), dualOutcome.values["battery.left"])
        assertEquals(StateValue.IntValue(90), dualOutcome.values["battery.right"])

        val caseOutcome = support.decodeInbound(
            definition.protocol.inboundDecoders.getValue("batteryCase"),
            byteArrayOf(0x11, 0x02, 0x64, 0x00),
        ) as DecodeOutcome.Decoded
        assertEquals(StateValue.IntValue(100), caseOutcome.values["battery.case"])

        val ancOutcome = support.decodeInbound(
            definition.protocol.inboundDecoders.getValue("anc"),
            byteArrayOf(0x67, 0x02, 0x11, 0x02, 0x00, 0x01, 0x00, 0x0F),
        ) as DecodeOutcome.Decoded
        assertEquals(StateValue.StringValue("ambient"), ancOutcome.values["ancMode"])
        assertEquals(StateValue.IntValue(15), ancOutcome.values["ancLevel"])

        val eqOutcome = support.decodeInbound(
            definition.protocol.inboundDecoders.getValue("eq"),
            byteArrayOf(0x57, 0x01, 0x14),
        ) as DecodeOutcome.Decoded
        assertEquals(StateValue.StringValue("vocal"), eqOutcome.values["eqPreset"])

        val upscalingOutcome = support.decodeInbound(
            definition.protocol.inboundDecoders.getValue("upscaling"),
            byteArrayOf(0xE7.toByte(), 0x02, 0x00, 0x01),
        ) as DecodeOutcome.Decoded
        assertEquals(StateValue.BooleanValue(true), upscalingOutcome.values["upscaling"])
    }

    @Test
    fun labGatt_splitWritesAndEchoAck_driveAllControls(): Unit = runBlocking {
        val simulator = DeviceSimulator(compileSample("lab.multifeature"), clock)
        val session = simulator.start()
        try {
            suspend fun control(key: String, value: StateValue, id: Int, code: Int) {
                val action = DeviceAction("$key.set", mapOf("value" to value))
                assertEquals(ActionResult.Success(value), session.execute(action))
                assertEquals(value, session.state.value(key))
                val chunks = simulator.writes.takeLast(2)
                assertEquals(listOf(4, 3), chunks.map { it.data.size })
                assertTrue(chunks.all { it.characteristicUuid.toString().startsWith("64dc2001-") })
                assertArrayEquals(
                    byteArrayOf(0xAA.toByte(), 0x55, 0x30, 2, 0, id.toByte(), code.toByte()),
                    chunks.first().data + chunks.last().data,
                )
            }
            control("noiseMode", StateValue.StringValue("anc"), 0, 1)
            repeat(10) { control("eq.$it", StateValue.IntValue(it - 5), it + 1, it + 7) }
            repeat(8) { control("gesture.$it", StateValue.StringValue("next"), it + 11, 2) }
            assertEquals(38, simulator.writes.size)
        } finally {
            simulator.stop()
        }
    }

    @Test
    fun labGatt_fragmentedAndCoalescedFrames_recoverAndReprojectCapabilities(): Unit = runBlocking {
        val definition = compileSample("lab.multifeature")
        val simulator = DeviceSimulator(definition, clock)
        val session = simulator.start()
        try {
            val notify = simulator.notifyTargets.single()
            assertTrue(notify.characteristicUuid.toString().startsWith("64dc2002-"))
            val initial = session.state.entries.value
            val groups = MelodyUiRouting.advancedGroups(definition, liveState = initial)
            assertEquals(2, groups.size)
            assertEquals(listOf("eq", "gestures"), groups.last().rows.map { it.target })
            assertEquals(listOf("off", "anc"), MelodyCapabilityMap.ancPlan(definition, initial).modes.map { it.state })
            val prefix = byteArrayOf(0xAA.toByte(), 0x55)
            // A truncated capability payload must not commit any partial writes.
            simulator.injectNotification(notify, prefix + byteArrayOf(0x40, 1, 0, 1) + prefix + byteArrayOf(0x41, 1, 0, 1))
            val afterError = withTimeout(3000) {
                session.state.entries.first { it["noiseMode"]?.value == StateValue.StringValue("anc") }
            }
            assertEquals(initial["cap.wind"], afterError["cap.wind"])
            simulator.injectNotification(notify, prefix + byteArrayOf(0x40, 3))
            simulator.injectNotification(notify, byteArrayOf(0, 1, 0, 0) + prefix + byteArrayOf(0x41, 1, 0, 2))
            val live = withTimeout(3000) {
                session.state.entries.first {
                    it["noiseMode"]?.value == StateValue.StringValue("wind") &&
                        it["cap.wind"]?.value == StateValue.BooleanValue(true)
                }
            }
            assertEquals(StateValue.BooleanValue(false), live["eqUnlocked"]?.value)
            assertEquals(StateValue.BooleanValue(false), live["cap.gestures"]?.value)
            val link = MelodyUiRouting.advancedGroups(definition, liveState = live).last().rows.single()
            assertEquals("eq", link.target)
            assertTrue(link.unavailable)
            assertEquals(listOf("off", "anc", "wind"), MelodyCapabilityMap.ancPlan(definition, live).modes.map { it.state })
        } finally {
            simulator.stop()
        }
    }

    private fun compileSample(sampleId: String) =
        compiler.compile(findSamplesDir().resolve("$sampleId/device.btdsl.json5")).let { compiled ->
            assertEquals(emptyList<String>(), compiled.warnings)
            validator.validate(DevicePackageReader().read(compiled.dcpkgBytes)).primaryDevice.definition
        }

    private fun findSamplesDir(): Path {
        var cur: Path? = Path.of(".").toAbsolutePath().normalize()
        while (cur != null) {
            val candidate = cur.resolve("samples")
            if (Files.isDirectory(candidate.resolve("_templates"))) return candidate
            val sibling = cur.parent?.resolve("samples")
            if (sibling != null && Files.isDirectory(sibling.resolve("_templates"))) return sibling
            cur = cur.parent
        }
        error("Could not locate samples/_templates directory from ${Path.of(".").toAbsolutePath()}")
    }
}
