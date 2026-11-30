package com.vidgrab.app

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Pure helper (no Android classes): salted PBKDF2 hash of the app-lock PIN or password. The PIN itself is never stored. */
object PinHash {
    private const val ITERATIONS = 120_000

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun newSalt(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.let { hex(it) }

    fun hash(pin: String, saltHex: String): String {
        val spec = PBEKeySpec(pin.toCharArray(), unhex(saltHex), ITERATIONS, 256)
        return hex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
    }

    fun matches(pin: String, saltHex: String, expectedHex: String): Boolean =
        saltHex.isNotEmpty() && expectedHex.isNotEmpty() &&
            MessageDigest.isEqual(hash(pin, saltHex).toByteArray(), expectedHex.toByteArray())
}
