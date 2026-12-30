package com.bitcoinwallet.core.script

import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.util.Hex
import java.io.ByteArrayOutputStream

/** Script opcodes used by this library. */
object Op {
    const val OP_0 = 0x00
    const val OP_PUSH1 = 0x01
    const val OP_1 = 0x51
    const val OP_16 = 0x60
    const val OP_DUP = 0x76
    const val OP_EQUAL = 0x87
    const val OP_EQUALVERIFY = 0x88
    const val OP_HASH160 = 0xa9
    const val OP_CHECKSIG = 0xac
    const val OP_CHECKMULTISIG = 0xae
}

/** Builders/parsers for the script types this wallet creates and spends. */
object Scripts {

    // ---- scriptPubKeys -------------------------------------------------

    /** 76 a9 14 <hash160> 88 ac */
    fun p2pkhScriptPubKey(pubKeyHash: ByteArray): ByteArray {
        require(pubKeyHash.size == 20)
        return byteArrayOf(Op.OP_DUP.toByte(), Op.OP_HASH160.toByte(), 20) +
            pubKeyHash + byteArrayOf(Op.OP_EQUALVERIFY.toByte(), Op.OP_CHECKSIG.toByte())
    }

    /** a9 14 <hash160> 87 */
    fun p2shScriptPubKey(scriptHash: ByteArray): ByteArray {
        require(scriptHash.size == 20)
        return byteArrayOf(Op.OP_HASH160.toByte(), 20) + scriptHash + byteArrayOf(Op.OP_EQUAL.toByte())
    }

    /** 00 14 <hash160> — native segwit v0 P2WPKH. */
    fun p2wpkhScriptPubKey(pubKeyHash: ByteArray): ByteArray {
        require(pubKeyHash.size == 20)
        return byteArrayOf(Op.OP_0.toByte(), 20) + pubKeyHash
    }

    /** 00 20 <sha256> — native segwit v0 P2WSH. */
    fun p2wshScriptPubKey(witnessScript: ByteArray): ByteArray {
        val hash = Hashes.sha256(witnessScript)
        return byteArrayOf(Op.OP_0.toByte(), 32) + hash
    }

    // ---- witness scripts -------------------------------------------------

    /** OP_m <pub1> ... <pubn> OP_n OP_CHECKMULTISIG. Pubkeys MUST already be BIP-67 sorted. */
    fun multisigWitnessScript(m: Int, sortedPubKeys: List<ByteArray>): ByteArray {
        require(m in 1..16) { "m must be 1..16" }
        require(sortedPubKeys.size in 1..16) { "n must be 1..16" }
        require(m <= sortedPubKeys.size) { "m cannot exceed n" }
        val out = ByteArrayOutputStream()
        out.write(0x50 + m)
        for (k in sortedPubKeys) {
            require(k.size == 33) { "Pubkeys must be compressed (33 bytes)" }
            out.write(33)
            out.write(k, 0, 33)
        }
        out.write(0x50 + sortedPubKeys.size)
        out.write(Op.OP_CHECKMULTISIG)
        return out.toByteArray()
    }

    data class MultisigScript(val m: Int, val n: Int, val pubKeys: List<ByteArray>)

    /** Parses a simple m-of-n CHECKMULTISIG witness script. Returns null if not of that shape. */
    fun parseMultisigScript(script: ByteArray): MultisigScript? {
        try {
            if (script.size < 4) return null
            val first = script[0].toInt() and 0xff
            if (first < 0x51 || first > 0x60) return null
            val m = first - 0x50
            var pos = 1
            val pubs = ArrayList<ByteArray>()
            while (pos < script.size && (script[pos].toInt() and 0xff) == 33) {
                if (pos + 34 > script.size) return null
                pubs.add(script.copyOfRange(pos + 1, pos + 34))
                pos += 34
            }
            if (pos >= script.size) return null
            val nOp = script[pos].toInt() and 0xff
            if (nOp < 0x51 || nOp > 0x60) return null
            val n = nOp - 0x50
            if (pos + 2 != script.size) return null
            if (script[pos + 1].toInt() and 0xff != Op.OP_CHECKMULTISIG) return null
            if (pubs.size != n || m > n) return null
            return MultisigScript(m, n, pubs)
        } catch (e: Exception) {
            return null
        }
    }

    /** BIP-67: lexicographic sort of compressed pubkey bytes. */
    fun bip67Sort(pubKeys: List<ByteArray>): List<ByteArray> =
        pubKeys.sortedBy { Hex.encode(it) }
}
