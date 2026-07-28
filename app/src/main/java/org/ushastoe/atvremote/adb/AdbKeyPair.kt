package org.ushastoe.atvremote.adb

import android.content.Context
import android.util.Base64
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher

/**
 * The RSA identity the box uses to recognise this phone.
 *
 * Only needed when the device has `ro.adb.secure` enabled. Generated once and kept, so a
 * device that has authorised us stays authorised.
 */
class AdbKeyPair(context: Context) {

    private val file = File(context.filesDir, "adb_key.pk8")

    private val privateKey: RSAPrivateKey by lazy {
        val factory = KeyFactory.getInstance("RSA")
        val encoded = if (file.exists()) {
            file.readBytes()
        } else {
            val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(KEY_SIZE) }
            generator.generateKeyPair().private.encoded.also { file.writeBytes(it) }
        }
        factory.generatePrivate(PKCS8EncodedKeySpec(encoded)) as RSAPrivateKey
    }

    private val publicKey: RSAPublicKey by lazy {
        KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(privateKey.modulus, EXPONENT)) as RSAPublicKey
    }

    /**
     * The token is a bare SHA-1 digest, so the ASN.1 DigestInfo header has to be prepended
     * by hand before the PKCS#1 signature.
     */
    fun sign(token: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        return cipher.doFinal(SHA1_DIGEST_INFO + token)
    }

    /**
     * ADB wants the public key as its own packed struct, not as DER: modulus word count,
     * a Montgomery constant, the modulus and R² little-endian, then the exponent.
     */
    fun adbPublicKey(): ByteArray {
        val modulus = publicKey.modulus
        val wordCount = KEY_SIZE / 32
        val radix = BigInteger.ONE.shiftLeft(32)
        val n0inv = radix.subtract(modulus.mod(radix).modInverse(radix)).toLong().toInt()
        val rr = BigInteger.ONE.shiftLeft(KEY_SIZE * 2).mod(modulus)

        val packed = java.nio.ByteBuffer
            .allocate(4 + 4 + MODULUS_BYTES + MODULUS_BYTES + 4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        packed.putInt(wordCount)
        packed.putInt(n0inv)
        packed.put(littleEndian(modulus, MODULUS_BYTES))
        packed.put(littleEndian(rr, MODULUS_BYTES))
        packed.putInt(EXPONENT.toInt())

        val encoded = Base64.encodeToString(packed.array(), Base64.NO_WRAP)
        return AdbProtocol.cstring("$encoded $USER_HOST")
    }

    private fun littleEndian(value: BigInteger, size: Int): ByteArray {
        val bigEndian = value.toByteArray()
        // toByteArray() may carry a leading zero sign byte, or be shorter than the field.
        val magnitude = if (bigEndian.size > size) {
            bigEndian.copyOfRange(bigEndian.size - size, bigEndian.size)
        } else {
            bigEndian
        }
        val out = ByteArray(size)
        for (i in magnitude.indices) {
            out[magnitude.size - 1 - i] = magnitude[i]
        }
        return out
    }

    private companion object {
        const val KEY_SIZE = 2048
        const val MODULUS_BYTES = KEY_SIZE / 8
        const val USER_HOST = "atvremote@android"
        val EXPONENT: BigInteger = BigInteger.valueOf(65537)

        /** ASN.1 DigestInfo prefix for SHA-1. */
        val SHA1_DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )
    }
}
