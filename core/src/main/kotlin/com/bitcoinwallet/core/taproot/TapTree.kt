package com.bitcoinwallet.core.taproot

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Schnorr
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex

/**
 * BIP-341 taproot script trees: merkle hashing (TapLeaf / TapBranch), merkle
 * proofs (control blocks) and the tweaked output key for a tree.
 *
 * A tree is either a single leaf or a binary branch. The merkle root commits to
 * every spending condition; only the leaf actually used is ever revealed
 * (together with its branch of sibling hashes).
 */
sealed interface Taptree

/** One spendable script leaf. */
data class TapLeaf(
    /** 0xC0 (BIP-342 tapscript) by default; the high bit is the parity flag in control blocks. */
    val leafVersion: Int = 0xC0,
    val script: ByteArray,
) : Taptree {
    init {
        require(script.isNotEmpty()) { "Tapscript must not be empty" }
        require(leafVersion and 0x01 == 0) { "Invalid leaf version" }
    }
}

/** An internal branch: exactly two subtrees. */
data class TapBranch(val left: Taptree, val right: Taptree) : Taptree

object Taptrees {

    /** leaf_hash = tagged_hash("TapLeaf", leaf_version || ser(script)). */
    fun leafHash(leaf: TapLeaf): ByteArray =
        Schnorr.taggedHash("TapLeaf", byteArrayOf(leaf.leafVersion.toByte()) + Bytes.varbytes(leaf.script))

    /** branch_hash = tagged_hash("TapBranch", smaller_hash || larger_hash). */
    fun branchHash(a: ByteArray, b: ByteArray): ByteArray {
        val first: ByteArray
        val second: ByteArray
        if (compare(a, b) < 0) {
            first = a; second = b
        } else {
            first = b; second = a
        }
        return Schnorr.taggedHash("TapBranch", first + second)
    }

    /** Merkle root of the whole tree; null only for a tree without leaves. */
    fun rootHash(tree: Taptree): ByteArray = when (tree) {
        is TapLeaf -> leafHash(tree)
        is TapBranch -> branchHash(rootHash(tree.left), rootHash(tree.right))
    }

    /** All leaves in in-order (left-to-right) order. */
    fun leaves(tree: Taptree): List<TapLeaf> = when (tree) {
        is TapLeaf -> listOf(tree)
        is TapBranch -> leaves(tree.left) + leaves(tree.right)
    }

    /**
     * Sibling hashes from the target leaf up to the root — the merkle path.
     * [leafIndex] refers to position in [leaves]. Null when the index is bad.
     */
    fun merklePath(tree: Taptree, leafIndex: Int): List<ByteArray>? {
        val path = ArrayList<ByteArray>()
        fun walk(node: Taptree, start: Int): Int = when (node) {
            is TapLeaf -> if (start == leafIndex) 1 else 0
            is TapBranch -> {
                val leftCount = countLeaves(node.left)
                if (leafIndex < start + leftCount) {
                    val found = walk(node.left, start)
                    if (found == 1) path.add(rootHash(node.right))
                    found
                } else {
                    val found = walk(node.right, start + leftCount)
                    if (found == 1) path.add(rootHash(node.left))
                    found
                }
            }
        }
        return if (walk(tree, 0) == 1) path else null
    }

    private fun countLeaves(tree: Taptree): Int = when (tree) {
        is TapLeaf -> 1
        is TapBranch -> countLeaves(tree.left) + countLeaves(tree.right)
    }

    /** 1 when the tweaked output key's Y coordinate is odd, else 0. */
    fun outputParityBit(internalPubKey33: ByteArray, merkleRoot: ByteArray?): Int {
        val xOnly = Taproot.xonly(internalPubKey33)
        val p = Ecc.decodePubKey(byteArrayOf(0x02) + xOnly) // even-Y lift_x
        val t = Taproot.tweakInt(xOnly, merkleRoot)
        val g = Ecc.decodePubKey(Ecc.multiplyG(t))
        val q = p.add(g).normalize()
        val odd = q.affineYCoord.toBigInteger().testBit(0)
        return if (odd) 1 else 0
    }

    /**
     * BIP-341 control block for spending [leaf]: version+parity byte, internal
     * key (x-only) and every sibling hash on the way to the root.
     */
    fun controlBlock(
        leaf: TapLeaf,
        internalPubKey33: ByteArray,
        merklePath: List<ByteArray>,
        outputParity: Int,
    ): ByteArray {
        val versionParity = (leaf.leafVersion and 0xfe) or outputParity
        return byteArrayOf(versionParity.toByte()) +
            Taproot.xonly(internalPubKey33) +
            merklePath.fold(ByteArray(0)) { acc, h -> acc + h }
    }

    /** A balanced tree built from an ordered leaf list (halves recursively). */
    fun balanced(leafList: List<TapLeaf>): Taptree {
        require(leafList.isNotEmpty()) { "Need at least one leaf" }
        fun build(items: List<TapLeaf>): Taptree = when {
            items.size == 1 -> items[0]
            else -> {
                // Left-leaning like Bitcoin Core's depth-first construction:
                // [a,b,c] becomes (a,(b,c)) — matches BIP-341 test vector trees.
                val mid = items.size / 2
                TapBranch(build(items.subList(0, mid)), build(items.subList(mid, items.size)))
            }
        }
        return build(leafList)
    }

    /** Unsigned lexicographic byte comparison. */
    private fun compare(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    /** Debug hex of a tree's structure. */
    fun structureHex(tree: Taptree): String = when (tree) {
        is TapLeaf -> "{v${leafVersionHex(tree)}:${Hex.encode(tree.script).take(16)}}"
        is TapBranch -> "(${structureHex(tree.left)},${structureHex(tree.right)})"
    }

    private fun leafVersionHex(leaf: TapLeaf): String =
        "0x" + Integer.toHexString(leaf.leafVersion).padStart(2, '0')
}
