package com.bitcoinwallet.studio

import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.util.Hex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Tap tree inspection: everything an explorer (or a tool like Sparrow /
 * bitcoin core) can show about a taproot output's script tree — per-leaf
 * scripts, leaf hashes, merkle paths and control blocks, plus a portable
 * JSON export.
 *
 * Reminder of the privacy model: none of this is derivable from the address.
 * It becomes visible to the world only when (a) a leaf is actually spent
 * (that leaf + its merkle path are revealed in the witness), or (b) someone
 * publishes the descriptor / this JSON / a PSBT carrying the tree.
 */
object TapTreeInspector {

    data class LeafInfo(
        val index: Int,
        val label: String,
        val summary: String,
        val leafVersion: Int,
        /** Depth in the tree = number of merkle-path hashes. */
        val depth: Int,
        val scriptHex: String,
        val scriptAsm: String,
        val scriptSize: Int,
        val leafHashHex: String,
        val merklePathHex: List<String>,
        val controlBlockHex: String,
        val controlBlockSize: Int,
        val sigOps: Int,
        /** Witness bytes revealed by spending this leaf (script + control block), in vB. */
        val revealVb: Int,
    )

    data class TreeInfo(
        val network: String,
        val address: String,
        val descriptor: String,
        val internalKeyHex: String,
        val outputKeyHex: String,
        val merkleRootHex: String?,
        val tweakHex: String,
        val leaves: List<LeafInfo>,
    )

    fun inspect(p: StudioProject, privateVersion: Boolean = false): TreeInfo {
        val built = PolicyBuilder.build(p, privateVersion)
        val internal = PolicyBuilder.internalKey33(p)
        val tree = PolicyBuilder.taptree(p, privateVersion)
        val root = tree?.let { Taptrees.rootHash(it) }
        val parity = Taptrees.outputParityBit(internal, root)
        val tapLeaves = tree?.let { Taptrees.leaves(it) } ?: emptyList()

        val leaves = tapLeaves.mapIndexed { i, leaf ->
            val path = tree?.let { Taptrees.merklePath(it, i) } ?: emptyList()
            val cb = Taptrees.controlBlock(leaf, internal, path, parity)
            val script = leaf.script
            val revealWitnessBytes = 1 + varintLen(cb.size) + cb.size + varintLen(script.size) + script.size
            LeafInfo(
                index = i,
                label = p.leaves[i].label.ifBlank { "Leaf ${i + 1}" },
                summary = PolicyBuilder.leafSummary(p, p.leaves[i]),
                leafVersion = leaf.leafVersion,
                depth = path.size,
                scriptHex = Hex.encode(script),
                scriptAsm = scriptAsm(script),
                scriptSize = script.size,
                leafHashHex = Hex.encode(Taptrees.leafHash(leaf)),
                merklePathHex = path.map { Hex.encode(it) },
                controlBlockHex = Hex.encode(cb),
                controlBlockSize = cb.size,
                sigOps = countSigOps(script),
                revealVb = (revealWitnessBytes + 3) / 4,
            )
        }

        val xonly = Taproot.xonly(internal)
        return TreeInfo(
            network = p.networkName,
            address = built.address,
            descriptor = built.descriptor,
            internalKeyHex = Hex.encode(xonly),
            outputKeyHex = built.outputKeyHex,
            merkleRootHex = root?.let { Hex.encode(it) },
            tweakHex = Taproot.tweakInt(xonly, root).toString(16).padStart(64, '0'),
            leaves = leaves,
        )
    }

    /** Portable, documented JSON export of the whole tree. */
    fun toJson(info: TreeInfo, pretty: Boolean = false): String {
        val obj = buildJsonObject {
            put("format", "taproot-studio/taptree")
            put("version", 1)
            put("network", info.network)
            put("address", info.address)
            put("descriptor", info.descriptor)
            put("internalKey", info.internalKeyHex)
            put("outputKey", info.outputKeyHex)
            put("merkleRoot", info.merkleRootHex)
            put("tweak", info.tweakHex)
            putJsonArray("leaves") {
                info.leaves.forEach { l ->
                    addJsonObject {
                        put("index", l.index)
                        put("label", l.label)
                        put("summary", l.summary)
                        put("leafVersion", l.leafVersion)
                        put("depth", l.depth)
                        put("script", l.scriptHex)
                        put("asm", l.scriptAsm)
                        put("scriptSize", l.scriptSize)
                        put("leafHash", l.leafHashHex)
                        putJsonArray("merklePath") { l.merklePathHex.forEach { add(it) } }
                        put("controlBlock", l.controlBlockHex)
                        put("sigOps", l.sigOps)
                        put("revealVb", l.revealVb)
                    }
                }
            }
        }
        return if (pretty) {
            Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), obj)
        } else {
            obj.toString()
        }
    }

    // ------------------------------------------------------------ script disassembly

    private val OPCODES = mapOf(
        0x00 to "OP_0",
        0x4c to "OP_PUSHDATA1",
        0x69 to "OP_VERIFY",
        0x75 to "OP_DROP",
        0x82 to "OP_SIZE",
        0x87 to "OP_EQUAL",
        0x88 to "OP_EQUALVERIFY",
        0x93 to "OP_ADD",
        0x9a to "OP_BOOLAND",
        0x9b to "OP_BOOLOR",
        0x9c to "OP_NUMEQUAL",
        0x9d to "OP_NUMEQUALVERIFY",
        0xa8 to "OP_SHA256",
        0xac to "OP_CHECKSIG",
        0xad to "OP_CHECKSIGVERIFY",
        0xb1 to "OP_CHECKLOCKTIMEVERIFY",
        0xb2 to "OP_CHECKSEQUENCEVERIFY",
        0xba to "OP_CHECKSIGADD",
    ).plus((0x51..0x60).associateWith { "OP_${it - 0x50}" })

    /** Disassembles tapscript into readable ASM (pushes shown as hex). */
    fun scriptAsm(script: ByteArray): String {
        val parts = ArrayList<String>()
        var i = 0
        while (i < script.size) {
            val op = script[i].toInt() and 0xff
            when {
                op in 1..0x4b -> {
                    parts += Hex.encode(script.copyOfRange(i + 1, i + 1 + op))
                    i += 1 + op
                }
                op == 0x4c && i + 1 < script.size -> {
                    val n = script[i + 1].toInt() and 0xff
                    parts += Hex.encode(script.copyOfRange(i + 2, minOf(i + 2 + n, script.size)))
                    i += 2 + n
                }
                else -> {
                    parts += OPCODES[op] ?: "OP_0x" + op.toString(16).padStart(2, '0').uppercase()
                    i += 1
                }
            }
        }
        return parts.joinToString(" ")
    }

    /** CHECKSIG / CHECKSIGVERIFY / CHECKSIGADD count (skip push payloads). */
    private fun countSigOps(script: ByteArray): Int {
        var count = 0
        var i = 0
        while (i < script.size) {
            val op = script[i].toInt() and 0xff
            when {
                op in 1..0x4b -> i += 1 + op
                op == 0x4c && i + 1 < script.size -> i += 2 + (script[i + 1].toInt() and 0xff)
                op == 0xac || op == 0xad || op == 0xba -> { count++; i++ }
                else -> i++
            }
        }
        return count
    }

    private fun varintLen(n: Int): Int = if (n < 0xfd) 1 else if (n < 0x10000) 3 else 5
}
