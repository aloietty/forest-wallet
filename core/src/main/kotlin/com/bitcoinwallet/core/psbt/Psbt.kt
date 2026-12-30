package com.bitcoinwallet.core.psbt

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.crypto.Schnorr
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.Scripts
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.util.Base64

class PsbtException(message: String) : Exception(message)

/** BIP-32 origin info attached to a pubkey inside a PSBT. */
class Bip32Derivation(
    val masterFingerprint: ByteArray,
    val path: List<Long>, // hardened entries have the 0x80000000 bit set
)

/** BIP-371 taproot BIP-32 derivation: x-only key -> (fingerprint, path, leaf hashes). */
class TapDerivation(
    val masterFingerprint: ByteArray,
    val path: List<Long>,
    val leafHashes: List<ByteArray> = emptyList(),
)

/** BIP-371 PSBT_IN_TAP_LEAF_SCRIPT: a revealed leaf with its control block. */
class TapLeafScript(
    val script: ByteArray,
    val controlBlock: ByteArray,
    val leafHash: ByteArray,
)

class PsbtInput(
    /** Serialized transaction output: value(8 LE) + varbytes(scriptPubKey). */
    var witnessUtxo: ByteArray? = null,
    var nonWitnessUtxo: ByteArray? = null,
    var witnessScript: ByteArray? = null,
    var redeemScript: ByteArray? = null,
    var sigHashType: Int? = null,
    /** pubkey hex -> signature bytes (DER sig + 1-byte sighash type). */
    val partialSigs: LinkedHashMap<String, ByteArray> = LinkedHashMap(),
    val bip32Derivations: LinkedHashMap<String, Bip32Derivation> = LinkedHashMap(),
    var finalScriptWitness: List<ByteArray>? = null,
    var finalScriptSig: ByteArray? = null,
    /** BIP-371: 64/65-byte taproot key-path signature. */
    var tapKeySig: ByteArray? = null,
    /** BIP-371: 32-byte x-only internal key. */
    var tapInternalKey: ByteArray? = null,
    /** BIP-371: 32-byte taproot merkle root of the output script tree (if any). */
    var tapMerkleRoot: ByteArray? = null,
    val tapBip32Derivations: LinkedHashMap<String, TapDerivation> = LinkedHashMap(),
    /** BIP-371: script-path signatures; key = hex(x-only pubkey) + hex(leaf hash). */
    val tapScriptSigs: LinkedHashMap<String, ByteArray> = LinkedHashMap(),
    /** BIP-371 leaf scripts: leaf-hash hex → script + control block. */
    val tapLeafScripts: LinkedHashMap<String, TapLeafScript> = LinkedHashMap(),
)

class PsbtOutput(
    var witnessScript: ByteArray? = null,
    var redeemScript: ByteArray? = null,
    val bip32Derivations: LinkedHashMap<String, Bip32Derivation> = LinkedHashMap(),
)

/** Input script classification used for signing and finalization. */
enum class InputScriptKind { P2WSH_MULTISIG, P2WPKH, P2SH_P2WPKH, P2PKH, P2TR, UNKNOWN }

/**
 * Partially Signed Bitcoin Transaction (BIP-174 + BIP-371 taproot fields).
 * Supports P2WPKH, P2WSH multisig, P2SH-P2WPKH, P2PKH and P2TR key-path inputs:
 * build, sign, merge, finalize, extract.
 */
class Psbt(
    var unsignedTx: Transaction? = null,
    var globalVersion: Long? = null,
) {
    val inputs = mutableListOf<PsbtInput>()
    val outputs = mutableListOf<PsbtOutput>()

    fun txid(): String = unsignedTx?.txid() ?: throw PsbtException("PSBT has no transaction")

    // ---- input inspection --------------------------------------------------

    /** (amount, scriptPubKey) of an input's prevout from witness_utxo or non_witness_utxo. */
    private fun prevoutOf(input: PsbtInput): Pair<Long, ByteArray>? {
        input.witnessUtxo?.let { utxo ->
            if (utxo.size < 9) return null
            val amount = Bytes.readUint64LE(utxo, 0)
            val (scriptLen, afterLen) = try {
                Bytes.readVarint(utxo, 8)
            } catch (e: Exception) {
                return null
            }
            if (afterLen + scriptLen.toInt() != utxo.size) return null
            return Pair(amount, utxo.copyOfRange(afterLen, utxo.size))
        }
        input.nonWitnessUtxo?.let { raw ->
            val tx = Transaction.parse(raw)
            val idx = unsignedTx?.inputs?.getOrNull(inputs.indexOf(input))?.prevIndex ?: return null
            val out = tx.outputs.getOrNull(idx.toInt()) ?: return null
            return Pair(out.value, out.scriptPubKey)
        }
        return null
    }

    fun inputScriptKind(index: Int): InputScriptKind {
        val input = inputs[index]
        if (input.witnessScript != null) return InputScriptKind.P2WSH_MULTISIG
        val spk = prevoutOf(input)?.second ?: return InputScriptKind.UNKNOWN
        return classifyScriptPubKey(spk, input.redeemScript)
    }

    private fun classifyScriptPubKey(spk: ByteArray, redeemScript: ByteArray?): InputScriptKind {
        return when {
            spk.size == 34 && spk[0] == 0x51.toByte() && spk[1] == 32.toByte() -> InputScriptKind.P2TR
            spk.size == 23 && spk[0] == 0xa9.toByte() && spk[1] == 20.toByte() && spk[22] == 0x87.toByte() &&
                redeemScript != null && redeemScript.size == 22 &&
                redeemScript[0] == 0x00.toByte() && redeemScript[1] == 20.toByte() -> InputScriptKind.P2SH_P2WPKH
            spk.size == 25 && spk[0] == 0x76.toByte() && spk[1] == 0xa9.toByte() &&
                spk[2] == 20.toByte() && spk[23] == 0x88.toByte() && spk[24] == 0xac.toByte() -> InputScriptKind.P2PKH
            spk.size == 22 && spk[0] == 0x00.toByte() && spk[1] == 20.toByte() -> InputScriptKind.P2WPKH
            else -> InputScriptKind.UNKNOWN
        }
    }

    // ---- signing ---------------------------------------------------------

    /**
     * Signs the given input with a private key if that key participates in the input's script.
     * Dispatches on the input's script type (P2WPKH, P2WSH multisig, P2SH-P2WPKH,
     * P2PKH legacy, P2TR taproot key path). Returns true when a signature was added.
     *
     * The sighash type comes from [hashTypeOverride] (user choice), else the PSBT's
     * declared PSBT_IN_SIGHASH_TYPE, else the default for the script type
     * (SIGHASH_ALL, or SIGHASH_DEFAULT on taproot). The chosen type is written back
     * into the PSBT so finalizers and other signers can see it.
     */
    /**
     * Signs one leaf of a taproot script-path spend (BIP-342). The signature
     * is stored in PSBT_IN_TAP_SCRIPT_SIG keyed by x-only pubkey + leaf hash,
     * always with an explicit sighash type byte (SIGHASH_DEFAULT is invalid
     * for script-path signatures).
     */
    fun signTapScriptInput(
        inputIndex: Int,
        privKey: BigInteger,
        pubKey: ByteArray,
        leafHashHex: String,
        script: ByteArray,
        hashType: Int = Sighash.SIGHASH_ALL,
    ): Boolean {
        val tx = unsignedTx ?: throw PsbtException("No unsigned transaction")
        require(inputIndex in inputs.indices) { "input index out of range" }
        val input = inputs[inputIndex]
        val xonly = Taproot.xonly(pubKey)
        val key = Hex.encode(xonly) + leafHashHex
        if (key in input.tapScriptSigs) return false

        val amounts = mutableListOf<Long>()
        val spks = mutableListOf<ByteArray>()
        for (i in inputs.indices) {
            val po = prevoutOf(inputs[i])
                ?: throw PsbtException("Taproot signing needs prevout data for every input (input $i missing)")
            amounts.add(po.first)
            spks.add(po.second)
        }
        val sighash = Sighash.bip341ScriptSigHash(tx, inputIndex, amounts, spks, hashType, script)
        // x-only convention: the signing key is the even-Y form
        val effPriv = if (Ecc.pubKeyFromPriv(privKey)[0] == 0x02.toByte()) privKey
        else Ecc.CURVE_ORDER.subtract(privKey)
        val sig = Schnorr.sign(sighash, effPriv)
        input.tapScriptSigs[key] = sig + byteArrayOf(hashType.toByte())
        return true
    }

    fun signInput(inputIndex: Int, privKey: BigInteger, pubKey: ByteArray, hashTypeOverride: Int? = null): Boolean {
        val tx = unsignedTx ?: throw PsbtException("No unsigned transaction")
        require(inputIndex in inputs.indices) { "input index out of range" }
        val input = inputs[inputIndex]
        val pubHex = Hex.encode(pubKey)

        val prevout = prevoutOf(input)
            ?: throw PsbtException("Input $inputIndex has no prevout information (witness/non-witness utxo)")
        val (amount, scriptPubKey) = prevout

        val isTaproot = scriptPubKey.size == 34 &&
            scriptPubKey[0] == 0x51.toByte() && scriptPubKey[1] == 32.toByte()
        val defaultType = if (isTaproot) Sighash.SIGHASH_DEFAULT_TAPROOT else Sighash.SIGHASH_ALL
        val hashType = hashTypeOverride ?: input.sigHashType ?: defaultType
        if (isTaproot) {
            require(
                hashType == Sighash.SIGHASH_DEFAULT_TAPROOT || Sighash.isValidEcdaHashType(hashType),
            ) { "Unsupported taproot sighash type 0x${hashType.toString(16)}" }
        } else {
            require(Sighash.isValidEcdaHashType(hashType)) {
                "Unsupported sighash type 0x${hashType.toString(16)}"
            }
        }
        val witnessScript = input.witnessScript

        when {
            // ---- P2WSH multisig (or generic witness script)
            witnessScript != null -> {
                val ms = Scripts.parseMultisigScript(witnessScript)
                    ?: throw PsbtException("Unsupported (non-multisig) witness script")
                if (!ms.pubKeys.any { it.contentEquals(pubKey) }) return false
                if (!scriptPubKey.contentEquals(Scripts.p2wshScriptPubKey(witnessScript))) {
                    throw PsbtException("Witness script does not match the input's scriptPubKey")
                }
                val sighash = Sighash.bip143SigHash(tx, inputIndex, Sighash.p2wshScriptCode(witnessScript), amount, hashType)
                val sig = Ecc.sign(sighash, privKey)
                input.partialSigs[pubHex] = sig.toDer() + byteArrayOf(hashType.toByte())
                recordHashType(input, hashType, defaultType)
                return true
            }

            // ---- Taproot key path
            isTaproot -> {
                val program = scriptPubKey.copyOfRange(2, 34)
                // Our key must tweak to the output key committed in the scriptPubKey.
                // The tweak includes the input's merkle root when the output has a
                // script tree (PSBT_IN_TAP_MERKLE_ROOT, BIP-371).
                if (!Taproot.outputKey(pubKey, input.tapMerkleRoot).contentEquals(program)) return false
                if (input.tapKeySig != null) return false
                val amounts = mutableListOf<Long>()
                val spks = mutableListOf<ByteArray>()
                for (i in inputs.indices) {
                    val po = prevoutOf(inputs[i])
                        ?: throw PsbtException("Taproot signing needs prevout data for every input (input $i missing)")
                    amounts.add(po.first)
                    spks.add(po.second)
                }
                val sighash = Sighash.bip341SigHash(tx, inputIndex, amounts, spks, hashType)
                input.tapKeySig = Taproot.signKeyPath(sighash, privKey, pubKey, hashType, input.tapMerkleRoot)
                recordHashType(input, hashType, defaultType)
                return true
            }

            // ---- Nested SegWit P2SH-P2WPKH
            scriptPubKey.size == 23 && scriptPubKey[0] == 0xa9.toByte() &&
                input.redeemScript != null && input.redeemScript!!.size == 22 -> {
                val redeem = input.redeemScript!!
                if (redeem[0] != 0x00.toByte() || redeem[1] != 20.toByte()) {
                    throw PsbtException("Unsupported redeem script inside P2SH")
                }
                if (!Hashes.hash160(pubKey).contentEquals(redeem.copyOfRange(2, 22))) return false
                val scriptCode = Sighash.p2wpkhScriptCode(Hashes.hash160(pubKey))
                val sighash = Sighash.bip143SigHash(tx, inputIndex, scriptCode, amount, hashType)
                val sig = Ecc.sign(sighash, privKey)
                input.partialSigs[pubHex] = sig.toDer() + byteArrayOf(hashType.toByte())
                recordHashType(input, hashType, defaultType)
                return true
            }

            // ---- Legacy P2PKH
            scriptPubKey.size == 25 && scriptPubKey[0] == 0x76.toByte() && scriptPubKey[1] == 0xa9.toByte() -> {
                if (!Hashes.hash160(pubKey).contentEquals(scriptPubKey.copyOfRange(3, 23))) return false
                val sighash = Sighash.legacySigHash(tx, inputIndex, scriptPubKey, hashType)
                val sig = Ecc.sign(sighash, privKey)
                input.partialSigs[pubHex] = sig.toDer() + byteArrayOf(hashType.toByte())
                recordHashType(input, hashType, defaultType)
                return true
            }

            // ---- Native P2WPKH
            scriptPubKey.size == 22 && scriptPubKey[0] == 0x00.toByte() && scriptPubKey[1] == 20.toByte() -> {
                if (!Hashes.hash160(pubKey).contentEquals(scriptPubKey.copyOfRange(2, 22))) return false
                val scriptCode = Sighash.p2wpkhScriptCode(Hashes.hash160(pubKey))
                val sighash = Sighash.bip143SigHash(tx, inputIndex, scriptCode, amount, hashType)
                val sig = Ecc.sign(sighash, privKey)
                input.partialSigs[pubHex] = sig.toDer() + byteArrayOf(hashType.toByte())
                recordHashType(input, hashType, defaultType)
                return true
            }

            else -> throw PsbtException("Unsupported input script type")
        }
    }

    /** Non-default sighash types are recorded so other signers/finalizers see them. */
    private fun recordHashType(input: PsbtInput, hashType: Int, defaultType: Int) {
        if (hashType != defaultType) input.sigHashType = hashType
    }

    /** Signs every input where the key participates. Returns number of signatures added. */
    fun signAll(privKey: BigInteger, pubKey: ByteArray, overrides: Map<Int, Int> = emptyMap()): Int {
        var added = 0
        for (i in inputs.indices) {
            if (trySign(i, privKey, pubKey, overrides[i])) added++
        }
        return added
    }

    private fun trySign(i: Int, privKey: BigInteger, pubKey: ByteArray, hashTypeOverride: Int? = null): Boolean = try {
        signInput(i, privKey, pubKey, hashTypeOverride)
    } catch (e: PsbtException) {
        false
    }

    // ---- merging / progress ----------------------------------------------

    /** Merges signatures and metadata from another PSBT of the same transaction. */
    fun merge(other: Psbt) {
        val mine = unsignedTx ?: throw PsbtException("No unsigned transaction")
        val theirs = other.unsignedTx ?: throw PsbtException("Imported PSBT has no transaction")
        if (!mine.txidBytes().contentEquals(theirs.txidBytes())) {
            throw PsbtException("The imported PSBT is for a different transaction")
        }
        if (inputs.size != other.inputs.size) throw PsbtException("Input count mismatch")
        for (i in inputs.indices) {
            val a = inputs[i]
            val b = other.inputs[i]
            for ((pub, sig) in b.partialSigs) {
                if (pub !in a.partialSigs) a.partialSigs[pub] = sig
            }
            for ((pub, der) in b.bip32Derivations) {
                if (pub !in a.bip32Derivations) a.bip32Derivations[pub] = der
            }
            for ((pub, der) in b.tapBip32Derivations) {
                if (pub !in a.tapBip32Derivations) a.tapBip32Derivations[pub] = der
            }
            if (a.witnessScript == null) a.witnessScript = b.witnessScript
            if (a.redeemScript == null) a.redeemScript = b.redeemScript
            if (a.sigHashType == null) a.sigHashType = b.sigHashType
            if (a.witnessUtxo == null) a.witnessUtxo = b.witnessUtxo
            if (a.nonWitnessUtxo == null) a.nonWitnessUtxo = b.nonWitnessUtxo
            if (a.tapKeySig == null) a.tapKeySig = b.tapKeySig
            if (a.tapInternalKey == null) a.tapInternalKey = b.tapInternalKey
            if (a.tapMerkleRoot == null) a.tapMerkleRoot = b.tapMerkleRoot
            for ((k, sig) in b.tapScriptSigs) {
                if (k !in a.tapScriptSigs) a.tapScriptSigs[k] = sig
            }
            for ((k, ls) in b.tapLeafScripts) {
                if (k !in a.tapLeafScripts) a.tapLeafScripts[k] = ls
            }
            if (a.finalScriptWitness == null) a.finalScriptWitness = b.finalScriptWitness
            if (a.finalScriptSig == null) a.finalScriptSig = b.finalScriptSig
        }
        for (i in outputs.indices) {
            val a = outputs[i]
            val b = other.outputs.getOrNull(i) ?: continue
            for ((pub, der) in b.bip32Derivations) {
                if (pub !in a.bip32Derivations) a.bip32Derivations[pub] = der
            }
            if (a.witnessScript == null) a.witnessScript = b.witnessScript
        }
    }

    private fun isTaprootInput(input: PsbtInput): Boolean {
        if (input.tapKeySig != null || input.tapInternalKey != null) return true
        val spk = prevoutOf(input)?.second ?: return false
        return spk.size == 34 && spk[0] == 0x51.toByte() && spk[1] == 32.toByte()
    }

    /** (signatures present, signatures required) — the minimum across all inputs. */
    fun signatureProgress(): Pair<Int, Int> {
        var have = Int.MAX_VALUE
        var required = Int.MAX_VALUE
        for ((i, input) in inputs.withIndex()) {
            val ws = input.witnessScript
            when {
                ws != null -> {
                    val ms = Scripts.parseMultisigScript(ws)
                        ?: throw PsbtException("Unsupported witness script")
                    val haveHere = ms.pubKeys.count { Hex.encode(it) in input.partialSigs }
                    if (haveHere < have) have = haveHere
                    if (ms.m < required) required = ms.m
                }

                isTaprootInput(input) -> {
                    // a directly-finalized witness (e.g. an applied FROST
                    // script-path signature) satisfies the input by itself
                    val haveHere = when {
                        input.finalScriptWitness != null || input.finalScriptSig != null -> 1
                        input.tapKeySig != null -> 1
                        else -> 0
                    }
                    if (haveHere < have) have = haveHere
                    if (1 < required) required = 1
                }

                else -> {
                    // A finalized input satisfies the requirement by itself; never
                    // double-count a partial sig AND its final script witness.
                    val haveHere = maxOf(
                        input.partialSigs.size,
                        if (input.finalScriptWitness != null || input.finalScriptSig != null) 1 else 0,
                    )
                    if (haveHere < have) have = haveHere
                    if (1 < required) required = 1
                }
            }
        }
        if (have == Int.MAX_VALUE) have = 0
        if (required == Int.MAX_VALUE) required = 0
        return Pair(have, required)
    }

    fun isComplete(): Boolean = signatureProgress().let { (have, need) -> need > 0 && have >= need }

    // ---- finalization ------------------------------------------------------

    fun finalizeInput(index: Int, preimages: Map<String, ByteArray> = emptyMap()) {
        val input = inputs[index]
        if (input.finalScriptWitness != null || input.finalScriptSig != null) return

        if (input.witnessScript != null) {
            // P2WSH multisig
            val ms = Scripts.parseMultisigScript(input.witnessScript!!)
                ?: throw PsbtException("Unsupported witness script for finalization")
            val sigs = mutableListOf<ByteArray>()
            for (pub in ms.pubKeys) {
                val sig = input.partialSigs[Hex.encode(pub)] ?: continue
                sigs.add(sig)
                if (sigs.size == ms.m) break
            }
            if (sigs.size < ms.m) {
                throw PsbtException("Only ${sigs.size} of ${ms.m} required signatures collected")
            }
            // CHECKMULTISIG pops a dummy element first
            input.finalScriptWitness = listOf(ByteArray(0)) + sigs + listOf(input.witnessScript!!)
            return
        }

        if (isTaprootInput(input)) {
            // key path when a key signature exists…
            input.tapKeySig?.let {
                input.finalScriptWitness = listOf(it)
                return
            }
            // …otherwise try every revealed leaf (BIP-371) until one satisfies
            for ((leafHashHex, ls) in input.tapLeafScripts) {
                val ast = TapscriptSatisfier.parse(ls.script)
                    ?: continue // unrecognized script pattern
                val sigs = input.tapScriptSigs.entries
                    .filter { it.key.endsWith(leafHashHex) }
                    .associate { (it.key.substring(0, 64)) to it.value }
                // preimages may be keyed by the leaf hash (our send flow) or
                // directly by the secret's sha256 — support both
                val pre = preimages[leafHashHex]
                val preMap: Map<String, ByteArray> = if (pre != null) {
                    TapscriptSatisfier.secretHashes(ls.script).associateWith { pre }
                } else {
                    preimages
                }
                val items = TapscriptSatisfier.satisfy(ast, sigs, preMap) ?: continue
                input.finalScriptWitness = items + listOf(ls.script, ls.controlBlock)
                return
            }
            throw PsbtException(
                "No satisfiable taproot script path — missing signatures or preimage, " +
                    "or the leaf's timelock has not matured",
            )
        }

        val spk = prevoutOf(input)?.second
            ?: throw PsbtException("Input $index has no prevout information")

        when (classifyScriptPubKey(spk, input.redeemScript)) {
            InputScriptKind.P2SH_P2WPKH -> {
                val redeem = input.redeemScript!!
                val entry = input.partialSigs.entries.firstOrNull()
                    ?: throw PsbtException("No signature for P2SH-P2WPKH input")
                input.finalScriptWitness = listOf(entry.value, Hex.decode(entry.key))
                input.finalScriptSig = Bytes.varbytes(redeem)
            }

            InputScriptKind.P2PKH -> {
                val entry = input.partialSigs.entries.firstOrNull()
                    ?: throw PsbtException("No signature for P2PKH input")
                input.finalScriptSig = Bytes.varbytes(entry.value) + Bytes.varbytes(Hex.decode(entry.key))
            }

            InputScriptKind.P2WPKH -> {
                val entry = input.partialSigs.entries.firstOrNull()
                    ?: throw PsbtException("No signature for P2WPKH input")
                input.finalScriptWitness = listOf(entry.value, Hex.decode(entry.key))
            }

            else -> throw PsbtException("Cannot finalize input $index: unsupported script type")
        }
    }

    fun tryFinalizeAll(preimages: Map<String, ByteArray> = emptyMap()): Boolean = try {
        for (i in inputs.indices) finalizeInput(i, preimages)
        true
    } catch (e: PsbtException) {
        false
    }

    /** Extracts the final, fully-signed transaction. */
    fun extract(): Transaction {
        val tx = (unsignedTx ?: throw PsbtException("No unsigned transaction")).copy()
        for (i in inputs.indices) {
            tx.inputs[i].scriptSig = inputs[i].finalScriptSig?.copyOf() ?: ByteArray(0)
            val witness = inputs[i].finalScriptWitness
            tx.inputs[i].witness = witness?.map { it.copyOf() }?.toMutableList()
        }
        return tx
    }

    // ---- serialization -----------------------------------------------------

    fun serialize(): ByteArray {
        val tx = unsignedTx ?: throw PsbtException("No unsigned transaction")
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x70, 0x73, 0x62, 0x74, 0xff.toByte()))

        writeKv(out, byteArrayOf(GLOBAL_UNSIGNED_TX), tx.serialize(false))
        globalVersion?.let { writeKv(out, byteArrayOf(GLOBAL_VERSION), Bytes.uint32LE(it)) }
        out.write(0x00)

        for (input in inputs) {
            input.nonWitnessUtxo?.let { writeKv(out, byteArrayOf(INPUT_NON_WITNESS_UTXO), it) }
            input.witnessUtxo?.let { writeKv(out, byteArrayOf(INPUT_WITNESS_UTXO), it) }
            for ((pub, sig) in input.partialSigs) writeKv(out, byteArrayOf(INPUT_PARTIAL_SIG) + Hex.decode(pub), sig)
            input.sigHashType?.let { writeKv(out, byteArrayOf(INPUT_SIGHASH_TYPE), Bytes.uint32LE(it.toLong())) }
            input.redeemScript?.let { writeKv(out, byteArrayOf(INPUT_REDEEM_SCRIPT), it) }
            input.witnessScript?.let { writeKv(out, byteArrayOf(INPUT_WITNESS_SCRIPT), it) }
            for ((pub, der) in input.bip32Derivations) {
                writeKv(out, byteArrayOf(INPUT_BIP32_DERIVATION) + Hex.decode(pub), encodeDerivation(der))
            }
            input.finalScriptSig?.let { writeKv(out, byteArrayOf(INPUT_FINAL_SCRIPTSIG), it) }
            input.finalScriptWitness?.let { writeKv(out, byteArrayOf(INPUT_FINAL_SCRIPTWITNESS), encodeWitnessItems(it)) }
            input.tapKeySig?.let { writeKv(out, byteArrayOf(INPUT_TAP_KEY_SIG), it) }
            for ((k, sig) in input.tapScriptSigs) {
                // key = x-only pubkey (64 hex) + leaf hash (64 hex)
                writeKv(out, byteArrayOf(INPUT_TAP_SCRIPT_SIG) + Hex.decode(k), sig)
            }
            for (ls in input.tapLeafScripts.values) {
                writeKv(out, byteArrayOf(INPUT_TAP_LEAF_SCRIPT) + ls.leafHash + ls.controlBlock, ls.script)
            }
            for ((pub, der) in input.tapBip32Derivations) {
                writeKv(out, byteArrayOf(INPUT_TAP_BIP32_DERIVATION) + Hex.decode(pub), encodeTapDerivation(der))
            }
            input.tapInternalKey?.let { writeKv(out, byteArrayOf(INPUT_TAP_INTERNAL_KEY), it) }
            input.tapMerkleRoot?.let { writeKv(out, byteArrayOf(INPUT_TAP_MERKLE_ROOT), it) }
            out.write(0x00)
        }

        for (output in outputs) {
            output.redeemScript?.let { writeKv(out, byteArrayOf(OUTPUT_REDEEM_SCRIPT), it) }
            output.witnessScript?.let { writeKv(out, byteArrayOf(OUTPUT_WITNESS_SCRIPT), it) }
            for ((pub, der) in output.bip32Derivations) {
                writeKv(out, byteArrayOf(OUTPUT_BIP32_DERIVATION) + Hex.decode(pub), encodeDerivation(der))
            }
            out.write(0x00)
        }
        return out.toByteArray()
    }

    fun toBase64(): String = Base64.getEncoder().encodeToString(serialize())

    fun toHex(): String = com.bitcoinwallet.core.util.Hex.encode(serialize())

    companion object {
        private const val GLOBAL_UNSIGNED_TX: Byte = 0x00.toByte()
        private const val GLOBAL_VERSION: Byte = 0xfb.toByte()
        private const val INPUT_NON_WITNESS_UTXO: Byte = 0x00.toByte()
        private const val INPUT_WITNESS_UTXO: Byte = 0x01.toByte()
        private const val INPUT_PARTIAL_SIG: Byte = 0x02.toByte()
        private const val INPUT_SIGHASH_TYPE: Byte = 0x03.toByte()
        private const val INPUT_REDEEM_SCRIPT: Byte = 0x04.toByte()
        private const val INPUT_WITNESS_SCRIPT: Byte = 0x05.toByte()
        private const val INPUT_BIP32_DERIVATION: Byte = 0x06.toByte()
        private const val INPUT_FINAL_SCRIPTSIG: Byte = 0x07.toByte()
        private const val INPUT_FINAL_SCRIPTWITNESS: Byte = 0x08.toByte()
        private const val INPUT_TAP_KEY_SIG: Byte = 0x13.toByte()
        private const val INPUT_TAP_SCRIPT_SIG: Byte = 0x14.toByte()
        private const val INPUT_TAP_LEAF_SCRIPT: Byte = 0x15.toByte()
        private const val INPUT_TAP_BIP32_DERIVATION: Byte = 0x16.toByte()
        private const val INPUT_TAP_INTERNAL_KEY: Byte = 0x17.toByte()
        private const val INPUT_TAP_MERKLE_ROOT: Byte = 0x18.toByte()
        private const val OUTPUT_REDEEM_SCRIPT: Byte = 0x00.toByte()
        private const val OUTPUT_WITNESS_SCRIPT: Byte = 0x01.toByte()
        private const val OUTPUT_BIP32_DERIVATION: Byte = 0x02.toByte()

        fun parse(bytes: ByteArray): Psbt {
            val magic = byteArrayOf(0x70, 0x73, 0x62, 0x74, 0xff.toByte())
            require(bytes.size > 5 && bytes.copyOfRange(0, 5).contentEquals(magic)) {
                "Not a PSBT: bad magic bytes"
            }
            var pos = 5

            fun readVarint(): Long {
                val (value, newPos) = Bytes.readVarint(bytes, pos)
                pos = newPos
                return value
            }

            /** Returns null at map separator. */
            fun readKv(): Pair<ByteArray, ByteArray>? {
                val keyLen = readVarint().toInt()
                if (keyLen == 0) return null
                require(pos + keyLen <= bytes.size) { "PSBT truncated" }
                val key = bytes.copyOfRange(pos, pos + keyLen)
                pos += keyLen
                val valueLen = readVarint().toInt()
                require(pos + valueLen <= bytes.size) { "PSBT truncated" }
                val value = bytes.copyOfRange(pos, pos + valueLen)
                pos += valueLen
                return key to value
            }

            val psbt = Psbt()
            while (true) {
                val kv = readKv() ?: break
                val (key, value) = kv
                when (key[0]) {
                    GLOBAL_UNSIGNED_TX -> {
                        require(psbt.unsignedTx == null) { "Duplicate global tx" }
                        val tx = Transaction.parse(value)
                        require(!tx.hasWitness()) { "Global tx must not have witness data" }
                        psbt.unsignedTx = tx
                    }
                    GLOBAL_VERSION -> psbt.globalVersion = Bytes.readUint32LE(value, 0)
                    else -> Unit // tolerate unknown globals (xpubs, proprietary)
                }
            }
            val tx = psbt.unsignedTx ?: throw PsbtException("PSBT has no global unsigned transaction")

            for (i in tx.inputs.indices) {
                val input = PsbtInput()
                psbt.inputs.add(input)
                while (true) {
                    val kv = readKv() ?: break
                    val (key, value) = kv
                    when (key[0]) {
                        INPUT_NON_WITNESS_UTXO -> input.nonWitnessUtxo = value
                        INPUT_WITNESS_UTXO -> input.witnessUtxo = value
                        INPUT_PARTIAL_SIG -> input.partialSigs[Hex.encode(key.copyOfRange(1, key.size))] = value
                        INPUT_SIGHASH_TYPE -> input.sigHashType = Bytes.readUint32LE(value, 0).toInt()
                        INPUT_REDEEM_SCRIPT -> input.redeemScript = value
                        INPUT_WITNESS_SCRIPT -> input.witnessScript = value
                        INPUT_BIP32_DERIVATION ->
                            input.bip32Derivations[Hex.encode(key.copyOfRange(1, key.size))] = decodeDerivation(value)
                        INPUT_FINAL_SCRIPTSIG -> input.finalScriptSig = value
                        INPUT_FINAL_SCRIPTWITNESS -> input.finalScriptWitness = decodeWitnessItems(value)
                        INPUT_TAP_KEY_SIG -> input.tapKeySig = value
                        INPUT_TAP_SCRIPT_SIG -> {
                            require(key.size == 65) { "TAP_SCRIPT_SIG key must be pubkey x + leaf hash" }
                            input.tapScriptSigs[Hex.encode(key.copyOfRange(1, key.size))] = value
                        }
                        INPUT_TAP_LEAF_SCRIPT -> {
                            require(key.size > 33) { "TAP_LEAF_SCRIPT key must be leaf hash + control block" }
                            val leafHash = key.copyOfRange(1, 33)
                            input.tapLeafScripts[Hex.encode(leafHash)] =
                                TapLeafScript(script = value, controlBlock = key.copyOfRange(33, key.size), leafHash = leafHash)
                        }
                        INPUT_TAP_BIP32_DERIVATION ->
                            input.tapBip32Derivations[Hex.encode(key.copyOfRange(1, key.size))] = decodeTapDerivation(value)
                        INPUT_TAP_INTERNAL_KEY -> input.tapInternalKey = value
                        INPUT_TAP_MERKLE_ROOT -> input.tapMerkleRoot = value
                        else -> Unit
                    }
                }
            }

            for (i in tx.outputs.indices) {
                val output = PsbtOutput()
                psbt.outputs.add(output)
                while (true) {
                    val kv = readKv() ?: break
                    val (key, value) = kv
                    when (key[0]) {
                        OUTPUT_REDEEM_SCRIPT -> output.redeemScript = value
                        OUTPUT_WITNESS_SCRIPT -> output.witnessScript = value
                        OUTPUT_BIP32_DERIVATION ->
                            output.bip32Derivations[Hex.encode(key.copyOfRange(1, key.size))] = decodeDerivation(value)
                        else -> Unit
                    }
                }
            }
            require(pos == bytes.size) { "PSBT has trailing data" }
            return psbt
        }

        /** Parses base64 (standard, padding optional) or hex PSBT text. */
        fun parseText(text: String): Psbt {
            val cleaned = text.trim().filter { !it.isWhitespace() }
            val bytes = try {
                if (cleaned.startsWith("70736274")) {
                    com.bitcoinwallet.core.util.Hex.decode(cleaned)
                } else {
                    val b64 = if (cleaned.length % 4 == 2) "$cleaned=="
                    else if (cleaned.length % 4 == 3) "$cleaned="
                    else cleaned
                    Base64.getMimeDecoder().decode(b64)
                }
            } catch (e: Exception) {
                throw PsbtException("Could not decode PSBT text (expected base64 or hex)")
            }
            return parse(bytes)
        }

        private fun writeKv(out: ByteArrayOutputStream, key: ByteArray, value: ByteArray) {
            out.write(Bytes.varbytes(key))
            out.write(Bytes.varbytes(value))
        }

        private fun encodeDerivation(derivation: Bip32Derivation): ByteArray {
            require(derivation.masterFingerprint.size == 4)
            val out = ByteArrayOutputStream()
            out.write(derivation.masterFingerprint)
            for (p in derivation.path) out.write(Bytes.uint32LE(p))
            return out.toByteArray()
        }

        private fun decodeDerivation(value: ByteArray): Bip32Derivation {
            require(value.size >= 4 && (value.size - 4) % 4 == 0) { "Bad BIP32 derivation" }
            val fingerprint = value.copyOfRange(0, 4)
            val path = mutableListOf<Long>()
            var off = 4
            while (off < value.size) {
                path.add(Bytes.readUint32LE(value, off))
                off += 4
            }
            return Bip32Derivation(fingerprint, path)
        }

        /** BIP-371: fingerprint(4) + varint leafCount + leaf hashes + derivation path. */
        private fun encodeTapDerivation(d: TapDerivation): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(d.masterFingerprint)
            out.write(Bytes.varint(d.leafHashes.size.toLong()))
            for (h in d.leafHashes) {
                require(h.size == 32) { "Leaf hash must be 32 bytes" }
                out.write(h)
            }
            for (p in d.path) out.write(Bytes.uint32LE(p))
            return out.toByteArray()
        }

        private fun decodeTapDerivation(value: ByteArray): TapDerivation {
            require(value.size >= 5) { "Bad taproot BIP32 derivation" }
            val fingerprint = value.copyOfRange(0, 4)
            var pos = 4
            val (count, afterCount) = Bytes.readVarint(value, pos)
            pos = afterCount
            val leaves = mutableListOf<ByteArray>()
            repeat(count.toInt()) {
                require(pos + 32 <= value.size) { "Bad taproot derivation leaf" }
                leaves.add(value.copyOfRange(pos, pos + 32))
                pos += 32
            }
            require((value.size - pos) % 4 == 0) { "Bad taproot derivation path" }
            val path = mutableListOf<Long>()
            while (pos < value.size) {
                path.add(Bytes.readUint32LE(value, pos))
                pos += 4
            }
            return TapDerivation(fingerprint, path, leaves)
        }

        private fun encodeWitnessItems(items: List<ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(Bytes.varint(items.size.toLong()))
            for (item in items) out.write(Bytes.varbytes(item))
            return out.toByteArray()
        }

        private fun decodeWitnessItems(value: ByteArray): List<ByteArray> {
            var pos = 0
            val (count, newPos) = Bytes.readVarint(value, pos)
            pos = newPos
            val items = mutableListOf<ByteArray>()
            repeat(count.toInt()) {
                val (len, p2) = Bytes.readVarint(value, pos)
                pos = p2
                items.add(value.copyOfRange(pos, pos + len.toInt()))
                pos += len.toInt()
            }
            return items
        }
    }
}
