package com.Fusion.Btremix.driver

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QuickJsVmTest {
    private fun evaluate(source: String) = QuickJsVm().use { vm -> runBlocking { vm.load(source.encodeToByteArray()) } }

    @Test fun realRuntime_hasOnlyProtocolCapabilities() {
        val result = evaluate("""
            for (let k of ["std","os","fetch","require","process","Java","eval","Function","Atomics","SharedArrayBuffer"])
                if (globalThis[k] !== undefined) throw Error(k);
            if ((()=>{}).constructor) throw Error();
            const data = new Uint8Array([1,2,3]);
            btremix.transport.send("default",data); data[0]=9;
            btremix.state.set("hash",btremix.crypto.sha256(data));
            btremix.runtime.markReady();
        """)
        assertEquals("010203", result.first().value)
        assertEquals(64, result[1].value.length)
        assertEquals(Operation.READY, result.last().op)
    }

    @Test(timeout = 5000) fun interruption_oom_and_exceptions_are_local() {
        for ((code, source) in listOf(
            "driver.timeout" to "while(true){}",
            "driver.timeout" to "async function loop(){while(true) await 1;} loop();",
            "driver.oom" to "new Uint8Array(8000000)",
            "driver.fault" to "throw Error('x')",
            "driver.fault" to "Promise.reject(1)",
            "driver.fault" to "for(let i=0;i<33;i++)btremix.transport.send('d',new Uint8Array(1))",
            "driver.fault" to "btremix.transport.send('d',new Uint8Array(4097))",
            "driver.fault" to "for(let i=0;i<17;i++)btremix.timers.setTimeout(1,()=>{})",
        )) {
            assertEquals(source, code, assertThrows(DriverFailure::class.java) { evaluate(source) }.code)
        }
        assertEquals(Operation.READY, evaluate("btremix.runtime.markReady()").single().op)
    }

    @Test fun configInjection_isDeeplyFrozenAndDefaultsToEmptyObject() = runBlocking {
        QuickJsVm().use { vm ->
            val cmds = vm.loadBundle(
                DriverLoadBundle(
                    baseSource = """
                        "use strict";
                        if (btremix.config.keyHex !== "00112233") throw Error("missing keyHex");
                        if (btremix.config.nested.timeout !== 500) throw Error("missing nested");
                        let threwTop = false;
                        try { btremix.config.keyHex = "ff"; } catch (e) { threwTop = e instanceof TypeError; }
                        let threwNested = false;
                        try { btremix.config.nested.timeout = 1; } catch (e) { threwNested = e instanceof TypeError; }
                        if (!threwTop || !threwNested) throw Error("config must be deeply frozen");
                        btremix.runtime.markReady();
                    """.trimIndent().encodeToByteArray(),
                    configJson = """{"keyHex":"00112233","nested":{"timeout":500}}""".encodeToByteArray(),
                ),
            )
            assertEquals(Operation.READY, cmds.single().op)
        }

        QuickJsVm().use { vm ->
            val cmds = vm.loadBundle(
                DriverLoadBundle(
                    baseSource = """
                        if (Object.keys(btremix.config).length !== 0) throw Error("expected empty config");
                        btremix.runtime.markReady();
                    """.trimIndent().encodeToByteArray(),
                ),
            )
            assertEquals(Operation.READY, cmds.single().op)
        }
    }

    @Test fun driverExport_andMultipleLifecycleListeners_workAcrossBaseAndOverlay() = runBlocking {
        QuickJsVm().use { vm ->
            val loadCmds = vm.loadBundle(
                DriverLoadBundle(
                    baseSource = """
                        btremix.driver.export({
                            prefix: new Uint8Array([0xAA, 0x55]),
                            buildFrame: (op, val) => new Uint8Array([0xAA, 0x55, op, val])
                        });
                        btremix.transport.onConnected(() => {
                            btremix.log.info("base-connected");
                        });
                        btremix.transport.onDisconnected(reason => {
                            btremix.log.info("base-disconnected:" + reason);
                        });
                    """.trimIndent().encodeToByteArray(),
                    overlaySource = """
                        "use strict";
                        let threwExport = false;
                        try { btremix.driver.export({ x: 1 }); } catch (e) { threwExport = true; }
                        if (!threwExport) throw Error("overlay must not export");
                        if (btremix.driver.base.prefix[0] !== 0xAA) throw Error("missing exported Uint8Array");
                        btremix.transport.onConnected(() => {
                            btremix.transport.send("default", btremix.driver.base.buildFrame(0x01, 0x02));
                            btremix.runtime.markReady();
                        });
                        btremix.transport.onDisconnected(reason => {
                            btremix.log.info("overlay-disconnected:" + reason);
                        });
                    """.trimIndent().encodeToByteArray(),
                ),
            )
            assertTrue(loadCmds.isEmpty())

            val connectCmds = vm.dispatch("""{"kind":"connect","name":"Test"}""".encodeToByteArray())
            assertEquals(listOf(Operation.LOG, Operation.SEND, Operation.READY), connectCmds.map { it.op })
            assertEquals("base-connected", connectCmds[0].value)
            assertEquals("aa550102", connectCmds[1].value)

            val disconnectCmds = vm.dispatch("""{"kind":"disconnect","reason":"bye"}""".encodeToByteArray())
            assertEquals(listOf("base-disconnected:bye", "overlay-disconnected:bye"), disconnectCmds.map { it.value })
        }
    }

    @Test fun actionOverride_andInterceptBytes_supportAsyncNextReplaceAndSwallow() = runBlocking {
        QuickJsVm().use { vm ->
            val loadCmds = vm.loadBundle(
                DriverLoadBundle(
                    baseSource = """
                        btremix.transport.onConnected(() => {
                            btremix.transport.onBytes("default", bytes => {
                                btremix.state.set("battery", bytes[1]);
                            });
                            btremix.runtime.markReady();
                        });
                        btremix.action.on("eq.set", async params => {
                            btremix.transport.send("default", new Uint8Array([0x10, params.preset]));
                        });
                        btremix.action.on("anc.set", params => {
                            btremix.transport.send("default", new Uint8Array([0x20, params.mode]));
                        });
                    """.trimIndent().encodeToByteArray(),
                    overlaySource = """
                        btremix.action.override("eq.set", async (params, next) => {
                            await next({ preset: params.preset + 1 });
                            btremix.transport.send("default", new Uint8Array([0x11, 0x99]));
                        });
                        btremix.action.override("anc.set", (params, _next) => {
                            btremix.transport.send("default", new Uint8Array([0x2F, params.mode]));
                        });
                        btremix.action.override("private.only", async (_params, next) => {
                            await next();
                        });
                        btremix.transport.interceptBytes("default", (bytes, next) => {
                            if (bytes[0] === 0xFE) {
                                btremix.state.set("privateFlag", bytes[1] === 1);
                                return;
                            }
                            if (bytes[0] === 0x05) {
                                next(new Uint8Array([0x05, bytes[1] + 5]));
                                return;
                            }
                            next();
                        });
                    """.trimIndent().encodeToByteArray(),
                ),
            )
            // private.only was not registered by base, so override emits REGISTER once; eq.set & anc.set already registered.
            assertEquals(listOf("eq.set", "anc.set", "private.only"), loadCmds.filter { it.op == Operation.REGISTER }.map { it.key })

            vm.dispatch("""{"kind":"connect","name":"Test"}""".encodeToByteArray())

            // Async await next() with overrideParams + trailing frame.
            val eqCmds = vm.dispatch("""{"kind":"action","id":"eq.set","token":"t1","params":{"preset":3}}""".encodeToByteArray())
            assertEquals(listOf("1004", "1199"), eqCmds.filter { it.op == Operation.SEND }.map { it.value })
            assertEquals("ok", eqCmds.last { it.op == Operation.RESULT }.type)

            // Full replacement without calling next().
            val ancCmds = vm.dispatch("""{"kind":"action","id":"anc.set","token":"t2","params":{"mode":2}}""".encodeToByteArray())
            assertEquals(listOf("2f02"), ancCmds.filter { it.op == Operation.SEND }.map { it.value })
            assertEquals("ok", ancCmds.last { it.op == Operation.RESULT }.type)

            // Calling next() on action without base handler fails cleanly.
            val privCmds = vm.dispatch("""{"kind":"action","id":"private.only","token":"t3","params":{}}""".encodeToByteArray())
            val privResult = privCmds.last { it.op == Operation.RESULT }
            assertEquals("error", privResult.type)
            assertTrue(privResult.value.contains("No base handler registered for action: private.only"))

            // Swallowed private frame.
            val swallowCmds = vm.dispatch("""{"kind":"bytes","channel":"default","hex":"fe01"}""".encodeToByteArray())
            assertEquals(1, swallowCmds.size)
            assertEquals("privateFlag", swallowCmds.single().key)
            assertEquals("true", swallowCmds.single().value)

            // Modified forwarded frame.
            val forwardCmds = vm.dispatch("""{"kind":"bytes","channel":"default","hex":"0550"}""".encodeToByteArray())
            assertEquals(1, forwardCmds.size)
            assertEquals("battery", forwardCmds.single().key)
            assertEquals("85", forwardCmds.single().value)
        }
    }

    @Test(timeout = 5000) fun loadBundle_enforcesReentrancyPhaseLockAndOverlayLimits() {
        // Double next() in action.override and interceptBytes fails cleanly.
        runBlocking {
            QuickJsVm().use { vm ->
                vm.loadBundle(
                    DriverLoadBundle(
                        baseSource = """
                            btremix.transport.onBytes("default", () => {});
                            btremix.action.on("a", () => {});
                            btremix.runtime.markReady();
                        """.trimIndent().encodeToByteArray(),
                        overlaySource = """
                            btremix.action.override("a", async (_p, next) => { await next(); await next(); });
                            btremix.transport.interceptBytes("default", (_b, next) => { next(); next(); });
                        """.trimIndent().encodeToByteArray(),
                    ),
                )
                val actionRes = vm.dispatch("""{"kind":"action","id":"a","token":"t1","params":{}}""".encodeToByteArray())
                assertEquals("error", actionRes.last { it.op == Operation.RESULT }.type)
                assertTrue(actionRes.last { it.op == Operation.RESULT }.value.contains("next() called multiple times"))

                val byteErr = assertThrows(DriverFailure::class.java) {
                    runBlocking { vm.dispatch("""{"kind":"bytes","channel":"default","hex":"01"}""".encodeToByteArray()) }
                }
                assertEquals("driver.fault", byteErr.code)
            }
        }

        // Internal lifecycle events rejected once runtime phase starts.
        runBlocking {
            QuickJsVm().use { vm ->
                vm.load("btremix.runtime.markReady();".encodeToByteArray())
                val err = assertThrows(DriverFailure::class.java) {
                    runBlocking { vm.dispatch("""{"kind":"__init_config","config":{"hacked":true}}""".encodeToByteArray()) }
                }
                assertEquals("driver.fault", err.code)
            }
        }

        // Overlay size, timeout, and OOM guards.
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                QuickJsVm().use { vm ->
                    vm.loadBundle(
                        DriverLoadBundle(
                            baseSource = "btremix.runtime.markReady();".encodeToByteArray(),
                            overlaySource = ByteArray(DriverLimits.OVERLAY_BYTES + 1) { ' '.code.toByte() },
                        ),
                    )
                }
            }
        }
        val overlayTimeout = assertThrows(DriverFailure::class.java) {
            runBlocking {
                QuickJsVm().use { vm ->
                    vm.loadBundle(
                        DriverLoadBundle(
                            baseSource = "btremix.runtime.markReady();".encodeToByteArray(),
                            overlaySource = "while(true){}".encodeToByteArray(),
                        ),
                    )
                }
            }
        }
        assertEquals("driver.timeout", overlayTimeout.code)

        val overlayOom = assertThrows(DriverFailure::class.java) {
            runBlocking {
                QuickJsVm().use { vm ->
                    vm.loadBundle(
                        DriverLoadBundle(
                            baseSource = "btremix.runtime.markReady();".encodeToByteArray(),
                            overlaySource = "new Uint8Array(8000000);".encodeToByteArray(),
                        ),
                    )
                }
            }
        }
        assertEquals("driver.oom", overlayOom.code)
    }

    @Test fun companionResolver_emitsConfigSupportsOverlayAndEnforcesPurity() = runBlocking {
        // Base registers resolver; overlay overrides it; verify manufacturerData is Uint8Array.
        QuickJsVm().use { vm ->
            val loadCmds = vm.loadBundle(
                DriverLoadBundle(
                    baseSource = """
                        "use strict";
                        btremix.transport.setCompanionResolver({
                            preferCompanion: false,
                            scanTimeoutMs: 4000,
                            match: () => false
                        });
                    """.trimIndent().encodeToByteArray(),
                    overlaySource = """
                        "use strict";
                        btremix.transport.setCompanionResolver({
                            preferCompanion: true,
                            scanTimeoutMs: 5000,
                            manufacturerId: 0x1234,
                            isCompanion: s => s.name === "Peer-CTRL",
                            match: (s, c) => {
                                const buf = c.manufacturerData["4660"];
                                if (!(buf instanceof Uint8Array)) throw Error("expected Uint8Array");
                                return c.source === "scan" && buf.length === 2 && buf[0] === 0xAA && buf[1] === 0xBB && s.mac === "11:22:33:44:55:66";
                            }
                        });
                    """.trimIndent().encodeToByteArray(),
                ),
            )
            val cfg = loadCmds.single { it.op == Operation.COMPANION && it.key == "config" }
            assertTrue(cfg.value.contains("\"preferCompanion\":true"))
            assertTrue(cfg.value.contains("\"scanTimeoutMs\":5000"))
            assertTrue(cfg.value.contains("\"manufacturerId\":4660"))

            val isSelfFalse = vm.dispatch(
                """{"kind":"companion.isSelf","session":{"mac":"11:22:33:44:55:66","name":"Peer"}}""".encodeToByteArray(),
            )
            assertEquals("false", isSelfFalse.single { it.op == Operation.COMPANION && it.key == "isSelf" }.value)

            val isSelfTrue = vm.dispatch(
                """{"kind":"companion.isSelf","session":{"mac":"AA:BB:CC:DD:EE:FF","name":"Peer-CTRL"}}""".encodeToByteArray(),
            )
            assertEquals("true", isSelfTrue.single { it.op == Operation.COMPANION && it.key == "isSelf" }.value)

            val matched = vm.dispatch(
                """{"kind":"companion.match","session":{"mac":"11:22:33:44:55:66","name":"Peer"},"candidate":{"mac":"AA:BB:CC:DD:EE:FF","name":"Peer-CTRL","source":"scan","rssi":-50,"manufacturerData":{"4660":"aabb"},"serviceUuids":[]}}""".encodeToByteArray(),
            )
            assertEquals("true", matched.single { it.op == Operation.COMPANION && it.key == "match" }.value)
        }

        // Side-effecting calls inside companion hooks must fault.
        for (forbidden in listOf(
            """btremix.transport.send("default", new Uint8Array([1]));""",
            """btremix.state.set("x", 1);""",
            """btremix.timers.setTimeout(10, () => {});""",
            """btremix.runtime.markReady();""",
        )) {
            val err = assertThrows(DriverFailure::class.java) {
                runBlocking {
                    QuickJsVm().use { vm ->
                        vm.load(
                            """
                                btremix.transport.setCompanionResolver({
                                    isCompanion: () => { $forbidden return true; },
                                    match: () => true
                                });
                            """.trimIndent().encodeToByteArray(),
                        )
                        vm.dispatch("""{"kind":"companion.isSelf","session":{"mac":"11:22:33:44:55:66"}}""".encodeToByteArray())
                    }
                }
            }
            assertEquals(forbidden, "driver.fault", err.code)
        }

        // Invalid options and post-load registration must fault.
        for (bad in listOf(
            """btremix.transport.setCompanionResolver({ scanTimeoutMs: 500, match: () => true });""",
            """btremix.transport.setCompanionResolver({ preferCompanion: true });""",
            """btremix.transport.onConnected(() => { btremix.transport.setCompanionResolver({ match: () => true }); });""",
        )) {
            val err = assertThrows(DriverFailure::class.java) {
                runBlocking {
                    QuickJsVm().use { vm ->
                        vm.load(bad.encodeToByteArray())
                        vm.dispatch("""{"kind":"connect"}""".encodeToByteArray())
                    }
                }
            }
            assertEquals(bad, "driver.fault", err.code)
        }
    }
}
