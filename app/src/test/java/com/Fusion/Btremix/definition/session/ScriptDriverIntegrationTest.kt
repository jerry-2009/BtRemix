package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.core.l2cap.api.L2capConnection
import com.Fusion.Btremix.core.transport.api.ByteStream
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.packages.BundleDeviceSpec
import com.Fusion.Btremix.definition.packages.DevicePackage
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.packages.DriverPackage
import com.Fusion.Btremix.definition.packages.DriverPackageRegistry
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.PackageDriver
import com.Fusion.Btremix.device.session.resolveDriverBundle
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.FakeBleConnection
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.driver.QuickJsVm
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import com.Fusion.Btremix.melody.projection.MelodyTemplateSource
import com.Fusion.Btremix.tools.btxc.BtxcCompiler
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ScriptDriverIntegrationTest {
    private val device = BleDevice("00:11:22:33:44:55", "Sandbox Earbuds")
    private val source = Path.of("../packs/examples/sandbox-earbuds/device.btdsl.json5")
    private val compiled = BtxcCompiler().compile(source)
    private val sample = load(compiled.dcpkgBytes)
    private fun load(bytes: ByteArray) = DevicePackageValidator().validate(DevicePackageReader().read(bytes))
    private fun factory(pkg: DevicePackage, timeout: Long = 3000) = DefinitionSessionFactory(
        dispatcher = Dispatchers.Unconfined,
        driverFactory = { QuickJsVm() },
        resolveDriver = { pkg.primaryDevice.driver },
        driverInitTimeoutMs = timeout,
    )

    @Test fun referenceDriver_authenticatesDecodesControlsAndProjects() = runBlocking {
        assertTrue(compiled.warnings.isEmpty())
        assertArrayEquals(compiled.dcpkgBytes, BtxcCompiler().compile(source, 7).dcpkgBytes)
        assertThrows(IllegalArgumentException::class.java) { BtxcCompiler().compile(source, 6) }
        assertEquals(2, sample.packageFormat)
        val definition = sample.primaryDevice.definition
        assertTrue(definition.ui.children.isEmpty())
        assertEquals(listOf("std.battery", "std.anc"), definition.effectiveUi.children.map { (it as UiNode.Section).id })
        val projection = MelodyProjectionBuilder(MelodyTemplateSource { Files.readString(Path.of("src/main").resolve(it)) })
            .build(MelodyManagedDevice(device.address, device.name!!, definition, definition.melody!!))
        assertEquals("anc.setMode", MelodyProviderMerge.ancOf(projection)?.modeAction)
        assertEquals("battery.left", MelodyProviderMerge.bindingsOf(projection).batteryLeft)
        val link = FakeRfcommConnection()
        link.onWrite = { request ->
            when (request[0].toInt()) {
                1 -> {
                    link.emit(byteArrayOf(2, 0, 1))
                    link.emit(ByteArray(14) { (it + 2).toByte() })
                }
                3 -> link.emit(byteArrayOf(4, 5, 80, 91, 0))
            }
        }
        val session = factory(sample).openStream(device, link, definition)
        try {
            assertEquals("03a390d079b87a4489", link.writes[1].toHexString())
            assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)
            assertEquals(StateValue.IntValue(80), session.state.value("battery.left"))
            assertEquals(StateValue.IntValue(91), session.state.value("battery.right"))
            val action = DeviceAction("anc.setMode", mapOf("mode" to StateValue.StringValue("anc")))
            assertTrue(session.execute(action) is ActionResult.Success)
            assertArrayEquals(byteArrayOf(6, 1), link.writes.last())
            assertEquals(StateValue.StringValue("anc"), session.state.value("ancMode"))
        } finally {
            session.close()
        }
        assertTrue(link.closed)
    }

    private fun custom(script: String, transport: String = """{"type":"l2cap","psm":129}"""): DevicePackage {
        val json = """
            {
              "manifest":{"id":"test.driver","displayName":"Demo","version":"1","schemaVersion":7,
                "runtimeApi":3,"requires":["driver.sandbox.v1"],"matchers":[{"type":"nameExact","value":"Demo"}]},
              "protocol":{"transport":$transport},
              "states":{"battery.left":{"type":"integer","min":0,"max":100}},
              "actions":{
                "battery.refresh":{"displayName":"Refresh"},
                "fallback":{"displayName":"Fallback","script":[{"op":"state.set","key":"battery.left","value":17}]}
              }
            }
        """
        return load(DevicePackageWriter.encode("test.driver", "1", json, driverBytes = script.encodeToByteArray()))
    }

    private fun l2cap(link: FakeRfcommConnection) = object : L2capConnection, ByteStream by link {
        override val address = link.address
        override val state = link.state
        override val psm = 129
    }

    @Test
    fun concurrentBundleSessionsKeepDistinctConfigurationOverlayAndVmState() = runBlocking {
        val drivers = DriverPackageRegistry()
        val base = PackageDriver.fromBytes("""
            let count = 0;
            btremix.transport.onConnected(() => btremix.runtime.markReady());
            btremix.action.on("battery.refresh", () => {
                btremix.state.set("battery.left", btremix.config.level + ++count);
            });
        """.toByteArray())
        drivers.register(DriverPackage("shared", "1", "Shared", base))
        val specs = listOf(10, 30).map { level ->
            val id = "child.$level"
            val overlay = PackageDriver.fromBytes(
                """
                    btremix.action.override("battery.refresh", async (params, next) => {
                        await next(params);
                        btremix.state.set("battery.right", $level);
                    });
                """.toByteArray(), "driver/$id.js", DriverRole.OVERLAY,
            )
            BundleDeviceSpec(id, "$id.json", """
                {
                  "manifest":{"id":"$id","displayName":"Demo","version":"1","schemaVersion":7,
                    "runtimeApi":3,"requires":["driver.sandbox.v1"],"matchers":[{"type":"nameExact","value":"$id"}]},
                  "driverRef":{"id":"shared","config":{"level":$level}},
                  "protocol":{"transport":{"type":"l2cap","psm":129}},
                  "states":{"battery.left":{"type":"integer"},"battery.right":{"type":"integer"}},
                  "actions":{"battery.refresh":{"displayName":"Refresh"}}
                }
            """.trimIndent(), overlay)
        }
        val pkg = load(DevicePackageWriter.encodeBundle("bundle", "1", "Demo", specs))
        var disabled: String? = null
        val registry = DevicePackageRegistry { it.definitionId != disabled }
        registry.register(pkg)
        val factory = DefinitionSessionFactory(
            dispatcher = Dispatchers.Unconfined,
            driverFactory = { QuickJsVm() },
            resolveDriverBundle = { registry.resolveDriverBundle(it, drivers) },
        )
        val (a, b) = pkg.devices
        assertNull(registry.resolveDriverBundle(a.definition.copy(), drivers))
        val first = factory.openStream(device, l2cap(FakeRfcommConnection()), a.definition)
        try {
            val second = factory.openStream(BleDevice("00:11:22:33:44:66", "Second"), l2cap(FakeRfcommConnection()), b.definition)
            try {
                val refresh = DeviceAction("battery.refresh")
                assertTrue(first.execute(refresh) is ActionResult.Success)
                assertTrue(second.execute(refresh) is ActionResult.Success)
                assertTrue(first.execute(refresh) is ActionResult.Success)
                assertEquals(StateValue.IntValue(12), first.state.value("battery.left"))
                assertEquals(StateValue.IntValue(31), second.state.value("battery.left"))
                assertEquals(StateValue.IntValue(10), first.state.value("battery.right"))
                assertEquals(StateValue.IntValue(30), second.state.value("battery.right"))
                disabled = a.definitionId
                assertNull(registry.resolveDriverBundle(a.definition, drivers))
                assertSame(b.driver, registry.resolveDriverBundle(b.definition, drivers)?.overlay)
            } finally {
                second.close()
            }
        } finally {
            first.close()
        }
    }

    @Test fun l2cap_asyncActionTimersAndInvalidStates() = runBlocking {
        val pkg = custom("""
            btremix.transport.onConnected(() => btremix.runtime.markReady());
            btremix.action.on("battery.refresh", () => new Promise(resolve => {
                btremix.timers.setTimeout(2, () => {
                    btremix.state.set("battery.left", 42);
                    btremix.state.set("battery.left", 222);
                    btremix.state.set("battery.left", "bad");
                    resolve();
                });
            }));
        """)
        val session = factory(pkg).openStream(device, l2cap(FakeRfcommConnection()), pkg.primaryDevice.definition)
        try {
            assertTrue(session.execute(DeviceAction("fallback")) is ActionResult.Success)
            assertEquals(StateValue.IntValue(17), session.state.value("battery.left"))
            assertTrue(withTimeout(2000) { session.execute(DeviceAction("battery.refresh")) } is ActionResult.Success)
            assertEquals(StateValue.IntValue(42), session.state.value("battery.left"))
        } finally {
            session.close()
        }
    }

    @Test fun gatt_rawSingleByteNotificationAndFaultCloseOnlyThisSession() = runBlocking {
        val characteristic = BleCharacteristic(FakeBleConnection.DEFAULT_SERVICE_UUID, FakeBleConnection.DEFAULT_CHARACTERISTIC_UUID)
        val link = FakeBleConnection(listOf(BleService(characteristic.serviceUuid, characteristics = listOf(characteristic))))
        val pkg = custom("""
            btremix.transport.onConnected(() => btremix.transport.send("default",new Uint8Array([1])));
            btremix.transport.onBytes("default", data => {
                if (!data[0]) throw Error();
                btremix.state.set("battery.left",data[0]); btremix.runtime.markReady();
            });
        """, """{"type":"gatt","service":"${characteristic.serviceUuid}","characteristic":"${characteristic.uuid}"}""")
        link.onWrite = { link.emitNotification(characteristic, byteArrayOf(73)) }
        val session = factory(pkg).open(device, link, pkg.primaryDevice.definition)
        assertEquals(StateValue.IntValue(73), session.state.value("battery.left"))
        assertTrue(session.execute(DeviceAction("battery.refresh")) is ActionResult.Failure)
        link.emitNotification(characteristic, byteArrayOf(0))
        val error = withTimeout(2000) { session.lifecycle.first { it is DeviceLifecycleState.Error } }
        assertEquals("driver.fault", (error as DeviceLifecycleState.Error).error.code)
        session.close()
    }

    @Test fun dual_rawConcurrentAndHandoff() = runBlocking {
        for (mode in listOf("concurrent", "handoff")) {
            val handoff = if (mode == "handoff") """"bootstrapChannel":"boot","primaryChannel":"data",""" else ""
            val pkg = custom("""
                btremix.transport.onConnected(() => btremix.transport.send("data",new Uint8Array([9])));
                btremix.transport.onBytes("data", () => btremix.runtime.markReady());
            """, """{"type":"dual","mode":"$mode",$handoff"channels":{
                "boot":{"type":"l2cap","psm":129},"data":{"type":"l2cap","psm":130}}}""")
            val links = mapOf("boot" to FakeRfcommConnection(), "data" to FakeRfcommConnection())
            links.getValue("data").apply { onWrite = { emit(it) } }
            val session = factory(pkg).openDual(device, pkg.primaryDevice.definition) { name, _, _ ->
                val link = links.getValue(name)
                OpenedChannelTransport.Stream(link, link.state)
            }
            assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)
            assertEquals(mode == "handoff", links.getValue("boot").closed)
            session.close()
            assertTrue(links.values.all { it.closed })
        }
    }

    @Test fun gatt_awaitsCccdSubscriptionBeforeDriverConnectAndFailsFastOnSubscribeError() = runBlocking {
        val characteristic = BleCharacteristic(FakeBleConnection.DEFAULT_SERVICE_UUID, FakeBleConnection.DEFAULT_CHARACTERISTIC_UUID)
        val pkg = custom("""
            btremix.transport.onConnected(() => btremix.transport.send("default", new Uint8Array([1])));
            btremix.transport.onBytes("default", data => {
                btremix.state.set("battery.left", data[0]);
                btremix.runtime.markReady();
            });
        """, """{"type":"gatt","service":"${characteristic.serviceUuid}","characteristic":"${characteristic.uuid}"}""")

        val backing = FakeBleConnection(listOf(BleService(characteristic.serviceUuid, characteristics = listOf(characteristic))))
        val cccdGate = CompletableDeferred<Unit>()
        val subscribedEntered = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        backing.onWrite = {
            events += "write"
            backing.emitNotification(characteristic, byteArrayOf(82))
        }
        val delayedConn = object : com.Fusion.Btremix.core.bluetooth.api.BleConnection by backing {
            override fun notifications(characteristic: BleCharacteristic): Flow<ByteArray> =
                notifications(characteristic) {}
            override fun notifications(characteristic: BleCharacteristic, onSubscribed: () -> Unit): Flow<ByteArray> = flow {
                subscribedEntered.complete(Unit)
                cccdGate.await()
                events += "subscribed"
                onSubscribed()
                backing.notifications(characteristic).collect { emit(it) }
            }
        }
        val openJob = launch {
            val session = factory(pkg).open(device, delayedConn, pkg.primaryDevice.definition)
            assertEquals(StateValue.IntValue(82), session.state.value("battery.left"))
            session.close()
        }
        subscribedEntered.await()
        delay(50)
        assertTrue("Expected no write before CCCD subscription completes, got $events", events.isEmpty())
        cccdGate.complete(Unit)
        withTimeout(3_000) { openJob.join() }
        assertEquals(listOf("subscribed", "write"), events)

        val failingBacking = FakeBleConnection(listOf(BleService(characteristic.serviceUuid, characteristics = listOf(characteristic))))
        val failingConn = object : com.Fusion.Btremix.core.bluetooth.api.BleConnection by failingBacking {
            override fun notifications(characteristic: BleCharacteristic): Flow<ByteArray> =
                notifications(characteristic) {}
            override fun notifications(characteristic: BleCharacteristic, onSubscribed: () -> Unit): Flow<ByteArray> = flow {
                throw IllegalStateException("CCCD write failed")
            }
        }
        val failure = runCatching {
            withTimeout(2_000) { factory(pkg, timeout = 5_000).open(device, failingConn, pkg.primaryDevice.definition) }
        }.exceptionOrNull()
        assertTrue("Expected DefinitionSessionException, got $failure", failure is DefinitionSessionException)
        assertTrue(failure!!.message!!.contains("CCCD write failed"))
    }

    @Test fun startupFailuresCloseTransport() = runBlocking {
        for ((script, code) in listOf(
            "while(true){}" to "driver.timeout",
            "new Uint8Array(9000000)" to "driver.oom",
            "btremix.runtime.failInit('test','bad')" to "driver.fault",
            "void 0" to "driver.timeout",
        )) {
            val pkg = custom(script)
            val link = FakeRfcommConnection()
            val failure = runCatching { factory(pkg, 500).openStream(device, l2cap(link), pkg.primaryDevice.definition) }.exceptionOrNull()
            assertEquals(code, (failure as DefinitionSessionException).error.code)
            assertTrue(link.closed)
        }
    }
}
