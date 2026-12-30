package com.bitcoinwallet.core.wallet

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.psbt.LeafPrivKey
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.TapLeafScript
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.taproot.TapLeaf
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.util.Hex
import java.math.BigInteger

/**
 * Resolves the PRIVATE keys of a taproot tree's leaf scripts — the fix for
 * "imported with private keys but the wallet holds none": descriptor import
 * keeps the tree's private tokens, and keys whose tokens share the account
 * key are derived straight from the account xprv.
 */
object TapLeafKeys {

    /**
     * Every leaf key this device can produce, as x-only hex → secret.
     * [privateTreeFragment] is the tree text with private tokens (highest
     * priority); tokens in [watchOnlyTreeFragment] whose base key equals the
     * account key are derived from [accountXprv].
     */
    /** Parses a tree fragment, tolerating missing or extra outer braces. */
    private fun parseFrag(fragment: String): com.bitcoinwallet.core.taproot.TrNode? {
        val f = fragment.trim()
        runCatching { return TrDescriptors.parseTreeFragment(f) }
        return when {
            f.startsWith("{") && f.endsWith("}") ->
                runCatching { TrDescriptors.parseTreeFragment(f.substring(1, f.length - 1)) }.getOrNull()
            else -> runCatching { TrDescriptors.parseTreeFragment("{$f}") }.getOrNull()
        }
    }

    fun resolve(
        accountXprv: String?,
        privateTreeFragment: String?,
        watchOnlyTreeFragment: String?,
        network: NetworkType,
    ): List<LeafPrivKey> {
        val out = LinkedHashMap<String, BigInteger>()

        fun tokensOf(fragment: String?): List<String> {
            if (fragment.isNullOrBlank()) return emptyList()
            val node = parseFrag(fragment) ?: return emptyList()
            val tokens = ArrayList<String>()
            fun walk(n: Any?) {
                when (n) {
                    is com.bitcoinwallet.core.taproot.TrNode.Leaf ->
                        when (val pol = n.policy) {
                            is com.bitcoinwallet.core.taproot.TrLeafPolicy.Pk -> pol.keys.forEach { tokens.add(it.rawToken) }
                            is com.bitcoinwallet.core.taproot.TrLeafPolicy.MultiA -> pol.keys.forEach { tokens.add(it.rawToken) }
                            is com.bitcoinwallet.core.taproot.TrLeafPolicy.MultiAAfter -> pol.keys.forEach { tokens.add(it.rawToken) }
                            is com.bitcoinwallet.core.taproot.TrLeafPolicy.MultiAOlder -> pol.keys.forEach { tokens.add(it.rawToken) }
                            is com.bitcoinwallet.core.taproot.TrLeafPolicy.KeyAfter -> pol.keys.forEach { tokens.add(it.rawToken) }
                            is com.bitcoinwallet.core.taproot.TrLeafPolicy.KeyOlder -> pol.keys.forEach { tokens.add(it.rawToken) }
                            is com.bitcoinwallet.core.taproot.TrLeafPolicy.KeyAndSecret -> pol.keys.forEach { tokens.add(it.rawToken) }
                            is com.bitcoinwallet.core.taproot.TrLeafPolicy.MultiAAndSecret -> pol.keys.forEach { tokens.add(it.rawToken) }
                            else -> Unit
                        }
                    is com.bitcoinwallet.core.taproot.TrNode.Branch -> { walk(n.left); walk(n.right) }
                }
            }
            walk(node)
            return tokens
        }

        // 1. private tokens: derive directly
        for (token in tokensOf(privateTreeFragment)) {
            privForToken(token, network)?.let { priv ->
                out[Hex.encode(xonlyOfPriv(priv))] = priv
            }
        }

        // 2. watch-only tokens derivable from the account key
        if (accountXprv != null) {
            val account = runCatching { ExtendedKey.parse(accountXprv).key }.getOrNull()
            if (account != null && account.isPrivate) {
                val accountXpub = account.serializeXpub(network.xpubVersion)
                for (token in tokensOf(watchOnlyTreeFragment)) {
                    val parts = splitToken(token) ?: continue
                    if (parts.second != accountXpub) continue
                    val suffix = parts.third
                    val derived = runCatching { account.derivePath(suffix.ifBlank { "0" }) }.getOrNull() ?: continue
                    derived.privKey?.let { priv ->
                        out[Hex.encode(xonlyOfPriv(priv))] = priv
                    }
                }
            }
        }
        return out.map { LeafPrivKey(it.key, it.value) }
    }

    /** "[fp/86h/1h/0h]xprv…/1/2" → (origin, baseKey, suffixPath). */
    private fun splitToken(token: String): Triple<String, String, String>? {
        var rest = token.trim()
        var origin = ""
        if (rest.startsWith("[")) {
            val close = rest.indexOf(']')
            if (close < 0) return null
            origin = rest.substring(0, close + 1)
            rest = rest.substring(close + 1)
        }
        // base key = up to the first '/' after the key body
        val slash = rest.indexOf('/')
        return if (slash < 0) Triple(origin, rest, "")
        else Triple(origin, rest.substring(0, slash), rest.substring(slash + 1))
    }

    private fun privForToken(token: String, network: NetworkType): BigInteger? {
        val parts = splitToken(token) ?: return null
        val base = runCatching { ExtendedKey.parse(parts.second).key }.getOrNull() ?: return null
        if (!base.isPrivate) return null
        val key = runCatching { base.derivePath(parts.third.ifBlank { "0" }) }.getOrNull() ?: return null
        return key.privKey
    }

    private fun xonlyOfPriv(priv: BigInteger): ByteArray = Taproot.xonly(Ecc.pubKeyFromPriv(priv))

    /**
     * Fills every input of [psbt] with the tree's leaf scripts + control
     * blocks (BIP-371 PSBT_IN_TAP_LEAF_SCRIPT) and the merkle root, so any
     * signer — ours, Sparrow, Core — can sign the script path.
     */
    fun decorate(psbt: Psbt, internalKey33OfInput: (Int) -> ByteArray, treeFragment: String) {
        val node = parseFrag(treeFragment)
            ?: throw IllegalArgumentException("Cannot parse the taproot tree")
        val tree = TrDescriptors.taptreeOf(node)
        val root = Taptrees.rootHash(tree)
        val leaves = Taptrees.leaves(tree)
        for (inputIndex in psbt.inputs.indices) {
            val input = psbt.inputs[inputIndex]
            val internalKey33 = internalKey33OfInput(inputIndex)
            val parity = Taptrees.outputParityBit(internalKey33, root)
            if (input.tapMerkleRoot == null) input.tapMerkleRoot = root
            if (input.tapInternalKey == null) input.tapInternalKey = Taproot.xonly(internalKey33)
            leaves.forEachIndexed { i, leaf ->
                val hash = Taptrees.leafHash(leaf)
                val hashHex = Hex.encode(hash)
                if (hashHex !in input.tapLeafScripts) {
                    val path = Taptrees.merklePath(tree, i) ?: emptyList()
                    input.tapLeafScripts[hashHex] = TapLeafScript(
                        script = leaf.script,
                        controlBlock = Taptrees.controlBlock(leaf, internalKey33, path, parity),
                        leafHash = hash,
                    )
                }
            }
        }
    }

    /** The parsed leaves of a tree fragment, in leaf order. */
    fun leavesOf(treeFragment: String): List<TapLeaf> {
        val node = parseFrag(treeFragment) ?: return emptyList()
        return Taptrees.leaves(TrDescriptors.taptreeOf(node))
    }
}
