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
                assertEquals("driver.fault", withTimeout(5000) { other.failures.first() }.code)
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
}
