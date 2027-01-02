package com.Fusion.Btremix.driver

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class IsolatedDriverTest {
    @Test fun deathAndResourceFailuresDoNotInterruptSiblingVm() = runBlocking {
        val factory = IsolatedDriverFactory(InstrumentationRegistry.getInstrumentation().targetContext)
        factory.open().use { healthy ->
            healthy.load("""
                if (typeof Java !== "undefined" || typeof fetch !== "undefined") throw Error();
                btremix.transport.onConnected(() => {
                    btremix.state.set("crc",btremix.crypto.crc8(new Uint8Array([1])));
                    btremix.runtime.markReady();
                });
            """.trimIndent().encodeToByteArray())
            suspend fun checkHealthy() {
                val result = healthy.dispatch("""{"kind":"connect"}""".encodeToByteArray())
                assertEquals("7", result.first().value)
                assertEquals(Operation.READY, result.last().op)
            }
            checkHealthy()
            factory.open().use { other ->
                other.load("void 0".encodeToByteArray())
                (other as IsolatedDriverFactory.Client).terminate()
                assertEquals("driver.process_died", withTimeout(5000) { other.failures.first() }.code)
            }
            checkHealthy()
            for ((source, code) in listOf(
                "while(true){}" to "driver.timeout",
                "new Uint8Array(8000000)" to "driver.oom",
                "throw Error()" to "driver.fault",
            )) {
                factory.open().use { other ->
                    val failure = runCatching { other.load(source.encodeToByteArray()) }.exceptionOrNull()
                    assertEquals(code, (failure as DriverFailure).code)
                }
                checkHealthy()
            }
        }
    }

    @Test fun loadBundle_configBaseAndOverlayRunInIsolatedProcess() = runBlocking {
        val factory = IsolatedDriverFactory(InstrumentationRegistry.getInstrumentation().targetContext)
        val bundle = DriverLoadBundle(
            baseSource = """
                btremix.driver.export({ prefix: 0xAA });
                btremix.transport.onConnected(() => {
                    btremix.state.set("cfgKey", btremix.config.deviceTag);
                    btremix.transport.onBytes("default", bytes => {
                        btremix.state.set("rxByte", bytes[1]);
                    });
                    btremix.runtime.markReady();
                });
                btremix.action.on("eq.set", params => {
                    btremix.transport.send("default", new Uint8Array([btremix.driver.base.prefix, params.code]));
                });
            """.trimIndent().encodeToByteArray(),
            configJson = """{"deviceTag":"isolated-v7"}""".encodeToByteArray(),
            overlaySource = """
                btremix.action.override("eq.set", async (params, next) => {
                    await next({ code: params.code + 1 });
                    btremix.transport.send("default", new Uint8Array([0xBB, 0x01]));
                });
                btremix.transport.interceptBytes("default", (bytes, next) => {
                    if (bytes[0] === 0xCC) {
                        btremix.state.set("intercepted", true);
                        return;
                    }
                    next(new Uint8Array([bytes[0], bytes[1] + 10]));
                });
            """.trimIndent().encodeToByteArray(),
        )
        factory.open().use { vm ->
            vm.loadBundle(bundle)
            val connectCmds = vm.dispatch("""{"kind":"connect","name":"Test"}""".encodeToByteArray())
            assertEquals("isolated-v7", connectCmds.first { it.op == Operation.SET }.value)
            assertEquals(Operation.READY, connectCmds.last().op)

            val actionCmds = vm.dispatch("""{"kind":"action","id":"eq.set","token":"t1","params":{"code":5}}""".encodeToByteArray())
            assertEquals(listOf("aa06", "bb01"), actionCmds.filter { it.op == Operation.SEND }.map { it.value })
            assertEquals("ok", actionCmds.last { it.op == Operation.RESULT }.type)

            val swallowCmds = vm.dispatch("""{"kind":"bytes","channel":"default","hex":"cc01"}""".encodeToByteArray())
            assertEquals("intercepted", swallowCmds.single().key)

            val forwardCmds = vm.dispatch("""{"kind":"bytes","channel":"default","hex":"0114"}""".encodeToByteArray())
            assertEquals("30", forwardCmds.single().value)
        }
    }

    @Test fun sharedTrustDomain_isolatesOomBetweenSiblingSessions() = runBlocking {
        val factory = IsolatedDriverFactory(InstrumentationRegistry.getInstrumentation().targetContext)
        val domain = DriverTrustDomain.BuiltInOrShared("test.shared")
        factory.open(domain).use { healthy ->
            healthy.load(
                """
                let n = 0;
                btremix.transport.onBytes("d", b => { btremix.state.set("n", ++n); });
                btremix.runtime.markReady();
                """.trimIndent().encodeToByteArray(),
            )
            factory.open(domain).use { doomed ->
                val err = runCatching { doomed.load("new Uint8Array(8000000)".encodeToByteArray()) }.exceptionOrNull()
                assertEquals("driver.oom", (err as DriverFailure).code)
            }
            val cmds = healthy.dispatch(DriverEventWire.encode(DriverBinaryEvent(DriverEventKind.BYTES, channel = "d", payload = byteArrayOf(1))))
            assertEquals("1", cmds.single().value)
        }
    }
}
