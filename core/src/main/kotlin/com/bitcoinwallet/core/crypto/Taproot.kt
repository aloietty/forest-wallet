package com.bitcoinwallet.core.crypto

import java.math.BigInteger
import org.bouncycastle.math.ec.ECPoint

/**
 * BIP-341 Taproot key tweaking: x-only keys, TapTweak, output keys and the
 * corresponding tweaked secret keys (empty script tree / key path only).
 */
object Taproot {

    /** The 32-byte x-only form of a 33-byte compressed public key. */
    fun xonly(pubKey: ByteArray): ByteArray {
        require(pubKey.size == 33) { "Expected compressed public key" }
        return pubKey.copyOfRange(1, 33)
    }

    /** Whether the compressed public key's Y coordinate is even. */
    fun hasEvenY(pubKey: ByteArray): Boolean {
        val p = Ecc.decodePubKey(pubKey)
        return !p.normalize().affineYCoord.toBigInteger().testBit(0)
    }

    /** int(tagged_hash("TapTweak", internalKeyXOnly || merkleRoot)) with empty root for key path. */
    fun tweakInt(internalKeyXOnly: ByteArray, merkleRoot: ByteArray? = null): BigInteger {
        val h = merkleRoot ?: ByteArray(0)
        val t = BigInteger(1, Schnorr.taggedHash("TapTweak", internalKeyXOnly + h))
        require(t < Ecc.CURVE_ORDER) { "TapTweak out of range" }
        return t
    }

    /**
     * The 32-byte tweaked output key x-only: x(lift_x(P) + tG).
     * The tweak always applies to the even-Y form of the internal key
     * (BIP-341 lift_x), regardless of the compressed key's Y parity.
     */
    fun outputKey(pubKey: ByteArray, merkleRoot: ByteArray? = null): ByteArray {
        val xInternal = xonly(pubKey)
        // lift_x: the point with this X coordinate and even Y.
        val p = Ecc.decodePubKey(byteArrayOf(0x02) + xInternal)
        val t = tweakInt(xInternal, merkleRoot)
        val gMul = Ecc.decodePubKey(Ecc.multiplyG(t))
        val q = p.add(gMul).normalize() as ECPoint
        return Bytes2.x32(q)
    }

    /** P2TR scriptPubKey: OP_1 <32-byte output key>. */
    fun outputScript(pubKey: ByteArray, merkleRoot: ByteArray? = null): ByteArray =
        byteArrayOf(0x51, 32) + outputKey(pubKey, merkleRoot)

    /**
     * The tweaked secret key for key-path spending: (d or n-d) + t, matching
     * taproot_tweak_seckey in BIP-341.
     */
    fun tweakedSecretKey(secretKey: BigInteger, pubKey: ByteArray, merkleRoot: ByteArray? = null): BigInteger {
        val d0 = secretKey
        require(d0.signum() > 0 && d0 < Ecc.CURVE_ORDER) { "Invalid secret key" }
        val d = if (hasEvenY(pubKey)) d0 else Ecc.CURVE_ORDER.subtract(d0)
        val t = tweakInt(xonly(pubKey), merkleRoot)
        return d.add(t).mod(Ecc.CURVE_ORDER)
    }

    /** Schnorr signature over a BIP-341 sighash with the tweaked key; appends the
     *  sighash byte unless SIGHASH_DEFAULT (0) is used. */
    fun signKeyPath(
        sighash: ByteArray,
        secretKey: BigInteger,
        pubKey: ByteArray,
        hashType: Int,
        merkleRoot: ByteArray? = null,
        auxRand: ByteArray = ByteArray(32),
    ): ByteArray {
        val tweaked = tweakedSecretKey(secretKey, pubKey, merkleRoot)
        val sig = Schnorr.sign(sighash, tweaked, auxRand)
        return if (hashType != 0) sig + byteArrayOf(hashType.toByte()) else sig
    }
}

/** Minimal internal helpers to keep Taproot readable. */
private object Bytes2 {
    fun x32(p: ECPoint): ByteArray {
        val v = p.normalize().affineXCoord.toBigInteger()
        val out = ByteArray(32)
        val raw = v.toByteArray()
        val start = maxOf(0, raw.size - 32)
        System.arraycopy(raw, start, out, 32 - (raw.size - start), raw.size - start)
        return out
    }
}
