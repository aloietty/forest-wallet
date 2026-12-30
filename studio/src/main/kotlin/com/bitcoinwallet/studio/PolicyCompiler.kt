package com.bitcoinwallet.studio

import com.bitcoinwallet.core.taproot.Tapscript
import com.bitcoinwallet.core.taproot.TrKeyExpr
import com.bitcoinwallet.core.taproot.TrLeafPolicy
import com.bitcoinwallet.core.util.Hex

/**
 * Compiles the builder's policy trees into tapscript leaf policies: the eight
 * canonical miniscript shapes (for cross-wallet descriptors) and, for anything
 * else, the boolean dialect wrapped in a raw() leaf.
 */
object PolicyCompiler {

    // ------------------------------------------------------------ validation

    /** Null when the node (recursively) is a valid spending condition. */
    fun problem(p: StudioProject, node: PolicyNode): String? {
        return when {
        node.atom == PolicyAtom.KEY -> {
            val key = node.keyId?.let { id -> p.ring.firstOrNull { it.id == id } }
            if (key == null) "Pick a key" else null
        }
        node.atom == PolicyAtom.KEYS -> {
            val keys = node.keyIds.mapNotNull { id -> p.ring.firstOrNull { it.id == id } }
            when {
                keys.size != node.keyIds.size -> "A selected key is missing from the ring"
                keys.size < 2 -> "k-of-n needs at least 2 keys"
                node.k !in 1..keys.size -> "k must be between 1 and ${keys.size}"
                else -> null
            }
        }
        node.atom == PolicyAtom.AFTER -> when {
            node.locktime < 1 -> "Set the unlock time"
            node.locktime >= 0x8000_0000L -> "Unlock time too large"
            node.afterIsDate && node.locktime < 500_000_000L ->
                "Pick a date from 1987 onward, or switch to block height"
            !node.afterIsDate && node.locktime >= 500_000_000L ->
                "That number is a date — switch to Date mode or use a block height below 500,000,000"
            else -> null
        }
        node.atom == PolicyAtom.OLDER -> when {
            node.delay < 1 -> "Set the delay"
            node.delay > 65535 -> "Delay too large (max 65535)"
            else -> null
        }
        node.atom == PolicyAtom.SECRET -> when {
            !listOf("sha256", "ripemd160", "hash160", "hash256").contains(node.secretHashAlgo) ->
                "Unknown hash algorithm"
            (node.secretHashHex.length != if (node.secretHashAlgo in setOf("hash160", "ripemd160")) 40 else 64) ||
                node.secretHashHex.any { it.lowercaseChar() !in "0123456789abcdef" } ->
                "Secret hash must be ${if (node.secretHashAlgo in setOf("hash160", "ripemd160")) 40 else 64} hex characters"
            else -> null
        }
        node.atom != null -> null
        else -> {
            // group (a single child is a harmless identity; empty saves are blocked)
            if (node.children.isEmpty()) return "Add at least one condition"
            if (node.mode == GroupMode.AT_LEAST && node.threshold !in 1..node.children.size) {
                return "Threshold must be between 1 and ${node.children.size}"
            }
            if (timelockMix(node)) {
                return "A single condition cannot require both a date/height lock and a delay — no spend could ever satisfy both"
            }
            node.children.firstNotNullOfOrNull { problem(p, it) }
        }
        }
    }

    /** True when some satisfaction path must satisfy both an absolute and a relative timelock. */
    private fun timelockMix(node: PolicyNode): Boolean {
        if (node.atom != null) return false
        if (node.mode == GroupMode.ALL) {
            val atoms = conjunctionAtoms(node)
            if (PolicyAtom.AFTER in atoms && PolicyAtom.OLDER in atoms) return true
        }
        return node.children.any { timelockMix(it) }
    }

    /** Atom kinds that must ALL hold simultaneously under this node. */
    private fun conjunctionAtoms(node: PolicyNode): Set<PolicyAtom> = when {
        node.atom != null -> setOf(node.atom!!)
        node.mode == GroupMode.ALL -> node.children.flatMap { conjunctionAtoms(it) }.toSet()
        else -> emptySet()
    }

    // ------------------------------------------------------------ summaries

    fun summary(p: StudioProject, node: PolicyNode): String = when (node.atom) {
        PolicyAtom.KEY -> keyLabel(p, node.keyId)
        PolicyAtom.KEYS -> {
            val labels = node.keyIds.mapNotNull { id -> p.ring.firstOrNull { it.id == id }?.label }
            "${node.k}-of-${labels.size} (${labels.joinToString(", ")})"
        }
        PolicyAtom.AFTER ->
            if (node.afterIsDate) "after ${PolicyBuilder.dateText(node.locktime)}"
            else "after block ${node.locktime}"
        PolicyAtom.OLDER ->
            if (node.delaySeconds) "after ${node.delay} × 512s" else "after ${node.delay} blocks"
        PolicyAtom.SECRET ->
            (if (node.secretHashAlgo == "sha256") "secret" else "secret(${node.secretHashAlgo})") +
                " ${node.secretHashHex.take(8)}…"
        null -> when (node.mode) {
            GroupMode.ALL -> node.children.joinToString(" and ") { childSummary(p, it) }
            GroupMode.ANY -> node.children.joinToString(" or ") { childSummary(p, it) }
            GroupMode.AT_LEAST ->
                "at least ${node.threshold} of (" + node.children.joinToString(", ") { childSummary(p, it) } + ")"
        }
    }

    private fun childSummary(p: StudioProject, node: PolicyNode): String = when {
        node.atom == null -> "(" + summary(p, node) + ")"
        else -> summary(p, node)
    }

    private fun keyLabel(p: StudioProject, keyId: String?): String =
        p.ring.firstOrNull { it.id == keyId }?.label ?: "key"

    /** Every SECRET atom in the tree (for the project's secrets section). */
    fun collectSecrets(node: PolicyNode): List<PolicyNode> {
        val out = ArrayList<PolicyNode>()
        fun walk(n: PolicyNode) {
            if (n.atom == PolicyAtom.SECRET) out.add(n)
            n.children.forEach { walk(it) }
        }
        walk(node)
        return out
    }

    // ------------------------------------------------------------ compilation

    /** True when the tree matches one of the eight cross-wallet canonical shapes. */
    fun isCanonical(p: StudioProject, root: PolicyNode): Boolean =
        canonical(p, root, privateVersion = true) != null

    /** The leaf policy for a configured condition: canonical form when possible, raw() otherwise. */
    fun leafPolicy(p: StudioProject, cfg: LeafConfig, privateVersion: Boolean): TrLeafPolicy {
        val root = cfg.effectiveRoot()
        canonical(p, root, privateVersion)?.let { return it }
        return TrLeafPolicy.Raw(compile(p, root, privateVersion))
    }

    /** The eight cross-wallet canonical forms, or null for anything else. */
    private fun canonical(p: StudioProject, root: PolicyNode, privateVersion: Boolean): TrLeafPolicy? {
        if (root.atom != null || root.mode != GroupMode.ALL) return null
        val kids = root.children
        fun keysAtom(n: PolicyNode) = n.atom == PolicyAtom.KEYS && problem(p, n) == null
        fun keyAtom(n: PolicyNode) = n.atom == PolicyAtom.KEY && problem(p, n) == null
        fun typeAtom(n: PolicyNode, a: PolicyAtom) = n.atom == a && problem(p, n) == null

        fun keyExprOf(n: PolicyNode): TrKeyExpr {
            val key = p.ring.first { it.id == n.keyId }
            return PolicyBuilder.keyExpr(p, key, privateVersion)
        }
        fun keyExprsOf(n: PolicyNode): List<TrKeyExpr> =
            n.keyIds.map { id -> PolicyBuilder.keyExpr(p, p.ring.first { it.id == id }, privateVersion) }

        val single = kids.firstOrNull { keyAtom(it) }
        val multi = kids.firstOrNull { keysAtom(it) }
        val after = kids.firstOrNull { typeAtom(it, PolicyAtom.AFTER) }
        val older = kids.firstOrNull { typeAtom(it, PolicyAtom.OLDER) }
        val secret = kids.firstOrNull { typeAtom(it, PolicyAtom.SECRET) }

        return when {
            kids.size == 1 && single != null -> TrLeafPolicy.Pk(listOf(keyExprOf(single)))
            kids.size == 1 && multi != null -> TrLeafPolicy.MultiA(multi.k, keyExprsOf(multi))
            kids.size == 2 && single != null && after != null ->
                TrLeafPolicy.KeyAfter(listOf(keyExprOf(single)), after.locktime)
            kids.size == 2 && single != null && older != null ->
                TrLeafPolicy.KeyOlder(listOf(keyExprOf(single)), older.delay, older.delaySeconds)
            kids.size == 2 && single != null && secret != null ->
                TrLeafPolicy.KeyAndSecret(listOf(keyExprOf(single)), Hex.decode(secret.secretHashHex))
            kids.size == 2 && multi != null && after != null ->
                TrLeafPolicy.MultiAAfter(multi.k, keyExprsOf(multi), after.locktime)
            kids.size == 2 && multi != null && older != null ->
                TrLeafPolicy.MultiAOlder(multi.k, keyExprsOf(multi), older.delay, older.delaySeconds)
            kids.size == 2 && multi != null && secret != null ->
                TrLeafPolicy.MultiAAndSecret(multi.k, keyExprsOf(multi), Hex.decode(secret.secretHashHex))
            else -> null
        }
    }

    /** Boolean-dialect tapscript for any tree (used for non-canonical policies). */
    fun compile(p: StudioProject, node: PolicyNode, privateVersion: Boolean): ByteArray {
        fun xonlyOf(keyId: String): ByteArray =
            PolicyBuilder.keyExpr(p, p.ring.first { it.id == keyId }, privateVersion).xonlyKey

        return when (node.atom) {
            PolicyAtom.KEY -> Tapscript.pk(xonlyOf(node.keyId!!))
            PolicyAtom.KEYS -> Tapscript.multiA(node.k, node.keyIds.map { xonlyOf(it) })
            PolicyAtom.AFTER -> Tapscript.afterBool(node.locktime)
            PolicyAtom.OLDER -> Tapscript.olderBool(node.delay, node.delaySeconds)
            PolicyAtom.SECRET -> Tapscript.hashLockBool(node.secretHashAlgo, Hex.decode(node.secretHashHex))
            null -> when (node.mode) {
                GroupMode.ALL -> node.children.drop(1)
                    .fold(compile(p, node.children[0], privateVersion)) { acc, c ->
                        Tapscript.andBool(acc, compile(p, c, privateVersion))
                    }
                GroupMode.ANY -> node.children.drop(1)
                    .fold(compile(p, node.children[0], privateVersion)) { acc, c ->
                        Tapscript.orBool(acc, compile(p, c, privateVersion))
                    }
                GroupMode.AT_LEAST -> Tapscript.atLeastBool(
                    node.threshold,
                    node.children.map { compile(p, it, privateVersion) },
                )
            }
        }
    }
}
