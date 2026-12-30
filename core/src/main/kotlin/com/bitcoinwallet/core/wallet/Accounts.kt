package com.bitcoinwallet.core.wallet

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Bech32
import com.bitcoinwallet.core.crypto.Bip39
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.psbt.Bip32Derivation
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.Scripts
import com.bitcoinwallet.core.taproot.Tapscript
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.taproot.TrNode
import com.bitcoinwallet.core.taproot.Taptrees
import java.math.BigInteger

/**
 * Account abstraction: everything the wallet needs to derive addresses and (when keys are
 * present) sign transactions for one wallet.
 */
sealed class Account {
    abstract val network: NetworkType

    /** Address for chain (0 = receive, 1 = change) at [index]. */
    abstract fun address(chain: Int, index: Int): String

    /** scriptPubKey for the address at (chain, index). */
    abstract fun scriptPubKey(chain: Int, index: Int): ByteArray

    /** Number of local signers available. */
    abstract val localSigners: Int

    /** Whether this account can produce at least one signature. */
    val canSign: Boolean get() = localSigners > 0
}

data class Bip32Origin(
    val masterFingerprint: ByteArray,
    /** Path relative to the master key (uint32s, hardened bit set where applicable). */
    val path: List<Long>,
)

class SingleSigAccount(
    override val network: NetworkType,
    /** Account-level extended key (m/purpose'/coin'/account'). Private if this device can spend. */
    val accountKey: ExtendedKey,
    /** Script/address type of this wallet. */
    val scriptType: ScriptType = ScriptType.P2WPKH,
    /** Absolute account path elements e.g. [84h, coin', 0'] when known. */
    private val accountPathElements: List<Long>? = null,
    private val masterFingerprint: ByteArray? = null,
    /**
     * Taproot script tree fragment from a tr(KEY,TREE) descriptor (watch-only
     * key tokens). Null for plain wallets. Only meaningful with P2TR.
     */
    val taprootTreeFragment: String? = null,
) : Account() {

    override val localSigners: Int = if (accountKey.isPrivate) 1 else 0

    /** Account xpub serialized with the SLIP-132 version matching the script type. */
    val accountXpub: String get() = accountKey.serializeXpub(scriptType.xpubVersion(network))

    /** Human-readable account derivation path when known (else "unknown"). */
    val accountPath: String
        get() {
            val els = accountPathElements ?: return ""
            return "m/" + els.joinToString("/") { e ->
                if (e >= 0x80000000L) "${e and 0x7fffffffL}'" else "$e"
            }
        }

    /** Master key fingerprint when the seed is (or was) on this device. */
    val rootFingerprint: ByteArray get() = masterFingerprint ?: accountKey.fingerprint

    fun key(chain: Int, index: Int): ExtendedKey =
        accountKey.derivePath("$chain/$index")

    /**
     * Merkle root of the taproot script tree, or null. Computed once from the
     * stored fragment; the tree (and thus the tweak) is the same for every
     * address of the wallet.
     */
    val taprootMerkleRoot: ByteArray? by lazy {
        if (scriptType != ScriptType.P2TR) return@lazy null
        taprootTreeFragment?.let { frag ->
            runCatching {
                Taptrees.rootHash(TrDescriptors.taptreeOf(TrDescriptors.parseTreeFragment(frag)))
            }.getOrNull()
        }
    }

    override fun address(chain: Int, index: Int): String {
        val root = taprootMerkleRoot
        return if (scriptType == ScriptType.P2TR && root != null) {
            Bech32.segwitEncode(
                network.bech32Hrp, 1,
                Taproot.outputKey(key(chain, index).pubKey, root),
            )
        } else {
            scriptType.address(key(chain, index).pubKey, network)
        }
    }

    override fun scriptPubKey(chain: Int, index: Int): ByteArray {
        val root = taprootMerkleRoot
        return if (scriptType == ScriptType.P2TR && root != null) {
            Taproot.outputScript(key(chain, index).pubKey, root)
        } else {
            scriptType.scriptPubKey(key(chain, index).pubKey)
        }
    }

    /** Copy of this account with a (different or no) taproot script tree. */
    fun withTaprootTree(fragment: String?): SingleSigAccount = SingleSigAccount(
        network = network,
        accountKey = accountKey,
        scriptType = scriptType,
        accountPathElements = accountPathElements,
        masterFingerprint = masterFingerprint,
        taprootTreeFragment = fragment,
    )

    /** Human-readable one-liners for each script leaf, in leaf order. */
    val taprootLeafSummaries: List<String> by lazy {
        if (scriptType != ScriptType.P2TR || taprootTreeFragment == null) return@lazy emptyList()
        runCatching {
            val node = TrDescriptors.parseTreeFragment(taprootTreeFragment!!)
            fun leavesOf(n: TrNode): List<TrNode.Leaf> = when (n) {
                is TrNode.Leaf -> listOf(n)
                is TrNode.Branch -> leavesOf(n.left) + leavesOf(n.right)
            }
            leavesOf(node).mapNotNull { Tapscript.describeAny(it.policy.script()) }
        }.getOrDefault(emptyList())
    }

    /** Compressed public key at (chain, index). */
    fun pubKeyAt(chain: Int, index: Int): ByteArray = key(chain, index).pubKey

    fun privateKey(chain: Int, index: Int): BigInteger? =
        if (accountKey.isPrivate) key(chain, index).privKey else null

    /** Compressed WIF for the key at (chain, index); null when watch-only. */
    fun wifAt(chain: Int, index: Int): String? =
        privateKey(chain, index)?.let { priv ->
            com.bitcoinwallet.core.crypto.Wif.encode(priv, network)
        }

    fun origin(chain: Int, index: Int): Bip32Origin {
        val fp = masterFingerprint ?: accountKey.fingerprint
        val prefix = accountPathElements ?: emptyList()
        return Bip32Origin(fp, prefix + listOf(chain.toLong(), index.toLong()))
    }

    companion object {
        fun fromMnemonic(
            words: List<String>,
            passphrase: String,
            network: NetworkType,
            account: Int = 0,
            scriptType: ScriptType = ScriptType.P2WPKH,
            taprootTreeFragment: String? = null,
        ): SingleSigAccount {
            Bip39.validate(words)
            val seed = Bip39.toSeed(words, passphrase)
            val master = ExtendedKey.fromSeed(seed)
            val coin = network.coinType
            val path = "m/${scriptType.purpose}'/$coin'/$account'"
            return SingleSigAccount(
                network = network,
                accountKey = master.derivePath(path),
                scriptType = scriptType,
                accountPathElements = listOf(
                    0x80000000L + scriptType.purpose,
                    0x80000000L + coin,
                    0x80000000L + account.toLong(),
                ),
                masterFingerprint = master.fingerprint,
                taprootTreeFragment = taprootTreeFragment,
            )
        }

        /**
         * From an account-level extended key (xprv/zprv/ypub/...), e.g. imported.
         * When [scriptType] is null it is inferred from the key's SLIP-132 prefix
         * (zpub->native, ypub->nested, xpub->legacy).
         */
        fun fromAccountXkey(
            encoded: String,
            network: NetworkType,
            scriptType: ScriptType? = null,
            taprootTreeFragment: String? = null,
        ): SingleSigAccount {
            val parsed = ExtendedKey.parse(encoded)
            val type = scriptType ?: ScriptType.fromKeyHint(parsed.scriptHint)
            val master = parsed.key
            if (master.depth == 0 && master.childNumber == 0L) {
                // A master key: derive the standard account level from it.
                require(parsed.isPrivate) {
                    "This is a master PUBLIC key — it cannot derive accounts (hardened paths). " +
                        "Import the master private key (xprv…) instead."
                }
                val coin = network.coinType
                val accountKey = master.derivePath("m/${type.purpose}'/$coin'/0'")
                return SingleSigAccount(
                    network = network,
                    accountKey = accountKey,
                    scriptType = type,
                    accountPathElements = listOf(
                        0x80000000L + type.purpose,
                        0x80000000L + coin,
                        0x80000000L,
                    ),
                    masterFingerprint = master.fingerprint,
                    taprootTreeFragment = taprootTreeFragment,
                )
            }
            return SingleSigAccount(
                network = network,
                accountKey = parsed.key,
                scriptType = type,
                accountPathElements = null,
                masterFingerprint = null,
                taprootTreeFragment = taprootTreeFragment,
            )
        }
    }
}

/**
 * A taproot account with a FIXED internal key (no derivation): the shape of
 * FROST collaborative-key wallets, where the internal key is an aggregate
 * group key that no single device can sign with. Address chain/index are
 * ignored — every address is the same output. Watch-only by construction.
 */
class FixedKeyAccount(
    override val network: NetworkType,
    /** Even-lift compressed internal key (33 bytes, 02…). */
    val internalKey33: ByteArray,
    /** Taproot script tree fragment from tr(KEY,TREE), if any. */
    val taprootTreeFragment: String? = null,
    /** Private internal key, when imported from a private token (xprv path or
     *  WIF). Its presence makes the KEY PATH spendable on this device. */
    val internalKeyPriv: java.math.BigInteger? = null,
) : Account() {

    /** 32-byte private key hex, or null when the key path is watch-only. */
    val internalKeyPrivHex: String? = internalKeyPriv?.let {
        val raw = it.toByteArray().let { b -> if (b.size > 32) b.copyOfRange(b.size - 32, b.size) else b }
        com.bitcoinwallet.core.util.Hex.encode(ByteArray(32 - raw.size) + raw)
    }

    override val localSigners: Int
        get() = if (internalKeyPriv != null) 1 else 0

    val taprootMerkleRoot: ByteArray? by lazy {
        taprootTreeFragment?.let { frag ->
            runCatching {
                Taptrees.rootHash(TrDescriptors.taptreeOf(TrDescriptors.parseTreeFragment(frag)))
            }.getOrNull()
        }
    }

    override fun address(chain: Int, index: Int): String =
        Bech32.segwitEncode(
            network.bech32Hrp, 1,
            Taproot.outputKey(internalKey33, taprootMerkleRoot),
        )

    override fun scriptPubKey(chain: Int, index: Int): ByteArray =
        Taproot.outputScript(internalKey33, taprootMerkleRoot)

    val taprootLeafSummaries: List<String> by lazy {
        val fragment = taprootTreeFragment ?: return@lazy emptyList<String>()
        runCatching {
            val node = TrDescriptors.parseTreeFragment(fragment)
            fun leavesOf(n: TrNode): List<TrNode.Leaf> = when (n) {
                is TrNode.Leaf -> listOf(n)
                is TrNode.Branch -> leavesOf(n.left) + leavesOf(n.right)
            }
            leavesOf(node).mapNotNull { Tapscript.describeAny(it.policy.script()) }
        }.getOrDefault(emptyList())
    }
}

class MultisigAccount(
    override val network: NetworkType,
    val m: Int,
    /** Account-level extended keys, one per cosigner (xpub; xprv when local). */
    val cosignerKeys: List<ExtendedKey>,
    val cosignerLabels: List<String> = emptyList(),
) : Account() {

    init {
        require(cosignerKeys.size >= m) { "m must be <= number of cosigners" }
    }

    override val localSigners: Int = cosignerKeys.count { it.isPrivate }

    /** BIP-67 sorted witness script for the given address index. */
    fun witnessScript(chain: Int, index: Int): ByteArray {
        val pubs = cosignerKeys.map { it.derivePath("$chain/$index").pubKey }
        return Scripts.multisigWitnessScript(m, Scripts.bip67Sort(pubs))
    }

    override fun address(chain: Int, index: Int): String =
        Addresses.p2wsh(witnessScript(chain, index), network)

    override fun scriptPubKey(chain: Int, index: Int): ByteArray =
        com.bitcoinwallet.core.script.Scripts.p2wshScriptPubKey(witnessScript(chain, index))

    /** Private key for a local cosigner, or null. */
    fun privateKey(chain: Int, index: Int): BigInteger? {
        for (key in cosignerKeys) {
            if (key.isPrivate) return key.derivePath("$chain/$index").privKey
        }
        return null
    }

    /** BIP-32 origin for the local signer's key at (chain, index), if any. */
    fun localOrigin(chain: Int, index: Int): Bip32Origin? {
        for (key in cosignerKeys) {
            if (key.isPrivate) {
                return Bip32Origin(
                    key.fingerprint,
                    listOf(chain.toLong(), index.toLong()),
                )
            }
        }
        return null
    }

    /** Human-readable output descriptor (Sparrow/Specter compatible). */
    /**
     * Account descriptor. With [includePrivate], cosigner keys held on this device
     * are serialized as xprv instead of xpub.
     */
    fun descriptor(includePrivate: Boolean = false): String {
        val parts = cosignerKeys.joinToString(",") { key ->
            val serialized = if (includePrivate && key.isPrivate) {
                key.serializeXprv(network.xprvVersion)
            } else {
                key.serializeXpub(network.xpubVersion)
            }
            "[${com.bitcoinwallet.core.util.Hex.encode(key.fingerprint)}${key.accountPathSuffix()}]$serialized"
        }
        return "wsh(sortedmulti($m,$parts))"
    }

    private fun ExtendedKey.accountPathSuffix(): String {
        // External xpubs are account-level; the standard address suffix is /0/* or /1/*.
        return ""
    }
}

/** Builds an [Account] from persisted wallet data. */
object Accounts {
    private fun treeOf(wallet: WalletData): String? =
        wallet.taprootTree.ifEmpty { null }

    fun fromWallet(wallet: WalletData): Account {
        if (wallet.fixedInternalKey.isNotEmpty()) {
            return FixedKeyAccount(
                network = wallet.network,
                internalKey33 = Hex.decode(wallet.fixedInternalKey),
                taprootTreeFragment = wallet.taprootTree.ifEmpty { null },
                internalKeyPriv = wallet.internalKeyPrivHex?.let {
                    java.math.BigInteger(1, Hex.decode(it))
                },
            )
        }
        return when (wallet.kind) {
        WalletKind.SINGLE_SIG ->
            when {
                wallet.mnemonic != null -> SingleSigAccount.fromMnemonic(
                    Bip39.normalizeAndSplit(wallet.mnemonic),
                    wallet.passphrase ?: "",
                    wallet.network,
                    scriptType = wallet.scriptType,
                    taprootTreeFragment = treeOf(wallet),
                )
                wallet.accountXprv != null -> SingleSigAccount.fromAccountXkey(
                    wallet.accountXprv, wallet.network, wallet.scriptType,
                    taprootTreeFragment = treeOf(wallet),
                )
                else -> SingleSigAccount.fromAccountXkey(
                    wallet.accountXpub, wallet.network, wallet.scriptType,
                    taprootTreeFragment = treeOf(wallet),
                )
            }

        WalletKind.WATCH_ONLY -> SingleSigAccount.fromAccountXkey(
            wallet.accountXpub, wallet.network, wallet.scriptType,
            taprootTreeFragment = treeOf(wallet),
        )

        WalletKind.MULTISIG -> {
            val keys = wallet.cosigners.map { c ->
                ExtendedKey.parse(c.xprv ?: c.xpub).key
            }
            MultisigAccount(
                network = wallet.network,
                m = wallet.m,
                cosignerKeys = keys,
                cosignerLabels = wallet.cosigners.map { it.label },
            )
        }
    }
    }
}
