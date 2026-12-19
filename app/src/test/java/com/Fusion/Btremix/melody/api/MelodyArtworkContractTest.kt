package com.Fusion.Btremix.melody.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyArtworkContractTest {

    @Test
    fun buildAndParseUri_roundTripsNormalizedMac() {
        val uri = MelodyArtworkContract.buildUriString("aa:bb:cc:dd:ee:ff")
        assertEquals("content://com.Fusion.Btremix.melody.artwork/device/AABBCCDDEEFF", uri)
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            MelodyArtworkContract.parseDeviceMac(listOf("device", "aabbccddeeff")),
        )
    }

    @Test
    fun parseDeviceMac_blocksTraversalAndMalformedSegments() {
        assertNull(MelodyArtworkContract.parseDeviceMac(null))
        assertNull(MelodyArtworkContract.parseDeviceMac(listOf("device")))
        assertNull(MelodyArtworkContract.parseDeviceMac(listOf("device", "../secret")))
        assertNull(MelodyArtworkContract.parseDeviceMac(listOf("device", "AABBCCDDEEFF", "extra")))
        assertNull(MelodyArtworkContract.parseDeviceMac(listOf("other", "AABBCCDDEEFF")))
        assertNull(MelodyArtworkContract.parseDeviceMac(listOf("device", "AABBCCDDEEFG")))
    }

    @Test
    fun isValidPng_checksMagicAndSizeLimit() {
        val valid = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01)
        assertTrue(MelodyArtworkContract.isValidPng(valid))
        assertFalse(MelodyArtworkContract.isValidPng(null))
        assertFalse(MelodyArtworkContract.isValidPng(byteArrayOf(0x89.toByte(), 0x50, 0x4E)))
        assertFalse(MelodyArtworkContract.isValidPng(ByteArray(16) { 0x42 }))
        val oversized = ByteArray(MelodyArtworkContract.MAX_ICON_BYTES + 1).also {
            System.arraycopy(valid, 0, it, 0, 8)
        }
        assertFalse(MelodyArtworkContract.isValidPng(oversized))
    }

    @Test
    fun policyOf_defaultsHasIconFalseAndReadsTrueWhenPresent() {
        val legacyEnvelope = """{"version":5,"definition":{"productType":1,"suppressTransport":true}}"""
        assertFalse(MelodyProviderMerge.policyOf(legacyEnvelope).hasIcon)

        val iconEnvelope = """{"version":5,"definition":{"productType":1,"suppressTransport":true,"hasIcon":true}}"""
        assertTrue(MelodyProviderMerge.policyOf(iconEnvelope).hasIcon)
    }
}
