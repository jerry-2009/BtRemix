package com.Fusion.Btremix.melody.hook.injection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyAncCardMenuInjectionTest {

    private class FakeNoiseInfo {
        private var currentIndex: Int = -1

        fun setCurrentNoiseReductionModeValue(index: Int, open: Boolean) {
            if (open) currentIndex = index
        }

        fun getCurrentNoiseReductionModeIndex(): Int = currentIndex
    }

    private class MissingSetterNoiseInfo

    private class ThrowingSetterNoiseInfo {
        fun setCurrentNoiseReductionModeValue(index: Int, open: Boolean) {
            error("boom $index $open")
        }
    }

    @Test
    fun buildNoiseValue_returnsInstanceWhenVoidSetterSucceeds() {
        val result = MelodyAncCardMenuInjection.buildNoiseValue(FakeNoiseInfo::class.java, 2)

        assertNotNull(result)
        assertTrue(result is FakeNoiseInfo)
        assertEquals(2, (result as FakeNoiseInfo).getCurrentNoiseReductionModeIndex())
    }

    @Test
    fun buildNoiseValue_usesResolvedSetterWhenProvided() {
        val setter = FakeNoiseInfo::class.java.getDeclaredMethod(
            "setCurrentNoiseReductionModeValue",
            Int::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!,
        )
        val result = MelodyAncCardMenuInjection.buildNoiseValue(
            noiseClass = FakeNoiseInfo::class.java,
            index = 5,
            resolvedSetter = setter,
        )

        assertTrue(result is FakeNoiseInfo)
        assertEquals(5, (result as FakeNoiseInfo).getCurrentNoiseReductionModeIndex())
    }

    @Test
    fun buildNoiseValue_failsOpenOnMissingClassSetterOrThrow() {
        assertNull(MelodyAncCardMenuInjection.buildNoiseValue(null, 2))
        assertNull(MelodyAncCardMenuInjection.buildNoiseValue(MissingSetterNoiseInfo::class.java, 2))
        assertNull(MelodyAncCardMenuInjection.buildNoiseValue(ThrowingSetterNoiseInfo::class.java, 2))
    }
}
