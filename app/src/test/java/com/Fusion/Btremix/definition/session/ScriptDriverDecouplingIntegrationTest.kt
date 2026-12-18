package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.PackageDriver
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceEvent
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.FakeBleConnection
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.driver.QuickJsVm
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptDriverDecouplingIntegrationTest {
    private val device = BleDevice("AA:BB:CC:DD:EE:01", "Decoupled Buds")

    @Test
    fun trimmedDevicePack_ignoresUndeclaredActionsAndStatesWhileKeepingStrictTypeValidation() = runBlocking {
        // Shared driver registers 5 actions and sets 8 states; trimmed device declares only 2 actions and 3 states.
        val sharedDriverJs = """
            btremix.driver.export({ prefix: 0x5A });
            btremix.transport.onConnected(() => {
                btremix.state.setMany({
                    "battery.left": 88,
                    "battery.right": 92,
                    "battery.case": 70,
                    "wear.left": true,
                    "wear.right": true,
                    "ancMode": "anc",
                    "eqPreset": "bass",
                    "spatialAudio": true
                });
                btremix.runtime.markReady();
            });
            btremix.transport.onBytes("default", bytes => {
                if (bytes[0] === 0xFF) {
                    // Invalid value on a DECLARED integer state must still be rejected & diagnosed.
                    btremix.state.set("battery.left", 999);
                }
            });
            ["battery.refresh", "anc.setMode", "eq.setPreset", "spatial.set", "find.ring"].forEach(id => {
                btremix.action.on(id, params => {
                    btremix.transport.send("default", new Uint8Array([0x01, id.length]));
                    if (id === "anc.setMode") btremix.state.set("ancMode", String(params.mode));
                });
            });
        """.trimIndent().encodeToByteArray()

        val trimmedDef = DefinitionJsonCodec.decode(
            """
            {
              "manifest": {
                "id": "vendor.trimmed",
                "displayName": "Trimmed Buds",
                "version": "1.0.0",
                "schemaVersion": 7,
                "runtimeApi": 3,
                "requires": ["driver.sandbox.v1"],
                "matchers": [{ "type": "namePrefix", "value": "Decoupled" }]
              },
              "driverRef": { "id": "shared.earbuds.driver" },
              "protocol": {
                "transport": {
                  "type": "rfcomm",
                  "service": "00001101-0000-1000-8000-00805f9b34fb"
                }
              },
              "states": {
                "battery.left": { "type": "integer", "min": 0, "max": 100, "default": 0 },
                "battery.right": { "type": "integer", "min": 0, "max": 100, "default": 0 },
                "ancMode": { "type": "string", "default": "off" }
              },
              "actions": {
                "battery.refresh": { "displayName": "Refresh" },
                "anc.setMode": { "displayName": "ANC", "parameters": [{ "name": "mode", "type": "string" }] }
              }
            }
            """.trimIndent(),
        )

        val link = FakeRfcommConnection()
        val factory = DefinitionSessionFactory(
            dispatcher = Dispatchers.Unconfined,
            driverFactory = { QuickJsVm() },
            resolveDriverBundle = { ResolvedDriverBundle(base = PackageDriver.fromBytes(sharedDriverJs)) },
        )
        val session = factory.openStream(device, link, trimmedDef)
        val diagnostics = mutableListOf<DeviceEvent.DecodeDiagnostic>()
        val diagJob = launch {
            session.events.filterIsInstance<DeviceEvent.DecodeDiagnostic>().collect { diagnostics += it }
        }
        try {
            assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)
            assertEquals(StateValue.IntValue(88), session.state.value("battery.left"))
            assertEquals(StateValue.IntValue(92), session.state.value("battery.right"))
            assertEquals(StateValue.StringValue("anc"), session.state.value("ancMode"))
            assertTrue(diagnostics.isEmpty())

            assertTrue(session.execute(DeviceAction("anc.setMode", mapOf("mode" to StateValue.StringValue("off")))) is ActionResult.Success)
            assertEquals(StateValue.StringValue("off"), session.state.value("ancMode"))

            // Undeclared action is simply absent.
            assertTrue(session.execute(DeviceAction("eq.setPreset")) is ActionResult.Failure)

            // Invalid value on declared state MUST still emit decode diagnostic & not overwrite 88.
            link.emit(byteArrayOf(0xFF.toByte()))
            delay(50)
            assertEquals(StateValue.IntValue(88), session.state.value("battery.left"))
            assertTrue(diagnostics.any { it.stateKey == "battery.left" && it.error.contains("Invalid driver state") })
        } finally {
            diagJob.cancel()
            session.close()
        }
    }

    @Test
    fun configOverride_declarativeOverrideActions_coexistingDecoders_andOverlayWorkTogether() = runBlocking {
        val baseDriverJs = """
            btremix.driver.export({
                buildFrame: (op, val) => new Uint8Array([op, val])
            });
            btremix.transport.onConnected(() => {
                const header = Number(btremix.config.headerByte || 0x10);
                btremix.transport.send("default", new Uint8Array([header, 0x01]));
                btremix.runtime.markReady();
            });
            btremix.transport.onBytes("default", bytes => {
                if (bytes.length >= 4 && bytes[1] === 0x05) {
                    btremix.state.set("battery.left", bytes[3]);
                }
            });
            btremix.action.on("anc.setMode", params => {
                // Should be bypassed when overrideActions includes anc.setMode!
                btremix.transport.send("default", new Uint8Array([0x99, 0x99]));
            });
            btremix.action.on("eq.setPreset", params => {
                btremix.transport.send("default", btremix.driver.base.buildFrame(0x07, Number(params.code)));
                btremix.state.set("eqPreset", Number(params.code));
            });
        """.trimIndent().encodeToByteArray()

        val overlayJs = """
            btremix.action.override("eq.setPreset", async (params, next) => {
                await next({ code: Number(params.code) + 10 });
                btremix.transport.send("default", btremix.driver.base.buildFrame(0x08, 0x01));
            });
            btremix.transport.interceptBytes("default", (bytes, next) => {
                if (bytes.length >= 4 && bytes[1] === 0x0A) {
                    btremix.state.set("spatialAudio", bytes[3] !== 0);
                    return;
                }
                next();
            });
        """.trimIndent().encodeToByteArray()

        val definition = DefinitionJsonCodec.decode(
            """
            {
              "manifest": {
                "id": "vendor.overlay",
                "displayName": "Overlay Buds",
                "version": "1.0.0",
                "schemaVersion": 7,
                "runtimeApi": 3,
                "requires": ["driver.sandbox.v1"],
                "matchers": [{ "type": "namePrefix", "value": "Decoupled" }]
              },
              "driverRef": {
                "id": "shared.earbuds.driver",
                "config": { "headerByte": 66 },
                "overrideActions": ["anc.setMode"]
              },
              "protocol": {
                "transport": {
                  "type": "rfcomm",
                  "service": "00001101-0000-1000-8000-00805f9b34fb"
                },
                "framing": {
                  "codec": "segmented",
                  "splitter": { "function": "lengthPrefixed" },
                  "request": [
                    { "role": "magic", "width": 1, "hex": "AA" },
                    { "role": "command", "width": 1 },
                    { "role": "length", "width": 1 },
                    { "role": "payload", "inLength": true }
                  ],
                  "response": [
                    { "role": "magic", "width": 1, "hex": "BB" },
                    { "role": "command", "width": 1 },
                    { "role": "length", "width": 1 },
                    { "role": "payload", "inLength": true }
                  ]
                },
                "messages": {
                  "ancReq": { "fields": [{ "name": "mode", "type": "uint8" }] },
                  "privDecode": { "fields": [{ "name": "code", "type": "uint8" }] }
                },
                "transactions": {
                  "ancTx": {
                    "requestCommand": 33,
                    "requestMessage": "ancReq",
                    "expectsResponse": false
                  }
                },
                "inboundDecoders": {
                  "vendorExtra": {
                    "matcher": { "command": 119 },
                    "message": "privDecode",
                    "writes": { "wearState": { "eq": [{ "field": [{ "var": "msg" }, "code"] }, 1] } }
                  }
                }
              },
              "states": {
                "battery.left": { "type": "integer", "min": 0, "max": 100, "default": 0 },
                "eqPreset": { "type": "integer", "min": 0, "max": 255, "default": 0 },
                "spatialAudio": { "type": "boolean", "default": false },
                "wearState": { "type": "boolean", "default": false }
              },
              "actions": {
                "anc.setMode": {
                  "displayName": "Declarative ANC",
                  "parameters": [{ "name": "mode", "type": "integer" }],
                  "transaction": "ancTx",
                  "arguments": { "mode": { "arg": "mode" } }
                },
                "eq.setPreset": {
                  "displayName": "EQ",
                  "parameters": [{ "name": "code", "type": "integer" }]
                }
              }
            }
            """.trimIndent(),
        )

        val link = FakeRfcommConnection()
        val factory = DefinitionSessionFactory(
            dispatcher = Dispatchers.Unconfined,
            driverFactory = { QuickJsVm() },
            resolveDriverBundle = {
                ResolvedDriverBundle(
                    base = PackageDriver.fromBytes(baseDriverJs),
                    overlay = PackageDriver.fromBytes(overlayJs, PackageDriver.DEFAULT_OVERLAY_ENTRY, DriverRole.OVERLAY),
                )
            },
        )
        val session = factory.openStream(device, link, definition)
        try {
            // Config override affected handshake frame (66 == 0x42).
            assertArrayEquals(byteArrayOf(0x42, 0x01), link.writes[0])

            // 1. Declarative overrideActions: anc.setMode runs declarative transaction (AA 21 01 02), NOT JS 0x99!
            assertTrue(session.execute(DeviceAction("anc.setMode", mapOf("mode" to StateValue.IntValue(2)))) is ActionResult.Success)
            assertArrayEquals(byteArrayOf(0xAA.toByte(), 0x21, 0x01, 0x02), link.writes.last())
            assertTrue(link.writes.none { it.contentEquals(byteArrayOf(0x99.toByte(), 0x99.toByte())) })

            // 2. overlay.js action.override: await next({code: 15}) + trailing frame 08 01.
            assertTrue(session.execute(DeviceAction("eq.setPreset", mapOf("code" to StateValue.IntValue(5)))) is ActionResult.Success)
            assertArrayEquals(byteArrayOf(0x07, 15), link.writes[link.writes.size - 2])
            assertArrayEquals(byteArrayOf(0x08, 0x01), link.writes.last())
            assertEquals(StateValue.IntValue(15), session.state.value("eqPreset"))

            // 3. Inbound framed packets ([BB, cmd, len, payload...]):
            // Packet for base driver (cmd=0x05, payload=[77]):
            link.emit(byteArrayOf(0xBB.toByte(), 0x05, 0x01, 77))
            // Packet swallowed by overlay interceptBytes (cmd=0x0A, payload=[1]):
            link.emit(byteArrayOf(0xBB.toByte(), 0x0A, 0x01, 0x01))
            // Packet decoded by coexisting declarative inboundDecoder (cmd=0x77, payload=[1]):
            link.emit(byteArrayOf(0xBB.toByte(), 0x77, 0x01, 0x01))
            delay(50)

            assertEquals(StateValue.IntValue(77), session.state.value("battery.left"))
            assertEquals(StateValue.BooleanValue(true), session.state.value("spatialAudio"))
            assertEquals(StateValue.BooleanValue(true), session.state.value("wearState"))
        } finally {
            session.close()
        }
    }

    @Test
    fun unframedGatt_coexistsBetweenDriverAndDeclarativeInboundDecoder() = runBlocking {
        val serviceUuid = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val writeCharUuid = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val notifyCharUuid = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        val declNotifyCharUuid = UUID.fromString("0000fff3-0000-1000-8000-00805f9b34fb")
        val writeChar = BleCharacteristic(serviceUuid, writeCharUuid)
        val notifyChar = BleCharacteristic(serviceUuid, notifyCharUuid)
        val declNotifyChar = BleCharacteristic(serviceUuid, declNotifyCharUuid)
        val gatt = FakeBleConnection(
            listOf(BleService(serviceUuid, characteristics = listOf(writeChar, notifyChar, declNotifyChar))),
        )
        val driverJs = """
            btremix.transport.onConnected(() => btremix.runtime.markReady());
            btremix.transport.onBytes("default", bytes => {
                if (bytes[0] === 0x55) btremix.state.set("driverVal", bytes[1]);
            });
        """.trimIndent().encodeToByteArray()

        val definition = DefinitionJsonCodec.decode(
            """
            {
              "manifest": {
                "id": "vendor.gatt.coexist",
                "displayName": "GATT Coexist",
                "version": "1.0.0",
                "schemaVersion": 7,
                "runtimeApi": 3,
                "requires": ["driver.sandbox.v1"],
                "matchers": [{ "type": "namePrefix", "value": "Decoupled" }]
              },
              "driverRef": { "id": "shared.gatt.driver" },
              "protocol": {
                "transport": {
                  "type": "gatt",
                  "service": "$serviceUuid",
                  "writeCharacteristic": "$writeCharUuid",
                  "notifyCharacteristic": "$notifyCharUuid"
                }
              },
              "states": {
                "driverVal": { "type": "integer", "min": 0, "max": 255, "default": 0 },
                "declVal": {
                  "type": "integer",
                  "min": 0,
                  "max": 255,
                  "default": 0,
                  "notify": {
                    "service": "$serviceUuid",
                    "characteristic": "$declNotifyCharUuid",
                    "decode": { "at": [{ "var": "raw" }, 1] }
                  }
                }
              }
            }
            """.trimIndent(),
        )

        val factory = DefinitionSessionFactory(
            dispatcher = Dispatchers.Unconfined,
            driverFactory = { QuickJsVm() },
            resolveDriverBundle = { ResolvedDriverBundle(base = PackageDriver.fromBytes(driverJs)) },
        )
        val session = factory.open(device, gatt, definition)
        try {
            gatt.emitNotification(notifyChar, byteArrayOf(0x55, 42))
            gatt.emitNotification(declNotifyChar, byteArrayOf(0xAA.toByte(), 99))
            delay(50)
            assertEquals(StateValue.IntValue(42), session.state.value("driverVal"))
            assertEquals(StateValue.IntValue(99), session.state.value("declVal"))
        } finally {
            session.close()
        }
    }
}
