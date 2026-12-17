package com.Fusion.Btremix.tools.btxc.snoop

import com.Fusion.Btremix.definition.fixture.FixtureJson5Parser
import com.Fusion.Btremix.protocol.api.ChecksumRegistry
import com.Fusion.Btremix.protocol.api.ChecksumSpec
import com.Fusion.Btremix.tools.btxc.runCli
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SnoopInspectPipelineTest {
    private val examplesRoot: Path = listOf(
        Path.of("packs/examples"),
        Path.of("../../packs/examples"),
    ).first { Files.isDirectory(it) }

    @Test
    fun detectsChecksums_diffsSegments_andExportsRunnableFixture() {
        val t0 = 10_000_000L
        val sum8 = ChecksumRegistry.create(ChecksumSpec("sum8", width = 8))
        val crc16 = ChecksumRegistry.create(
            ChecksumSpec("crc", width = 16, polynomial = 0x1021, initial = 0xFFFF),
        )

        fun sum8Frame(seq: Int, cmd: Int, mode: Int): ByteArray {
            val body = byteArrayOf(0xAA.toByte(), 0x55, seq.toByte(), cmd.toByte(), 0x01, mode.toByte())
            val chk = (sum8.calculate(body.copyOfRange(2, body.size)) and 0xFF).toByte()
            return body + byteArrayOf(chk)
        }

        fun crc16Frame(cmd: Int, value: Int): ByteArray {
            val body = byteArrayOf(0xBB.toByte(), 0x66, cmd.toByte(), value.toByte())
            val crc = crc16.calculate(body.copyOfRange(2, body.size))
            return body + byteArrayOf(((crc ushr 8) and 0xFF).toByte(), (crc and 0xFF).toByte())
        }

        val records = listOf(
            // Segment "off" at 0.0..1.0s
            SyntheticBtsnoopBuilder.h4Acl(1, 0, true, t0 + 200_000L, SyntheticBtsnoopBuilder.l2cap(0x0004, byteArrayOf(0x12, 0x20, 0x00) + sum8Frame(0, 0x30, 0x00))),
            // Segment "anc" at 2.0..3.0s
            SyntheticBtsnoopBuilder.h4Acl(1, 0, true, t0 + 2_200_000L, SyntheticBtsnoopBuilder.l2cap(0x0004, byteArrayOf(0x12, 0x20, 0x00) + sum8Frame(1, 0x30, 0x05))),
            // Segment "ambient" at 4.0..5.0s
            SyntheticBtsnoopBuilder.h4Acl(1, 0, true, t0 + 4_200_000L, SyntheticBtsnoopBuilder.l2cap(0x0004, byteArrayOf(0x12, 0x20, 0x00) + sum8Frame(2, 0x30, 0x02))),
            // Separate notify channel with CRC16
            SyntheticBtsnoopBuilder.h4Acl(1, 0, false, t0 + 4_500_000L, SyntheticBtsnoopBuilder.l2cap(0x0004, byteArrayOf(0x1B, 0x21, 0x00) + crc16Frame(0x90, 0x50))),
            SyntheticBtsnoopBuilder.h4Acl(1, 0, false, t0 + 4_600_000L, SyntheticBtsnoopBuilder.l2cap(0x0004, byteArrayOf(0x1B, 0x21, 0x00) + crc16Frame(0x90, 0x55))),
        )

        val tempDir = Files.createTempDirectory("snoop-inspect-test")
        try {
            val snoopFile = tempDir.resolve("capture.log")
            val outDir = tempDir.resolve("out")
            Files.write(snoopFile, SyntheticBtsnoopBuilder.buildLog(BtsnoopReader.DATALINK_HCI_UART_H4, records))

            val exit = runCli(
                arrayOf(
                    "snoop-inspect",
                    "--file", snoopFile.toString(),
                    "--segment", "off=0.0..1.0",
                    "--segment", "anc=2.0..3.0",
                    "--segment", "ambient=4.0..5.0",
                    "--out", outDir.toString(),
                ),
            )
            assertEquals(0, exit)

            val md = Files.readString(outDir.resolve("snoop-report.md"))
            val json = Files.readString(outDir.resolve("snoop-report.json"))
            val fixtureText = Files.readString(outDir.resolve("fixtures/captured.btfixture.json5"))
            val draftDsl = Files.readString(outDir.resolve("device.draft.btdsl.json5"))

            assertTrue(md.contains("sum8"))
            assertTrue(md.contains("crc16-ccitt-false"))
            assertTrue(md.contains("Segment Action Diffs"))
            assertTrue(json.contains("\"segmentDiffs\""))
            assertTrue(draftDsl.contains("@std/families/gatt-tlv.base.btdsl.json5"))

            val parsedSuite = FixtureJson5Parser.parse(fixtureText, "captured.btfixture.json5")
            assertEquals(3, parsedSuite.cases.size)
            assertEquals(listOf("off", "anc", "ambient"), parsedSuite.cases.map { it.name })
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun exportedCapturedFixture_passesBtxcTestAgainstMatchingPack() {
        // Record RX notifications matching standard-earbuds (AA 55 90 03 00 50 C1 5F)
        val t0 = 1_000_000L
        val notifyL2cap = SyntheticBtsnoopBuilder.l2cap(
            cid = 0x0004,
            payload = byteArrayOf(0x1B, 0x02, 0x20, 0xAA.toByte(), 0x55, 0x90.toByte(), 0x03, 0x00, 0x50, 0xC1.toByte(), 0x5F),
        )
        val tempDir = Files.createTempDirectory("snoop-roundtrip")
        try {
            val snoopFile = tempDir.resolve("std.log")
            val packDir = tempDir.resolve("pack")
            Files.createDirectories(packDir)
            Files.write(snoopFile, SyntheticBtsnoopBuilder.buildLog(BtsnoopReader.DATALINK_HCI_UART_H4, listOf(
                SyntheticBtsnoopBuilder.h4Acl(1, 0, false, t0, notifyL2cap),
            )))
            Files.copy(examplesRoot.resolve("standard-earbuds/device.btdsl.json5"), packDir.resolve("device.btdsl.json5"))

            assertEquals(0, runCli(arrayOf("snoop-inspect", "--file", snoopFile.toString(), "--out", packDir.toString())))
            assertEquals(0, runCli(arrayOf("test", "--input", packDir.toString())))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
