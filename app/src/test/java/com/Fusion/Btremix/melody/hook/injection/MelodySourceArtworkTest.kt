package com.Fusion.Btremix.melody.hook.injection

import com.Fusion.Btremix.melody.api.MelodyWhitelistIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodySourceArtworkTest {

    private fun identity(mac: String, hexId: String, decimalId: String, name: String = "TestBuds") =
        MelodyWhitelistIdentity(
            mac = mac,
            name = name,
            hexId = hexId,
            decimalId = decimalId,
            type = "T1",
            uuid = null,
            supportSpp = false,
            whitelistJson = "{}",
        )

    @Test
    fun matchesProductIdHandlesHexPrefixDecimalAndBlank() {
        val id = identity("14:3F:A6:02:5F:B0", "000CE0", "3296")

        assertTrue(MelodySourceArtworkMatcher.matchesProductId(id, "000CE0"))
        assertTrue(MelodySourceArtworkMatcher.matchesProductId(id, "000ce0"))
        assertTrue(MelodySourceArtworkMatcher.matchesProductId(id, "0x000ce0"))
        assertTrue(MelodySourceArtworkMatcher.matchesProductId(id, "0X000CE0"))
        assertTrue(MelodySourceArtworkMatcher.matchesProductId(id, " 3296 "))
        assertTrue(MelodySourceArtworkMatcher.matchesProductId(id, "ce0"))

        assertFalse(MelodySourceArtworkMatcher.matchesProductId(id, "000CE1"))
        assertFalse(MelodySourceArtworkMatcher.matchesProductId(id, "9999"))
        assertFalse(MelodySourceArtworkMatcher.matchesProductId(id, ""))
        assertFalse(MelodySourceArtworkMatcher.matchesProductId(id, "   "))
        assertFalse(MelodySourceArtworkMatcher.matchesProductId(id, null))
    }

    @Test
    fun resolveUniqueManagedMacFailsOpenOnMissAndAmbiguity() {
        val first = "14:3f:a6:02:5f:b0" to identity("14:3F:A6:02:5F:B0", "000CE0", "3296")
        val second = "aa:bb:cc:dd:ee:ff" to identity("AA:BB:CC:DD:EE:FF", "000CE1", "3297")
        val duplicatePid = "11:22:33:44:55:66" to identity("11:22:33:44:55:66", "000CE0", "3296")

        assertEquals(
            "14:3F:A6:02:5F:B0",
            MelodySourceArtworkMatcher.resolveUniqueManagedMac(listOf(first, second), "3296"),
        )
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            MelodySourceArtworkMatcher.resolveUniqueManagedMac(listOf(first, second), "0x000ce1"),
        )
        // Same normalized MAC appearing twice is still a single unambiguous device.
        assertEquals(
            "14:3F:A6:02:5F:B0",
            MelodySourceArtworkMatcher.resolveUniqueManagedMac(listOf(first, first.copy(first = "14:3F:A6:02:5F:B0")), "000CE0"),
        )
        assertNull(MelodySourceArtworkMatcher.resolveUniqueManagedMac(listOf(first, second), "009999"))
        assertNull(MelodySourceArtworkMatcher.resolveUniqueManagedMac(listOf(first, duplicatePid), "3296"))
        assertNull(MelodySourceArtworkMatcher.resolveUniqueManagedMac(listOf(first), null))
    }

    @Test
    fun hasOfficialMediaChecksPicWebpAndModelGetters() {
        val getPic = DetailSourceStandIn::class.java.getDeclaredMethod("getPicFilePath")
        val getWebp = DetailSourceStandIn::class.java.getDeclaredMethod("getWebpFilePath")
        val getModel = DetailSourceStandIn::class.java.getDeclaredMethod("getModelFilePath")

        assertFalse(MelodySourceArtworkMatcher.hasOfficialMedia(null, getPic, getWebp, getModel))
        assertFalse(MelodySourceArtworkMatcher.hasOfficialMedia(DetailSourceStandIn(), getPic, getWebp, getModel))
        assertFalse(
            MelodySourceArtworkMatcher.hasOfficialMedia(
                DetailSourceStandIn().apply { setPicFilePath("   ") },
                getPic,
                getWebp,
                getModel,
            ),
        )
        assertTrue(
            MelodySourceArtworkMatcher.hasOfficialMedia(
                DetailSourceStandIn().apply { setPicFilePath("/data/a.png") },
                getPic,
                getWebp,
                getModel,
            ),
        )
        assertTrue(
            MelodySourceArtworkMatcher.hasOfficialMedia(
                DetailSourceStandIn().apply { setWebpFilePath("/data/a.webp") },
                getPic,
                getWebp,
                getModel,
            ),
        )
        assertTrue(
            MelodySourceArtworkMatcher.hasOfficialMedia(
                DetailSourceStandIn().apply { setModelFilePath("/data/a.glb") },
                getPic,
                getWebp,
                getModel,
            ),
        )
    }

    @Test
    fun buildDetailSourceDtoPopulatesExactRequestedFields() {
        val cls = DetailSourceStandIn::class.java
        val dto = MelodySourceArtworkMatcher.buildDetailSourceDto(
            dtoClass = cls,
            setProductId = cls.getDeclaredMethod("setProductId", String::class.java),
            setColorId = cls.getDeclaredMethod("setColorId", Int::class.javaPrimitiveType),
            setPicFilePath = cls.getDeclaredMethod("setPicFilePath", String::class.java),
            productId = "000CE0",
            colorId = 0,
            picFilePath = "/data/user/0/com.oplus.melody/files/android_asset_export/btremix_icon_143FA6025FB0_12345678.png",
        ) as? DetailSourceStandIn

        assertNotNull(dto)
        assertEquals("000CE0", dto!!.getProductId())
        assertEquals(0, dto.getColorId())
        assertEquals(
            "/data/user/0/com.oplus.melody/files/android_asset_export/btremix_icon_143FA6025FB0_12345678.png",
            dto.getPicFilePath(),
        )
        assertNull(dto.getWebpFilePath())
        assertNull(dto.getModelFilePath())
    }

    private class DetailSourceStandIn {
        private var productId: String? = null
        private var colorId: Int = -1
        private var picFilePath: String? = null
        private var webpFilePath: String? = null
        private var modelFilePath: String? = null

        fun getProductId(): String? = productId
        fun setProductId(value: String?) {
            productId = value
        }

        fun getColorId(): Int = colorId
        fun setColorId(value: Int) {
            colorId = value
        }

        fun getPicFilePath(): String? = picFilePath
        fun setPicFilePath(value: String?) {
            picFilePath = value
        }

        fun getWebpFilePath(): String? = webpFilePath
        fun setWebpFilePath(value: String?) {
            webpFilePath = value
        }

        fun getModelFilePath(): String? = modelFilePath
        fun setModelFilePath(value: String?) {
            modelFilePath = value
        }
    }
}
