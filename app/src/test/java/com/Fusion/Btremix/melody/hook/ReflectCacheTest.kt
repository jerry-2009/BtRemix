package com.Fusion.Btremix.melody.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that [Reflect]'s cached method/field/hierarchy lookups preserve exact reflection
 * semantics across repeated invocations, including shadowed fields, coercion, and negative misses.
 */
class ReflectCacheTest {

    private open class BaseSubject {
        @Suppress("unused")
        private var label: String? = "base-label"

        @Suppress("unused")
        private var mac: String? = "AA:BB:CC:DD:EE:FF"

        @Suppress("unused")
        private fun baseOnly(): String = "from-base"
    }

    private class ChildSubject : BaseSubject() {
        @Suppress("unused")
        private var label: String? = null

        @Suppress("unused")
        private var count: Int = 7

        @Suppress("unused")
        private val badge: CharSequence = "Pro"

        @Suppress("unused")
        private fun ping(value: Int): String = "pong-$value"

        @Suppress("unused")
        private fun setFlag(enabled: Boolean) {
            count = if (enabled) 100 else 0
        }
    }

    @Test
    fun noArgMethods_andNegativeLookups_workRepeatedly() {
        val child = ChildSubject()

        assertSame(Reflect.findNoArgMethod(ChildSubject::class.java, "baseOnly"), Reflect.findNoArgMethod(ChildSubject::class.java, "baseOnly"))
        assertEquals("from-base", Reflect.call(child, "baseOnly"))
        assertEquals("from-base", Reflect.call(child, "baseOnly"))
        assertNull(Reflect.findNoArgMethod(ChildSubject::class.java, "missingMethod"))
        assertNull(Reflect.call(child, "missingMethod"))
        assertEquals("pong-42", Reflect.callWithInt(child, "ping", 42))
        assertEquals("pong-42", Reflect.callWithInt(child, "ping", 42))
    }

    @Test
    fun readAndWriteField_handlesShadowedNullAndCoercion() {
        val child = ChildSubject()

        // Child declares `label = null`, so readField falls through to BaseSubject's non-null field.
        assertEquals("base-label", Reflect.readField(child, "label"))
        assertEquals("base-label", Reflect.readField(child, "missing", "label"))
        assertEquals(7, Reflect.readField(child, "count"))

        assertTrue(Reflect.writeField(child, arrayOf("count"), 99L))
        assertEquals(99, Reflect.readField(child, "count"))
        assertFalse(Reflect.writeField(child, arrayOf("nonExistent"), 1))
    }

    @Test
    fun typedAndStringFieldLookups_andSingleArgInvoke_workAcrossCacheHits() {
        val child = ChildSubject()

        assertEquals("AA:BB:CC:DD:EE:FF", Reflect.readStringFieldWhere(child) { it.contains(":") })
        assertNull(Reflect.readStringFieldWhere(child) { it == "nope" })
        assertEquals("Pro", Reflect.readFieldOfType(child, CharSequence::class.java)?.toString())

        assertTrue(Reflect.invokeSingleArg(child, "setFlag", true))
        assertEquals(100, Reflect.readField(child, "count"))
        assertFalse(Reflect.invokeSingleArg(child, "missingSetter", true))
    }
}
