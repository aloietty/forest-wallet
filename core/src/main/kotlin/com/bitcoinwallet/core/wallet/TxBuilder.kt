package com.bitcoinwallet.core.wallet

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.psbt.TapscriptSatisfier
import com.bitcoinwallet.core.psbt.Bip32Derivation
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtInput
import com.bitcoinwallet.core.psbt.PsbtOutput
import com.bitcoinwallet.core.psbt.TapDerivation
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.TxDcd
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.Units

/** One payment destination of a transaction being built. */
data class PaymentOutput(
    val address: String,
    val valueSats: Long,
)

/**
 * A manually specified transaction input (raw builder): either one of the wallet's
 * own UTXOs ([chain]/[index] set) or an external input to be signed elsewhere.
 */
data class RawInput(
    val txid: String,
    val vout: Long,
    val valueSats: Long,
    /** scriptPubKey hex; required for external inputs we cannot derive ourselves. */
    val scriptPubKeyHex: String? = null,
    /** Derivation coordinates when this is one of the wallet's UTXOs (-1 otherwise). */
    val chain: Int = -1,
    val index: Int = -1,
    val address: String? = null,
)

/**
 * One output of a transaction under construction. The order of [BuildSpec.outputs]
 * is the order the outputs appear in on chain: payments, OP_RETURNs and the
 * change marker can be interleaved freely. [Change] places the change output at
 * its position; an output list without [Change] spends the leftover on fee.
 */
sealed class OutSpec {
    data class Payment(val address: String, val valueSats: Long) : OutSpec()
    class OpReturnData(val data: ByteArray) : OutSpec()
    object Change : OutSpec()

    /**
     * "Everything minus fee" output: no amount is given; the leftover input
     * value after payments and the fee goes to [address] at this position.
     */
    data class Sweep(val address: String) : OutSpec()
}

/**
 * One payment row of per-output UTXO mode ("mode B"), for [TxBuilder.resolveModeB].
 */
data class ModeBRow(
    val address: String,
    /** Explicit amount in sats, or null for "everything after the fee". */
    val explicitSats: Long?,
    val utxoIds: List<String>,
)

/** Everything needed to build (and locally sign) a transaction. */
data class BuildSpec(
    val outputs: List<OutSpec>,
    val feeRateSatVb: Long,
    /** Absolute total fee in sats for the whole transaction; overrides the rate when set. */
    val feeSats: Long? = null,
    /** "txid:vout" ids for coin control; empty = automatic selection. */
    val selectedUtxoIds: List<String> = emptyList(),
    /** Explicit inputs (raw builder). When set, [selectedUtxoIds] and auto-selection are skipped. */
    val extraInputs: List<RawInput> = emptyList(),
    val rbf: Boolean = true,
    /** 0 = none; block heights are < 500,000,000, timestamps >= 500,000,000. */
    val locktime: Long = 0L,
    /** Transaction version: 1 (classic) or 2 (default, required for BIP-68). */
    val version: Long = 2L,
    /** BIP-68 relative locktime in BLOCKS (tx valid N blocks after each prevout confirmed). 0 = off. */
    val relativeLocktimeBlocks: Int = 0,
    /** BIP-68 relative locktime in 512-SECOND units. 0 = off. At most one of the two is set. */
    val relativeLocktime512s: Int = 0,
    /** Send change somewhere else (e.g. a cold-storage address). */
    val changeAddress: String? = null,
    /** "txid:vout" ids that must not be spent (frozen UTXOs). Enforced everywhere. */
    val frozenUtxoIds: Set<String> = emptySet(),
    /** false = never sign locally, even if the keys are here: return an unsigned PSBT. */
    val signLocally: Boolean = true,
    /** Spend via this taproot tree leaf (script path) instead of the key path. */
    val spendLeafIndex: Int? = null,
)

/**
 * General purpose transaction builder: any number of inputs (automatic, coin control
 * or fully manual) and outputs, optional OP_RETURN, locktime and RBF control, and
 * every single-key script type (P2PKH / P2SH-P2WPKH / P2WPKH / P2TR) plus P2WSH
 * multisig. Signs locally where possible and returns the same result shape as
 * [SendService.buildSend].
 */
object TxBuilder {

    /** Unified input description used while building. */
    private data class In(
        val txid: String,
        val vout: Long,
        val value: Long,
        val chain: Int?, // null = external, not signable here
        val index: Int?,
        val spk: ByteArray?, // null = unknown script (PSBT carries no prevout info)
    )

    fun build(account: Account, wallet: WalletData, utxos: UtxoSet, spec: BuildSpec): SendBuildResult {
        require(
            spec.outputs.isNotEmpty() || spec.extraInputs.isNotEmpty() || spec.selectedUtxoIds.isNotEmpty(),
        ) { "At least one payment output is required" }
        require(spec.feeRateSatVb in 0..1000) { "Fee rate must be between 0 and 1000 sat/vB" }
        require(spec.feeSats == null || spec.feeSats >= 0) { "Absolute fee must be zero or more" }
        require(spec.locktime in 0..0xffffffffL) { "Locktime out of range" }

        // Parse and validate destinations, preserving the caller's order.
        data class Out(val spk: ByteArray, val value: Long)
        val outs = mutableListOf<Out>()
        val opReturnScripts = mutableListOf<ByteArray>()
        var changeWanted = false
        var sweepSpk: ByteArray? = null
        for (o in spec.outputs) {
            when (o) {
                is OutSpec.Payment -> {
                    require(o.valueSats >= Units.DUST_LIMIT) {
                        "Output to ${o.address.take(12)}… is below the dust limit (546 sats)"
                    }
                    val parsed = Addresses.parse(o.address.trim(), wallet.network)
                    outs.add(Out(parsed.scriptPubKey, o.valueSats))
                }
                is OutSpec.OpReturnData -> opReturnScripts.add(TxDcd.opReturnScript(o.data))
                OutSpec.Change -> changeWanted = true
                is OutSpec.Sweep -> {
                    require(sweepSpk == null) { "Only one sweep (everything-minus-fee) output is allowed" }
                    sweepSpk = Addresses.parse(o.address.trim(), wallet.network).scriptPubKey
                }
            }
        }
        if (sweepSpk != null && changeWanted) {
            throw SendException("Choose either a sweep output or a change output, not both")
        }

        // ---------------------------------------------------------------- inputs

        val walletInputVb = when (account) {
            is MultisigAccount -> TxSizes.multisigInputVb(account.m, account.cosignerKeys.size)
            is SingleSigAccount -> account.scriptType.inputVb()
            // Fixed-key accounts are always taproot outputs
            else -> ScriptType.P2TR.inputVb()
        }
        val changeVb = when (account) {
            is MultisigAccount -> TxSizes.p2wshOutputVb()
            is SingleSigAccount -> account.scriptType.changeVb()
            else -> ScriptType.P2TR.changeVb()
        }

        val selected = mutableListOf<In>()
        if (spec.extraInputs.isNotEmpty()) {
            // Raw builder mode: inputs are exactly what the user specified.
            for (r in spec.extraInputs) {
                require("${r.txid}:${r.vout}" !in spec.frozenUtxoIds) {
                    "UTXO ${r.txid.take(16)}…:${r.vout} is frozen — unfreeze it in the UTXOs screen first"
                }
                val ours = r.chain >= 0 && r.index >= 0
                val spk = if (ours) {
                    account.scriptPubKey(r.chain, r.index)
                } else {
                    r.scriptPubKeyHex?.let { Hex.decode(it) }
                }
                selected.add(In(r.txid, r.vout, r.valueSats, r.chain.takeIf { ours }, r.index.takeIf { ours }, spk))
            }
        } else {
            // Coin control or automatic largest-first selection.
            val candidates: List<Spendable> = if (spec.selectedUtxoIds.isNotEmpty()) {
                val wanted = spec.selectedUtxoIds.toSet()
                val byId = utxos.spendables.associateBy { "${it.txid}:${it.vout}" }
                // Preserve the caller's ordering of selectedUtxoIds.
                val picked = spec.selectedUtxoIds.mapNotNull { byId[it] }
                val missing = wanted - picked.map { "${it.txid}:${it.vout}" }.toSet()
                require(missing.isEmpty()) { "Selected UTXOs not found: ${missing.joinToString(", ").take(120)}" }
                val frozenSelected = wanted.intersect(spec.frozenUtxoIds)
                require(frozenSelected.isEmpty()) {
                    "UTXO ${frozenSelected.first()} is frozen — unfreeze it in the UTXOs screen first"
                }
                picked
            } else {
                // Confirmed coins first (largest-first). Unconfirmed coins join
                // as a fallback when the confirmed pool can't cover the payment:
                // spending one chains this transaction onto its unconfirmed
                // parent — it only confirms if the parent does.
                val unfrozen = utxos.spendables
                    .filter { "${it.txid}:${it.vout}" !in spec.frozenUtxoIds }
                unfrozen.filter { it.confirmed }.sortedByDescending { it.valueSats } +
                    unfrozen.filter { !it.confirmed }.sortedByDescending { it.valueSats }
            }
            if (candidates.isEmpty()) {
                throw SendException("No UTXOs to spend — deposit and sync, or unfreeze coins in the UTXOs screen")
            }
            if (spec.selectedUtxoIds.isNotEmpty()) {
                for (s in candidates) {
                    selected.add(In(s.txid, s.vout, s.valueSats, s.chain, s.index, account.scriptPubKey(s.chain, s.index)))
                }
            } else {
                val outSum = outs.sumOf { it.value }
                for (c in candidates) {
                    selected.add(In(c.txid, c.vout, c.valueSats, c.chain, c.index, account.scriptPubKey(c.chain, c.index)))
                    val feeEstimate = spec.feeSats ?: feeFor(
                        selected.map { inputVbOf(it, walletInputVb) },
                        outs.map { it.spk },
                        opReturnScripts.sumOf { TxSizes.outputVb(it.size) },
                        changeVb,
                        spec.feeRateSatVb,
                    )
                    // A sweep output wants everything: never stop early.
                    if (sweepSpk == null && selected.sumOf { it.value } >= outSum + feeEstimate) break
                }
            }
        }
        if (selected.isEmpty()) throw SendException("No inputs selected")

        val inputVbs = selected.map { inputVbOf(it, walletInputVb) }
        val fixedOutVb = outs.sumOf { TxSizes.outputVb(it.spk.size) } +
            opReturnScripts.sumOf { TxSizes.outputVb(it.size) } +
            (sweepSpk?.let { TxSizes.outputVb(it.size) } ?: 0L)

        fun fee(withChange: Boolean): Long =
            spec.feeSats ?: (
                (TxSizes.TX_OVERHEAD_VB + inputVbs.sum() + fixedOutVb + (if (withChange) changeVb else 0L)) *
                    spec.feeRateSatVb
                )

        val outSum = outs.sumOf { it.value }
        val inSum = selected.sumOf { it.value }

        var feeSats = fee(withChange = changeWanted && sweepSpk == null)
        var changeSats = inSum - outSum - feeSats
        var sweepSats = 0L
        if (sweepSpk != null) {
            // Sweep: leftover after payments and fee goes to the sweep output.
            feeSats = fee(withChange = false)
            sweepSats = inSum - outSum - feeSats
            if (sweepSats < Units.DUST_LIMIT) {
                throw SendException(
                    "Not enough funds: after the fee, only $sweepSats sats would reach the sweep output " +
                        "(dust limit is ${Units.DUST_LIMIT} sats)",
                )
            }
            changeSats = 0
        } else if (!changeWanted && changeSats > 0) {
            // Leftover stays with the fee.
            feeSats = if (spec.feeSats != null && spec.feeSats < inSum - outSum) {
                // An absolute fee below the leftover cannot be honored without an
                // output to absorb the remainder — the rest would burn to fees.
                throw SendException(
                    "The absolute fee (${spec.feeSats} sats) leaves ${inSum - outSum - spec.feeSats} sats " +
                        "unassigned — add a change or sweep output to receive them",
                )
            } else {
                inSum - outSum
            }
            changeSats = 0
        } else if (changeSats in 1 until Units.DUST_LIMIT) {
            // Dust change is folded into the fee.
            feeSats = inSum - outSum
            changeSats = 0
        } else if (changeSats < 0) {
            feeSats = fee(withChange = false)
            changeSats = 0
        }
        if (inSum < outSum + feeSats) {
            throw SendException(
                "Not enough funds: need ${Units.toBtcString(outSum + feeSats)} BTC (incl. fee) " +
                    "but the selected inputs only hold ${Units.toBtcString(inSum)} BTC",
            )
        }

        // Change destination.
        val changeSpk: ByteArray? = if (changeWanted && changeSats >= Units.DUST_LIMIT) {
            spec.changeAddress?.let { Addresses.parse(it.trim(), wallet.network).scriptPubKey }
                ?: account.scriptPubKey(1, wallet.lastUsedChange + 1)
        } else {
            null
        }

        // ---------------------------------------------------------------- assemble

        val relLockActive = spec.relativeLocktimeBlocks > 0 || spec.relativeLocktime512s > 0
        if (relLockActive) {
            require(spec.version >= 2) {
                "BIP-68 relative timelocks require transaction version 2"
            }
            require(spec.relativeLocktimeBlocks in 0..65535 && spec.relativeLocktime512s in 0..65535) {
                "Relative locktime value must be 1..65535"
            }
            require(!(spec.relativeLocktimeBlocks > 0 && spec.relativeLocktime512s > 0)) {
                "Pick blocks OR 512-second units for the relative locktime"
            }
        }
        // ---- script-path (leaf) spending: the chosen leaf's locks shape the tx
        val treeFragment: String? = when (account) {
            is FixedKeyAccount -> account.taprootTreeFragment
            is SingleSigAccount -> account.taprootTreeFragment
            else -> null
        }
        val spendLeaves = if (treeFragment != null) TapLeafKeys.leavesOf(treeFragment) else emptyList()
        val chosenLeaf = spec.spendLeafIndex?.let { idx ->
            spendLeaves.getOrNull(idx)
                ?: throw IllegalArgumentException("Spending leaf ${idx + 1} does not exist")
        }
        val leafLocks = chosenLeaf?.let { TapscriptSatisfier.locks(it.script) }
        val leafCsv = chosenLeaf?.let { TapscriptSatisfier.csvSequence(it.script) }
        val effectiveLocktime = maxOf(spec.locktime, leafLocks?.maxAfter ?: 0L)

        val tx = Transaction(version = spec.version, lockTime = effectiveLocktime)
        for (s in selected) {
            val input = TxInput.fromTxidHex(s.txid, s.vout)
            when {
                leafCsv != null -> input.sequence = leafCsv // the leaf's CSV delay (RBF stays on)
                // BIP-68: bits 0..15 = value, bit 22 = time-unit flag. Such a
                // sequence is also below 0xfffffffd, so it signals RBF as well.
                spec.relativeLocktimeBlocks > 0 -> input.sequence = spec.relativeLocktimeBlocks.toLong()
                spec.relativeLocktime512s > 0 -> input.sequence = 0x00400000L or spec.relativeLocktime512s.toLong()
                spec.rbf -> input.markRbf()
                effectiveLocktime > 0 -> input.sequence = 0xfffffffeL // keep the locktime effective
                else -> input.sequence = TxInput.DEFAULT_SEQUENCE
            }
            tx.inputs.add(input)
        }
        val payIter = outs.iterator()
        val opIter = opReturnScripts.iterator()
        for (o in spec.outputs) {
            when (o) {
                is OutSpec.Payment -> {
                    val parsed = payIter.next()
                    tx.outputs.add(TxOutput(parsed.value, parsed.spk))
                }
                is OutSpec.OpReturnData -> tx.outputs.add(TxOutput(0, opIter.next()))
                is OutSpec.Sweep -> if (sweepSpk != null && sweepSats > 0) {
                    tx.outputs.add(TxOutput(sweepSats, sweepSpk))
                }
                OutSpec.Change -> if (changeSpk != null && changeSats > 0) {
                    tx.outputs.add(TxOutput(changeSats, changeSpk))
                }
            }
        }

        // ---------------------------------------------------------------- PSBT

        val psbt = Psbt(unsignedTx = tx.copy())
        for ((i, s) in selected.withIndex()) {
            val psbtInput = PsbtInput()
            if (s.spk != null) {
                psbtInput.witnessUtxo = Bytes.uint64LE(s.value) + Bytes.varbytes(s.spk)
            }
            if (s.chain != null && s.index != null && s.spk != null) {
                when (account) {
                    is FixedKeyAccount -> {
                        psbtInput.sigHashType = Sighash.SIGHASH_DEFAULT_TAPROOT
                        psbtInput.tapInternalKey = Taproot.xonly(account.internalKey33)
                        psbtInput.tapMerkleRoot = account.taprootMerkleRoot
                    }
                    is SingleSigAccount -> {
                        val pub = account.pubKeyAt(s.chain, s.index)
                        val origin = account.origin(s.chain, s.index)
                        if (account.scriptType == ScriptType.P2TR) {
                            psbtInput.sigHashType = Sighash.SIGHASH_DEFAULT_TAPROOT
                            psbtInput.tapInternalKey = Taproot.xonly(pub)
                            psbtInput.tapMerkleRoot = account.taprootMerkleRoot
                            psbtInput.tapBip32Derivations[Hex.encode(Taproot.xonly(pub))] =
                                TapDerivation(origin.masterFingerprint, origin.path)
                        } else {
                            psbtInput.sigHashType = Sighash.SIGHASH_ALL
                            psbtInput.bip32Derivations[Hex.encode(pub)] =
                                Bip32Derivation(origin.masterFingerprint, origin.path)
                            account.scriptType.redeemScriptFor(pub)?.let { psbtInput.redeemScript = it }
                        }
                    }
                    is MultisigAccount -> {
                        psbtInput.sigHashType = Sighash.SIGHASH_ALL
                        psbtInput.witnessScript = account.witnessScript(s.chain, s.index)
                    }
                    else -> Unit
                }
            }
            psbt.inputs.add(psbtInput)
        }
        for (o in tx.outputs) {
            val psbtOutput = PsbtOutput()
            if (account is MultisigAccount && changeSpk != null &&
                o.scriptPubKey.contentEquals(changeSpk)
            ) {
                // Label our change output with its witness script for cosigners.
                psbtOutput.witnessScript = account.witnessScript(1, wallet.lastUsedChange + 1)
            }
            psbt.outputs.add(psbtOutput)
        }

        // Script-path spend: reveal the tree in the PSBT (BIP-371) so any signer
        // (this wallet, Sparrow, Core) can sign the leaf; the key path is NOT
        // signed — the spend goes through the chosen leaf.
        if (chosenLeaf != null && treeFragment != null) {
            val internalKeyOf: (Int) -> ByteArray = { i ->
                when (account) {
                    is FixedKeyAccount -> account.internalKey33
                    is SingleSigAccount -> selected[i].chain?.let { c ->
                        selected[i].index?.let { n -> account.pubKeyAt(c, n) }
                    } ?: throw IllegalArgumentException("Missing address info for input $i")
                    else -> throw IllegalArgumentException("This account cannot spend via a script leaf")
                }
            }
            TapLeafKeys.decorate(psbt, internalKeyOf, treeFragment)
        }

        // ---------------------------------------------------------------- local signing

        var signaturesHave = 0
        var signaturesRequired = 1
        if (spec.signLocally && account.canSign && chosenLeaf == null) {
            for ((i, s) in selected.withIndex()) {
                if (s.chain == null || s.index == null) continue
                when (account) {
                    is FixedKeyAccount -> {
                        // A private internal key (imported from a WIF / fixed-path
                        // xprv token) signs the key path right here.
                        val priv = account.internalKeyPriv ?: continue
                        psbt.signInput(i, priv, account.internalKey33)
                    }
                    is SingleSigAccount -> {
                        val priv = account.privateKey(s.chain, s.index) ?: continue
                        val pub = account.pubKeyAt(s.chain, s.index)
                        psbt.signInput(i, priv, pub)
                        val origin = account.origin(s.chain, s.index)
                        val derivation = Bip32Derivation(origin.masterFingerprint, origin.path)
                        if (account.scriptType == ScriptType.P2TR) {
                            val xonlyHex = Hex.encode(Taproot.xonly(pub))
                            psbt.inputs[i].tapBip32Derivations[xonlyHex] =
                                TapDerivation(derivation.masterFingerprint, derivation.path)
                            psbt.inputs[i].tapInternalKey = Taproot.xonly(pub)
                        } else {
                            psbt.inputs[i].bip32Derivations[Hex.encode(pub)] = derivation
                        }
                    }

                    is MultisigAccount -> {
                        // Every local (private) cosigner key signs — several keys can
                        // live on this device.
                        for (ck in account.cosignerKeys.filter { it.isPrivate }) {
                            val derived = ck.derivePath("${s.chain}/${s.index}")
                            val priv = derived.privKey ?: continue
                            val pub = derived.pubKey
                            psbt.signInput(i, priv, pub)
                            psbt.inputs[i].bip32Derivations[Hex.encode(pub)] =
                                Bip32Derivation(ck.fingerprint, listOf(s.chain.toLong(), s.index.toLong()))
                        }
                    }
                }
            }
            val progress = psbt.signatureProgress()
            signaturesHave = progress.first
            signaturesRequired = progress.second
        } else {
            signaturesRequired = if (account is MultisigAccount) account.m else 1
        }

        val vsizeEstimate = TxSizes.TX_OVERHEAD_VB + inputVbs.sum() +
            tx.outputs.sumOf { TxSizes.outputVb(it.scriptPubKey.size) }

        if (psbt.isComplete()) {
            psbt.tryFinalizeAll()
            val finalTx = psbt.extract()
            return SendBuildResult.ReadyToBroadcast(
                tx = finalTx,
                txid = finalTx.txid(),
                hex = Hex.encode(finalTx.serialize()),
                feeSats = feeSats,
                vsize = finalTx.vsize(),
                amountSats = outSum,
            )
        }
        return SendBuildResult.RequiresSignatures(
            psbt = psbt,
            psbtBase64 = psbt.toBase64(),
            feeSats = feeSats,
            vsizeEstimate = vsizeEstimate,
            signaturesHave = signaturesHave,
            signaturesRequired = signaturesRequired,
            amountSats = outSum,
        )
    }

    private fun feeFor(
        inputVbs: List<Long>,
        outputSpks: List<ByteArray>,
        opReturnVb: Long,
        changeVb: Long,
        feeRate: Long,
    ): Long {
        val outVb = outputSpks.sumOf { TxSizes.outputVb(it.size) } + opReturnVb
        return (TxSizes.TX_OVERHEAD_VB + inputVbs.sum() + outVb + changeVb) * feeRate
    }

    /** vbytes of one input: wallet type or classification of an external scriptPubKey. */
    private fun inputVbOf(inSpec: In, walletInputVb: Long): Long {
        if (inSpec.chain != null) return walletInputVb
        val spk = inSpec.spk ?: return 110L
        return when {
            spk.size == 34 && spk[0] == 0x51.toByte() -> 58L // P2TR
            spk.size == 22 && spk[0] == 0x00.toByte() -> 69L // P2WPKH
            spk.size == 34 && spk[0] == 0x00.toByte() -> 105L // P2WSH
            spk.size == 23 && spk[0] == 0xa9.toByte() -> 91L // P2SH (assume nested segwit)
            spk.size == 25 && spk[0] == 0x76.toByte() -> 149L // P2PKH
            else -> 110L
        }
    }

    /**
     * Resolves per-output UTXO mode ("mode B") payment amounts. Rows with an
     * explicit amount keep it; blank rows ("all") receive everything left of
     * their UTXOs' value after the fee and all explicit rows — so a single
     * UTXO can fund both an output and the fee ("send everything to one
     * address"). Blank rows are filled in output order. The fee estimate
     * matches what [build] will charge for this shape (it includes the change
     * output when one is expected; dust change gets folded into the fee by the
     * builder, so the estimate never understates the fee).
     */
    fun resolveModeB(
        account: Account,
        network: NetworkType,
        utxoValueById: Map<String, Long>,
        rows: List<ModeBRow>,
        opReturnScripts: List<ByteArray>,
        feeUtxoIds: List<String>,
        changeNone: Boolean,
        feeRateSatVb: Long,
        feeSats: Long?,
    ): List<Long> {
        val inputIds = (rows.flatMap { it.utxoIds } + feeUtxoIds).distinct()
        require(inputIds.isNotEmpty()) { "No UTXOs assigned" }
        val inSum = inputIds.sumOf { utxoValueById[it] ?: 0L }

        val feeEstimate = feeSats ?: run {
            val inputVb = when (account) {
                is MultisigAccount -> TxSizes.multisigInputVb(account.m, account.cosignerKeys.size)
                is SingleSigAccount -> account.scriptType.inputVb()
                else -> ScriptType.P2TR.inputVb()
            }
            val changeVb = when (account) {
                is MultisigAccount -> TxSizes.p2wshOutputVb()
                is SingleSigAccount -> account.scriptType.changeVb()
                else -> ScriptType.P2TR.changeVb()
            }
            val payVb = rows.sumOf { row ->
                val spkLen = runCatching {
                    Addresses.parse(row.address.trim(), network).scriptPubKey.size
                }.getOrDefault(25)
                TxSizes.outputVb(spkLen)
            }
            val opVb = opReturnScripts.sumOf { TxSizes.outputVb(it.size) }
            (TxSizes.TX_OVERHEAD_VB + inputIds.size * inputVb + payVb + opVb +
                (if (changeNone) 0L else changeVb)) * feeRateSatVb
        }

        val explicitTotal = rows.sumOf { it.explicitSats ?: 0L }
        var remaining = inSum - feeEstimate - explicitTotal
        val resolved = mutableListOf<Long>()
        for (row in rows) {
            val amount = row.explicitSats ?: run {
                val rowSum = row.utxoIds.sumOf { utxoValueById[it] ?: 0L }
                minOf(rowSum, maxOf(remaining, 0L)).also { remaining -= it }
            }
            if (row.explicitSats == null && amount < Units.DUST_LIMIT) {
                throw SendException(
                    "Not enough funds: after the fee ($feeEstimate sats), only $amount sats would " +
                        "reach ${row.address.take(12)}… (dust limit is ${Units.DUST_LIMIT} sats)",
                )
            }
            resolved.add(amount)
        }
        return resolved
    }

    /**
     * Security warnings for a transaction under review.
     * Returns a list of human-readable warning strings (empty when all clear).
     */
    /**
     * Fee a CPFP child must pay so the parent+child package reaches
     * [targetRateSatVb]: the child must pay its own size at the target rate AND
     * cover whatever the parent is short of the combined package fee.
     */
    fun cpfpChildFee(parentVsize: Long, parentFee: Long, childVsize: Long, targetRateSatVb: Long): Long {
        require(targetRateSatVb >= 1) { "Target fee rate must be at least 1 sat/vB" }
        require(parentVsize >= 0) { "Parent vsize must not be negative" }
        require(childVsize > 0) { "Child vsize must be positive" }
        val ownFee = childVsize * targetRateSatVb
        val packageFee = (parentVsize + childVsize) * targetRateSatVb - parentFee
        return maxOf(ownFee, packageFee)
    }

    fun warnings(
        feeSats: Long,
        vsize: Long,
        amountSats: Long,
        walletBalanceSats: Long,
        inputCount: Int,
        outputCount: Int,
        opReturnPresent: Boolean,
        relativeLocktimeBlocks: Int = 0,
        relativeLocktime512s: Int = 0,
        locktime: Long = 0,
        rbf: Boolean = false,
    ): List<String> {
        val warnings = mutableListOf<String>()
        if (relativeLocktimeBlocks > 0) {
            warnings.add(
                "Relative timelock: valid only $relativeLocktimeBlocks block(s) after each input's prevout " +
                    "confirmed — broadcasting earlier will be rejected by the network.",
            )
        }
        if (relativeLocktime512s > 0) {
            warnings.add(
                "Relative timelock: valid only $relativeLocktime512s × 512-second interval(s) " +
                    "(≈${relativeLocktime512s * 512 / 3600} h) after each input's prevout confirmed — " +
                    "broadcasting earlier will be rejected by the network.",
            )
        }
        if (locktime > 0 && !rbf && relativeLocktimeBlocks == 0 && relativeLocktime512s == 0) {
            warnings.add(
                "Locktime is set but every input uses the final sequence number, so it is ignored " +
                    "by consensus — enable RBF (or a relative timelock) to make it take effect.",
            )
        }
        val rate = if (vsize > 0) feeSats / vsize else 0
        when {
            feeSats == 0L && vsize > 0 -> warnings.add(
                "Zero fee: most nodes refuse to relay free transactions — this may never confirm. " +
                    "Only useful for hand-delivered transactions (e.g. via RBF later).",
            )
            // fee > 0 but under 1 sat/vB on average (rounding can shave a few
            // sats off a 1 sat/vB fee — that still pays, just barely)
            feeSats in 1 until vsize -> warnings.add(
                "The fee (${feeSats} sats for ${vsize} vB ≈ 0.${feeSats * 100 / vsize} sat/vB) is below the " +
                    "1 sat/vB minimum most nodes enforce — it may never confirm. Raise the fee rate.",
            )
        }
        when {
            feeSats > 1_000_000 -> warnings.add(
                "The fee is extremely high (${Units.toSatsString(feeSats)} sats). Double-check the fee rate.",
            )
            rate > 200 -> warnings.add(
                "The fee rate ($rate sat/vB) is unusually high. Mempool minimums are usually much lower.",
            )
        }
        if (amountSats in 1 until 1000) {
            warnings.add("The payment amount is dust-like and may be unspendable by the recipient.")
        }
        if (walletBalanceSats > 0 && amountSats + feeSats > walletBalanceSats * 9 / 10 && inputCount > 0) {
            warnings.add("This spends more than 90% of the wallet balance.")
        }
        if (inputCount > 20) {
            warnings.add("Unusually many inputs ($inputCount) — high fee and slow confirmation.")
        }
        if (outputCount > 15) {
            warnings.add("Unusually many outputs ($outputCount) — some wallets flag such transactions.")
        }
        if (opReturnPresent) {
            warnings.add("This transaction carries an OP_RETURN output — the data is permanently embedded in the blockchain.")
        }
        return warnings
    }
}
