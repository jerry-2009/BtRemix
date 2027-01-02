package com.Fusion.Btremix.melody.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MelodyStateMirrorCodecTest {

    @Test
    fun roundTrip_emptySnapshot() {
        val original = MirrorSnapshot(diagnosticsEnabled = false, generation = 1L, devices = emptyList())
        val decoded = MelodyStateMirrorCodec.decode(MelodyStateMirrorCodec.encode(original))
        assertEquals(MelodyStateMirrorCodec.SCHEMA_VERSION, decoded.schemaVersion)
        assertFalse(decoded.diagnosticsEnabled)
        assertEquals(1L, decoded.generation)
        assertTrue(decoded.devices.isEmpty())
    }

    @Test
    fun roundTrip_multiDeviceWithAllWireValueTypesAndUtf8() {
        val states = linkedMapOf<String, WireValue>(
            "bool" to WireValue.Bool(true),
            "int" to WireValue.Int32(-42),
            "long" to WireValue.Int64(9_876_543_210L),
            "float" to WireValue.Float32(1.5f),
            "double" to WireValue.Float64(3.1415926535),
            "text" to WireValue.Text("降噪模式 🎧"),
            "bytes" to WireValue.Bytes(byteArrayOf(0x00, 0x7F, 0x80.toByte(), 0xFF.toByte())),
            "items" to WireValue.Items(listOf(WireValue.Int32(1), WireValue.Text("a"))),
            "fields" to WireValue.Fields(mapOf("nested" to WireValue.Bool(false))),
        )
        val original = MirrorSnapshot(
            diagnosticsEnabled = true,
            generation = 42L,
            devices = listOf(
                MirrorDeviceEntry(
                    mac = "aa:bb:cc:dd:ee:01",
                    support = MirrorSupportInfo(
                        mac = "AA:BB:CC:DD:EE:01",
                        managed = true,
                        name = "Test Buds",
                        brand = "Fusion",
                        productId = "123456",
                        productType = 2,
                        uuid = "00001101-0000-1000-8000-00805F9B34FB",
                        supportSpp = true,
                    ),
                    projectionJson = """{"version":5,"whitelist":{}}""",
                    lifecycle = MelodyLifecycleWire.READY,
                    iconRevision = 999L,
                    states = states,
                ),
                MirrorDeviceEntry(
                    mac = "AA:BB:CC:DD:EE:02",
                    support = null,
                    projectionJson = null,
                    lifecycle = MelodyLifecycleWire.ERROR,
                    iconRevision = 0L,
                    states = emptyMap(),
                ),
            ),
        )
        val encoded = MelodyStateMirrorCodec.encode(original)
        val decoded = MelodyStateMirrorCodec.decode(encoded)
        assertTrue(decoded.diagnosticsEnabled)
        assertEquals(42L, decoded.generation)
        assertEquals(2, decoded.devices.size)

        val d1 = decoded.devices[0]
        assertEquals("AA:BB:CC:DD:EE:01", d1.mac)
        assertEquals("Test Buds", d1.support?.name)
        assertEquals(MelodyLifecycleWire.READY, d1.lifecycle)
        assertEquals(999L, d1.iconRevision)
        assertEquals(original.devices[0].states, d1.states)

        val d2 = decoded.devices[1]
        assertNull(d2.support)
        assertNull(d2.projectionJson)
        assertEquals(MelodyLifecycleWire.ERROR, d2.lifecycle)
        assertTrue(d2.states.isEmpty())
    }

    @Test
    fun roundTrip_allLifecycleStates() {
        val states = listOf(
            MelodyLifecycleWire.CREATED,
            MelodyLifecycleWire.DISCOVERED,
            MelodyLifecycleWire.CONNECTING,
            MelodyLifecycleWire.CONNECTED,
            MelodyLifecycleWire.INITIALIZING,
            MelodyLifecycleWire.READY,
            MelodyLifecycleWire.REFRESHING_STATE,
            MelodyLifecycleWire.DISCONNECTING,
            MelodyLifecycleWire.DISCONNECTED,
            MelodyLifecycleWire.ERROR,
        )
        val devices = states.mapIndexed { i, state ->
            MirrorDeviceEntry("00:00:00:00:00:${i.toString(16).padStart(2, '0')}", null, null, state, i.toLong(), emptyMap())
        }
        val decoded = MelodyStateMirrorCodec.decode(
            MelodyStateMirrorCodec.encode(MirrorSnapshot(diagnosticsEnabled = false, generation = 7L, devices = devices)),
        )
        assertEquals(states, decoded.devices.map { it.lifecycle })
    }

    @Test(expected = IllegalArgumentException::class)
    fun decode_rejectsWrongMagic() {
        val bytes = MelodyStateMirrorCodec.encode(MirrorSnapshot(diagnosticsEnabled = false, generation = 1L, devices = emptyList()))
        bytes[0] = 'X'.code.toByte()
        MelodyStateMirrorCodec.decode(bytes)
    }

    @Test(expected = IllegalArgumentException::class)
    fun decode_rejectsUnsupportedSchemaVersion() {
        val bytes = MelodyStateMirrorCodec.encode(MirrorSnapshot(diagnosticsEnabled = false, generation = 1L, devices = emptyList()))
        ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).putShort(4, 99)
        MelodyStateMirrorCodec.decode(bytes)
    }

    @Test(expected = IllegalArgumentException::class)
    fun decode_rejectsTruncatedHeader() {
        MelodyStateMirrorCodec.decode(ByteArray(10))
    }

    @Test(expected = IllegalArgumentException::class)
    fun decode_rejectsTruncatedPayload() {
        val bytes = MelodyStateMirrorCodec.encode(
            MirrorSnapshot(
                diagnosticsEnabled = false,
                generation = 1L,
                devices = listOf(MirrorDeviceEntry("AA:BB:CC:DD:EE:FF", null, "{}", MelodyLifecycleWire.READY, 0L, emptyMap())),
            ),
        )
        MelodyStateMirrorCodec.decode(bytes.copyOf(bytes.size - 2))
    }

    @Test(expected = IllegalArgumentException::class)
    fun decode_rejectsDeviceCountAboveCap() {
        val bytes = ByteArray(MelodyStateMirrorCodec.HEADER_BYTES)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buf.put("BTM2".toByteArray())
        buf.putShort(MelodyStateMirrorCodec.SCHEMA_VERSION.toShort())
        buf.putShort(0)
        buf.putLong(1L)
        buf.putInt(MelodyStateMirrorCodec.MAX_DEVICES + 1)
        buf.putInt(0)
        MelodyStateMirrorCodec.decode(bytes)
    }

    @Test(expected = IllegalArgumentException::class)
    fun decode_rejectsTrailingGarbage() {
        val bytes = MelodyStateMirrorCodec.encode(MirrorSnapshot(diagnosticsEnabled = false, generation = 1L, devices = emptyList()))
        MelodyStateMirrorCodec.decode(bytes + byteArrayOf(0x01))
    }

    @Test
    fun encode_trimsOversizedDiagnosticStatesToFitCap() {
        val hugeDiag = WireValue.Bytes(ByteArray(MelodyStateMirrorCodec.MAX_MIRROR_BYTES + 1024))
        val snapshot = MirrorSnapshot(
            diagnosticsEnabled = true,
            generation = 5L,
            devices = listOf(
                MirrorDeviceEntry(
                    mac = "AA:BB:CC:DD:EE:FF",
                    support = null,
                    projectionJson = null,
                    lifecycle = MelodyLifecycleWire.READY,
                    iconRevision = 1L,
                    states = mapOf(
                        "diag_dump" to hugeDiag,
                        "battery.left" to WireValue.Int32(80),
                    ),
                ),
            ),
        )
        val encoded = MelodyStateMirrorCodec.encode(snapshot)
        assertTrue(encoded.size <= MelodyStateMirrorCodec.MAX_MIRROR_BYTES)
        val decoded = MelodyStateMirrorCodec.decode(encoded)
        assertEquals(WireValue.Int32(80), decoded.devices.single().states["battery.left"])
        assertNull(decoded.devices.single().states["diag_dump"])
    }
}
