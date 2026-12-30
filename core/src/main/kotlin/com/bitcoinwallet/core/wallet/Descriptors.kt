package com.bitcoinwallet.core.wallet

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.Taproot

class DescriptorException(message: String) : Exception(message)

/** Key origin info parsed from a descriptor's [fingerprint/path] block. */
data class DescriptorOrigin(
    val fingerprintHex: String,
    val path: List<Long>,
)

/**
 * Import/export of Bitcoin output descriptors for the wallet types this app
 * supports: `pkh(…)` (legacy), `sh(wpkh(…))` (nested SegWit), `wpkh(…)` (native
 * SegWit), `tr(…)` (taproot, key path) and `wsh(sortedmulti(m, …))` / `wsh(multi(m, …))`
 * (native segwit multisig). Key origins `[fingerprint/84h/0h/0h]` are preserved
 * on export and tolerated (but not required) on import.
 */
object Descriptors {

    /** Parses a descriptor into a live account. */
    /**
     * Recovers the private key from a private internal-key token: a WIF string
     * or an extended key with a fixed derivation path (…/1/3). Returns null
     * for public tokens.
     */
    private fun derivePrivateInternalKey(rawToken: String): java.math.BigInteger? {
        var t = rawToken.trim()
        if (t.startsWith("[")) t = t.substring(t.indexOf(']') + 1)
        if (!t.contains("prv") && !com.bitcoinwallet.core.crypto.Wif.looksLikeWif(t)) return null
        val priv = when {
            !t.contains('/') -> com.bitcoinwallet.core.crypto.Wif.decode(t)
            else -> {
                val slash = t.indexOf('/')
                val parsed = com.bitcoinwallet.core.crypto.ExtendedKey.parse(t.substring(0, slash))
                val derived = parsed.key.derivePath(t.substring(slash + 1))
                derived.privKey ?: throw IllegalArgumentException("Token is not private")
            }
        }
        // The account's internal key is the EVEN-Y lift (02…). If this scalar's
        // pubkey is odd-Y, the equivalent even secret is n - d.
        return if (com.bitcoinwallet.core.crypto.Ecc.pubKeyFromPriv(priv)[0] == 0x02.toByte()) {
            priv
        } else {
            com.bitcoinwallet.core.crypto.Ecc.CURVE_ORDER.subtract(priv)
        }
    }

    fun parse(descriptor: String, network: NetworkType): Account {
        val d = descriptor.trim().replace(Regex("\\s"), "").substringBefore('#')
        if (d.isEmpty()) throw DescriptorException("Empty descriptor")

        data class KeyInfo(val key: ExtendedKey, val origin: DescriptorOrigin?)

        fun xkeyOf(token: String): KeyInfo {
            var t = token
            var origin: DescriptorOrigin? = null
            if (t.startsWith("[")) {
                if (!t.contains("]")) throw DescriptorException("Malformed key origin in $token")
                val inner = t.substring(1, t.indexOf(']'))
                t = t.substringAfter("]")
                origin = parseOrigin(inner)
            }
            t = t.replace(Regex("/(\\d+|<0;1>)/\\*$"), "")
                .trimEnd('/')
            val parsed = try {
                ExtendedKey.parse(t)
            } catch (e: Exception) {
                throw DescriptorException("Not a valid extended key in '$token': ${e.message}")
            }
            return KeyInfo(parsed.key, origin)
        }

        fun singleSig(info: KeyInfo, scriptType: ScriptType): SingleSigAccount {
            val normalized = if (info.key.isPrivate) {
                info.key.serializeXprv(scriptType.xprvVersion(network))
            } else {
                info.key.serializeXpub(scriptType.xpubVersion(network))
            }
            return SingleSigAccount.fromAccountXkey(normalized, network, scriptType)
                .withOrigin(info.origin)
        }

        /**
         * Account for a tr() key token: an extended key WITH a wildcard is a
         * BIP-86-style address CHAIN; anything else (raw hex x-only key,
         * fixed-path xpub/xprv, WIF) is a single fixed key — one address.
         */
        fun trAccount(keyToken: String, treeFragment: String?): Account {
            val isExtended = keyToken.contains("xprv") || keyToken.contains("xpub") ||
                keyToken.contains("tprv") || keyToken.contains("tpub") ||
                keyToken.contains("zprv") || keyToken.contains("zpub") ||
                keyToken.contains("vprv") || keyToken.contains("vpub")
            val hasWildcard = keyToken.endsWith("/*") || keyToken.endsWith("/*h") || keyToken.endsWith("/*'")
            if (!isExtended || !hasWildcard) {
                val key = com.bitcoinwallet.core.taproot.TrDescriptors.parse("tr($keyToken)").internalKey
                val internalPriv = runCatching { derivePrivateInternalKey(key.rawToken) }.getOrNull()
                return FixedKeyAccount(
                    network = network,
                    internalKey33 = byteArrayOf(0x02) + key.xonlyKey,
                    taprootTreeFragment = treeFragment,
                    internalKeyPriv = internalPriv,
                )
            }
            return singleSig(xkeyOf(keyToken), ScriptType.P2TR).withTaprootTree(treeFragment)
        }

        when {
            d.startsWith("wpkh(") && d.endsWith(")") ->
                return singleSig(xkeyOf(d.removePrefix("wpkh(").removeSuffix(")")), ScriptType.P2WPKH)

            d.startsWith("pkh(") && d.endsWith(")") ->
                return singleSig(xkeyOf(d.removePrefix("pkh(").removeSuffix(")")), ScriptType.P2PKH)

            d.startsWith("tr(") && d.endsWith(")") -> {
                val inner = d.removePrefix("tr(").removeSuffix(")")
                if (!inner.contains("{") && !inner.contains(",")) {
                    return trAccount(inner, null)
                }
                // tr(KEY,TREE): full taproot policy (BIP-386). Parse & validate the
                // whole descriptor, then keep the tree as a watch-only fragment.
                val policy = try {
                    com.bitcoinwallet.core.taproot.TrDescriptors.parse(d)
                } catch (e: DescriptorException) {
                    throw e
                } catch (e: Exception) {
                    throw DescriptorException("Invalid tr() descriptor: ${e.message}")
                }
                // A FIXED internal key (raw hex, FROST group key, fixed-path
                // xpub/xprv, WIF) imports as a single-address fixed-key account;
                // only an extended key WITH a wildcard is a chain. The tree is
                // kept as a watch-only fragment for script-path spending.
                val keyToken = policy.internalKey.rawToken
                val fragment = policy.tree?.let {
                    com.bitcoinwallet.core.taproot.TrDescriptors.treeFragment(
                        com.bitcoinwallet.core.taproot.TrDescriptors.watchOnlyTree(it),
                    )
                }
                return trAccount(keyToken, fragment)
            }

            d.startsWith("sh(") && d.endsWith(")") -> {
                val inner = d.removePrefix("sh(").removeSuffix(")")
                if (inner.startsWith("wpkh(") && inner.endsWith(")")) {
                    val keyToken = inner.removePrefix("wpkh(").removeSuffix(")")
                    return singleSig(xkeyOf(keyToken), ScriptType.P2SH_P2WPKH)
                }
                throw DescriptorException("Only sh(wpkh(…)) descriptors are supported inside sh()")
            }

            d.startsWith("wsh(") && d.endsWith(")") -> {
                val inner = d.removePrefix("wsh(").removeSuffix(")")
                val body = when {
                    inner.startsWith("sortedmulti(") && inner.endsWith(")") ->
                        inner.removePrefix("sortedmulti(").removeSuffix(")")

                    inner.startsWith("multi(") && inner.endsWith(")") ->
                        inner.removePrefix("multi(").removeSuffix(")")

                    else -> throw DescriptorException("Only sortedmulti/multi policies inside wsh() are supported")
                }
                val parts = body.split(",")
                val m = parts.first().trim().toIntOrNull()
                    ?: throw DescriptorException("Missing m in multisig descriptor")
                val keys = parts.drop(1).filter { it.isNotBlank() }.map { xkeyOf(it.trim()).key }
                if (keys.size < 2) throw DescriptorException("A multisig descriptor needs at least 2 keys")
                if (m !in 1..keys.size) throw DescriptorException("m must be between 1 and ${keys.size}")
                return MultisigAccount(network, m, keys)
            }

            else -> throw DescriptorException(
                "Unrecognized descriptor. Expected pkh(…), sh(wpkh(…)), wpkh(…), tr(…) or wsh(sortedmulti(m,…))",
            )
        }
    }

    private fun parseOrigin(inner: String): DescriptorOrigin {
        val parts = inner.split("/")
        val fp = parts.firstOrNull()?.lowercase()
        if (fp == null || fp.length != 8 || fp.any { it !in "0123456789abcdef" }) {
            throw DescriptorException("Bad master fingerprint in key origin '$inner'")
        }
        val path = parts.drop(1).map { el ->
            val hardened = el.endsWith("h") || el.endsWith("H") || el.endsWith("'")
            val n = el.trimEnd('h', 'H', '\'').toLongOrNull()
                ?: throw DescriptorException("Bad path element in key origin '$inner'")
            if (n < 0 || n >= 0x80000000L) throw DescriptorException("Path element out of range in '$inner'")
            if (hardened) n or 0x80000000L else n
        }
        return DescriptorOrigin(fp, path)
    }

    /**
     * Exports the single-key account as a descriptor of its script type, with key origin
     * when known. With [includePrivate] the account xprv replaces the xpub (when this
     * device holds the private key) — a descriptor that can restore spending power.
     */
    fun forSingleSig(account: SingleSigAccount, includePrivate: Boolean = false): String {
        val origin = account.origin(0, 0)
        val prefix = origin.path.dropLast(2) // strip chain/index
        val originPart = if (prefix.isNotEmpty()) {
            val fp = Hex.encode(origin.masterFingerprint)
            val path = prefix.joinToString("/") { el ->
                if (el >= 0x80000000L) "${el and 0x7fffffffL}h" else "$el"
            }
            "[$fp/$path]"
        } else {
            ""
        }
        val key = if (includePrivate && account.accountKey.isPrivate) {
            account.accountKey.serializeXprv(account.scriptType.xprvVersion(account.network))
        } else {
            account.accountXpub
        }
        val body = "$originPart$key/0/*"
        return when (account.scriptType) {
            ScriptType.P2PKH -> "pkh($body)"
            ScriptType.P2SH_P2WPKH -> "sh(wpkh($body))"
            ScriptType.P2WPKH -> "wpkh($body)"
            ScriptType.P2TR -> {
                val tree = account.taprootTreeFragment
                if (tree != null) "tr($body,$tree)" else "tr($body)"
            }
        }
    }

    /** Descriptor of a fixed-internal-key taproot wallet (FROST group keys). */
    fun forFixedKey(account: FixedKeyAccount): String {
        val keyHex = Hex.encode(Taproot.xonly(account.internalKey33))
        val tree = account.taprootTreeFragment
        return if (tree != null) "tr($keyHex,$tree)" else "tr($keyHex)"
    }
}

private val Hex = com.bitcoinwallet.core.util.Hex

/** Rebuilds the account keeping its imported descriptor origin for display purposes. */
private fun SingleSigAccount.withOrigin(origin: DescriptorOrigin?): SingleSigAccount {
    if (origin == null) return this
    return SingleSigAccount(
        network = network,
        accountKey = accountKey,
        scriptType = scriptType,
        accountPathElements = origin.path.takeIf { it.isNotEmpty() },
        masterFingerprint = com.bitcoinwallet.core.util.Hex.decode(origin.fingerprintHex),
    )
}
