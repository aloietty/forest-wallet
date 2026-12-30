package com.bitcoinwallet.core.script

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Base58Check
import com.bitcoinwallet.core.crypto.Bech32
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex

enum class OutputType { P2PKH, P2SH, P2WPKH, P2WSH, P2TR, OP_RETURN, UNKNOWN }

/** Decoded OP_RETURN payload. */
data class OpReturnData(
    val hex: String,
    /** Printable UTF-8 rendering, when the data is valid UTF-8 text. */
    val utf8: String?,
    val byteSize: Int,
)

data class DecodedOutput(
    val valueSats: Long,
    val scriptPubKeyHex: String,
    val type: OutputType,
    /** Address for this output, when the script matches a known address type. */
    val address: String?,
    val opReturn: OpReturnData?,
)

data class DecodedInput(
    val txid: String,
    val vout: Long,
    val sequence: Long,
    val scriptSigHex: String,
    val witnessHex: List<String>,
    /** Previous output value, when known (PSBT witness utxo / signed tx of ours). */
    val prevValueSats: Long?,
    val prevAddress: String?,
    val prevScriptPubKeyHex: String?,
)

data class DecodedTx(
    val txid: String,
    val version: Long,
    val locktime: Long,
    val size: Int,
    val vsize: Long,
    val weight: Long,
    val segwit: Boolean,
    /** Any input sequence < 0xfffffffe signals BIP-125 replaceability. */
    val rbf: Boolean,
    val inputs: List<DecodedInput>,
    val outputs: List<DecodedOutput>,
)

data class MultisigInfo(val m: Int, val n: Int, val pubKeysHex: List<String>)

data class DecodedPsbtInput(
    val base: DecodedInput,
    val witnessScriptHex: String?,
    val redeemScriptHex: String?,
    val multisig: MultisigInfo?,
    /** Pubkeys (hex) that already carry a signature. */
    val signedBy: List<String>,
    /** pubkey hex -> "fingerprint/path" origin. */
    val derivations: List<Pair<String, String>>,
    val sighashType: Int?,
)

data class DecodedPsbt(
    val tx: DecodedTx,
    val feeSats: Long?,
    val feeRateSatVb: Double?,
    val inputs: List<DecodedPsbtInput>,
    val signaturesHave: Int,
    val signaturesRequired: Int,
    val complete: Boolean,
)

/** Decodes raw transactions and PSBTs into human-readable structures. */
object TxDcd {

    fun decode(tx: Transaction, network: NetworkType = NetworkType.MAINNET): DecodedTx {
        val serialized = tx.serialize()
        val inputSumKnown: List<Long?> = tx.inputs.map { null }
        require(inputSumKnown.size == tx.inputs.size)
        return DecodedTx(
            txid = tx.txid(),
            version = tx.version,
            locktime = tx.lockTime,
            size = serialized.size,
            vsize = tx.vsize(),
            weight = tx.weight(),
            segwit = tx.hasWitness(),
            rbf = tx.inputs.any { it.sequence < 0xfffffffeL },
            inputs = tx.inputs.map { i ->
                DecodedInput(
                    txid = Hex.encode(Bytes.reversed(i.prevTxid)),
                    vout = i.prevIndex,
                    sequence = i.sequence,
                    scriptSigHex = Hex.encode(i.scriptSig),
                    witnessHex = i.witness?.map { Hex.encode(it) } ?: emptyList(),
                    prevValueSats = null,
                    prevAddress = null,
                    prevScriptPubKeyHex = null,
                )
            },
            outputs = tx.outputs.map { o -> decodeOutput(o.value, o.scriptPubKey, network) },
        )
    }

    fun decodeOutput(value: Long, spk: ByteArray, network: NetworkType = NetworkType.MAINNET): DecodedOutput {
        val type = classify(spk)
        return DecodedOutput(
            valueSats = value,
            scriptPubKeyHex = Hex.encode(spk),
            type = type,
            address = addressFor(spk, network),
            opReturn = if (type == OutputType.OP_RETURN) opReturnOf(spk) else null,
        )
    }

    fun classify(spk: ByteArray): OutputType = when {
        spk.size == 25 && spk[0] == 0x76.toByte() && spk[1] == 0xa9.toByte() &&
            spk[23] == 0x88.toByte() && spk[24] == 0xac.toByte() -> OutputType.P2PKH

        spk.size == 23 && spk[0] == 0xa9.toByte() && spk[22] == 0x87.toByte() -> OutputType.P2SH

        spk.size == 22 && spk[0] == 0x00.toByte() && spk[1] == 0x14.toByte() -> OutputType.P2WPKH

        spk.size == 34 && spk[0] == 0x00.toByte() && spk[1] == 0x20.toByte() -> OutputType.P2WSH

        spk.size == 34 && spk[0] == 0x51.toByte() && spk[1] == 0x20.toByte() -> OutputType.P2TR

        spk.isNotEmpty() && spk[0] == 0x6a.toByte() -> OutputType.OP_RETURN

        else -> OutputType.UNKNOWN
    }

    /** Reconstructs the address for a scriptPubKey in the context of a network. */
    fun addressFor(spk: ByteArray, network: NetworkType): String? = when (classify(spk)) {
        OutputType.P2PKH -> Base58Check.encode(
            byteArrayOf(if (network == NetworkType.MAINNET) 0x00 else 0x6f) + spk.copyOfRange(3, 23),
        )
        OutputType.P2SH -> Base58Check.encode(
            byteArrayOf(if (network == NetworkType.MAINNET) 0x05 else 0xc4.toByte()) + spk.copyOfRange(2, 22),
        )
        OutputType.P2WPKH -> Bech32.segwitEncode(network.bech32Hrp, 0, spk.copyOfRange(2, 22))
        OutputType.P2WSH -> Bech32.segwitEncode(network.bech32Hrp, 0, spk.copyOfRange(2, 34))
        OutputType.P2TR -> Bech32.segwitEncode(network.bech32Hrp, 1, spk.copyOfRange(2, 34))
        else -> null
    }

    /** Extracts the first data push of an OP_RETURN script. */
    fun opReturnOf(spk: ByteArray): OpReturnData? {
        if (spk.isEmpty() || spk[0] != 0x6a.toByte()) return null
        var pos = 1
        var len = -1
        when {
            pos < spk.size && spk[pos] in 0x01..0x4b -> {
                len = spk[pos].toInt(); pos += 1
            }
            pos < spk.size && spk[pos] == 0x4c.toByte() && pos + 1 < spk.size -> {
                len = spk[pos + 1].toInt() and 0xff; pos += 2
            }
            pos < spk.size && spk[pos] == 0x4d.toByte() && pos + 2 < spk.size -> {
                len = (spk[pos + 1].toInt() and 0xff) or ((spk[pos + 2].toInt() and 0xff) shl 8); pos += 3
            }
            else -> return OpReturnData(hex = "", utf8 = null, byteSize = 0)
        }
        if (len < 0 || pos + len > spk.size) return OpReturnData("", null, 0)
        val data = spk.copyOfRange(pos, pos + len)
        val utf8 = data.decodeToString(throwOnInvalidSequence = false)
            .takeIf { it.all { ch -> !ch.isISOControl() || ch == '\n' || ch == '\r' || ch == '\t' } }
        return OpReturnData(hex = Hex.encode(data), utf8 = utf8, byteSize = data.size)
    }

    /** Builds a standard OP_RETURN script: OP_RETURN <push data>. */
    fun opReturnScript(data: ByteArray): ByteArray {
        require(data.size <= 80) { "OP_RETURN data exceeds the 80-byte standardness limit" }
        val out = ArrayList<Byte>(2 + data.size)
        out.add(0x6a)
        when {
            data.size < 0x4c -> out.add(data.size.toByte())
            data.size <= 0xff -> {
                out.add(0x4c); out.add(data.size.toByte())
            }
            else -> {
                out.add(0x4d)
                out.add((data.size and 0xff).toByte())
                out.add((data.size shr 8).toByte())
            }
        }
        for (b in data) out.add(b)
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- PSBT

    fun decodePsbt(psbt: Psbt, network: NetworkType): DecodedPsbt {
        val tx = psbt.unsignedTx
            ?: throw com.bitcoinwallet.core.psbt.PsbtException("PSBT has no unsigned transaction")
        val base = decode(tx, network)
        val inputs = tx.inputs.mapIndexed { i, raw ->
            val psbtInput = psbt.inputs.getOrNull(i)
            val witnessUtxo = psbtInput?.witnessUtxo
            var prevValue: Long? = null
            var prevSpk: ByteArray? = null
            if (witnessUtxo != null && witnessUtxo.size > 9) {
                prevValue = Bytes.readUint64LE(witnessUtxo, 0)
                val (scriptLen, afterLen) = Bytes.readVarint(witnessUtxo, 8)
                if (afterLen + scriptLen.toInt() == witnessUtxo.size) {
                    prevSpk = witnessUtxo.copyOfRange(afterLen, witnessUtxo.size)
                }
            }
            val ws = psbtInput?.witnessScript
            val multisig = ws?.let { w ->
                Scripts.parseMultisigScript(w)?.let { ms ->
                    MultisigInfo(ms.m, ms.pubKeys.size, ms.pubKeys.map { Hex.encode(it) })
                }
            }
            DecodedPsbtInput(
                base = base.inputs[i].copy(
                    prevValueSats = prevValue,
                    prevAddress = prevSpk?.let { addressFor(it, network) },
                    prevScriptPubKeyHex = prevSpk?.let { Hex.encode(it) },
                ),
                witnessScriptHex = ws?.let { Hex.encode(it) },
                redeemScriptHex = psbtInput?.redeemScript?.let { Hex.encode(it) },
                multisig = multisig,
                signedBy = psbtInput?.partialSigs?.keys?.toList() ?: emptyList(),
                derivations = psbtInput?.bip32Derivations?.entries?.map { (pub, der) ->
                    pub to "${Hex.encode(der.masterFingerprint)}/${
                        der.path.joinToString("/") { el ->
                            if (el >= 0x80000000L) "${el and 0x7fffffffL}h" else "$el"
                        }
                    }"
                } ?: emptyList(),
                sighashType = psbtInput?.sigHashType,
            )
        }
        val (have, need) = psbt.signatureProgress()
        val fee = run {
            val inSum = psbt.inputs.mapNotNull { it.witnessUtxo }.takeIf { it.size == psbt.inputs.size }
                ?.sumOf { Bytes.readUint64LE(it, 0) }
            val outSum = tx.outputs.sumOf { it.value }
            inSum?.let { it - outSum }
        }
        val vsizeEst = com.bitcoinwallet.core.wallet.TxSizes.TX_OVERHEAD_VB +
            tx.inputs.size * com.bitcoinwallet.core.wallet.TxSizes.p2wpkhInputVb() +
            tx.outputs.sumOf { com.bitcoinwallet.core.wallet.TxSizes.outputVb(it.scriptPubKey.size) }
        return DecodedPsbt(
            tx = base,
            feeSats = fee,
            feeRateSatVb = fee?.let { it.toDouble() / vsizeEst },
            inputs = inputs,
            signaturesHave = have,
            signaturesRequired = need,
            complete = psbt.isComplete(),
        )
    }
}
