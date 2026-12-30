package com.bitcoinwallet.core.crypto

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.util.Bytes
import java.math.BigInteger
import java.util.Base64

/**
 * Bitcoin "signmessage" (Electrum / Bitcoin Core compatible compact signatures).
 *
 * IMPORTANT: message signing is completely separate from signing Bitcoin
 * transactions. A signed message proves ownership of a key/address; it cannot
 * move coins and never appears on the blockchain.
 */
object MessageSigner {

    private const val MAGIC = "Bitcoin Signed Message:\n"

    /** double-SHA256 over varbytes(MAGIC) || varbytes(message). */
    fun messageHash(message: String): ByteArray {
        val magic = MAGIC.toByteArray(Charsets.UTF_8)
        val msg = message.toByteArray(Charsets.UTF_8)
        return Hashes.sha256d(
            Bytes.varint(magic.size.toLong()) + magic + Bytes.varint(msg.size.toLong()) + msg,
        )
    }

    /**
     * Signs a message with a private key; returns the base64 compact signature
     * (65 bytes: header 31..34 + r + s, compressed keys).
     */
    fun sign(message: String, privKey: BigInteger): String {
        val hash = messageHash(message)
        val (sig, recid) = Ecc.signRecoverable(hash, privKey)
        val header = (27 + 4 + recid).toByte()
        val out = ByteArray(65)
        out[0] = header
        writeUint256(out, 1, sig.r)
        writeUint256(out, 33, sig.s)
        return Base64.getEncoder().encodeToString(out)
    }

    /**
     * Verifies a compact signature against a Bitcoin address (P2WPKH or P2PKH).
     * Returns null when the signature/address is malformed; true/false otherwise.
     */
    fun verify(message: String, address: String, signatureBase64: String, network: NetworkType): Boolean? {
        val pub = recoverPublicKey(message, signatureBase64) ?: return null
        val hash = messageHash(message)
        // The signature itself must verify against the recovered key.
        val sig = parseCompact(signatureBase64) ?: return null
        if (!Ecc.verify(hash, Ecc.Signature(sig.second, sig.third), pub)) return false
        // And the key must hash to the given address.
        val parsed = runCatching { Addresses.parse(address.trim(), network) }.getOrNull() ?: return null
        val wpkhSpk = Scripts_ref.p2wpkh(pub)
        val pkhSpk = Scripts_ref.p2pkh(pub)
        return parsed.scriptPubKey.contentEquals(wpkhSpk) || parsed.scriptPubKey.contentEquals(pkhSpk)
    }

    /** Recovers the compressed public key from a compact signature; null if invalid. */
    fun recoverPublicKey(message: String, signatureBase64: String): ByteArray? {
        val (header, r, s) = parseCompact(signatureBase64) ?: return null
        var recid = header - 27
        if (recid < 4) {
            // Uncompressed form (27..30): we do not have the uncompressed key,
            // but recovery is identical; only the header range differs.
        }
        if (header >= 31) recid -= 4
        if (recid !in 0..3) return null
        if (r.signum() <= 0 || s.signum() <= 0) return null
        if (r >= Ecc.CURVE_ORDER || s >= Ecc.CURVE_ORDER) return null

        val x = if (recid and 2 != 0) r.add(Ecc.CURVE_ORDER) else r
        val rPoint = Ecc.decompressPoint(x, (recid and 1) == 1) ?: return null

        val z = BigInteger(1, messageHash(message)).mod(Ecc.CURVE_ORDER)
        val rInv = r.modInverse(Ecc.CURVE_ORDER)
        val sR = Ecc.multiplyPoint(rPoint, s)
        val negZG = Ecc.negatePoint(Ecc.multiplyG(z))
        val sum = Ecc.pointAdd(sR, negZG) ?: return null
        return Ecc.multiplyPoint(sum, rInv)
    }

    /** The P2WPKH and P2PKH addresses of the recovered key, for display. */
    fun recoveredAddresses(message: String, signatureBase64: String, network: NetworkType): Pair<String, String>? {
        val pub = recoverPublicKey(message, signatureBase64) ?: return null
        return Addresses.p2wpkh(pub, network) to legacyP2pkh(pub, network)
    }

    fun legacyP2pkh(pub: ByteArray, network: NetworkType): String = Base58Check.encode(
        byteArrayOf(if (network == NetworkType.MAINNET) 0x00 else 0x6f) + Hashes.hash160(pub),
    )

    private fun parseCompact(signatureBase64: String): Triple<Int, BigInteger, BigInteger>? = try {
        val bytes = Base64.getDecoder().decode(signatureBase64.trim())
        if (bytes.size != 65 || bytes[0] < 27 || bytes[0] > 34) null
        else Triple(bytes[0].toInt(), BigInteger(1, bytes.copyOfRange(1, 33)), BigInteger(1, bytes.copyOfRange(33, 65)))
    } catch (e: Exception) {
        null
    }

    private fun writeUint256(out: ByteArray, offset: Int, value: BigInteger) {
        val raw = value.toByteArray()
        val body = if (raw.size > 1 && raw[0].toInt() == 0) raw.copyOfRange(1, raw.size) else raw
        for (i in body.indices) out[offset + (32 - body.size) + i] = body[i]
    }
}

/** Small indirection so MessageSigner does not import the script package twice. */
private object Scripts_ref {
    fun p2wpkh(pub: ByteArray): ByteArray =
        com.bitcoinwallet.core.script.Scripts.p2wpkhScriptPubKey(Hashes.hash160(pub))

    fun p2pkh(pub: ByteArray): ByteArray =
        com.bitcoinwallet.core.script.Scripts.p2pkhScriptPubKey(Hashes.hash160(pub))
}
