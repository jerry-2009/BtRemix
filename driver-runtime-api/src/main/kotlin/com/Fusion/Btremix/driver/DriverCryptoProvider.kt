package com.Fusion.Btremix.driver

import com.Fusion.Btremix.protocol.api.Crc8
import com.Fusion.Btremix.protocol.api.Crc16
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Fixed allowlist. No caller-supplied algorithm, provider, alias or transformation names. */
fun interface DriverCryptoProvider {
    fun compute(operation: String, data: String, key: String, options: String): String

    /** Zero-hex binary crypto path. Defaults to hex delegation for custom providers. */
    fun computeBinary(operation: String, data: ByteArray, key: ByteArray, options: String): ByteArray {
        val dataArg = if (operation == "randomBytes") options else data.toHexString()
        val res = compute(operation, dataArg, key.toHexString(), options)
        return if (operation.startsWith("crc")) res.encodeToByteArray() else res.hexToByteArray()
    }
}

class StandardDriverCrypto : DriverCryptoProvider {
    private val random = SecureRandom()

    override fun compute(operation: String, data: String, key: String, options: String): String {
        if (operation == "randomBytes") {
            val length = data.toInt()
            require(length in 0..DriverLimits.RANDOM_BYTES)
            return ByteArray(length).also(random::nextBytes).toHexString()
        }
        val input = data.hexToByteArray()
        val keyBytes = if (key.isEmpty()) ByteArray(0) else key.hexToByteArray()
        val output = computeBinaryInternal(operation, input, keyBytes, options)
        return if (operation.startsWith("crc")) output.decodeToString() else output.toHexString()
    }

    override fun computeBinary(operation: String, data: ByteArray, key: ByteArray, options: String): ByteArray {
        if (operation == "randomBytes") {
            val length = options.toInt()
            require(length in 0..DriverLimits.RANDOM_BYTES)
            return ByteArray(length).also(random::nextBytes)
        }
        return computeBinaryInternal(operation, data, key, options)
    }

    private fun computeBinaryInternal(operation: String, input: ByteArray, key: ByteArray, options: String): ByteArray =
        when (operation) {
            "sha256" -> MessageDigest.getInstance("SHA-256").digest(input)
            "hmacSha256" -> Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(input)
            }
            "crc32" -> CRC32().apply { update(input) }.value.toString().encodeToByteArray()
            "crc8", "crc16" -> {
                val (poly, init, xor, reflect) = options.split(',').map(String::toInt)
                val max = if (operation == "crc8") 255 else 65535
                require(poly in 1..max && init in 0..max && xor in 0..max && reflect in 0..1)
                val reverse = reflect == 1
                val crc = if (operation == "crc8") Crc8(poly, init, xor, reverse, reverse)
                else Crc16(poly, init, xor, reverse, reverse)
                crc.calculate(input).toString().encodeToByteArray()
            }
            "aesEcbEncrypt", "aesEcbDecrypt", "aesCbcEncrypt", "aesCbcDecrypt" -> {
                val cbc = operation.startsWith("aesCbc")
                val mode = if (operation.endsWith("Encrypt")) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
                val padding = if (options.startsWith("1")) "PKCS5Padding" else "NoPadding"
                val secret = SecretKeySpec(key, "AES")
                val cipher = Cipher.getInstance("AES/${if (cbc) "CBC" else "ECB"}/$padding")
                if (cbc) cipher.init(mode, secret, IvParameterSpec(options.drop(1).hexToByteArray()))
                else cipher.init(mode, secret)
                cipher.doFinal(input)
            }
            else -> throw IllegalArgumentException("unknown crypto operation")
        }
}
