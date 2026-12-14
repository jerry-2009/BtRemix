package com.Fusion.Btremix.driver

import org.junit.Assert.*
import org.junit.Test

class DriverCryptoTest {
    private val crypto = StandardDriverCrypto()

    @Test fun knownAnswers_andBounds() {
        val digits = "123456789".encodeToByteArray().toHexString()
        assertEquals("244", crypto.compute("crc8", digits, "", "7,0,0,0"))
        assertEquals("12739", crypto.compute("crc16", digits, "", "4129,0,0,0"))
        assertEquals("3421780262", crypto.compute("crc32", digits, "", ""))
        assertEquals("b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7",
            crypto.compute("hmacSha256", "Hi There".encodeToByteArray().toHexString(), "0b".repeat(20), ""))
        val key = "000102030405060708090a0b0c0d0e0f"
        val plain = "00112233445566778899aabbccddeeff"
        val cipher = "69c4e0d86a7b0430d8cdb78070b4c55a"
        assertEquals(cipher, crypto.compute("aesEcbEncrypt", plain, key, "0"))
        assertEquals(plain, crypto.compute("aesEcbDecrypt", cipher, key, "0"))
        val encrypted = crypto.compute("aesCbcEncrypt", digits, key, "1$key")
        assertEquals(digits, crypto.compute("aesCbcDecrypt", encrypted, key, "1$key"))
        assertEquals(2048, crypto.compute("randomBytes", "1024", "", "").length)
        assertThrows(IllegalArgumentException::class.java) { crypto.compute("randomBytes", "1025", "", "") }
    }
}
