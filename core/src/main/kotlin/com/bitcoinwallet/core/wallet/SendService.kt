package com.bitcoinwallet.core.wallet

import com.bitcoinwallet.core.psbt.Bip32Derivation
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtInput
import com.bitcoinwallet.core.psbt.PsbtOutput
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.ParsedAddress
import com.bitcoinwallet.core.script.Scripts
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.explorer.ExplorerApi
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.Units
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.math.BigInteger

class SendException(message: String) : Exception(message)

/** A UTXO we can spend, along with its derivation coordinates. */
data class Spendable(
    val txid: String,
    val vout: Long,
    val valueSats: Long,
    val chain: Int,
    val index: Int,
    val confirmed: Boolean,
)

data class UtxoSet(
    val spendables: List<Spendable>,
    val confirmedSats: Long,
    val totalSats: Long,
)

sealed class SendBuildResult {
    data class ReadyToBroadcast(
        val tx: Transaction,
        val txid: String,
        val hex: String,
        val feeSats: Long,
        val vsize: Long,
        val amountSats: Long,
    ) : SendBuildResult()

    data class RequiresSignatures(
        val psbt: Psbt,
        val psbtBase64: String,
        val feeSats: Long,
        val vsizeEstimate: Long,
        val signaturesHave: Int,
        val signaturesRequired: Int,
        val amountSats: Long,
    ) : SendBuildResult()
}

/** Transaction size math for fee estimation (segwit v0 only). */
object TxSizes {
    const val TX_OVERHEAD_VB = 11L // version(4) + counts(2) + locktime(4) + marker/flag amortized
    const val BASE_INPUT_BYTES = 41L // outpoint(36) + script len(1) + sequence(4)

    fun p2wpkhInputVb(): Long = (BASE_INPUT_BYTES * 3 + 1 + (1 + 73) + (1 + 33) + BASE_INPUT_BYTES) / 4 + 1

    fun multisigInputVb(m: Int, n: Int): Long {
        val witnessScriptLen = 34L * n + 3
        // scripts over 252 bytes (n >= 8) need a 3-byte length prefix
        val scriptLenPrefix = if (witnessScriptLen < 253) 1L else 3L
        val witness = 1 + (1 + 0) + m * (1 + 73) + (scriptLenPrefix + witnessScriptLen)
        val base = BASE_INPUT_BYTES
        return (base * 3 + base + witness) / 4 + 1
    }

    fun outputVb(spkLen: Int): Long = 8L + 1 + spkLen // value(8) + varint(1) + script

    fun p2wpkhOutputVb(): Long = outputVb(22)
    fun p2wshOutputVb(): Long = outputVb(34)
    fun legacyOutputVb(): Long = outputVb(25)
    fun p2shOutputVb(): Long = outputVb(23) // P2SH-P2WPKH recipient (HASH160 + 22-byte redeem script)
    fun p2trOutputVb(): Long = outputVb(34) // OP_1 + push32
}

/**
 * Builds, signs and coordinates spending: UTXO gathering, coin selection, fee handling,
 * PSBT construction (single-key and multisig), local signing and finalization.
 */
class SendService(private val api: ExplorerApi) {

    /**
     * Gathers UTXOs for every address of the account up to its last used index
     * (+margin), plus any [extra] (chain, index) targets such as given-out
     * addresses far beyond the window — each costs a single lookup.
     */
    suspend fun gatherUtxos(
        wallet: WalletData,
        account: Account,
        extra: List<Pair<Int, Int>> = emptyList(),
    ): UtxoSet = coroutineScope {
        // Fixed-key taproot wallets have one address for every (chain, index) —
        // enumerate it ONCE or the same UTXO would enter the coin list (and the
        // spend) multiple times.
        if (account is FixedKeyAccount) {
            val fixedAddress = account.address(0, 0)
            val fixedUtxos = api.addressUtxos(fixedAddress).map { u ->
                Spendable(
                    txid = u.txid, vout = u.vout, valueSats = u.value,
                    chain = 0, index = 0,
                    confirmed = u.status?.confirmed ?: false,
                )
            }
            return@coroutineScope UtxoSet(
                spendables = fixedUtxos,
                confirmedSats = fixedUtxos.filter { it.confirmed }.sumOf { it.valueSats },
                totalSats = fixedUtxos.sumOf { it.valueSats },
            )
        }
        val maxReceive = maxOf(wallet.lastUsedReceive, wallet.receiveCursor, 0) + 2
        val maxChange = maxOf(wallet.lastUsedChange, 0) + 2
        val targets = (
            (0..maxReceive).map { Pair(0, it) } +
                (0..maxChange).map { Pair(1, it) } +
                extra.filter { it.first in 0..1 && it.second >= 0 }
            ).distinct()

        val spendables = mutableListOf<Spendable>()
        for (chunk in targets.chunked(8)) {
            val results = chunk.map { (chain, index) ->
                async {
                    val address = account.address(chain, index)
                    api.addressUtxos(address).map { u ->
                        Spendable(
                            txid = u.txid,
                            vout = u.vout,
                            valueSats = u.value,
                            chain = chain,
                            index = index,
                            confirmed = u.status?.confirmed ?: false,
                        )
                    }
                }
            }.awaitAll()
            for (list in results) spendables.addAll(list)
        }
        spendables.sortByDescending { it.valueSats }
        UtxoSet(
            spendables = spendables,
            confirmedSats = spendables.filter { it.confirmed }.sumOf { it.valueSats },
            totalSats = spendables.sumOf { it.valueSats },
        )
    }

    /** A UTXO with everything the coin-control UI needs. */
    data class UtxoDetail(
        val txid: String,
        val vout: Long,
        val valueSats: Long,
        val chain: Int,
        val index: Int,
        val address: String,
        val confirmed: Boolean,
        val blockHeight: Long?,
        val blockTime: Long?,
    )

    /** Gathers UTXOs with addresses and confirmation info for coin control. */
    suspend fun gatherDetailedUtxos(
        wallet: WalletData,
        account: Account,
        extra: List<Pair<Int, Int>> = emptyList(),
    ): List<UtxoDetail> = coroutineScope {
        // Fixed-key taproot wallets have one address for every (chain, index) —
        // enumerate it ONCE or the same UTXO would enter the coin list (and the
        // spend) multiple times.
        if (account is FixedKeyAccount) {
            val fixedAddress = account.address(0, 0)
            return@coroutineScope api.addressUtxos(fixedAddress).map { u ->
                UtxoDetail(
                    u.txid, u.vout, u.value, 0, 0, fixedAddress,
                    u.status?.confirmed ?: false,
                    u.status?.block_height,
                    u.status?.block_time,
                )
            }.sortedByDescending { it.valueSats }
        }
        val maxReceive = maxOf(wallet.lastUsedReceive, wallet.receiveCursor, 0) + 2
        val maxChange = maxOf(wallet.lastUsedChange, 0) + 2
        val targets = (
            (0..maxReceive).map { Pair(0, it) } +
                (0..maxChange).map { Pair(1, it) } +
                extra.filter { it.first in 0..1 && it.second >= 0 }
            ).distinct()
        val out = mutableListOf<UtxoDetail>()
        for (chunk in targets.chunked(8)) {
            val results = chunk.map { (chain, index) ->
                async {
                    val address = account.address(chain, index)
                    api.addressUtxos(address).map { u ->
                        UtxoDetail(
                            u.txid, u.vout, u.value, chain, index, address,
                            u.status?.confirmed ?: false,
                            u.status?.block_height,
                            u.status?.block_time,
                        )
                    }
                }
            }.awaitAll()
            for (list in results) out.addAll(list)
        }
        out.sortByDescending { it.valueSats }
        out
    }

    /** Largest amount spendable at the given fee rate (spending everything). */
    fun estimateMaxSpend(account: Account, utxos: UtxoSet, feeRateSatVb: Long): Long {
        // Unconfirmed coins spend too (chained onto their parent), so max is
        // computed over everything the caller passed (frozen coins are
        // filtered out before this).
        val confirmed = utxos.spendables
        if (confirmed.isEmpty()) return 0
        // A MAX spend has exactly ONE payment output and no change output —
        // never reserve vbytes (and fee) for a change that will not exist, or
        // the effective rate lands well above the requested one. The payment
        // output is reserved at the largest standard size (43 vB, P2TR/P2WSH)
        // because the recipient is not known here.
        val vsize = TxSizes.TX_OVERHEAD_VB + confirmed.size * inputVbFor(account) +
            TxSizes.p2trOutputVb()
        val confirmedSats = confirmed.sumOf { it.valueSats }
        return (confirmedSats - vsize * feeRateSatVb).coerceAtLeast(0)
    }

    /**
     * Builds the send transaction. Signs with local keys where possible:
     * returns [SendBuildResult.ReadyToBroadcast] when fully signed, otherwise a PSBT
     * for the remaining cosigners.
     */
    fun buildSend(
        account: Account,
        utxos: UtxoSet,
        recipient: ParsedAddress,
        amountSats: Long,
        feeRateSatVb: Long,
        wallet: WalletData,
        spendLeafIndex: Int? = null,
        preimageHex: String? = null,
        leafKeys: List<com.bitcoinwallet.core.psbt.LeafPrivKey> = emptyList(),
    ): SendBuildResult {
        require(amountSats >= Units.DUST_LIMIT) { SendException("Amount is below the dust limit (546 sats)") }
        require(feeRateSatVb in 0..1000) { SendException("Fee rate must be between 0 and 1000 sat/vB") }

        // Confirmed coins first (largest-first); unconfirmed as a fallback when
        // the confirmed pool cannot cover the payment.
        val candidates = utxos.spendables.filter { it.confirmed }.sortedByDescending { it.valueSats } +
            utxos.spendables.filter { !it.confirmed }.sortedByDescending { it.valueSats }
        if (candidates.isEmpty()) throw SendException("No UTXOs to spend — deposit and sync, or unfreeze coins in the UTXOs screen")

        val inputVb = inputVbFor(account)
        val changeOutVb = when (account) {
            is MultisigAccount -> TxSizes.p2wshOutputVb()
            is SingleSigAccount -> account.scriptType.changeVb()
            else -> ScriptType.P2TR.changeVb() // fixed-key accounts are taproot
        }
        val recipientOutVb = TxSizes.outputVb(recipient.scriptPubKey.size)

        /** Fee estimate for [nIn] inputs, optionally including a change output. */
        fun feeFor(nIn: Int, withChange: Boolean): Long =
            (TxSizes.TX_OVERHEAD_VB + nIn * inputVb + recipientOutVb + (if (withChange) changeOutVb else 0L)) *
                feeRateSatVb

        // Greedy coin selection (largest-first) until amount + fee (incl. change) is covered.
        val selected = mutableListOf<Spendable>()
        var selectedSats = 0L
        for (c in candidates) {
            selected.add(c)
            selectedSats += c.valueSats
            if (selectedSats >= amountSats + feeFor(selected.size, withChange = true)) break
        }

        // Final change decision (dust change is folded into the fee).
        var feeSats = feeFor(selected.size, withChange = true)
        var changeSats = selectedSats - amountSats - feeSats
        if (changeSats < Units.DUST_LIMIT) {
            feeSats = feeFor(selected.size, withChange = false)
            changeSats = 0
        }
        if (selectedSats < amountSats + feeSats) {
            val pending = utxos.totalSats - utxos.confirmedSats
            val hint = if (pending > 0) " (${Units.toBtcString(pending)} BTC is still unconfirmed — wait for a confirmation)" else ""
            throw SendException(
                "Not enough confirmed funds: need ${Units.toBtcString(amountSats + feeSats)} BTC " +
                    "(incl. fee) but only ${Units.toBtcString(utxos.confirmedSats)} BTC available$hint",
            )
        }

        val changeIndex = wallet.lastUsedChange + 1
        val changeSpk: ByteArray? = if (changeSats >= Units.DUST_LIMIT) {
            account.scriptPubKey(1, changeIndex)
        } else {
            null
        }

        // ---- optional script-path (leaf) spending
        val treeFragment: String? = when (account) {
            is FixedKeyAccount -> account.taprootTreeFragment
            is SingleSigAccount -> account.taprootTreeFragment
            else -> null
        }
        val spendLeaves = if (treeFragment != null) TapLeafKeys.leavesOf(treeFragment) else emptyList()
        val chosenLeaf = spendLeafIndex?.let { idx ->
            spendLeaves.getOrNull(idx) ?: throw SendException("Spending leaf ${idx + 1} does not exist")
        }
        val chosenLocks = chosenLeaf?.let { com.bitcoinwallet.core.psbt.TapscriptSatisfier.locks(it.script) }
        val csvSequence = chosenLeaf?.let { com.bitcoinwallet.core.psbt.TapscriptSatisfier.csvSequence(it.script) }

        // Assemble the unsigned transaction.
        val tx = Transaction(version = 2, lockTime = chosenLocks?.maxAfter ?: 0L)
        for (s in selected) {
            val input = TxInput.fromTxidHex(s.txid, s.vout)
            if (csvSequence != null) input.sequence = csvSequence // CSV delay (RBF stays enabled)
            else input.markRbf() // opt-in RBF
            tx.inputs.add(input)
        }
        tx.outputs.add(TxOutput(amountSats, recipient.scriptPubKey))
        if (changeSpk != null) tx.outputs.add(TxOutput(changeSats, changeSpk))

        // Build the PSBT.
        val psbt = Psbt(unsignedTx = tx.copy())
        for ((i, s) in selected.withIndex()) {
            val spk = account.scriptPubKey(s.chain, s.index)
            val witnessUtxo = Bytes.uint64LE(s.valueSats) + Bytes.varbytes(spk)
            val psbtInput = PsbtInput(
                witnessUtxo = witnessUtxo,
                sigHashType = Sighash.SIGHASH_ALL,
            )
            when (account) {
                is MultisigAccount -> psbtInput.witnessScript = account.witnessScript(s.chain, s.index)
                is FixedKeyAccount -> {
                    psbtInput.tapInternalKey = com.bitcoinwallet.core.crypto.Taproot.xonly(account.internalKey33)
                    psbtInput.tapMerkleRoot = account.taprootMerkleRoot
                }
                is SingleSigAccount -> {
                    val pub = account.pubKeyAt(s.chain, s.index)
                    account.scriptType.redeemScriptFor(pub)?.let { psbtInput.redeemScript = it }
                    if (account.scriptType == ScriptType.P2TR) {
                        psbtInput.tapInternalKey = com.bitcoinwallet.core.crypto.Taproot.xonly(pub)
                        psbtInput.tapMerkleRoot = account.taprootMerkleRoot
                    }
                }
                else -> Unit
            }
            psbt.inputs.add(psbtInput)
        }
        for (o in tx.outputs) {
            val psbtOutput = PsbtOutput()
            if (changeSpk != null && o.scriptPubKey.contentEquals(changeSpk) && account is MultisigAccount) {
                psbtOutput.witnessScript = account.witnessScript(1, changeIndex)
            }
            psbt.outputs.add(psbtOutput)
        }

        // Script-path spending: reveal the tree in the PSBT (BIP-371) and sign
        // the chosen leaf with every local key it needs.
        if (chosenLeaf != null && treeFragment != null) {
            val internalKeyOf: (Int) -> ByteArray = { i ->
                when (account) {
                    is FixedKeyAccount -> account.internalKey33
                    is SingleSigAccount -> account.pubKeyAt(selected[i].chain, selected[i].index)
                    else -> throw SendException("This account cannot spend via a script leaf")
                }
            }
            TapLeafKeys.decorate(psbt, internalKeyOf, treeFragment)
            val leafHashHex = Hex.encode(com.bitcoinwallet.core.taproot.Taptrees.leafHash(chosenLeaf))
            val needed = com.bitcoinwallet.core.psbt.TapscriptSatisfier.keyXonlys(chosenLeaf.script).toSet()
            for (i in psbt.inputs.indices) {
                for (k in leafKeys) {
                    if (k.xonlyHex !in needed) continue
                    val pub = com.bitcoinwallet.core.crypto.Ecc.pubKeyFromPriv(k.priv)
                    psbt.signTapScriptInput(i, k.priv, pub, leafHashHex, chosenLeaf.script)
                }
            }
            val preimages = if (preimageHex != null) {
                val pre = Hex.decode(preimageHex.trim())
                mapOf(leafHashHex to pre)
            } else emptyMap()
            if (psbt.tryFinalizeAll(preimages)) {
                val finalTx = psbt.extract()
                return SendBuildResult.ReadyToBroadcast(
                    tx = finalTx,
                    txid = finalTx.txid(),
                    hex = finalTx.toHex(),
                    feeSats = finalTx.outputs.sumOf { it.value }.let { selectedSats - it },
                    vsize = finalTx.vsize(),
                    amountSats = amountSats,
                )
            }
            return SendBuildResult.RequiresSignatures(
                psbt = psbt,
                psbtBase64 = psbt.toBase64(),
                feeSats = feeSats,
                vsizeEstimate = TxSizes.TX_OVERHEAD_VB + tx.inputs.size * inputVb +
                    tx.outputs.sumOf { 8L + 1 + it.scriptPubKey.size },
                signaturesHave = psbt.inputs.count { it.finalScriptWitness != null },
                signaturesRequired = psbt.inputs.size,
                amountSats = amountSats,
            )
        }

        // Sign locally where possible.
        var signaturesHave = 0
        var signaturesRequired = 1
        if (account.canSign) {
            for (s in selected.withIndex()) {
                val (i, spend) = s
                when (account) {
                    is FixedKeyAccount -> { } // watch-only: signs via FROST, not here
                    is SingleSigAccount -> {
                        val priv = account.privateKey(spend.chain, spend.index)
                        val pub = account.key(spend.chain, spend.index).pubKey
                        if (priv != null) {
                            psbt.signInput(i, priv, pub)
                            val origin = account.origin(spend.chain, spend.index)
                            if (account.scriptType == ScriptType.P2TR) {
                                psbt.inputs[i].tapInternalKey = com.bitcoinwallet.core.crypto.Taproot.xonly(pub)
                                psbt.inputs[i].tapMerkleRoot = account.taprootMerkleRoot
                                psbt.inputs[i].tapBip32Derivations[Hex.encode(com.bitcoinwallet.core.crypto.Taproot.xonly(pub))] =
                                    com.bitcoinwallet.core.psbt.TapDerivation(origin.masterFingerprint, origin.path)
                            } else {
                                psbt.inputs[i].bip32Derivations[Hex.encode(pub)] = Bip32Derivation(origin.masterFingerprint, origin.path)
                            }
                        }
                    }
                    is MultisigAccount -> {
                        // Every local (private) cosigner key contributes its signature —
                        // a wallet can hold several keys on this device.
                        for (ck in account.cosignerKeys.filter { it.isPrivate }) {
                            val derived = ck.derivePath("${spend.chain}/${spend.index}")
                            val priv = derived.privKey ?: continue
                            val pub = derived.pubKey
                            psbt.signInput(i, priv, pub)
                            psbt.inputs[i].bip32Derivations[Hex.encode(pub)] =
                                Bip32Derivation(ck.fingerprint, listOf(spend.chain.toLong(), spend.index.toLong()))
                        }
                    }
                }
            }
            val progress = psbt.signatureProgress()
            signaturesHave = progress.first
            signaturesRequired = progress.second
        } else {
            signaturesHave = 0
            signaturesRequired = if (account is MultisigAccount) account.m else 1
        }

        if (psbt.isComplete()) {
            psbt.tryFinalizeAll()
            val finalTx = psbt.extract()
            return SendBuildResult.ReadyToBroadcast(
                tx = finalTx,
                txid = finalTx.txid(),
                hex = finalTx.toHex(),
                feeSats = finalTx.outputs.sumOf { it.value }.let { selectedSats - it },
                vsize = finalTx.vsize(),
                amountSats = amountSats,
            )
        }

        return SendBuildResult.RequiresSignatures(
            psbt = psbt,
            psbtBase64 = psbt.toBase64(),
            feeSats = feeSats,
            vsizeEstimate = TxSizes.TX_OVERHEAD_VB + tx.inputs.size * inputVb +
                tx.outputs.sumOf { 8L + 1 + it.scriptPubKey.size },
            signaturesHave = signaturesHave,
            signaturesRequired = signaturesRequired,
            amountSats = amountSats,
        )
    }

    /** Merges an externally-signed PSBT into ours and finalizes when complete. */
    fun mergeSignedPsbt(current: Psbt, imported: Psbt): SendBuildResult {
        current.merge(imported)
        val (have, need) = current.signatureProgress()
        if (current.isComplete()) {
            current.tryFinalizeAll()
            val tx = current.extract()
            val inputSum = current.inputs.sumOf { input ->
                val utxo = input.witnessUtxo ?: throw SendException("PSBT input missing witness utxo")
                Bytes.readUint64LE(utxo, 0)
            }
            val outputSum = tx.outputs.sumOf { it.value }
            return SendBuildResult.ReadyToBroadcast(
                tx = tx,
                txid = tx.txid(),
                hex = tx.toHex(),
                feeSats = inputSum - outputSum,
                vsize = tx.vsize(),
                amountSats = 0,
            )
        }
        val estimateTx = current.unsignedTx
        val estimatedVsize = if (estimateTx != null) {
            estimateTx.outputs.sumOf { 8L + 1 + it.scriptPubKey.size } +
                estimateTx.inputs.size * currentInputVb(current) + TxSizes.TX_OVERHEAD_VB
        } else 0L
        return SendBuildResult.RequiresSignatures(
            psbt = current,
            psbtBase64 = current.toBase64(),
            feeSats = 0,
            vsizeEstimate = estimatedVsize,
            signaturesHave = have,
            signaturesRequired = need,
            amountSats = 0,
        )
    }

    private fun currentInputVb(psbt: Psbt): Long {
        val input = psbt.inputs.firstOrNull() ?: return TxSizes.p2wpkhInputVb()
        val ws = input.witnessScript
        if (ws != null) {
            val ms = Scripts.parseMultisigScript(ws)
                ?: return TxSizes.p2wpkhInputVb()
            return TxSizes.multisigInputVb(ms.m, ms.n)
        }
        val spk = input.witnessUtxo?.let { utxo ->
            val (len, after) = Bytes.readVarint(utxo, 8)
            if (after + len.toInt() == utxo.size) utxo.copyOfRange(after, utxo.size) else null
        }
        return when {
            spk == null -> TxSizes.p2wpkhInputVb()
            spk.size == 34 && spk[0] == 0x51.toByte() -> 58L // P2TR
            spk.size == 34 && spk[0] == 0x00.toByte() -> 105L // P2WSH
            spk.size == 23 && spk[0] == 0xa9.toByte() -> 91L // P2SH
            spk.size == 25 && spk[0] == 0x76.toByte() -> 149L // P2PKH
            else -> TxSizes.p2wpkhInputVb()
        }
    }

    private fun inputVbFor(account: Account): Long =
        when (account) {
            is SingleSigAccount -> account.scriptType.inputVb()
            is MultisigAccount -> TxSizes.multisigInputVb(account.m, account.cosignerKeys.size)
            else -> ScriptType.P2TR.inputVb() // fixed-key accounts are taproot
        }
}
