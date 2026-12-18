package com.Fusion.Btremix.driver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverBundleWireTest {
    @Test
    fun roundTrip_withAndWithoutOverlayAndConfig() {
        val simple = DriverLoadBundle(baseSource = "btremix.runtime.markReady();".encodeToByteArray())
        val simpleWire = DriverBundleWire.encode(simple)
        assertTrue(DriverBundleWire.isEncoded(simpleWire))
        val decodedSimple = DriverBundleWire.decode(simpleWire)
        assertEquals(simple, decodedSimple)
        assertNull(decodedSimple.overlaySource)

        val full = DriverLoadBundle(
            baseSource = "const base = 1;".encodeToByteArray(),
            configJson = """{"keyHex":"00112233","nested":{"flag":true}}""".encodeToByteArray(),
            overlaySource = "btremix.action.override('a', async (_, next) => next());".encodeToByteArray(),
        )
        val fullWire = DriverBundleWire.encode(full)
        assertTrue(DriverBundleWire.isEncoded(fullWire))
        assertEquals(full, DriverBundleWire.decode(fullWire))
    }

    @Test
    fun encodeAndDecode_rejectOversizeAndCorruptFrames() {
        assertFalse(DriverBundleWire.isEncoded("btremix.runtime.markReady();".encodeToByteArray()))

        assertThrows(IllegalArgumentException::class.java) {
            DriverBundleWire.encode(DriverLoadBundle(baseSource = ByteArray(DriverLimits.SCRIPT_BYTES + 1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DriverBundleWire.encode(
                DriverLoadBundle(
                    baseSource = byteArrayOf(1),
                    configJson = ByteArray(DriverLimits.CONFIG_BYTES + 1),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            DriverBundleWire.encode(
                DriverLoadBundle(
                    baseSource = byteArrayOf(1),
                    overlaySource = ByteArray(DriverLimits.OVERLAY_BYTES + 1),
                ),
            )
        }

        val valid = DriverBundleWire.encode(
            DriverLoadBundle(baseSource = "x".encodeToByteArray(), overlaySource = "y".encodeToByteArray()),
        )
        assertThrows(IllegalArgumentException::class.java) {
            DriverBundleWire.decode(valid.copyOf(valid.size - 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DriverBundleWire.decode(valid + byteArrayOf(0))
        }
        val badMagic = valid.copyOf().also { it[0] = 'X'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            DriverBundleWire.decode(badMagic)
        }
    }
}
