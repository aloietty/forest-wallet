package com.bitcoinwallet.studio

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Bip39
import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.taproot.Taptree
import com.bitcoinwallet.core.taproot.TrKeyExpr
import com.bitcoinwallet.core.taproot.TrLeafPolicy
import com.bitcoinwallet.core.taproot.TrNode
import com.bitcoinwallet.core.taproot.TrPolicy
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.util.Hex
import java.time.Instant
import java.time.ZoneOffset

class BuiltPolicy(
    val descriptor: String,
    val address: String,
    val outputKeyHex: String,
    val merkleRootHex: String?,
    val treeLines: List<String>,
    val leafSummaries: List<String>,
)

/**
 * Turns a [StudioProject] into descriptors, addresses and previews by driving
 * the shared core library (BIP-32/39/86, taproot trees, tr() descriptors).
 */
object PolicyBuilder {

    // BIP-39 seed derivation (PBKDF2) is slow — cache the account key per seed.
    private var accountCache: Pair<String, ExtendedKey>? = null

    fun network(p: StudioProject): NetworkType = NetworkType.fromName(p.networkName)

    private fun words(p: StudioProject): List<String>? =
        p.mnemonic?.split(" ")?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }

    fun hasSeed(p: StudioProject): Boolean = words(p) != null

    fun accountKey(p: StudioProject): ExtendedKey? {
        val w = words(p) ?: return null
        val cacheKey = "${p.mnemonic}|${p.passphrase}"
        accountCache?.let { (k, key) -> if (k == cacheKey) return key }
        val coin = network(p).coinType
        val key = ExtendedKey.fromSeed(Bip39.toSeed(w, p.passphrase)).derivePath("m/86'/$coin'/0'")
        accountCache = cacheKey to key
        return key
    }

    fun masterFingerprintHex(p: StudioProject): String? {
        val w = words(p) ?: return null
        val master = ExtendedKey.fromSeed(Bip39.toSeed(w, p.passphrase))
        return Hex.encode(master.fingerprint)
    }

    /** Deterministic provably-unspendable key (NUMS point) for this project. */
    fun generateNumsHex(projectId: String): String {
        var x = Hashes.sha256("TaprootStudio/NUMS/$projectId".toByteArray())
        while (true) {
            val candidate = byteArrayOf(0x02) + x
            try {
                Ecc.decodePubKey(candidate)
                return Hex.encode(candidate)
            } catch (e: Exception) {
                x = Hashes.sha256(x)
            }
        }
    }

    /** Converts an xprv-family token to its watch-only (xpub) form. */
    fun toWatchOnly(token: String): String {
        var rest = token.trim()
        var origin = ""
        if (rest.startsWith("[")) {
            val close = rest.indexOf(']')
            if (close > 0) {
                origin = rest.substring(0, close + 1)
                rest = rest.substring(close + 1)
            }
        }
        val slash = rest.indexOf('/')
        val keyPart = if (slash >= 0) rest.substring(0, slash) else rest
        val path = if (slash >= 0) rest.substring(slash) else ""
        if (keyPart.length == 64 || keyPart.length == 66) return token // raw hex key
        return try {
            val parsed = ExtendedKey.parse(keyPart)
            if (!parsed.isPrivate) return token
            val xpubVersion = when (parsed.versionHex) {
                "0488ade4" -> "0488b21e" // xprv -> xpub
                "04358394" -> "043587cf" // tprv -> tpub
                else -> parsed.versionHex
            }
            origin + parsed.key.serializeXpub(xpubVersion) + path
        } catch (e: Exception) {
            token
        }
    }

    /** Descriptor token for a ring key in the requested variant. */
    fun tokenFor(p: StudioProject, key: RingKey, privateVersion: Boolean): String {
        if (key.fromSeed) {
            val acct = accountKey(p) ?: return key.tokenBase ?: ""
            val fp = masterFingerprintHex(p) ?: "00000000"
            val coin = network(p).coinType
            val serialized = if (privateVersion) {
                acct.serializeXprv(network(p).xprvVersion)
            } else {
                acct.serializeXpub(network(p).xpubVersion)
            }
            return "[$fp/86h/${coin}h/0h]$serialized/1/${key.childIndex}"
        }
        val base = key.tokenBase ?: ""
        return if (privateVersion) base else toWatchOnly(base)
    }

    /** The internal (key-path) key token. */
    fun internalToken(p: StudioProject, privateVersion: Boolean): String {
        val coin = network(p).coinType
        if (effectiveInternalKind(p) == InternalKind.FROST) {
            return p.frost!!.groupPubX // fixed group key: a plain x-only hex token
        }
        return when (effectiveInternalKind(p)) {
            InternalKind.SEED_CHAIN -> {
                val acct = accountKey(p)!!
                val fp = masterFingerprintHex(p)!!
                val serialized = if (privateVersion) {
                    acct.serializeXprv(network(p).xprvVersion)
                } else {
                    acct.serializeXpub(network(p).xpubVersion)
                }
                // A FIXED index, not a wildcard: a studio policy is ONE address
                // (its key at chain 0, index 0). A "/0/*" here made wallets
                // import the policy as a whole address CHAIN — addresses the
                // studio never shows and cannot watch.
                "[$fp/86h/${coin}h/0h]$serialized/0/0"
            }
            InternalKind.NUMS -> p.numsKeyHex
            InternalKind.RING -> {
                val key = p.ring.firstOrNull { it.id == p.internalKeyId } ?: p.ring.first()
                tokenFor(p, key, privateVersion)
            }
            InternalKind.FROST -> p.frost!!.groupPubX // handled above; unreachable
        }
    }

    /** SEED_CHAIN needs a seed; FROST needs a group; otherwise fall back to NUMS. */
    fun effectiveInternalKind(p: StudioProject): InternalKind = when {
        p.internalKind == InternalKind.SEED_CHAIN && !hasSeed(p) -> InternalKind.NUMS
        p.internalKind == InternalKind.FROST && p.frost == null -> InternalKind.NUMS
        // the ring key was deleted — the key path falls back to unspendable
        p.internalKind == InternalKind.RING && p.ring.isEmpty() -> InternalKind.NUMS
        else -> p.internalKind
    }

    /** Resolves any descriptor key token to its 32-byte x-only key (validates it). */
    fun resolveXonly(token: String): ByteArray =
        TrDescriptors.parse("tr($token)").internalKey.xonlyKey

    fun keyExpr(p: StudioProject, key: RingKey, privateVersion: Boolean): TrKeyExpr =
        TrKeyExpr(
            rawToken = tokenFor(p, key, privateVersion),
            xonlyKey = resolveXonly(tokenFor(p, key, true)),
            origin = null,
        )

    private fun internalExpr(p: StudioProject, privateVersion: Boolean): TrKeyExpr =
        TrKeyExpr(
            rawToken = internalToken(p, privateVersion),
            xonlyKey = resolveXonly(internalToken(p, true)),
            origin = null,
        )

    /** 33-byte internal pubkey used for the output key computation. */
    private fun internalPub33(p: StudioProject): ByteArray {
        if (effectiveInternalKind(p) == InternalKind.FROST) {
            return byteArrayOf(0x02) + Hex.decode(p.frost!!.groupPubX)
        }
        return when (effectiveInternalKind(p)) {
        InternalKind.SEED_CHAIN -> accountKey(p)!!.derivePath("0/0").pubKey
        InternalKind.NUMS -> Hex.decode(p.numsKeyHex)
        InternalKind.RING -> {
            val key = p.ring.firstOrNull { it.id == p.internalKeyId } ?: p.ring.first()
            byteArrayOf(0x02) + resolveXonly(tokenFor(p, key, true))
        }
        InternalKind.FROST -> byteArrayOf(0x02) + Hex.decode(p.frost!!.groupPubX)
        }
    }

    fun leafPolicy(p: StudioProject, cfg: LeafConfig, privateVersion: Boolean): TrLeafPolicy =
        PolicyCompiler.leafPolicy(p, cfg, privateVersion)

    /** Balanced binary tree over the leaf list — same shape as Taptrees.balanced. */
    private fun buildTree(nodes: List<TrNode>): TrNode = when (nodes.size) {
        1 -> nodes[0]
        else -> {
            val mid = nodes.size / 2
            TrNode.Branch(buildTree(nodes.subList(0, mid)), buildTree(nodes.subList(mid, nodes.size)))
        }
    }

    fun build(p: StudioProject, privateVersion: Boolean): BuiltPolicy {
        val treeNodes = p.leaves.map { TrNode.Leaf(leafPolicy(p, it, privateVersion)) }
        val tree = if (treeNodes.isEmpty()) null else buildTree(treeNodes)
        val policy = TrPolicy(internalExpr(p, privateVersion), tree)
        val descriptor = TrDescriptors.encode(policy)

        val tap = TrDescriptors.taptree(policy)
        val root = tap?.let { Taptrees.rootHash(it) }
        val outputKey = Taproot.outputKey(internalPub33(p), root)
        val address = com.bitcoinwallet.core.crypto.Bech32.segwitEncode(
            network(p).bech32Hrp, 1, outputKey,
        )

        return BuiltPolicy(
            descriptor = descriptor,
            address = address,
            outputKeyHex = Hex.encode(outputKey),
            merkleRootHex = root?.let { Hex.encode(it) },
            treeLines = treeLines(p),
            leafSummaries = p.leaves.map { leafSummary(p, it) },
        )
    }

    /** The real BIP-341 script tree (null when the policy is key-path only). */
    fun taptree(p: StudioProject, privateVersion: Boolean = false): Taptree? {
        val treeNodes = p.leaves.map { TrNode.Leaf(leafPolicy(p, it, privateVersion)) }
        if (treeNodes.isEmpty()) return null
        val policy = TrPolicy(internalExpr(p, privateVersion), buildTree(treeNodes))
        return TrDescriptors.taptree(policy)
    }

    /** 33-byte even-Y internal key the output key is tweaked from. */
    fun internalKey33(p: StudioProject): ByteArray = internalPub33(p)

    // ---------------------------------------------------------- summaries & validation

    fun leafSummary(p: StudioProject, cfg: LeafConfig): String =
        PolicyCompiler.summary(p, cfg.effectiveRoot())

    /** Null when the leaf's policy tree is valid. */
    fun leafProblem(p: StudioProject, cfg: LeafConfig): String? =
        PolicyCompiler.problem(p, cfg.effectiveRoot())

    fun dateText(epochSeconds: Long): String {
        val t = Instant.ofEpochSecond(epochSeconds).atOffset(ZoneOffset.UTC)
        // midnight UTC stays date-only (old saves and plain date picks look unchanged)
        return if (t.toLocalTime() == java.time.LocalTime.MIDNIGHT) t.toLocalDate().toString()
        else t.toLocalDate().toString() + " " + t.toLocalTime()
    }

    fun dateOnlyText(epochSeconds: Long): String =
        Instant.ofEpochSecond(epochSeconds).atOffset(ZoneOffset.UTC).toLocalDate().toString()

    /** Time-of-day part (UTC) of an `after()` timestamp, e.g. "14:30". */
    fun timeText(epochSeconds: Long): String =
        Instant.ofEpochSecond(epochSeconds).atOffset(ZoneOffset.UTC).toLocalTime().toString()

    /** Null when the leaf configuration is valid; otherwise a user-facing error. */
    private fun treeLines(p: StudioProject): List<String> {
        if (p.leaves.isEmpty()) return listOf("(no leaves — key path only)")
        val lines = ArrayList<String>()
        fun render(prefix: String, range: List<LeafConfig>, top: Boolean, last: Boolean) {
            val connector = if (top) "" else if (last) "└─ " else "├─ "
            if (range.size == 1) {
                lines.add(prefix + connector + leafSummary(p, range[0]))
            } else {
                lines.add(prefix + connector + "any of below")
                val childPrefix = prefix + if (top) "" else if (last) "    " else "│   "
                val mid = range.size / 2
                render(childPrefix, range.subList(0, mid), false, false)
                render(childPrefix, range.subList(mid, range.size), false, true)
            }
        }
        render("", p.leaves, true, false)
        return lines
    }
}
