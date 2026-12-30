package com.bitcoinwallet.studio

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.taproot.TrLeafPolicy
import com.bitcoinwallet.core.taproot.TrNode
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * General policy trees: canonical-shape detection, boolean compilation via
 * raw() leaves, legacy migration and validation.
 */
class PolicyCompilerTest {

    private val mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

    private fun project(seedKeys: Int = 3): StudioProject {
        val id = "compiler-test"
        val p = StudioProject(
            id = id, name = "T", networkName = "TESTNET4",
            mnemonic = mnemonic,
            numsKeyHex = PolicyBuilder.generateNumsHex(id),
            createdAt = 0,
        )
        repeat(seedKeys) { i -> p.ring.add(RingKey("k$i", "Key ${i + 1}", fromSeed = true, childIndex = i.toLong())) }
        p.nextSeedKeyIndex = seedKeys.toLong()
        return p
    }

    private fun node(block: PolicyNode.() -> Unit): PolicyNode =
        PolicyNode(id = java.util.UUID.randomUUID().toString()).apply(block)

    // -------------------------------------------------------- export shape

    @Test
    fun `seed projects export a fixed internal key - one address, no chain wildcard`() {
        val p = project()
        val token = PolicyBuilder.internalToken(p, privateVersion = false)
        assertTrue("token must be a fixed path, not a chain: $token", !token.contains("*"))
        assertTrue("token must pin chain 0 index 0: $token", token.endsWith("/0/0"))
        // and the wallet must read it as a single-address (fixed-key) wallet
        val built = PolicyBuilder.build(p, privateVersion = false)
        val account = com.bitcoinwallet.core.wallet.Descriptors.parse(built.descriptor, NetworkType.TESTNET4)
        assertTrue(
            "descriptor must import as a fixed-key account, got ${account.javaClass.simpleName}",
            account is com.bitcoinwallet.core.wallet.FixedKeyAccount,
        )
    }

    // -------------------------------------------------------- canonical shapes

    @Test
    fun `legacy leaf kinds stay canonical and produce identical descriptors`() {
        val p = project()
        // the exact leaf the pre-0.3 studio produced for "k-of-n + date"
        val legacy = LeafConfig(
            id = "l", kind = LeafKind.MULTI_AFTER, k = 2,
            keyIds = mutableListOf("k0", "k1", "k2"),
            locktime = 1_830_297_600L, afterIsDate = true,
        )
        assertTrue(PolicyCompiler.isCanonical(p, legacy.effectiveRoot()))
        val policy = PolicyCompiler.leafPolicy(p, legacy, privateVersion = true)
        assertTrue(policy is TrLeafPolicy.MultiAAfter)
        val desc = PolicyBuilder.build(p.copy(leaves = mutableListOf(legacy)), privateVersion = true).descriptor
        assertTrue(desc.contains("and_v(v:multi_a(2,"))
        // summary text
        assertEquals(
            "2-of-3 (Key 1, Key 2, Key 3) and after 2028-01-01",
            PolicyCompiler.summary(p, legacy.effectiveRoot()),
        )
    }

    @Test
    fun `all eight legacy kinds migrate to canonical shapes`() {
        val p = project()
        val cases = listOf(
            LeafConfig(id = "1", kind = LeafKind.PK, keyIds = mutableListOf("k0")),
            LeafConfig(id = "2", kind = LeafKind.KEY_AFTER, keyIds = mutableListOf("k0"), locktime = 2_000_000_000L),
            LeafConfig(id = "3", kind = LeafKind.KEY_OLDER, keyIds = mutableListOf("k0"), delay = 512),
            LeafConfig(id = "4", kind = LeafKind.MULTI_A, k = 2, keyIds = mutableListOf("k0", "k1", "k2")),
            LeafConfig(id = "5", kind = LeafKind.MULTI_OLDER, k = 2, keyIds = mutableListOf("k0", "k1"), delay = 100, delaySeconds = true),
            LeafConfig(id = "6", kind = LeafKind.KEY_SECRET, keyIds = mutableListOf("k0"), secretHashHex = Hex.encode(ByteArray(32))),
            LeafConfig(id = "7", kind = LeafKind.MULTI_SECRET, k = 2, keyIds = mutableListOf("k0", "k1"), secretHashHex = Hex.encode(ByteArray(32))),
        )
        cases.forEach { cfg ->
            assertTrue("kind ${cfg.kind} should be canonical", PolicyCompiler.isCanonical(p, cfg.effectiveRoot()))
            assertNull(PolicyCompiler.problem(p, cfg.effectiveRoot()))
        }
        // idempotent: second migration is the saved root
        val root = cases[0].effectiveRoot()
        assertEquals(root, cases[0].copy(root = root).effectiveRoot())
    }

    // -------------------------------------------------------- custom policies

    @Test
    fun `vault preset compiles to raw leaf and decompiles`() {
        val p = project()
        // Vault: ANY of [2-of-3 keys, (single key AND delay)]
        val root = node {
            mode = GroupMode.ANY
            children.add(node { atom = PolicyAtom.KEYS; keyIds = mutableListOf("k0", "k1", "k2"); k = 2 })
            children.add(
                node {
                    mode = GroupMode.ALL
                    children.add(node { atom = PolicyAtom.KEY; keyId = "k0" })
                    children.add(node { atom = PolicyAtom.OLDER; delay = 26_352 })
                },
            )
        }
        assertFalse(PolicyCompiler.isCanonical(p, root))
        val policy = PolicyCompiler.leafPolicy(p, root.let { LeafConfig(id = "l", root = it) }, privateVersion = true)
        assertTrue(policy is TrLeafPolicy.Raw)
        val script = (policy as TrLeafPolicy.Raw).scriptBytes
        assertEquals(
            "2-of-3 keys or (key ${Hex.encode(PolicyBuilder.keyExpr(p, p.ring[0], true).xonlyKey).take(8)}… and after delay 26352 blocks)",
            com.bitcoinwallet.core.taproot.Tapscript.describeBool(script),
        )
        assertEquals(
            "2-of-3 (Key 1, Key 2, Key 3) or (Key 1 and after 26352 blocks)",
            PolicyCompiler.summary(p, root),
        )
    }

    @Test
    fun `custom policy descriptor round-trips and gives identical addresses in both variants`() {
        val p = project()
        val root = node {
            mode = GroupMode.AT_LEAST
            threshold = 2
            children.add(node { atom = PolicyAtom.KEY; keyId = "k0" })
            children.add(node { atom = PolicyAtom.KEYS; keyIds = mutableListOf("k1", "k2"); k = 2 })
            children.add(node { atom = PolicyAtom.SECRET; secretHashHex = Hex.encode(ByteArray(32) { it.toByte() }) })
        }
        val cfg = LeafConfig(id = "l", root = root)
        p.leaves.add(cfg)
        assertNull(PolicyCompiler.problem(p, root))

        val priv = PolicyBuilder.build(p, privateVersion = true)
        val watch = PolicyBuilder.build(p, privateVersion = false)
        assertTrue(priv.descriptor.contains("raw("))
        assertEquals(priv.address, watch.address)

        val parsed = TrDescriptors.parse(priv.descriptor)
        assertEquals(priv.descriptor, TrDescriptors.encode(parsed))
        val leaf = parsed.tree as TrNode.Leaf
        assertTrue(leaf.policy is TrLeafPolicy.Raw)
        // the raw script in the descriptor decompiles to the same description
        assertTrue(
            com.bitcoinwallet.core.taproot.Tapscript.describeBool(leaf.policy.script())!!
                .startsWith("at least 2 of ("),
        )
    }

    @Test
    fun `nested groups compile and decompile exactly`() {
        val p = project()
        // (A or B) and at-least-2-of (2-of-3, delay, after)
        val root = node {
            mode = GroupMode.ALL
            children.add(
                node {
                    mode = GroupMode.ANY
                    children.add(node { atom = PolicyAtom.KEY; keyId = "k0" })
                    children.add(node { atom = PolicyAtom.KEY; keyId = "k1" })
                },
            )
            children.add(
                node {
                    mode = GroupMode.AT_LEAST
                    threshold = 2
                    children.add(node { atom = PolicyAtom.KEYS; keyIds = mutableListOf("k0", "k1", "k2"); k = 2 })
                    children.add(node { atom = PolicyAtom.OLDER; delay = 144 })
                    children.add(node { atom = PolicyAtom.AFTER; locktime = 1_900_000_000L })
                },
            )
        }
        val policy = PolicyCompiler.leafPolicy(p, LeafConfig(id = "l", root = root), privateVersion = true)
        val described = com.bitcoinwallet.core.taproot.Tapscript.describeBool(policy.script())
        assertNotNull("decompile failed", described)
        assertTrue("got: " + described, described!!.contains("(key")) // left group in parens
        assertTrue(described.contains("at least 2 of ("))
        assertTrue(described.contains("after delay 144 blocks"))
        assertTrue(described.contains("after date 1900000000"))
    }

    // -------------------------------------------------------- validation

    @Test
    fun `group validation`() {
        val p = project()
        // single child is a valid identity; empty is not
        assertNull(
            PolicyCompiler.problem(p, node { children.add(node { atom = PolicyAtom.KEY; keyId = "k0" }) }),
        )
        assertEquals(
            "Add at least one condition",
            PolicyCompiler.problem(p, node { }),
        )
        // threshold out of range
        assertEquals(
            "Threshold must be between 1 and 2",
            PolicyCompiler.problem(
                p,
                node {
                    mode = GroupMode.AT_LEAST; threshold = 3
                    children.add(node { atom = PolicyAtom.KEY; keyId = "k0" })
                    children.add(node { atom = PolicyAtom.KEY; keyId = "k1" })
                },
            ),
        )
        // k-of-n with one key
        assertNotNull(
            PolicyCompiler.problem(p, node { atom = PolicyAtom.KEYS; keyIds = mutableListOf("k0"); k = 1 }),
        )
        // height mode with a date-scale number
        assertNotNull(
            PolicyCompiler.problem(
                p,
                node { atom = PolicyAtom.AFTER; locktime = 1_900_000_000L; afterIsDate = false },
            ),
        )
    }

    @Test
    fun `date and delay cannot be required together but may be alternatives`() {
        val p = project()
        // ALL of [after, older] — impossible to satisfy both
        assertEquals(
            "A single condition cannot require both a date/height lock and a delay — no spend could ever satisfy both",
            PolicyCompiler.problem(
                p,
                node {
                    children.add(node { atom = PolicyAtom.AFTER; locktime = 1_900_000_000L })
                    children.add(node { atom = PolicyAtom.OLDER; delay = 144 })
                },
            ),
        )
        // ANY of them is fine (spend via either)
        assertNull(
            PolicyCompiler.problem(
                p,
                node {
                    mode = GroupMode.ANY
                    children.add(node { atom = PolicyAtom.AFTER; locktime = 1_900_000_000L })
                    children.add(node { atom = PolicyAtom.OLDER; delay = 144 })
                },
            ),
        )
        // also fine: ALL of [key, ANY(after, older)]
        assertNull(
            PolicyCompiler.problem(
                p,
                node {
                    children.add(node { atom = PolicyAtom.KEY; keyId = "k0" })
                    children.add(
                        node {
                            mode = GroupMode.ANY
                            children.add(node { atom = PolicyAtom.AFTER; locktime = 1_900_000_000L })
                            children.add(node { atom = PolicyAtom.OLDER; delay = 144 })
                        },
                    )
                },
            ),
        )
    }

    @Test
    fun `all four hash algorithms compile to the right opcode and hash size`() {
        val pre = ByteArray(32) { (it * 3).toByte() }
        val cases = listOf(
            Triple("sha256", Hex.encode(com.bitcoinwallet.core.crypto.Hashes.sha256(pre)), 0xa8),
            Triple("ripemd160", Hex.encode(com.bitcoinwallet.core.crypto.Hashes.ripemd160(pre)), 0xa6),
            Triple("hash160", Hex.encode(com.bitcoinwallet.core.crypto.Hashes.hash160(pre)), 0xa9),
            Triple("hash256", Hex.encode(com.bitcoinwallet.core.crypto.Hashes.sha256d(pre)), 0xaa),
        )
        for ((algo, hashHex, op) in cases) {
            val script = com.bitcoinwallet.core.taproot.Tapscript
                .hashLockBool(algo, Hex.decode(hashHex))
            // the hash opcode is present…
            assertTrue(algo, script.contains(op.toByte()))
            // …and the hash bytes travel with it
            assertTrue(algo, Hex.encode(script).contains(hashHex.take(8)))
            // the satisfier still understands it as a secret condition
            val ast = com.bitcoinwallet.core.psbt.TapscriptSatisfier.parse(script)
            assertNotNull(algo, ast)
            assertTrue(algo, com.bitcoinwallet.core.psbt.TapscriptSatisfier.needsPreimage(script))
            // the description names the algorithm (sha256 stays plain "secret")
            val d = com.bitcoinwallet.core.taproot.Tapscript.describeAny(script)!!
            if (algo == "sha256") assertTrue(d.startsWith("secret")) else assertTrue(algo, d.contains("($algo)"))
        }
    }

    fun `secrets are collected from anywhere in the tree`() {
        val p = project()
        val root = node {
            children.add(node { atom = PolicyAtom.KEY; keyId = "k0" })
            children.add(
                node {
                    mode = GroupMode.AT_LEAST; threshold = 2
                    children.add(node { atom = PolicyAtom.SECRET; secretHashHex = Hex.encode(ByteArray(32) { 1 }) })
                    children.add(node { atom = PolicyAtom.KEY; keyId = "k1" })
                    children.add(node { atom = PolicyAtom.SECRET; secretHashHex = Hex.encode(ByteArray(32) { 2 }) })
                },
            )
        }
        val secrets = PolicyCompiler.collectSecrets(root)
        assertEquals(2, secrets.size)
        assertEquals(Hex.encode(ByteArray(32) { 1 }), secrets[0].secretHashHex)
    }

    @Test
    fun `old project files migrate on load`() {
        // a pre-0.3 save: root == null, kind = MULTI_A
        val legacy = LeafConfig(
            id = "old", kind = LeafKind.MULTI_A, k = 2,
            keyIds = mutableListOf("k0", "k1"),
        )
        val p = project()
        val root = legacy.effectiveRoot()
        assertEquals(GroupMode.ALL, root.mode)
        assertEquals(1, root.children.size)
        assertEquals(PolicyAtom.KEYS, root.children[0].atom)
        assertEquals(2, root.children[0].k)
        assertEquals(listOf("k0", "k1"), root.children[0].keyIds)
        assertTrue(PolicyCompiler.isCanonical(p, root))
    }
}
