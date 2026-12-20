package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.fixture.FixtureJson5Parser
import com.Fusion.Btremix.definition.fixture.FixtureRunner
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.driver.QuickJsVm
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixtureRunnerTest {
    private val examplesRoot: Path = listOf(
        Path.of("packs/examples"),
        Path.of("../../packs/examples"),
    ).first { Files.isDirectory(it) }

    private val packsRoot: Path = examplesRoot.parent

    @Test
    fun cliTest_runsDeclarativeV6AndSandboxV7Examples() {
        val exitCode = runCli(arrayOf("test", "--input", examplesRoot.toString()))
        assertEquals(0, exitCode)
    }

    @Test
    fun cliTest_runsDecoupledXiaomiAndOverlayEarbudsWithDriverLib() {
        val driversDir = packsRoot.resolve("drivers")
        assertEquals(
            0,
            runCli(arrayOf("test", "--input", packsRoot.resolve("xiaomi.mma").toString(), "--driver-lib", driversDir.toString())),
        )
        assertEquals(
            0,
            runCli(arrayOf("test", "--input", examplesRoot.resolve("overlay-earbuds").toString(), "--driver-lib", driversDir.toString())),
        )
    }

    @Test
    fun cliTest_runsDecoupledCleerArc3WithDriverLib() {
        val driversDir = packsRoot.resolve("drivers")
        assertEquals(
            0,
            runCli(arrayOf("test", "--input", packsRoot.resolve("cleer.arc3").toString(), "--driver-lib", driversDir.toString())),
        )
    }

    @Test
    fun cliTest_supportsFilterGlob() {
        val exitCode = runCli(arrayOf("test", "--input", examplesRoot.toString(), "--filter", "*handshake*"))
        assertEquals(0, exitCode)
    }

    @Test
    fun advanceTimeMs_drivesDeclarativeTimeoutAndQuickJsTimers() {
        val compiler = BtxcCompiler()
        val stdCompiled = compiler.compile(examplesRoot.resolve("standard-earbuds/device.btdsl.json5"))
        val stdPkg = DevicePackageValidator().validate(DevicePackageReader().read(stdCompiled.dcpkgBytes))

        val timeoutFixture = FixtureJson5Parser.parse(
            """
            {
              name: "declarative_timeout",
              transport: "gatt",
              cases: [
                {
                  name: "ack_timeout_fails_action",
                  steps: [
                    { op: "connect" },
                    { op: "action", id: "battery.refresh", expect: "failure" },
                    { op: "assertTx", hex: "AA 55 10 00 00" },
                    { op: "advanceTimeMs", ms: 1250 },
                    { op: "awaitAction", expect: "failure" },
                  ]
                }
              ]
            }
            """.trimIndent(),
        )
        val timeoutReport = FixtureRunner.run(stdPkg.primaryDevice.definition, suite = timeoutFixture)
        assertTrue(timeoutReport.formatSummary(), timeoutReport.allPassed)

        val v7Json = """
            {
              "manifest": {
                "id": "test.timer",
                "displayName": "Timer Test",
                "version": "1.0.0",
                "schemaVersion": 7,
                "runtimeApi": 3,
                "requires": ["driver.sandbox.v1"],
                "matchers": [{ "type": "nameExact", "value": "Timer Test" }]
              },
              "protocol": { "transport": { "type": "l2cap", "psm": 129 } },
              "states": { "battery.left": { "type": "integer", "min": 0, "max": 100 } },
              "actions": { "battery.refresh": { "displayName": "Refresh" } }
            }
        """.trimIndent()
        val v7Script = """
            btremix.transport.onConnected(() => btremix.runtime.markReady());
            btremix.action.on("battery.refresh", () => new Promise(resolve => {
                btremix.timers.setTimeout(500, () => {
                    btremix.state.set("battery.left", 73);
                    resolve();
                });
            }));
        """.trimIndent().encodeToByteArray()
        val v7Pkg = DevicePackageValidator().validate(
            DevicePackageReader().read(DevicePackageWriter.encode("test.timer", "1.0.0", v7Json, driverBytes = v7Script)),
        )
        val timerFixture = FixtureJson5Parser.parse(
            """
            {
              name: "quickjs_timer",
              transport: "l2cap",
              cases: [
                {
                  name: "virtual_clock_advances_js_timer",
                  steps: [
                    { op: "connect" },
                    { op: "action", id: "battery.refresh" },
                    { op: "advanceTimeMs", ms: 499 },
                    { op: "advanceTimeMs", ms: 1 },
                    { op: "awaitAction", expect: "success" },
                    { op: "assertState", key: "battery.left", equals: 73 },
                  ]
                }
              ]
            }
            """.trimIndent(),
        )
        val timerReport = FixtureRunner.run(
            definition = v7Pkg.primaryDevice.definition,
            driverBytes = v7Pkg.primaryDevice.driver?.bytes,
            suite = timerFixture,
            driverVmFactory = { QuickJsVm() },
        )
        assertTrue(timerReport.formatSummary(), timerReport.allPassed)
    }

    @Test
    fun failures_reportByteDiffsStateMismatchesAndNonZeroCliExit() {
        val compiler = BtxcCompiler()
        val stdCompiled = compiler.compile(examplesRoot.resolve("standard-earbuds/device.btdsl.json5"))
        val stdPkg = DevicePackageValidator().validate(DevicePackageReader().read(stdCompiled.dcpkgBytes))

        val badTxSuite = FixtureJson5Parser.parse(
            """
            {
              name: "bad_tx",
              cases: [{
                name: "wrong_tx_byte",
                steps: [
                  { op: "connect" },
                  { op: "action", id: "battery.refresh" },
                  { op: "assertTx", hex: "AA 55 10 00 FF" },
                ]
              }]
            }
            """.trimIndent(),
        )
        val txReport = FixtureRunner.run(stdPkg.primaryDevice.definition, suite = badTxSuite)
        assertFalse(txReport.allPassed)
        val txFailure = txReport.cases.single().failure
        assertNotNull(txFailure)
        assertEquals(3, txFailure!!.stepIndex)
        assertTrue(txFailure.detail.orEmpty().contains("^^"))

        val badStateSuite = FixtureJson5Parser.parse(
            """
            {
              name: "bad_state",
              cases: [{
                name: "wrong_state",
                steps: [
                  { op: "connect" },
                  { op: "rx", hex: "AA 55 90 03 00 50 C1 5F" },
                  { op: "assertState", key: "battery.left", equals: 99 },
                ]
              }]
            }
            """.trimIndent(),
        )
        val stateReport = FixtureRunner.run(stdPkg.primaryDevice.definition, suite = badStateSuite)
        assertFalse(stateReport.allPassed)
        assertTrue(stateReport.cases.single().failure!!.message.contains("99"))

        val tempDir = Files.createTempDirectory("btxc-fail-fixture")
        try {
            Files.copy(examplesRoot.resolve("standard-earbuds/device.btdsl.json5"), tempDir.resolve("device.btdsl.json5"))
            val fixturesDir = Files.createDirectories(tempDir.resolve("fixtures"))
            Files.writeString(
                fixturesDir.resolve("fail.btfixture.json5"),
                """
                {
                  name: "cli_fail",
                  cases: [{
                    name: "tx_mismatch",
                    steps: [
                      { op: "connect" },
                      { op: "action", id: "battery.refresh" },
                      { op: "assertTx", hex: "AA 55 99 00 00" },
                    ]
                  }]
                }
                """.trimIndent(),
            )
            val errBuf = ByteArrayOutputStream()
            val savedErr = System.err
            val exitCode = try {
                System.setErr(PrintStream(errBuf))
                runCli(arrayOf("test", "--input", tempDir.toString()))
            } finally {
                System.setErr(savedErr)
            }
            assertEquals(1, exitCode)
            assertTrue(errBuf.toString().contains("tx_mismatch"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
