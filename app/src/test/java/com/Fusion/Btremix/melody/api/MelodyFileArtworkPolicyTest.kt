package com.Fusion.Btremix.melody.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyFileArtworkPolicyTest {

    @Test
    fun sha256Hex8IsDeterministicAndEightLowercaseHexChars() {
        val sample = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val first = MelodyFileArtworkPolicy.sha256Hex8(sample)
        val second = MelodyFileArtworkPolicy.sha256Hex8(sample)
        assertEquals(first, second)
        assertEquals(8, first.length)
        assertTrue(Regex("""^[0-9a-f]{8}$""").matches(first))
    }

    @Test
    fun fileNamingAndValidationRejectMismatchesAndTraversal() {
        val mac = "aa:bb:cc:dd:ee:ff"
        val hash = "1A2B3C4D"
        assertEquals("btremix_icon_AABBCCDDEEFF_", MelodyFileArtworkPolicy.filePrefixForMac(mac))

        val name = MelodyFileArtworkPolicy.fileName(mac, hash)
        assertEquals("btremix_icon_AABBCCDDEEFF_1a2b3c4d.png", name)
        assertTrue(MelodyFileArtworkPolicy.isManagedExportFileName(name, mac))
        assertTrue(MelodyFileArtworkPolicy.isManagedExportFileName(name, "AA:BB:CC:DD:EE:FF"))

        assertFalse(MelodyFileArtworkPolicy.isManagedExportFileName(name, "11:22:33:44:55:66"))
        assertFalse(MelodyFileArtworkPolicy.isManagedExportFileName("btremix_icon_AABBCCDDEEFF_1a2b3c4d.webp", mac))
        assertFalse(MelodyFileArtworkPolicy.isManagedExportFileName("btremix_icon_AABBCCDDEEFF_1a2b.png", mac))
        assertFalse(MelodyFileArtworkPolicy.isManagedExportFileName("btremix_icon_AABBCCDDEEFF_1a2b3c4d99.png", mac))
        assertFalse(MelodyFileArtworkPolicy.isManagedExportFileName("../btremix_icon_AABBCCDDEEFF_1a2b3c4d.png", mac))
        assertFalse(MelodyFileArtworkPolicy.isManagedExportFileName("btremix_icon_AABBCCDDEEFF_..1a2b3c.png", mac))
        assertFalse(MelodyFileArtworkPolicy.isManagedExportFileName(name, "not-a-mac"))

        assertEquals("1a2b3c4d", MelodyFileArtworkPolicy.hash8OfManagedExportFileName(name, mac))
        assertEquals(null, MelodyFileArtworkPolicy.hash8OfManagedExportFileName(name, "11:22:33:44:55:66"))
        assertEquals(null, MelodyFileArtworkPolicy.hash8OfManagedExportFileName("../$name", mac))
    }

    @Test
    fun controlDirNamingAndConfigJsonEnforceStrictValidation() {
        val mac = "aa:bb:cc:dd:ee:ff"
        val hash = "1A2B3C4D"
        assertEquals("btremix_control_AABBCCDDEEFF_", MelodyFileArtworkPolicy.controlDirPrefixForMac(mac))

        val dirName = MelodyFileArtworkPolicy.controlDirName(mac, hash)
        assertEquals("btremix_control_AABBCCDDEEFF_1a2b3c4d", dirName)
        assertTrue(MelodyFileArtworkPolicy.isManagedControlDirName(dirName, mac))
        assertTrue(MelodyFileArtworkPolicy.isManagedControlDirName(dirName, "AA:BB:CC:DD:EE:FF"))

        assertFalse(MelodyFileArtworkPolicy.isManagedControlDirName(dirName, "11:22:33:44:55:66"))
        assertFalse(MelodyFileArtworkPolicy.isManagedControlDirName("btremix_control_AABBCCDDEEFF_1a2b", mac))
        assertFalse(MelodyFileArtworkPolicy.isManagedControlDirName("btremix_control_AABBCCDDEEFF_1a2b3c4d.png", mac))
        assertFalse(MelodyFileArtworkPolicy.isManagedControlDirName("../$dirName", mac))
        assertFalse(MelodyFileArtworkPolicy.isManagedControlDirName("btremix_control_AABBCCDDEEFF_..1a2b3c", mac))
        assertFalse(MelodyFileArtworkPolicy.isManagedControlDirName(dirName, "not-a-mac"))

        val json = MelodyFileArtworkPolicy.buildControlConfigJson()
        val expected = """{"detailImageRes":{"path":"icon.png"},"boxImageRes":{"path":"icon.png"},"capsuleImageRes":{"path":"icon.png"},"leftImageRes":{"path":"icon.png"},"rightImageRes":{"path":"icon.png"}}"""
        assertEquals(expected, json)
        assertEquals(expected, MelodyFileArtworkPolicy.buildControlConfigJson("../evil.png"))
        assertEquals(expected, MelodyFileArtworkPolicy.buildControlConfigJson("""a"b.png"""))
        assertEquals(
            expected.replace("icon.png", "custom.png"),
            MelodyFileArtworkPolicy.buildControlConfigJson("custom.png"),
        )
    }

    @Test
    fun buildFallbackFileProviderUriUsesExpectedAuthorityAndSubdir() {
        val uri = MelodyFileArtworkPolicy.buildFallbackFileProviderUri(
            "com.oplus.melody",
            "btremix_icon_143FA6025FB0_deadbeef.png",
        )
        assertEquals(
            "content://com.oplus.melody.fileProvider/android_asset_export/btremix_icon_143FA6025FB0_deadbeef.png",
            uri,
        )
    }

    @Test
    fun shouldReplaceIconUrlHandlesEmptyFallbackSameAndBlankTarget() {
        val target = "content://com.oplus.melody.fileProvider/android_asset_export/btremix_icon_143FA6025FB0_12345678.png"
        val older = "content://com.oplus.melody.fileProvider/android_asset_export/btremix_icon_143FA6025FB0_00000000.png"
        val fallback = "content://com.oplus.melody.fileProvider/android_asset_export/melody_ui_img_capsule.webp"

        assertTrue(MelodyFileArtworkPolicy.shouldReplaceIconUrl(null, target))
        assertTrue(MelodyFileArtworkPolicy.shouldReplaceIconUrl("", target))
        assertTrue(MelodyFileArtworkPolicy.shouldReplaceIconUrl(fallback, target))
        assertTrue(MelodyFileArtworkPolicy.shouldReplaceIconUrl(older, target))

        assertFalse(MelodyFileArtworkPolicy.shouldReplaceIconUrl(target, target))
        assertFalse(MelodyFileArtworkPolicy.shouldReplaceIconUrl(fallback, ""))
        assertFalse(MelodyFileArtworkPolicy.shouldReplaceIconUrl(fallback, "   "))
    }

    @Test
    fun grantPackagesContainSystemSurfaces() {
        val packages = MelodyFileArtworkPolicy.GRANT_PACKAGES
        assertTrue("com.heytap.mydevices" in packages)
        assertTrue("com.android.launcher" in packages)
        assertTrue("com.coloros.assistantscreen" in packages)
        assertTrue("com.android.systemui" in packages)
    }
}
