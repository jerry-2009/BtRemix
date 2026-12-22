package com.Fusion.Btremix.fluidcloud

import org.junit.Assert.*
import org.junit.Test
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol as P
import com.Fusion.Btremix.melody.hook.fluidcloud.MyDevicesCapsuleDispatcher

@Suppress("UNUSED_PARAMETER")
class MyDevicesCapsuleDispatcherTest {
    class Context
    class Icon(val context: Context)
    class Helper(val icon: Icon, val flag: Boolean) {
        var b = 123L
        var shows = 0
        var fail = false
        fun f(mac: String, model: String, name: String, battery: IntArray, x: Boolean, y: Boolean) {
            check(b == 0L && !fail)
            shows++
        }
        fun b(mac: String, model: String, name: String, battery: IntArray, x: Boolean) = name
    }
    object Action {
        var json = ""
        fun updateCapsule(value: String) {
            check(value != "fail")
            json = value
        }
    }

    @Test fun injectsDependenciesAndFallsBackBothWays() {
        val context = Context()
        val dispatcher = MyDevicesCapsuleDispatcher(Helper::class.java, Icon::class.java, { Action::class.java }, context)
        fun send(mode: Int, name: String) = assertTrue(dispatcher.dispatch(mode, "mac", "model", name, IntArray(6)))
        send(P.MODE_SHOW, "first")
        val helper = dispatcher.captured as Helper
        assertSame(context, helper.icon.context)
        assertFalse(helper.flag)
        assertEquals(1, helper.shows)
        send(P.MODE_UPDATE, "second")
        assertEquals("second", Action.json)
        send(P.MODE_UPDATE, "fail")
        assertEquals(2, helper.shows)
        helper.fail = true
        send(P.MODE_SHOW, "fallback")
        assertEquals("fallback", Action.json)
    }
}
