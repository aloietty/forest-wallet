package com.bitcoinwallet.core.util

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password verification and wallet-file encryption.
 *
 * v1 (legacy): one PBKDF2 output was reused for verification and AES encryption.
 * v2: PBKDF2-HMAC-SHA256, 120,000 iterations, with separate verification and
 *     encryption domains. Supported for backward compatibility only.
 * v3 (current): Argon2id (19 MiB, 2 iterations, 1 lane), again with separate
 *     verification and encryption domains.
 *
 * Version prefixes are stored with hashes and ciphertexts so parameters are
 * self-describing and old wallets/backups remain readable.
 */
object WalletCrypto {
    private const val LEGACY_PBKDF2_ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val KEY_BYTES = KEY_BITS / 8
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private const val ARGON2_MEMORY_KIB = 19 * 1024
    private const val ARGON2_ITERATIONS = 2
    private const val ARGON2_PARALLELISM = 1

    private const val PLAIN_PREFIX = "plain:"
    private const val V2_PREFIX = "v2:"
    private const val V3_PREFIX = "v3:"
    private const val DOMAIN_VERIFY = "wallet-crypto/verify"
    private const val DOMAIN_ENC = "wallet-crypto/enc"

    private enum class Scheme { V1, V2, V3 }
    private enum class Purpose(val domain: String?) {
        LEGACY(null),
        VERIFY(DOMAIN_VERIFY),
        ENCRYPT(DOMAIN_ENC),
    }

    fun newSaltB64(): String {
        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)
        return Base64.getEncoder().encodeToString(salt)
    }

    /**
     * A short-lived password session derives each required key at most once.
     * Wallet unlock uses one session for the verifier and every secret field,
     * avoiding repeated Argon2 work for wallets with several private fields.
     * Callers must close the session promptly.
     */
    class Session internal constructor(password: String, saltB64: String) : AutoCloseable {
        private val salt = Base64.getDecoder().decode(saltB64)
        private val passwordChars = password.toCharArray()
        private val keys = mutableMapOf<String, ByteArray>()
        private var closed = false

        private fun key(scheme: Scheme, purpose: Purpose): ByteArray {
            check(!closed) { "password session is closed" }
            val cacheKey = "${scheme.name}:${purpose.name}"
            return keys.getOrPut(cacheKey) {
                val domainSalt = purpose.domain?.let {
                    it.toByteArray(Charsets.UTF_8) + salt
                } ?: salt.copyOf()
                try {
                    when (scheme) {
                        Scheme.V1, Scheme.V2 -> {
                            val spec = PBEKeySpec(
                                passwordChars.copyOf(),
                                domainSalt,
                                WalletCrypto.LEGACY_PBKDF2_ITERATIONS,
                                WalletCrypto.KEY_BITS,
                            )
                            try {
                                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                                    .generateSecret(spec).encoded
                            } finally {
                                spec.clearPassword()
                            }
                        }
                        Scheme.V3 -> {
                            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                                .withIterations(WalletCrypto.ARGON2_ITERATIONS)
                                .withMemoryAsKB(WalletCrypto.ARGON2_MEMORY_KIB)
                                .withParallelism(WalletCrypto.ARGON2_PARALLELISM)
                                .withSalt(domainSalt)
                                .build()
                            val generator = Argon2BytesGenerator()
                            generator.init(params)
                            ByteArray(WalletCrypto.KEY_BYTES).also { output ->
                                generator.generateBytes(passwordChars, output)
                            }
                        }
                    }
                } finally {
                    domainSalt.fill(0)
                }
            }
        }

        fun hashPassword(): String {
            val derived = key(Scheme.V3, Purpose.VERIFY)
            return WalletCrypto.V3_PREFIX + Base64.getEncoder().encodeToString(derived)
        }

        fun verifyPassword(hash: String): Boolean {
            return try {
            val scheme: Scheme
            val encoded: String
            when {
                hash.startsWith(WalletCrypto.V3_PREFIX) -> {
                    scheme = Scheme.V3
                    encoded = hash.removePrefix(WalletCrypto.V3_PREFIX)
                }
                hash.startsWith(WalletCrypto.V2_PREFIX) -> {
                    scheme = Scheme.V2
                    encoded = hash.removePrefix(WalletCrypto.V2_PREFIX)
                }
                WalletCrypto.hasUnknownVersionPrefix(hash) || hash.startsWith(WalletCrypto.PLAIN_PREFIX) -> return false
                else -> {
                    scheme = Scheme.V1
                    encoded = hash
                }
            }
            val expected = Base64.getDecoder().decode(encoded)
            try {
                val purpose = if (scheme == Scheme.V1) Purpose.LEGACY else Purpose.VERIFY
                MessageDigest.isEqual(key(scheme, purpose), expected)
            } finally {
                // The stored verifier is itself derived key material. Do not
                // leave its decoded byte array for the garbage collector.
                expected.fill(0)
            }
            } catch (_: Exception) {
                false
            }
        }

        fun encrypt(plain: String): String {
            if (passwordChars.isEmpty()) {
                return WalletCrypto.PLAIN_PREFIX + Base64.getEncoder()
                    .encodeToString(plain.toByteArray(Charsets.UTF_8))
            }
            val iv = ByteArray(WalletCrypto.IV_BYTES)
            SecureRandom().nextBytes(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(key(Scheme.V3, Purpose.ENCRYPT), "AES"),
                GCMParameterSpec(WalletCrypto.GCM_TAG_BITS, iv),
            )
            val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            return WalletCrypto.V3_PREFIX + Base64.getEncoder().encodeToString(iv + ciphertext)
        }

        fun decrypt(blob: String): String {
            if (blob.startsWith(WalletCrypto.PLAIN_PREFIX)) {
                if (passwordChars.isNotEmpty()) {
                    throw IllegalArgumentException(
                        "this secret is stored WITHOUT a passphrase - clear the passphrase field",
                    )
                }
                return String(
                    Base64.getDecoder().decode(blob.removePrefix(WalletCrypto.PLAIN_PREFIX)),
                    Charsets.UTF_8,
                )
            }

            val scheme: Scheme
            val encoded: String
            when {
                blob.startsWith(WalletCrypto.V3_PREFIX) -> {
                    scheme = Scheme.V3
                    encoded = blob.removePrefix(WalletCrypto.V3_PREFIX)
                }
                blob.startsWith(WalletCrypto.V2_PREFIX) -> {
                    scheme = Scheme.V2
                    encoded = blob.removePrefix(WalletCrypto.V2_PREFIX)
                }
                WalletCrypto.hasUnknownVersionPrefix(blob) -> throw IllegalArgumentException("unsupported encrypted data version")
                else -> {
                    scheme = Scheme.V1
                    encoded = blob
                }
            }

            val all = Base64.getDecoder().decode(encoded)
            require(all.size > WalletCrypto.IV_BYTES) { "corrupted encrypted blob" }
            val purpose = if (scheme == Scheme.V1) Purpose.LEGACY else Purpose.ENCRYPT
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key(scheme, purpose), "AES"),
                GCMParameterSpec(WalletCrypto.GCM_TAG_BITS, all.copyOfRange(0, WalletCrypto.IV_BYTES)),
            )
            return String(cipher.doFinal(all.copyOfRange(WalletCrypto.IV_BYTES, all.size)), Charsets.UTF_8)
        }

        override fun close() {
            if (closed) return
            keys.values.forEach { it.fill(0) }
            keys.clear()
            passwordChars.fill('\u0000')
            salt.fill(0)
            closed = true
        }
    }

    fun newSession(password: String, saltB64: String): Session = Session(password, saltB64)

    fun hashPassword(password: String, saltB64: String): String =
        newSession(password, saltB64).use { it.hashPassword() }

    fun verifyPassword(password: String, saltB64: String, hash: String): Boolean =
        newSession(password, saltB64).use { it.verifyPassword(hash) }

    fun encrypt(plain: String, password: String, saltB64: String): String =
        newSession(password, saltB64).use { it.encrypt(plain) }

    fun decrypt(blob: String, password: String, saltB64: String): String =
        newSession(password, saltB64).use { it.decrypt(blob) }

    private fun hasUnknownVersionPrefix(value: String): Boolean {
        val separator = value.indexOf(':')
        return separator in 2..3 &&
            value[0] == 'v' &&
            value.substring(1, separator).all { it.isDigit() } &&
            value.substring(1, separator).toIntOrNull() != 2 &&
            value.substring(1, separator).toIntOrNull() != 3
    }

    /** True for v1/v2 values that should be migrated after successful unlock. */
    fun isLegacy(value: String?): Boolean =
        value != null && !value.startsWith(V3_PREFIX) && !value.startsWith(PLAIN_PREFIX)

    fun needsUpgrade(passwordHash: String?, vararg encryptedFields: String?): Boolean =
        isLegacy(passwordHash) || encryptedFields.any { isLegacy(it) }
}
