package com.bitcoinwallet.core.crypto

import com.bitcoinwallet.core.util.Bytes
import org.bouncycastle.math.ec.ECPoint
import java.math.BigInteger
import java.security.SecureRandom

/**
 * BIP-340 Schnorr signatures over secp256k1: deterministic signing (with auxiliary
 * randomness), verification, and tagged hashes. Used for Taproot key-path spending.
 */
object Schnorr {

    private val random = SecureRandom()

    /** tagged_hash(tag, m) = SHA256(SHA256(tag) || SHA256(tag) || m). */
    fun taggedHash(tag: String, data: ByteArray): ByteArray {
        val tagHash = Hashes.sha256(tag.toByteArray(Charsets.US_ASCII))
        return Hashes.sha256(Bytes.concat(tagHash, tagHash, data))
    }

    private fun bytes32(v: BigInteger): ByteArray = Bytes.bigIntToBytes(v.mod(Ecc.CURVE_ORDER), 32)

    private fun x(p: ECPoint): ByteArray = Bytes.bigIntToBytes(p.normalize().affineXCoord.toBigInteger(), 32)

    private fun hasEvenY(p: ECPoint): Boolean =
        !p.normalize().affineYCoord.toBigInteger().testBit(0)

    /** lift_x(x): the point with that X coordinate and even Y, or null. */
    private fun liftX(xBytes: ByteArray): ECPoint? = try {
        Ecc.decodePubKey(byteArrayOf(0x02) + xBytes)
    } catch (e: Exception) {
        null
    }

    /**
     * BIP-340 signing. [msg] may be any length (transactions sign 32-byte sighashes).
     * Returns the 64-byte signature rx || s.
     */
    fun sign(msg: ByteArray, secretKey: BigInteger, auxRand: ByteArray = randomRand()): ByteArray {
        require(msg.isNotEmpty()) { "Message must not be empty" }
        require(auxRand.size == 32) { "Aux randomness must be 32 bytes" }
        val d0 = secretKey
        require(d0.signum() > 0 && d0 < Ecc.CURVE_ORDER) { "Invalid secret key" }

        val p = Ecc.decodePubKey(Ecc.pubKeyFromPriv(d0))
        val d = if (hasEvenY(p)) d0 else Ecc.CURVE_ORDER.subtract(d0)

        val auxHash = taggedHash("BIP0340/aux", auxRand)
        val dBytes = bytes32(d)
        val t = ByteArray(32)
        for (i in 0 until 32) t[i] = (dBytes[i].toInt() xor auxHash[i].toInt()).toByte()
        val rand = taggedHash("BIP0340/nonce", Bytes.concat(t, x(p), msg))
        val k0 = BigInteger(1, rand).mod(Ecc.CURVE_ORDER)
        require(k0.signum() != 0) { "Nonce is zero" }

        val r = Ecc.decodePubKey(Ecc.multiplyG(k0))
        val k = if (hasEvenY(r)) k0 else Ecc.CURVE_ORDER.subtract(k0)

        val e = BigInteger(
            1,
            taggedHash("BIP0340/challenge", Bytes.concat(x(r), x(p), msg)),
        ).mod(Ecc.CURVE_ORDER)

        val sig = Bytes.concat(x(r), bytes32(k.add(e.multiply(d)).mod(Ecc.CURVE_ORDER)))
        require(verify(x(p), msg, sig)) { "Generated signature failed self-verification" }
        return sig
    }

    /** BIP-340 verification of a 64-byte signature against a 32-byte x-only public key. */
    fun verify(pubKeyX: ByteArray, msg: ByteArray, sig: ByteArray): Boolean {
        if (pubKeyX.size != 32 || sig.size != 64) return false
        val rx = sig.copyOfRange(0, 32)
        val s = BigInteger(1, sig.copyOfRange(32, 64))
        if (s >= Ecc.CURVE_ORDER) return false
        val p = liftX(pubKeyX) ?: return false
        val r = liftX(rx) ?: return false // validates rx is on the curve (result unused)

        val e = BigInteger(
            1,
            taggedHash("BIP0340/challenge", Bytes.concat(rx, pubKeyX, msg)),
        ).mod(Ecc.CURVE_ORDER)

        // R' = s*G - e*P
        val sp = Ecc.decodePubKey(Ecc.multiplyG(s))
        val ep = p.multiply(e).negate().normalize()
        val rp = sp.add(ep).normalize()
        if (rp.isInfinity) return false
        return hasEvenY(rp) && x(rp).contentEquals(rx)
    }

    private fun randomRand(): ByteArray = ByteArray(32).also { random.nextBytes(it) }
}
