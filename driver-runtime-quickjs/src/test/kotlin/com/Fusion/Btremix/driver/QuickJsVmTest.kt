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
}
