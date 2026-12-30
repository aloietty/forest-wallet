package com.bitcoinwallet.core.transaction

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.crypto.Schnorr
import com.bitcoinwallet.core.script.Op
import com.bitcoinwallet.core.util.Bytes
import java.io.ByteArrayOutputStream
import java.math.BigInteger

/**
 * Signature hashing: legacy (P2PKH/P2PK), BIP-143 (segwit v0) and BIP-341 (taproot).
 * All standard hash types are supported: ALL / NONE / SINGLE, each with or
 * without ANYONECANPAY, plus SIGHASH_DEFAULT on taproot.
 */
object Sighash {
    const val SIGHASH_ALL = 0x01
    const val SIGHASH_NONE = 0x02
    const val SIGHASH_SINGLE = 0x03
    const val SIGHASH_ANYONECANPAY = 0x80
    const val SIGHASH_DEFAULT_TAPROOT = 0x00

    /** Only the base type bits (0x01/0x02/0x03) plus the ANYONECANPAY flag (0x80) may be set. */
    fun isValidEcdaHashType(hashType: Int): Boolean {
        val base = hashType and 0x03
        return base in SIGHASH_ALL..SIGHASH_SINGLE &&
            (hashType and (SIGHASH_ALL or SIGHASH_NONE or SIGHASH_SINGLE or SIGHASH_ANYONECANPAY).inv()) == 0
    }

    fun bip143SigHash(
        tx: Transaction,
        inputIndex: Int,
        scriptCode: ByteArray,
        amountSats: Long,
        hashType: Int = SIGHASH_ALL,
    ): ByteArray {
        require(isValidEcdaHashType(hashType)) { "Unsupported sighash type 0x${hashType.toString(16)}" }
        require(inputIndex in tx.inputs.indices) { "input index out of range" }
        val base = hashType and 0x03
        val anyoneCanPay = (hashType and SIGHASH_ANYONECANPAY) != 0

        val hashPrevouts: ByteArray = if (anyoneCanPay) {
            ByteArray(32)
        } else {
            val prevouts = ByteArrayOutputStream()
            for (input in tx.inputs) {
                prevouts.write(input.prevTxid)
                prevouts.write(Bytes.uint32LE(input.prevIndex))
            }
            Hashes.sha256d(prevouts.toByteArray())
        }

        val hashSequence: ByteArray = if (anyoneCanPay || base == SIGHASH_NONE || base == SIGHASH_SINGLE) {
            ByteArray(32)
        } else {
            val sequences = ByteArrayOutputStream()
            for (input in tx.inputs) sequences.write(Bytes.uint32LE(input.sequence))
            Hashes.sha256d(sequences.toByteArray())
        }

        val hashOutputs: ByteArray = when {
            base != SIGHASH_NONE && base != SIGHASH_SINGLE -> {
                val outputs = ByteArrayOutputStream()
                for (o in tx.outputs) {
                    outputs.write(Bytes.uint64LE(o.value))
                    outputs.write(Bytes.varbytes(o.scriptPubKey))
                }
                Hashes.sha256d(outputs.toByteArray())
            }
            base == SIGHASH_SINGLE && inputIndex < tx.outputs.size -> {
                val o = tx.outputs[inputIndex]
                Hashes.sha256d(Bytes.uint64LE(o.value) + Bytes.varbytes(o.scriptPubKey))
            }
            else -> ByteArray(32)
        }

        val spending = tx.inputs[inputIndex]
        val preimage = Bytes.concat(
            Bytes.uint32LE(tx.version),
            hashPrevouts,
            hashSequence,
            spending.prevTxid,
            Bytes.uint32LE(spending.prevIndex),
            Bytes.varbytes(scriptCode),
            Bytes.uint64LE(amountSats),
            Bytes.uint32LE(spending.sequence),
            hashOutputs,
            Bytes.uint32LE(tx.lockTime),
            Bytes.uint32LE(hashType.toLong()),
        )
        return Hashes.sha256d(preimage)
    }

    /** scriptCode for a P2WPKH input: 76 a9 14 <hash160> 88 ac (no length prefix). */
    fun p2wpkhScriptCode(pubKeyHash: ByteArray): ByteArray {
        require(pubKeyHash.size == 20)
        val out = ByteArrayOutputStream()
        out.write(Op.OP_DUP)
        out.write(Op.OP_HASH160)
        out.write(20)
        out.write(pubKeyHash)
        out.write(Op.OP_EQUALVERIFY)
        out.write(Op.OP_CHECKSIG)
        return out.toByteArray()
    }

    /** scriptCode for a P2WSH input is the witness script itself (no length prefix). */
    fun p2wshScriptCode(witnessScript: ByteArray): ByteArray = witnessScript

    // ---------------------------------------------------------------- legacy

    /**
     * Pre-segwit signature hash (Bitcoin Core's legacy SignatureHash), including
     * the SIGHASH_SINGLE "one hash" bug for out-of-range input indexes:
     *
     *  - ANYONECANPAY: serialize only the signing input
     *  - NONE: outputs removed, other inputs' sequences zeroed
     *  - SINGLE: only the output at the same index is committed to (earlier
     *    outputs become null outputs), other inputs' sequences zeroed; if the
     *    input index is past the outputs, the digest is 0x01 followed by 31 zero
     *    bytes — replicated from Core for signature compatibility.
     */
    fun legacySigHash(
        tx: Transaction,
        inputIndex: Int,
        subscript: ByteArray,
        hashType: Int = SIGHASH_ALL,
    ): ByteArray {
        require(isValidEcdaHashType(hashType)) { "Unsupported sighash type 0x${hashType.toString(16)}" }
        require(inputIndex in tx.inputs.indices) { "input index out of range" }
        val base = hashType and 0x03
        val anyoneCanPay = (hashType and SIGHASH_ANYONECANPAY) != 0

        if (base == SIGHASH_SINGLE && inputIndex >= tx.outputs.size) {
            return ByteArray(32).also { it[0] = 1 } // the famous consensus bug, must match Core
        }

        val work = tx.copy()
        var signingIndex = inputIndex

        if (anyoneCanPay) {
            val only = work.inputs[inputIndex]
            work.inputs.clear()
            work.inputs.add(only)
            signingIndex = 0
        }

        for (i in work.inputs.indices) {
            if (i == signingIndex) {
                work.inputs[i].scriptSig = subscript.copyOf()
            } else {
                work.inputs[i].scriptSig = ByteArray(0)
                if (base == SIGHASH_NONE || base == SIGHASH_SINGLE) {
                    work.inputs[i].sequence = 0
                }
            }
        }

        when (base) {
            SIGHASH_NONE -> work.outputs.clear()
            SIGHASH_SINGLE -> {
                // Only the output at the same index as the signing input is committed to;
                // Core uses the ORIGINAL input index here, even under ANYONECANPAY.
                val outIndex = inputIndex
                val kept = mutableListOf<TxOutput>()
                for (i in 0..outIndex) {
                    kept.add(
                        if (i == outIndex) work.outputs[i]
                        else TxOutput(-1L, ByteArray(0)),
                    )
                }
                work.outputs.clear()
                work.outputs.addAll(kept)
            }
        }

        return Hashes.sha256d(work.serialize(includeWitness = false) + Bytes.uint32LE(hashType.toLong()))
    }

    // ---------------------------------------------------------------- taproot (BIP-341)

    /**
     * BIP-341 signature hash for a Taproot key-path spend (ext_flag = 0, no annex).
     * Supports SIGHASH_DEFAULT/ALL/NONE/SINGLE with and without ANYONECANPAY.
     * [prevoutAmounts] and [prevoutSpks] must cover every input of [tx].
     */
    fun bip341SigHash(
        tx: Transaction,
        inputIndex: Int,
        prevoutAmounts: List<Long>,
        prevoutSpks: List<ByteArray>,
        hashType: Int,
    ): ByteArray = bip341SigHashExt(tx, inputIndex, prevoutAmounts, prevoutSpks, hashType, null, 0xC0)

    /** The raw BIP-341 signature message (pre-tagged-hash) — for tests and debugging. */
    fun bip341SigMsg(
        tx: Transaction,
        inputIndex: Int,
        prevoutAmounts: List<Long>,
        prevoutSpks: List<ByteArray>,
        hashType: Int,
    ): ByteArray = buildSigMsg(tx, inputIndex, prevoutAmounts, prevoutSpks, hashType, null, 0xC0)

    /**
     * BIP-341/342 signature hash for a TAPSCRIPT (script-path) spend:
     * ext_flag = 1, so spend_type = 2, and the leaf script + leaf version are
     * appended to the message. SIGHASH_DEFAULT (0) is not valid here —
     * script-path signatures must state their hash type explicitly.
     */
    fun bip341ScriptSigHash(
        tx: Transaction,
        inputIndex: Int,
        prevoutAmounts: List<Long>,
        prevoutSpks: List<ByteArray>,
        hashType: Int,
        script: ByteArray,
        leafVersion: Int = 0xC0,
    ): ByteArray {
        require(
            hashType == SIGHASH_ALL || hashType == SIGHASH_NONE || hashType == SIGHASH_SINGLE ||
                hashType == (SIGHASH_ALL or SIGHASH_ANYONECANPAY) ||
                hashType == (SIGHASH_NONE or SIGHASH_ANYONECANPAY) ||
                hashType == (SIGHASH_SINGLE or SIGHASH_ANYONECANPAY),
        ) { "SIGHASH_DEFAULT is not valid for script-path signatures" }
        return bip341SigHashExt(tx, inputIndex, prevoutAmounts, prevoutSpks, hashType, script, leafVersion)
    }

    /** The raw BIP-341/342 script-path signature message (pre-tagged-hash). */
    fun bip341ScriptSigMsg(
        tx: Transaction,
        inputIndex: Int,
        prevoutAmounts: List<Long>,
        prevoutSpks: List<ByteArray>,
        hashType: Int,
        script: ByteArray,
        leafVersion: Int = 0xC0,
    ): ByteArray = buildSigMsg(tx, inputIndex, prevoutAmounts, prevoutSpks, hashType, script, leafVersion)

    private fun bip341SigHashExt(
        tx: Transaction,
        inputIndex: Int,
        prevoutAmounts: List<Long>,
        prevoutSpks: List<ByteArray>,
        hashType: Int,
        extScript: ByteArray?,
        leafVersion: Int,
    ): ByteArray {
        val msg = buildSigMsg(tx, inputIndex, prevoutAmounts, prevoutSpks, hashType, extScript, leafVersion)
        val e = BigInteger(1, Schnorr.taggedHash("TapSighash", msg)).mod(Ecc.CURVE_ORDER)
        return Bytes.bigIntToBytes(e, 32)
    }

    private fun buildSigMsg(
        tx: Transaction,
        inputIndex: Int,
        prevoutAmounts: List<Long>,
        prevoutSpks: List<ByteArray>,
        hashType: Int,
        extScript: ByteArray?,
        leafVersion: Int,
    ): ByteArray {
        require(inputIndex in tx.inputs.indices) { "input index out of range" }
        require(prevoutAmounts.size == tx.inputs.size) { "amount count mismatch" }
        require(prevoutSpks.size == tx.inputs.size) { "scriptPubKey count mismatch" }
        val base = hashType and 0x03
        val anyoneCanPay = (hashType and SIGHASH_ANYONECANPAY) != 0
        val allowedBits = 0x03 or 0x80
        require(
            hashType == SIGHASH_DEFAULT_TAPROOT ||
                (base in SIGHASH_ALL..SIGHASH_SINGLE && (hashType and allowedBits.inv()) == 0),
        ) { "Unsupported taproot sighash type $hashType" }

        fun sha(vararg parts: ByteArray): ByteArray = Hashes.sha256(Bytes.concat(*parts))

        val msg = ByteArrayOutputStream()

        fun shaAll(items: (Int) -> ByteArray): ByteArray {
            val stream = ByteArrayOutputStream()
            for (i in tx.inputs.indices) stream.write(items(i))
            return Hashes.sha256(stream.toByteArray())
        }

        msg.write(0x00) // sig_hash_epoch
        msg.write(hashType)
        msg.write(Bytes.uint32LE(tx.version))
        msg.write(Bytes.uint32LE(tx.lockTime))

        if (!anyoneCanPay) {
            // sha_prevouts
            val prevouts = ByteArrayOutputStream()
            val amounts = ByteArrayOutputStream()
            val spks = ByteArrayOutputStream()
            val seqs = ByteArrayOutputStream()
            for (i in tx.inputs.indices) {
                prevouts.write(tx.inputs[i].prevTxid)
                prevouts.write(Bytes.uint32LE(tx.inputs[i].prevIndex))
                amounts.write(Bytes.uint64LE(prevoutAmounts[i]))
                spks.write(Bytes.varbytes(prevoutSpks[i]))
                seqs.write(Bytes.uint32LE(tx.inputs[i].sequence))
            }
            msg.write(Hashes.sha256(prevouts.toByteArray()))
            msg.write(Hashes.sha256(amounts.toByteArray()))
            msg.write(Hashes.sha256(spks.toByteArray()))
            msg.write(Hashes.sha256(seqs.toByteArray()))
        }

        if (base != SIGHASH_NONE && base != SIGHASH_SINGLE) {
            val outputs = ByteArrayOutputStream()
            for (o in tx.outputs) {
                outputs.write(Bytes.uint64LE(o.value))
                outputs.write(Bytes.varbytes(o.scriptPubKey))
            }
            msg.write(Hashes.sha256(outputs.toByteArray()))
        }

        // spend_type = ext_flag * 2 + annex_present (annex is never used here)
        msg.write(((if (extScript != null) 2 else 0)))

        if (anyoneCanPay) {
            val inp = tx.inputs[inputIndex]
            msg.write(inp.prevTxid)
            msg.write(Bytes.uint32LE(inp.prevIndex))
            msg.write(Bytes.uint64LE(prevoutAmounts[inputIndex]))
            msg.write(Bytes.varbytes(prevoutSpks[inputIndex]))
            msg.write(Bytes.uint32LE(inp.sequence))
        } else {
            msg.write(Bytes.uint32LE(inputIndex.toLong())) // input_index
        }

        if (base == SIGHASH_SINGLE) {
            if (inputIndex < tx.outputs.size) {
                val o = tx.outputs[inputIndex]
                val out = Bytes.uint64LE(o.value) + Bytes.varbytes(o.scriptPubKey)
                msg.write(Hashes.sha256(out))
            } else {
                msg.write(ByteArray(32))
            }
        }

        // Script path (BIP-342): the executed leaf's script and version.
        if (extScript != null) {
            msg.write(Bytes.varbytes(extScript))
            msg.write(leafVersion)
        }

        return msg.toByteArray()
    }
}
