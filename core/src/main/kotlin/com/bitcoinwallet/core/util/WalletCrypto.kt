package com.bitcoinwallet.core.util

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password hashing and wallet-file encryption.
 *
 * - Passwords are never stored: only a PBKDF2-HMAC-SHA256 hash with a random salt.
 * - Wallet secrets (mnemonic, xprv) are encrypted with AES-256-GCM under a key
 *   derived from the wallet password, so a stolen wallet file cannot be read.
 */
object WalletCrypto {
    private const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val PLAIN_PREFIX = "plain:"

    fun newSaltB64(): String {
        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)
        return Base64.getEncoder().encodeToString(salt)
    }

    private fun deriveKey(password: String, saltB64: String): ByteArray {
        val salt = Base64.getDecoder().decode(saltB64)
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    /** Salted PBKDF2 hash of a password, base64. */
    fun hashPassword(password: String, saltB64: String): String =
        Base64.getEncoder().encodeToString(deriveKey(password, saltB64))

    /** Constant-time password verification. */
    fun verifyPassword(password: String, saltB64: String, hashB64: String): Boolean = try {
        val expected = Base64.getDecoder().decode(hashB64)
        MessageDigest.isEqual(deriveKey(password, saltB64), expected)
    } catch (e: Exception) {
        false
    }

    /**
     * AES-256-GCM encrypt; returns base64(iv || ciphertext+tag).
     * An EMPTY password is honored as an explicit "no encryption" choice and
     * stores the value in plain sight, marked so decryption cannot mistake it.
     */
    fun encrypt(plain: String, password: String, saltB64: String): String {
        if (password.isEmpty()) {
            return PLAIN_PREFIX + Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))
        }
        val iv = ByteArray(IV_BYTES)
        SecureRandom().nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(deriveKey(password, saltB64), "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv + ct)
    }

    /** Decrypts [blobB64]; throws on wrong password or tampered data. */
    fun decrypt(blobB64: String, password: String, saltB64: String): String {
        if (blobB64.startsWith(PLAIN_PREFIX)) {
            if (password.isNotEmpty()) {
                throw IllegalArgumentException("this secret is stored WITHOUT a passphrase - clear the passphrase field")
            }
            return String(Base64.getDecoder().decode(blobB64.removePrefix(PLAIN_PREFIX)), Charsets.UTF_8)
        }
        val all = Base64.getDecoder().decode(blobB64)
        require(all.size > IV_BYTES) { "corrupted encrypted blob" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(deriveKey(password, saltB64), "AES"),
            GCMParameterSpec(GCM_TAG_BITS, all.copyOfRange(0, IV_BYTES)),
        )
        return String(cipher.doFinal(all.copyOfRange(IV_BYTES, all.size)), Charsets.UTF_8)
    }
}
