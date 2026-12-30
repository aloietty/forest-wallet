package com.bitcoinwallet.core.crypto

import org.bouncycastle.crypto.digests.RIPEMD160Digest
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Hash primitives used by Bitcoin (SHA-256, double SHA-256, RIPEMD-160, hash160, HMAC, PBKDF2). */
object Hashes {

    fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    fun sha256(part1: ByteArray, part2: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(part1 + part2)

    fun sha256d(data: ByteArray): ByteArray = sha256(sha256(data))

    fun ripemd160(data: ByteArray): ByteArray {
        val digest = RIPEMD160Digest()
        digest.update(data, 0, data.size)
        val out = ByteArray(20)
        digest.doFinal(out, 0)
        return out
    }

    /** hash160 = RIPEMD160(SHA256(data)) — used for pubkey hashing. */
    fun hash160(data: ByteArray): ByteArray = ripemd160(sha256(data))

    fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA512")
        mac.init(SecretKeySpec(key, "HmacSHA512"))
        return mac.doFinal(data)
    }

    /** BIP-39 seed derivation (PBKDF2-HMAC-SHA512, 2048 iterations). */
    fun pbkdf2HmacSha512(password: ByteArray, salt: ByteArray, iterations: Int, outLen: Int): ByteArray {
        val generator = PKCS5S2ParametersGenerator(SHA512Digest())
        generator.init(password, salt, iterations)
        val params = generator.generateDerivedParameters(outLen * 8) as KeyParameter
        return params.key.copyOf(outLen)
    }
}
