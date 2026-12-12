package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.tools.btxc.BtxcCompiler
import com.Fusion.Btremix.vendor.xiaomi.XiaomiMmaAuthExtension
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleV6GoldenVectorTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-12T00:00:00Z"), ZoneOffset.UTC)
    private val compiler = BtxcCompiler()
    private val validator = DevicePackageValidator(
        ProtocolExtensionRegistry(listOf(XiaomiMmaAuthExtension())),
    )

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
    fun xiaomiMmaV6Compiled_decodesBatteryAndNoiseGoldenFrames(): Unit = runBlocking {
        val definition = compileSample("xiaomi.mma")
        val stateStore = mutableMapOf<String, StateValue>()
        val support = DeclarativeProtocolSupport(definition, clock) { stateStore[it] }

        val batteryDecoder = definition.protocol.inboundDecoders.getValue("battery")
        // payload: 04 07 55 D0 64 -> L=85(false), R=80(true), Case=100(false)
        val batteryOutcome = support.decodeInbound(
            batteryDecoder,
            byteArrayOf(0x04, 0x07, 0x55, 0xD0.toByte(), 0x64),
        ) as DecodeOutcome.Decoded
        assertEquals(StateValue.IntValue(85), batteryOutcome.values["battery.left"])
        assertEquals(StateValue.BooleanValue(false), batteryOutcome.values["battery.leftCharging"])
        assertEquals(StateValue.IntValue(80), batteryOutcome.values["battery.right"])
        assertEquals(StateValue.BooleanValue(true), batteryOutcome.values["battery.rightCharging"])
        assertEquals(StateValue.IntValue(100), batteryOutcome.values["battery.case"])
        assertEquals(StateValue.BooleanValue(false), batteryOutcome.values["battery.caseCharging"])

        val noiseDecoder = definition.protocol.inboundDecoders.getValue("noise")
        val noiseOutcome = support.decodeInbound(
            noiseDecoder,
            byteArrayOf(0x04, 0x00, 0x0B, 0x02),
        ) as DecodeOutcome.Decoded
        assertEquals(StateValue.StringValue("transparency"), noiseOutcome.values["noiseMode"])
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

    private fun compileSample(sampleId: String) =
        compiler.compile(findSamplesDir().resolve("$sampleId/device.btdsl.json5")).let { compiled ->
            assertEquals(emptyList<String>(), compiled.warnings)
            validator.validate(DevicePackageReader().read(compiled.dcpkgBytes)).definition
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
