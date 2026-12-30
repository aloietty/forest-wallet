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
 *   derived from the wallet password.
 *
 * ## Key-derivation schemes
 *
 * **v1 (legacy, pre-fix)** used ONE derivation for both purposes:
 * `key = PBKDF2(password, salt)`. The stored password hash was therefore
 * byte-identical to the AES key that encrypted the secrets, so anyone holding
 * the stored row (salt + hash + encrypted blob) could decrypt the secrets
 * without knowing the password. It is supported for reading only.
 *
 * **v2 (current)** domain-separates the two derivations with distinct salt
 * prefixes, so the stored verification hash is NOT the encryption key:
 * - verification: `PBKDF2(password, "wallet-crypto/verify" || salt)`
 * - encryption:   `PBKDF2(password, "wallet-crypto/enc"    || salt)`
 *
 * v2 values are marked with a `v2:` prefix; legacy v1 values are recognized
 * by its absence (`plain:` marks the explicit no-password choice).
 */
object WalletCrypto {
    private const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val PLAIN_PREFIX = "plain:"
    private const val V2_PREFIX = "v2:"
    private const val DOMAIN_VERIFY = "wallet-crypto/verify"
    private const val DOMAIN_ENC = "wallet-crypto/enc"

    fun newSaltB64(): String {
        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)
        return Base64.getEncoder().encodeToString(salt)
    }

    private fun deriveKey(password: String, saltB64: String, domain: String?): ByteArray {
        val salt = Base64.getDecoder().decode(saltB64)
        val domainSalt = if (domain != null) domain.toByteArray(Charsets.UTF_8) + salt else salt
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, domainSalt, PBKDF2_ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun deriveVerifyHash(password: String, saltB64: String): ByteArray =
        deriveKey(password, saltB64, DOMAIN_VERIFY)

    private fun deriveEncKey(password: String, saltB64: String): ByteArray =
        deriveKey(password, saltB64, DOMAIN_ENC)

    /** v1 legacy key, read-only for existing data. */
    private fun deriveLegacyKey(password: String, saltB64: String): ByteArray =
        deriveKey(password, saltB64, null)

    /** New password hashes use a domain-separated v2 verifier. */
    fun hashPassword(password: String, saltB64: String): String =
        V2_PREFIX + Base64.getEncoder().encodeToString(deriveVerifyHash(password, saltB64))

    /** Constant-time password verification; accepts v2 and legacy v1 hashes. */
    fun verifyPassword(password: String, saltB64: String, hashB64: String): Boolean = try {
        val expected = Base64.getDecoder().decode(stripV2(hashB64))
        val actual = if (hashB64.startsWith(V2_PREFIX)) {
            deriveVerifyHash(password, saltB64)
        } else {
            deriveLegacyKey(password, saltB64)
        }
        MessageDigest.isEqual(actual, expected)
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
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(deriveEncKey(password, saltB64), "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return V2_PREFIX + Base64.getEncoder().encodeToString(iv + ct)
    }

    /** Decrypts [blobB64]; throws on wrong password or tampered data. */
    fun decrypt(blobB64: String, password: String, saltB64: String): String {
        if (blobB64.startsWith(PLAIN_PREFIX)) {
            if (password.isNotEmpty()) {
                throw IllegalArgumentException("this secret is stored WITHOUT a passphrase - clear the passphrase field")
            }
            return String(Base64.getDecoder().decode(blobB64.removePrefix(PLAIN_PREFIX)), Charsets.UTF_8)
        }
        val isV2 = blobB64.startsWith(V2_PREFIX)
        val all = Base64.getDecoder().decode(stripV2(blobB64))
        require(all.size > IV_BYTES) { "corrupted encrypted blob" }
        val key = if (isV2) deriveEncKey(password, saltB64) else deriveLegacyKey(password, saltB64)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, all.copyOfRange(0, IV_BYTES)),
        )
        return String(cipher.doFinal(all.copyOfRange(IV_BYTES, all.size)), Charsets.UTF_8)
    }

    fun isLegacy(value: String?): Boolean =
        value != null && !value.startsWith(V2_PREFIX) && !value.startsWith(PLAIN_PREFIX)

    fun needsUpgrade(passwordHash: String?, vararg encryptedFields: String?): Boolean =
        isLegacy(passwordHash) || encryptedFields.any { isLegacy(it) }

    private fun stripV2(value: String): String =
        if (value.startsWith(V2_PREFIX)) value.removePrefix(V2_PREFIX) else value
}
