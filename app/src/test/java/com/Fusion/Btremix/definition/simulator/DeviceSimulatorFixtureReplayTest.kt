package com.Fusion.Btremix.definition.simulator

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.device.runtime.StateValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSimulatorFixtureReplayTest {
    private val definition = DefinitionJsonCodec.decode(
        """
        {
          "manifest": {
            "id": "sim.fixture.demo",
            "displayName": "Simulator Fixture Demo",
            "version": "1.0.0",
            "schemaVersion": 6,
            "runtimeApi": 2,
            "matchers": [{ "type": "nameExact", "value": "Simulator Fixture Demo" }]
          },
          "protocol": {
            "transport": {
              "type": "gatt",
              "service": "64dc2000-803a-438f-bfa7-20c6fcb0f08a",
              "writeCharacteristic": "64dc2001-803a-438f-bfa7-20c6fcb0f08a",
              "notifyCharacteristic": "64dc2002-803a-438f-bfa7-20c6fcb0f08a"
            },
            "framing": {
              "codec": "segmented",
              "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 1024 },
              "request": [
                { "role": "magic", "width": 2, "hex": "AA 55" },
                { "role": "command", "width": 1 },
                { "role": "length", "width": 1 },
                { "role": "payload", "inLength": true }
              ],
              "response": [
                { "role": "magic", "width": 2, "hex": "AA 55" },
                { "role": "command", "width": 1 },
                { "role": "length", "width": 1 },
                { "role": "payload", "inLength": true }
              ]
            },
            "transactions": {
              "battery.get": { "requestCommand": 16, "expectedCommand": 144, "timeoutMs": 1000 }
            },
            "inboundDecoders": {
              "battery": {
                "matcher": { "command": 144 },
                "writes": { "battery.left": { "at": [{ "var": "raw" }, 0] } }
              }
            }
          },
          "states": {
            "battery.left": { "type": "integer", "min": 0, "max": 100, "default": 0 }
          },
          "actions": {
            "battery.refresh": { "displayName": "Refresh", "transaction": "battery.get" }
          }
        }
        """.trimIndent(),
    )

    @Test
    fun replayFixture_returnsPassingReportAndUpdatesFinalState() {
        val fixture = """
            {
              name: "studio_replay_pass",
              transport: "gatt",
              cases: [{
                name: "refresh_battery",
                steps: [
                  { op: "connect" },
                  { op: "action", id: "battery.refresh" },
                  { op: "assertTx", hex: "AA 55 10 00" },
                  { op: "rx", chunks: ["AA 55", "90 01 52"] },
                  { op: "awaitAction", expect: "success" },
                  { op: "assertState", key: "battery.left", equals: 82 },
                ]
              }]
            }
        """.trimIndent()

        val outcome = DeviceSimulator(definition).replayFixture(fixture, "pass.btfixture.json5")
        assertTrue(outcome.report.formatSummary(), outcome.report.allPassed)
        assertEquals(1, outcome.report.passedCount)
        assertEquals(StateValue.IntValue(82), outcome.finalState["battery.left"]?.value)
    }

    @Test
    fun replayFixture_capturesStepFailureDiagnostics() {
        val failingFixture = """
            {
              name: "studio_replay_fail",
              transport: "gatt",
              cases: [{
                name: "mismatch_tx",
                steps: [
                  { op: "connect" },
                  { op: "action", id: "battery.refresh" },
                  { op: "assertTx", hex: "AA 55 99 00" },
                ]
              }]
            }
        """.trimIndent()

        val outcome = DeviceSimulator(definition).replayFixture(failingFixture, "fail.btfixture.json5")
        assertFalse(outcome.report.allPassed)
        val failure = outcome.report.cases.single().failure
        assertNotNull(failure)
        assertEquals(3, failure!!.stepIndex)
        assertTrue(failure.detail.orEmpty().contains("^^"))
    }
}
