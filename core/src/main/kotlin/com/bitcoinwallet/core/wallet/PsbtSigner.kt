package com.bitcoinwallet.core.wallet

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.psbt.Bip32Derivation
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtException
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import java.math.BigInteger

/**
 * Signs any PSBT with this wallet's keys — the heart of the offline signing flow.
 *
 * An input is matched to our keys in one of three ways, so PSBTs created by
 * other software (Sparrow, Specter, Electrum, …) also work:
 *  1. the input's BIP-32 derivation list contains one of our pubkeys;
 *  2. the input's witness script (multisig) embeds one of our pubkeys;
 *  3. the witness utxo's scriptPubKey is P2WPKH of one of our pubkeys.
 *
 * No network access is needed or performed.
 */
object PsbtSigner {

    private class Signable(
        val priv: BigInteger,
        val pub: ByteArray,
        val pubHex: String,
        val pubHash160: ByteArray,
        val xonlyHex: String,
        val tapOutputKey: ByteArray,
        val origin: Bip32Derivation,
    )

    /**
     * Signs every input it can. Returns the number of NEW signatures added.
     * [scanLimit] how many addresses per chain to derive while searching.
     * [hashTypeOverrides] optional per-input sighash type (input index -> type),
     * overriding both the wallet default and the PSBT's declared type.
     */
    fun sign(
        psbt: Psbt,
        account: Account,
        scanLimit: Int = 100,
        hashTypeOverrides: Map<Int, Int> = emptyMap(),
        extraLeafKeys: List<com.bitcoinwallet.core.psbt.LeafPrivKey> = emptyList(),
    ): Int {
        if (psbt.unsignedTx == null) throw PsbtException("PSBT has no unsigned transaction")
        val keys = buildKeyTable(account, scanLimit)

        // ---- taproot script path: sign every revealed leaf we hold keys for
        var leafSigned = 0
        if (extraLeafKeys.isNotEmpty()) {
            for (i in psbt.inputs.indices) {
                val input = psbt.inputs[i]
                if (input.finalScriptWitness != null || input.tapLeafScripts.isEmpty()) continue
                for ((leafHashHex, ls) in input.tapLeafScripts) {
                    val needed = com.bitcoinwallet.core.psbt.TapscriptSatisfier.keyXonlys(ls.script).toSet()
                    for (k in extraLeafKeys) {
                        if (k.xonlyHex !in needed) continue
                        val pub = Ecc.pubKeyFromPriv(k.priv)
                        if (psbt.signTapScriptInput(i, k.priv, pub, leafHashHex, ls.script)) {
                            leafSigned++
                            if (k.xonlyHex !in input.tapBip32Derivations) {
                                input.tapBip32Derivations[k.xonlyHex] =
                                    com.bitcoinwallet.core.psbt.TapDerivation(ByteArray(4), emptyList())
                            }
                        }
                    }
                }
            }
        }
        if (keys.isEmpty()) return leafSigned

        var signed = 0
        for (i in psbt.inputs.indices) {
            val input = psbt.inputs[i]
            if (input.finalScriptWitness != null) continue

            val witnessScript = input.witnessScript
            val spk = extractSpk(input.witnessUtxo)

            for (key in keys.values) {
                if (key.pubHex in input.partialSigs) continue
                val relevant =
                    key.pubHex in input.bip32Derivations ||
                        key.xonlyHex in input.tapBip32Derivations ||
                        (input.tapInternalKey != null &&
                            input.tapInternalKey!!.contentEquals(Taproot.xonly(key.pub))) ||
                        (witnessScript != null && contains(witnessScript, key.pub)) ||
                        (spk != null && spk.size == 22 && spk[0] == 0x00.toByte() &&
                            spk.copyOfRange(2, 22).contentEquals(key.pubHash160)) ||
                        (spk != null && spk.size == 25 && spk[0] == 0x76.toByte() &&
                            spk.copyOfRange(3, 23).contentEquals(key.pubHash160)) ||
                        (input.redeemScript != null && input.redeemScript!!.size == 22 &&
                            input.redeemScript!!.copyOfRange(2, 22).contentEquals(key.pubHash160)) ||
                        (spk != null && spk.size == 34 && spk[0] == 0x51.toByte() &&
                            (spk.copyOfRange(2, 34).contentEquals(key.tapOutputKey) ||
                                // tr() with a script tree: the tweak includes the
                                // input's merkle root (BIP-371)
                                (input.tapMerkleRoot != null && spk.copyOfRange(2, 34)
                                    .contentEquals(Taproot.outputKey(key.pub, input.tapMerkleRoot)))))
                if (!relevant) continue
                if (psbt.signInput(i, key.priv, key.pub, hashTypeOverrides[i])) {
                    signed++
                    if (key.pubHex !in input.bip32Derivations) {
                        input.bip32Derivations[key.pubHex] = key.origin
                    }
                    if (key.xonlyHex !in input.tapBip32Derivations &&
                        (input.tapInternalKey != null || input.witnessUtxo?.let { extractSpk(it) }?.let {
                            it.size == 34 && it[0] == 0x51.toByte()
                        } == true)
                    ) {
                        input.tapBip32Derivations[key.xonlyHex] =
                            com.bitcoinwallet.core.psbt.TapDerivation(
                                key.origin.masterFingerprint, key.origin.path,
                            )
                    }
                }
            }
        }
        return signed + leafSigned
    }

    /** Whether this account holds any of the keys needed by the PSBT's inputs. */
    fun canContribute(psbt: Psbt, account: Account, scanLimit: Int = 100): Boolean {
        val keys = buildKeyTable(account, scanLimit)
        if (keys.isEmpty()) return false
        return psbt.inputs.any { input ->
            val witnessScript = input.witnessScript
            val spk = extractSpk(input.witnessUtxo)
            keys.values.any { key ->
                key.pubHex in input.bip32Derivations ||
                    key.xonlyHex in input.tapBip32Derivations ||
                    (input.tapInternalKey != null &&
                        input.tapInternalKey!!.contentEquals(Taproot.xonly(key.pub))) ||
                    (witnessScript != null && contains(witnessScript, key.pub)) ||
                    (spk != null && spk.size == 22 && spk[0] == 0x00.toByte() &&
                        spk.copyOfRange(2, 22).contentEquals(key.pubHash160)) ||
                    (spk != null && spk.size == 25 && spk[0] == 0x76.toByte() &&
                        spk.copyOfRange(3, 23).contentEquals(key.pubHash160)) ||
                    (input.redeemScript != null && input.redeemScript!!.size == 22 &&
                        input.redeemScript!!.copyOfRange(2, 22).contentEquals(key.pubHash160)) ||
                    (spk != null && spk.size == 34 && spk[0] == 0x51.toByte() &&
                        spk.copyOfRange(2, 34).contentEquals(key.tapOutputKey))
            }
        }
    }

    // ------------------------------------------------------------------ internals

    private fun buildKeyTable(account: Account, scanLimit: Int): Map<String, Signable> {
        val out = LinkedHashMap<String, Signable>()
        when (account) {
            is FixedKeyAccount -> {
                // Private internal key imported from a WIF / fixed-path xprv
                // token: one signable key (the key path).
                val priv = account.internalKeyPriv ?: return out
                val pub = account.internalKey33
                out[Hex.encode(pub)] = Signable(
                    priv, pub, Hex.encode(pub), Hashes.hash160(pub),
                    Hex.encode(Taproot.xonly(pub)),
                    // root-aware: a fixed-key wallet's address commits to its tree
                    Taproot.outputKey(pub, account.taprootMerkleRoot),
                    Bip32Derivation(ByteArray(4), emptyList()),
                )
            }
            is SingleSigAccount -> {
                val accountKey = account.accountKey
                if (!accountKey.isPrivate) return out
                for (chain in 0..1) {
                    for (index in 0 until scanLimit) {
                        val k = account.key(chain, index)
                        val priv = k.privKey ?: continue
                        val pub = k.pubKey
                        val origin = account.origin(chain, index)
                        out[Hex.encode(pub)] = Signable(
                            priv, pub, Hex.encode(pub), Hashes.hash160(pub),
                            Hex.encode(Taproot.xonly(pub)), Taproot.outputKey(pub),
                            Bip32Derivation(origin.masterFingerprint, origin.path),
                        )
                    }
                }
            }

            is MultisigAccount -> {
                for (cosigner in account.cosignerKeys) {
                    if (!cosigner.isPrivate) continue
                    for (chain in 0..1) {
                        for (index in 0 until scanLimit) {
                            val k = cosigner.derivePath("$chain/$index")
                            val priv = k.privKey ?: continue
                            val pub = k.pubKey
                            out[Hex.encode(pub)] = Signable(
                                priv, pub, Hex.encode(pub), Hashes.hash160(pub),
                                Hex.encode(Taproot.xonly(pub)), Taproot.outputKey(pub),
                                Bip32Derivation(cosigner.fingerprint, listOf(chain.toLong(), index.toLong())),
                            )
                        }
                    }
                }
            }
        }
        return out
    }

    private fun extractSpk(witnessUtxo: ByteArray?): ByteArray? {
        if (witnessUtxo == null || witnessUtxo.size < 9) return null
        val (scriptLen, afterLen) = try {
            Bytes.readVarint(witnessUtxo, 8)
        } catch (e: Exception) {
            return null
        }
        return if (afterLen + scriptLen.toInt() == witnessUtxo.size) {
            witnessUtxo.copyOfRange(afterLen, witnessUtxo.size)
        } else {
            null
        }
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty()) return true
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

}
