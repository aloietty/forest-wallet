package com.bitcoinwallet.core.taproot

import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.util.DescriptorChecksum
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.wallet.DescriptorException
import com.bitcoinwallet.core.wallet.DescriptorOrigin

/**
 * A resolved key expression from a tr() descriptor: the original token
 * (origin + key + derivation, kept verbatim for re-encoding) together with
 * the 32-byte x-only key it resolves to inside the tapscript.
 */
class TrKeyExpr(
    val rawToken: String,
    val xonlyKey: ByteArray,
    val origin: DescriptorOrigin?,
)

/** One curated leaf policy. Keys are single-element lists for the key forms. */
sealed interface TrLeafPolicy {
    val keys: List<TrKeyExpr>

    /** The canonical tapscript (BIP-342) for this leaf. */
    fun script(): ByteArray

    /** The canonical descriptor fragment for this leaf (BIP-386/387/388). */
    fun fragment(): String

    /** Short human-readable summary (same wording as Tapscript.describe). */
    fun summary(): String = Tapscript.describeAny(script()) ?: "custom script"

    /** A pre-compiled tapscript (boolean-dialect policies beyond the canonical forms). */
    data class Raw(val scriptBytes: ByteArray) : TrLeafPolicy {
        override val keys: List<TrKeyExpr> get() = emptyList()
        override fun script(): ByteArray = scriptBytes
        override fun fragment(): String = "raw(" + Hex.encode(scriptBytes) + ")"
        override fun equals(other: Any?): Boolean =
            other is Raw && scriptBytes.contentEquals(other.scriptBytes)
        override fun hashCode(): Int = scriptBytes.contentHashCode()
    }

    data class Pk(override val keys: List<TrKeyExpr>) : TrLeafPolicy {
        init { require(keys.size == 1) }
        override fun script(): ByteArray = Tapscript.pk(keys[0].xonlyKey)
        override fun fragment(): String = "pk(${keys[0].rawToken})"
    }

    data class MultiA(val k: Int, override val keys: List<TrKeyExpr>) : TrLeafPolicy {
        override fun script(): ByteArray = Tapscript.multiA(k, keys.map { it.xonlyKey })
        override fun fragment(): String = "multi_a(${keyList()})"
        private fun keyList() = (listOf("$k") + keys.map { it.rawToken }).joinToString(",")
    }

    data class MultiAAfter(
        val k: Int,
        override val keys: List<TrKeyExpr>,
        val locktime: Long,
    ) : TrLeafPolicy {
        override fun script(): ByteArray = Tapscript.multiAAfter(k, keys.map { it.xonlyKey }, locktime)
        override fun fragment(): String =
            "and_v(v:multi_a(${(listOf("$k") + keys.map { it.rawToken }).joinToString(",")}),after($locktime))"
    }

    data class MultiAOlder(
        val k: Int,
        override val keys: List<TrKeyExpr>,
        val delay: Int,
        val seconds: Boolean,
    ) : TrLeafPolicy {
        override fun script(): ByteArray = Tapscript.multiAOlder(k, keys.map { it.xonlyKey }, delay, seconds)
        private fun seq() = if (seconds) delay.toLong() or (1L shl 22) else delay.toLong()
        override fun fragment(): String =
            "and_v(v:multi_a(${(listOf("$k") + keys.map { it.rawToken }).joinToString(",")}),older(${seq()}))"
    }

    data class KeyAfter(
        override val keys: List<TrKeyExpr>,
        val locktime: Long,
    ) : TrLeafPolicy {
        init { require(keys.size == 1) }
        override fun script(): ByteArray = Tapscript.keyAfter(keys[0].xonlyKey, locktime)
        override fun fragment(): String = "and_v(v:pk(${keys[0].rawToken}),after($locktime))"
    }

    data class KeyOlder(
        override val keys: List<TrKeyExpr>,
        val delay: Int,
        val seconds: Boolean,
    ) : TrLeafPolicy {
        init { require(keys.size == 1) }
        override fun script(): ByteArray = Tapscript.keyOlder(keys[0].xonlyKey, delay, seconds)
        private fun seq() = if (seconds) delay.toLong() or (1L shl 22) else delay.toLong()
        override fun fragment(): String = "and_v(v:pk(${keys[0].rawToken}),older(${seq()}))"
    }

    data class KeyAndSecret(
        override val keys: List<TrKeyExpr>,
        val secretSha256: ByteArray,
    ) : TrLeafPolicy {
        init {
            require(keys.size == 1)
            require(secretSha256.size == 32)
        }
        override fun script(): ByteArray = Tapscript.keyAndSecret(keys[0].xonlyKey, secretSha256)
        override fun fragment(): String =
            "and_v(v:pk(${keys[0].rawToken}),sha256(${Hex.encode(secretSha256)}))"
    }

    data class MultiAAndSecret(
        val k: Int,
        override val keys: List<TrKeyExpr>,
        val secretSha256: ByteArray,
    ) : TrLeafPolicy {
        init { require(secretSha256.size == 32) }
        override fun script(): ByteArray =
            Tapscript.multiAAndSecret(k, keys.map { it.xonlyKey }, secretSha256)
        override fun fragment(): String =
            "and_v(v:multi_a(${(listOf("$k") + keys.map { it.rawToken }).joinToString(",")})," +
                "sha256(${Hex.encode(secretSha256)}))"
    }
}

/** A tr() tree: binary branches of leaf policies. */
sealed interface TrNode {
    data class Leaf(val policy: TrLeafPolicy) : TrNode
    data class Branch(val left: TrNode, val right: TrNode) : TrNode
}

/** A full tr() descriptor: internal key plus an optional script tree. */
class TrPolicy(
    val internalKey: TrKeyExpr,
    val tree: TrNode?,
)

/**
 * BIP-386 `tr(KEY)` / `tr(KEY,TREE)` descriptors for Taproot Studio's curated
 * policy set, with BIP-380 checksums on export. Trees are binary `{L,R}`
 * structures; leaves are the canonical miniscript fragments for our policies
 * (multi_a, pk + after/older/sha256 combinations), so other wallets compile
 * the exact same scripts and derive the same addresses.
 */
object TrDescriptors {

    /** Parses and validates a tr() descriptor (checksum optional but verified). */
    fun parse(descriptor: String): TrPolicy {
        val bare = DescriptorChecksum.strip(descriptor.trim().replace(" ", ""))
        if (!bare.startsWith("tr(") || !bare.endsWith(")")) {
            throw DescriptorException("Not a tr() descriptor: $descriptor")
        }
        val body = bare.substring(3, bare.length - 1)
        val parts = splitTop(body)
        if (parts.isEmpty()) throw DescriptorException("Empty tr() descriptor")

        val internal = parseKeyExpr(parts[0], allowWildcard = true)
        val tree = when (parts.size) {
            1 -> null
            2 -> parseTree(parts[1])
            else -> throw DescriptorException("tr() takes KEY or KEY,TREE")
        }
        return TrPolicy(internal, tree)
    }

    /** Encodes a policy with a BIP-380 checksum. */
    fun encode(policy: TrPolicy): String = DescriptorChecksum.add(encodeBare(policy))

    /** Encodes without the checksum. */
    fun encodeBare(policy: TrPolicy): String {
        val treePart = policy.tree?.let { ",${nodeString(it)}" } ?: ""
        return "tr(${policy.internalKey.rawToken}$treePart)"
    }

    private fun nodeString(node: TrNode): String = when (node) {
        is TrNode.Leaf -> node.policy.fragment()
        is TrNode.Branch -> "{${nodeString(node.left)},${nodeString(node.right)}}"
    }

    /** Converts the policy tree into hashing-ready [Taptree] leaves. */
    fun taptree(policy: TrPolicy): Taptree? = policy.tree?.let { toTaptree(it) }

    /** Parses a bare TREE fragment (what tr(KEY,TREE) holds after the comma). */
    fun parseTreeFragment(fragment: String): TrNode = parseTree(fragment.trim())

    /** Converts a parsed tree node into hashing-ready [Taptree] leaves. */
    fun taptreeOf(node: TrNode): Taptree = toTaptree(node)

    /** Re-encodes a tree node as a descriptor TREE fragment. */
    fun treeFragment(node: TrNode): String = nodeString(node)

    /**
     * Converts a key token to its watch-only form: xprv-family keys become the
     * matching xpub (same derivation), hex keys and already-public keys pass
     * through. Origins and paths are preserved.
     */
    fun toWatchOnlyToken(token: String): String {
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
        if (keyPart.length == 64 || keyPart.length == 66) return token.trim() // raw hex key
        return try {
            val parsed = ExtendedKey.parse(keyPart)
            if (!parsed.isPrivate) return token.trim()
            val xpubVersion = when (parsed.versionHex) {
                "0488ade4" -> "0488b21e" // xprv -> xpub
                "04358394" -> "043587cf" // tprv -> tpub
                else -> parsed.versionHex
            }
            origin + parsed.key.serializeXpub(xpubVersion) + path
        } catch (e: Exception) {
            token.trim()
        }
    }

    /** A copy of the tree with every leaf key in watch-only (xpub) form. */
    fun watchOnlyTree(node: TrNode): TrNode = when (node) {
        is TrNode.Leaf -> TrNode.Leaf(watchOnlyLeaf(node.policy))
        is TrNode.Branch -> TrNode.Branch(watchOnlyTree(node.left), watchOnlyTree(node.right))
    }

    private fun watchOnlyLeaf(policy: TrLeafPolicy): TrLeafPolicy = when (policy) {
        is TrLeafPolicy.Raw -> policy
        is TrLeafPolicy.Pk -> policy.copy(keys = policy.keys.map { it.watchOnly() })
        is TrLeafPolicy.MultiA -> policy.copy(keys = policy.keys.map { it.watchOnly() })
        is TrLeafPolicy.MultiAAfter -> policy.copy(keys = policy.keys.map { it.watchOnly() })
        is TrLeafPolicy.MultiAOlder -> policy.copy(keys = policy.keys.map { it.watchOnly() })
        is TrLeafPolicy.KeyAfter -> policy.copy(keys = policy.keys.map { it.watchOnly() })
        is TrLeafPolicy.KeyOlder -> policy.copy(keys = policy.keys.map { it.watchOnly() })
        is TrLeafPolicy.KeyAndSecret -> policy.copy(keys = policy.keys.map { it.watchOnly() })
        is TrLeafPolicy.MultiAAndSecret -> policy.copy(keys = policy.keys.map { it.watchOnly() })
    }

    private fun TrKeyExpr.watchOnly(): TrKeyExpr {
        if (rawToken == toWatchOnlyToken(rawToken)) return this
        return TrKeyExpr(toWatchOnlyToken(rawToken), xonlyKey, origin)
    }

    private fun toTaptree(node: TrNode): Taptree = when (node) {
        is TrNode.Leaf -> TapLeaf(script = node.policy.script())
        is TrNode.Branch -> TapBranch(toTaptree(node.left), toTaptree(node.right))
    }

    // ---------------------------------------------------------- tree parsing

    private fun parseTree(expr: String): TrNode {
        if (expr.startsWith("{") && expr.endsWith("}")) {
            val inner = expr.substring(1, expr.length - 1)
            val children = splitTop(inner)
            // BIP-386 allows a one-element group: {A} is the same tree as A.
            if (children.size == 1) return parseTree(children[0])
            if (children.size != 2) {
                throw DescriptorException("Tree branches must have exactly 2 children, got ${children.size}")
            }
            return TrNode.Branch(parseTree(children[0]), parseTree(children[1]))
        }
        return TrNode.Leaf(parseLeaf(expr))
    }

    private fun parseLeaf(expr: String): TrLeafPolicy {
        // unwrap and_v(v:X,Y)
        if (expr.startsWith("and_v(v:") && expr.endsWith(")")) {
            val inner = expr.substring("and_v(".length, expr.length - 1)
            val args = splitTop(inner)
            if (args.size != 2) throw DescriptorException("Malformed and_v() in tree: $expr")
            val x = args[0].removePrefix("v:")
            val y = args[1]
            val keys = when {
                x.startsWith("pk(") -> listOf(parseKeyExpr(x.substring(3, x.length - 1)))
                x.startsWith("multi_a(") -> parseMultiAKeys(x)
                else -> throw DescriptorException("Unsupported fragment in tree: $x")
            }
            return when {
                y.startsWith("after(") -> {
                    val t = y.substring(6, y.length - 1).toLongOrNull()
                        ?: throw DescriptorException("Bad after() value in $y")
                    if (keys.size == 1 && x.startsWith("pk(")) TrLeafPolicy.KeyAfter(keys, t)
                    else TrLeafPolicy.MultiAAfter(multiAK(x), keys, t)
                }
                y.startsWith("older(") -> {
                    val n = y.substring(6, y.length - 1).toLongOrNull()
                        ?: throw DescriptorException("Bad older() value in $y")
                    if (n !in 1 until 0x8000_0000L) throw DescriptorException("older() out of range")
                    val seconds = n and (1L shl 22) != 0L
                    val delay = (n and 0xffff).toInt()
                    if (delay < 1) throw DescriptorException("older() delay must be at least 1")
                    if (keys.size == 1 && x.startsWith("pk(")) TrLeafPolicy.KeyOlder(keys, delay, seconds)
                    else TrLeafPolicy.MultiAOlder(multiAK(x), keys, delay, seconds)
                }
                y.startsWith("sha256(") -> {
                    val h = y.substring(7, y.length - 1)
                    if (h.length != 64 || h.any { it.lowercaseChar() !in "0123456789abcdef" }) {
                        throw DescriptorException("sha256() needs a 64-character hex hash")
                    }
                    val hash = Hex.decode(h)
                    if (keys.size == 1 && x.startsWith("pk(")) TrLeafPolicy.KeyAndSecret(keys, hash)
                    else TrLeafPolicy.MultiAAndSecret(multiAK(x), keys, hash)
                }
                else -> throw DescriptorException("Unsupported right side of and_v(): $y")
            }
        }

        if (expr.startsWith("pk(") && expr.endsWith(")")) {
            return TrLeafPolicy.Pk(listOf(parseKeyExpr(expr.substring(3, expr.length - 1))))
        }

        if (expr.startsWith("multi_a(") && expr.endsWith(")")) {
            val keys = parseMultiAKeys(expr)
            return TrLeafPolicy.MultiA(multiAK(expr), keys)
        }

        // Bare key leaf is treated as pk(KEY).
        if (expr.isNotEmpty() && !expr.contains('(')) {
            return TrLeafPolicy.Pk(listOf(parseKeyExpr(expr)))
        }

        // raw(HEX): a pre-compiled tapscript leaf (boolean-dialect policies).
        if (expr.startsWith("raw(") && expr.endsWith(")")) {
            val hex = expr.substring(4, expr.length - 1)
            if (hex.isEmpty() || hex.length % 2 != 0 ||
                hex.any { it.lowercaseChar() !in "0123456789abcdef" }
            ) {
                throw DescriptorException("raw() needs an even-length hex script")
            }
            val script = Hex.decode(hex)
            if (script.size > 1000) throw DescriptorException("raw() script too large (max 1000 bytes)")
            return TrLeafPolicy.Raw(script)
        }

        throw DescriptorException("Unsupported tapscript in tree: $expr")
    }

    private fun parseMultiAKeys(expr: String): List<TrKeyExpr> {
        val inner = expr.substring(expr.indexOf('(') + 1, expr.length - 1)
        val args = splitTop(inner)
        if (args.size < 3) throw DescriptorException("multi_a needs k and at least 2 keys")
        val k = args[0].toIntOrNull()
            ?: throw DescriptorException("Bad k in multi_a(): $expr")
        if (k < 1 || k > args.size - 1) {
            throw DescriptorException("multi_a k must be 1..${args.size - 1}: $expr")
        }
        return args.drop(1).map { parseKeyExpr(it) }
    }

    private fun multiAK(expr: String): Int {
        val inner = expr.substring(expr.indexOf('(') + 1, expr.length - 1)
        val k = splitTop(inner).firstOrNull()?.toIntOrNull()
            ?: throw DescriptorException("Bad k in multi_a(): $expr")
        return k
    }

    // ---------------------------------------------------------- key parsing

    private fun parseKeyExpr(token: String, allowWildcard: Boolean = false): TrKeyExpr {
        var t = token.trim()
        var origin: DescriptorOrigin? = null
        if (t.startsWith("[")) {
            val close = t.indexOf(']')
            if (close < 0) throw DescriptorException("Malformed key origin in $token")
            origin = parseOrigin(t.substring(1, close))
            t = t.substring(close + 1)
        }

        if (t.endsWith("/*") || t.endsWith("/*h") || t.endsWith("/*'")) {
            if (!allowWildcard) throw DescriptorException("Wildcards are not allowed in tree keys: $token")
            t = t.removeSuffix("/*").removeSuffix("/*h").removeSuffix("/*'")
        }

        val xonly: ByteArray = when {
            // WIF private keys (single keys, no derivation path)
            !t.contains('/') && com.bitcoinwallet.core.crypto.Wif.looksLikeWif(t) -> {
                val priv = com.bitcoinwallet.core.crypto.Wif.decode(t)
                Taproot.xonly(com.bitcoinwallet.core.crypto.Ecc.pubKeyFromPriv(priv))
            }
            // raw hex keys
            t.length == 64 && t.isHex() -> Taproot.xonly(Hex.decode("02" + t))
            t.length == 66 && t.isHex() && t.startsWith("02") || t.length == 66 && t.isHex() && t.startsWith("03") ->
                Taproot.xonly(Hex.decode(t))
            // extended keys, possibly with a derivation path
            else -> {
                val slash = t.indexOf('/')
                val keyPart = if (slash >= 0) t.substring(0, slash) else t
                val pathPart = if (slash >= 0) t.substring(slash) else ""
                val parsed = try {
                    ExtendedKey.parse(keyPart)
                } catch (e: Exception) {
                    throw DescriptorException("Not a valid key expression: $token (${e.message})")
                }
                val derived = if (pathPart.isEmpty()) parsed.key else try {
                    parsed.key.derivePath(pathPart.removePrefix("/"))
                } catch (e: Exception) {
                    throw DescriptorException("Cannot derive '$pathPart' from key in: $token (${e.message})")
                }
                Taproot.xonly(derived.pubKey)
            }
        }

        // keep the token verbatim (a wildcard, if present, survives for re-encode)
        return TrKeyExpr(token.trim(), xonly, origin)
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

    // ---------------------------------------------------------- helpers

    /** Splits "a,b,c" on top-level commas (ignoring (), [], {}). */
    private fun splitTop(s: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var depth = 0
        for (c in s) {
            when (c) {
                '(', '[', '{' -> { depth++; sb.append(c) }
                ')', ']', '}' -> { depth--; sb.append(c) }
                ',' -> if (depth == 0) {
                    out.add(sb.toString().trim()); sb.clear()
                } else {
                    sb.append(c)
                }
                else -> sb.append(c)
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString().trim())
        return out
    }

    private fun String.isHex(): Boolean = all { it.lowercaseChar() in "0123456789abcdef" }
}
