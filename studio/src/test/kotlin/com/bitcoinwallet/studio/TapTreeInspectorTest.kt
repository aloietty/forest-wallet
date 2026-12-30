package com.bitcoinwallet.studio

import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.util.Hex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tap tree inspection: leaf artifacts, merkle proofs and the JSON export. */
class TapTreeInspectorTest {

    private fun project(): StudioProject {
        val p = StudioProject(
            id = "t", name = "Tree test", networkName = "TESTNET4",
            mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about",
            numsKeyHex = "02" + "ab".repeat(32),
            createdAt = 1L,
        ).apply {
            ring.add(RingKey("k1", "Seed key 1", true, 0))
            ring.add(RingKey("k2", "Seed key 2", true, 1))
            ring.add(RingKey("k3", "Seed key 3", true, 2))
            leaves.add(LeafConfig(id = "l1").apply {
                root = PolicyNode(id = "r1", mode = GroupMode.ALL, children = mutableListOf(
                    PolicyNode(id = "a", atom = PolicyAtom.KEYS, keyIds = mutableListOf("k1", "k2", "k3"), k = 2),
                ))
            })
            leaves.add(LeafConfig(id = "l2").apply {
                root = PolicyNode(id = "r2", mode = GroupMode.ALL, children = mutableListOf(
                    PolicyNode(id = "b", atom = PolicyAtom.KEY, keyId = "k1"),
                    PolicyNode(id = "c", atom = PolicyAtom.AFTER, locktime = 1_800_000_000L, afterIsDate = true),
                ))
            })
            leaves.add(LeafConfig(id = "l3").apply {
                root = PolicyNode(id = "r3", mode = GroupMode.ALL, children = mutableListOf(
                    PolicyNode(id = "d", atom = PolicyAtom.SECRET,
                        secretHashHex = Hex.encode(ByteArray(32) { it.toByte() })),
                ))
            })
        }
        return p
    }

    @Test
    fun `merkle proofs fold back to the root`() {
        val p = project()
        val info = TapTreeInspector.inspect(p)
        assertEquals(3, info.leaves.size)
        assertNotNull(info.merkleRootHex)
        // balanced tree over 3 leaves is left-leaning: (a,(b,c)) -> depths 1, 2, 2
        assertEquals(listOf(1, 2, 2), info.leaves.map { it.depth })

        info.leaves.forEach { leaf ->
            var h = Hex.decode(leaf.leafHashHex)
            assertTrue(h.contentEquals(Taptrees.leafHash(com.bitcoinwallet.core.taproot.TapLeaf(script = Hex.decode(leaf.scriptHex)))))
            leaf.merklePathHex.forEach { sibHex ->
                h = Taptrees.branchHash(h, Hex.decode(sibHex))
            }
            assertEquals(info.merkleRootHex, Hex.encode(h))
        }
    }

    @Test
    fun `control blocks are well formed`() {
        val p = project()
        val info = TapTreeInspector.inspect(p)
        val internal = PolicyBuilder.internalKey33(p)
        val root = Hex.decode(info.merkleRootHex!!)
        val parity = Taptrees.outputParityBit(internal, root)

        info.leaves.forEach { leaf ->
            val cb = Hex.decode(leaf.controlBlockHex)
            assertEquals(33 + 32 * leaf.depth, cb.size)
            assertEquals(0xC0, cb[0].toInt() and 0xfe) // leaf version 0xc0 + parity bit
            assertEquals(parity, cb[0].toInt() and 1)
            // internal key follows the header
            assertTrue(cb.copyOfRange(1, 33).contentEquals(Hex.decode(info.internalKeyHex)))
        }
    }

    @Test
    fun `asm disassembly matches the compiled policy`() {
        val info = TapTreeInspector.inspect(project())
        val multi = info.leaves[0].scriptAsm
        assertTrue(multi.contains("OP_CHECKSIGADD"))
        assertTrue(multi.contains("OP_NUMEQUAL"))
        assertEquals(3, info.leaves[0].sigOps)
        val keyAfter = info.leaves[1].scriptAsm
        assertTrue(keyAfter.contains("OP_CHECKSIG"))
        assertTrue(keyAfter.contains("OP_CHECKLOCKTIMEVERIFY"))
        val secret = info.leaves[2].scriptAsm
        assertTrue(secret.contains("OP_SHA256"))
        // 3 keys + 3 sigops in leaf 1 -> script at least 32*3 + opcodes bytes
        assertTrue(info.leaves[0].scriptSize > 32 * 3)
    }

    @Test
    fun `json export carries everything`() {
        val info = TapTreeInspector.inspect(project())
        val json = Json.parseToJsonElement(TapTreeInspector.toJson(info)).jsonObject

        assertEquals("taproot-studio/taptree", json["format"]!!.jsonPrimitive.content)
        assertEquals(info.address, json["address"]!!.jsonPrimitive.content)
        assertEquals(info.descriptor, json["descriptor"]!!.jsonPrimitive.content)
        assertEquals(info.merkleRootHex, json["merkleRoot"]!!.jsonPrimitive.content)
        val leaves = json["leaves"]!!.jsonArray
        assertEquals(3, leaves.size)
        val first = leaves[0].jsonObject
        assertEquals(info.leaves[0].controlBlockHex, first["controlBlock"]!!.jsonPrimitive.content)
        assertEquals(info.leaves[0].scriptAsm, first["asm"]!!.jsonPrimitive.content)
        assertEquals(info.leaves[0].depth, first["merklePath"]!!.jsonArray.size)
    }

    @Test
    fun `key-path-only project has no tree`() {
        val p = project().apply { leaves.clear() }
        val info = TapTreeInspector.inspect(p)
        assertNull(info.merkleRootHex)
        assertEquals(0, info.leaves.size)
        assertTrue(info.address.isNotBlank())
        assertTrue(info.tweakHex.length == 64)
        // JSON still valid, with an empty leaf list and a null merkle root
        val json = Json.parseToJsonElement(TapTreeInspector.toJson(info)).jsonObject
        assertEquals(0, json["leaves"]!!.jsonArray.size)
        assertTrue(json["merkleRoot"] is kotlinx.serialization.json.JsonNull)
    }

    @Test
    fun `reveal cost covers the revealed bytes`() {
        val info = TapTreeInspector.inspect(project())
        info.leaves.forEach { leaf ->
            // witness overhead: item count varint + one varint per known item
            val bytes = leaf.controlBlockSize + leaf.scriptSize + 3
            assertTrue(leaf.revealVb * 4 >= bytes)
            assertTrue(leaf.revealVb * 4 < bytes + 8) // and no more than ~2 vB of padding
        }
    }
}
