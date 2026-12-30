package com.bitcoinwallet.core.crypto

import com.bitcoinwallet.core.util.Bytes
import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import java.io.ByteArrayOutputStream
import java.math.BigInteger

/**
 * secp256k1 ECDSA: public key derivation, deterministic (RFC 6979) low-S signing and verification.
 */
object Ecc {
    private val x9 = CustomNamedCurves.getByName("secp256k1")
        ?: throw IllegalStateException("secp256k1 not available")
    private val domain = ECDomainParameters(x9.curve, x9.g, x9.n, x9.h)

    /** Curve order n. */
    val CURVE_ORDER: BigInteger = x9.n

    /** Derives the compressed 33-byte public key for private scalar [d]. */
    fun pubKeyFromPriv(d: BigInteger): ByteArray =
        domain.g.multiply(d).normalize().getEncoded(true)

    /** Decompresses/validates a public key (33-byte compressed or 65-byte uncompressed). */
    fun decodePubKey(pub: ByteArray) = domain.curve.decodePoint(pub)

    /** scalar * G as compressed pubkey. */
    fun multiplyG(scalar: BigInteger): ByteArray =
        domain.g.multiply(scalar).normalize().getEncoded(true)

    /** Point addition of two compressed pubkeys; null if the result is the point at infinity. */
    fun pointAdd(pub1: ByteArray, pub2: ByteArray): ByteArray? {
        val p1 = domain.curve.decodePoint(pub1)
        val p2 = domain.curve.decodePoint(pub2)
        val sum = p1.add(p2).normalize()
        return if (sum.isInfinity) null else sum.getEncoded(true)
    }

    data class Signature(val r: BigInteger, val s: BigInteger) {
        fun toDer(): ByteArray = Der.encode(r, s)

        companion object {
            fun fromDer(bytes: ByteArray): Signature {
                val (r, s) = Der.decode(bytes)
                return Signature(r, s)
            }
        }
    }

    /**
     * Deterministic ECDSA signature (RFC 6979) over a 32-byte message hash,
     * normalized to low-S as required by Bitcoin consensus rules.
     */
    fun sign(hash: ByteArray, d: BigInteger): Signature {
        require(hash.size == 32) { "Message hash must be 32 bytes" }
        val signer = ECDSASigner(HMacDSAKCalculator(org.bouncycastle.crypto.digests.SHA256Digest()))
        signer.init(true, ECPrivateKeyParameters(d, domain))
        val rs = signer.generateSignature(hash)
        var r = rs[0]
        var s = rs[1]
        if (s > CURVE_ORDER.shiftRight(1)) {
            s = CURVE_ORDER.subtract(s)
        }
        return Signature(r, s)
    }

    fun verify(hash: ByteArray, signature: Signature, pubKey: ByteArray): Boolean {
        return try {
            val q = decodePubKey(pubKey)
            val verifier = ECDSASigner()
            verifier.init(false, ECPublicKeyParameters(q, domain))
            verifier.verifySignature(hash, signature.r, signature.s)
        } catch (e: Exception) {
            false
        }
    }

    /** scalar * P for an arbitrary point P, returned compressed. */
    fun multiplyPoint(pub: ByteArray, scalar: BigInteger): ByteArray =
        domain.curve.decodePoint(pub).multiply(scalar).normalize().getEncoded(true)

    /** Flips the sign of a compressed pubkey (02 <-> 03 header). */
    fun negatePoint(pub: ByteArray): ByteArray {
        require(pub.size == 33 && (pub[0] == 0x02.toByte() || pub[0] == 0x03.toByte()))
        val out = pub.copyOf()
        out[0] = (if (pub[0] == 0x02.toByte()) 0x03 else 0x02).toByte()
        return out
    }

    private val FIELD_P = BigInteger(
        "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16,
    )

    /** Decompresses a point from x and the parity of y; null if x is not on the curve. */
    fun decompressPoint(x: BigInteger, yOdd: Boolean): ByteArray? {
        val xm = x.mod(FIELD_P)
        if (xm.signum() <= 0) return null
        val rhs = xm.modPow(BigInteger.valueOf(3), FIELD_P).add(BigInteger.valueOf(7)).mod(FIELD_P)
        val y = rhs.modPow(FIELD_P.add(BigInteger.ONE).shiftRight(2), FIELD_P)
        if (y.multiply(y).mod(FIELD_P) != rhs) return null
        val yy = if (y.testBit(0) == yOdd) y else FIELD_P.subtract(y)
        val header = if (yy.testBit(0)) 0x03 else 0x02
        val xb = ByteArray(32)
        val xbRaw = xm.toByteArray()
        System.arraycopy(xbRaw, 0, xb, 32 - xbRaw.size, xbRaw.size)
        return byteArrayOf(header.toByte()) + xb
    }

    /**
     * Deterministic signature with a recovery id (for Bitcoin message signing,
     * compact 65-byte format). Returns (signature, recid).
     */
    fun signRecoverable(hash: ByteArray, d: BigInteger): Pair<Signature, Int> {
        require(hash.size == 32) { "Message hash must be 32 bytes" }
        val calc = HMacDSAKCalculator(org.bouncycastle.crypto.digests.SHA256Digest())
        calc.init(CURVE_ORDER, d, hash)
        val z = BigInteger(1, hash).mod(CURVE_ORDER)
        while (true) {
            val k = calc.nextK()
            val rPoint = domain.g.multiply(k).normalize()
            val rx = rPoint.affineXCoord.toBigInteger()
            val r = rx.mod(CURVE_ORDER)
            if (r.signum() == 0) continue
            var s = k.modInverse(CURVE_ORDER).multiply(z.add(d.multiply(r))).mod(CURVE_ORDER)
            if (s.signum() == 0) continue
            var recid = if (rPoint.affineYCoord.toBigInteger().testBit(0)) 1 else 0
            if (rx >= CURVE_ORDER) recid = recid or 2
            if (s > CURVE_ORDER.shiftRight(1)) {
                // low-S normalization; negating s flips the parity of the recovered point.
                s = CURVE_ORDER.subtract(s)
                recid = recid xor 1
            }
            return Signature(r, s) to recid
        }
    }
}

/** Minimal DER encoding/decoding of ECDSA signatures. */
object Der {
    fun encode(r: BigInteger, s: BigInteger): ByteArray {
        val rBytes = intBytes(r)
        val sBytes = intBytes(s)
        val out = ByteArrayOutputStream()
        out.write(0x30)
        out.write(rBytes.size + sBytes.size + 4)
        out.write(0x02)
        out.write(rBytes.size)
        out.write(rBytes)
        out.write(0x02)
        out.write(sBytes.size)
        out.write(sBytes)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): Pair<BigInteger, BigInteger> {
        var pos = 0
        require(bytes[pos].toInt() == 0x30) { "Not a DER sequence" }
        pos++
        val seqLen = bytes[pos].toInt() and 0xff
        pos++
        require(bytes[pos].toInt() == 0x02) { "Expected DER integer" }
        pos++
        val rLen = bytes[pos].toInt() and 0xff
        pos++
        val r = BigInteger(1, bytes.copyOfRange(pos, pos + rLen))
        pos += rLen
        require(bytes[pos].toInt() == 0x02) { "Expected DER integer" }
        pos++
        val sLen = bytes[pos].toInt() and 0xff
        pos++
        val s = BigInteger(1, bytes.copyOfRange(pos, pos + sLen))
        pos += sLen
        require(pos == bytes.size) { "Trailing bytes after DER signature" }
        return Pair(r, s)
    }

    /**
     * DER integer contents for a non-negative value: minimal magnitude, plus a
     * leading 0x00 when the top byte has its high bit set (so it never reads as
     * negative). BigInteger.toByteArray() already produces exactly this for
     * non-negative values — the padding byte must NOT be stripped.
     */
    private fun intBytes(v: BigInteger): ByteArray {
        require(v.signum() >= 0) { "DER integers must be non-negative" }
        return v.toByteArray()
    }
}
