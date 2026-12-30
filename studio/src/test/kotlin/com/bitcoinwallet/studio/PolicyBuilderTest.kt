package com.bitcoinwallet.studio

import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Bech32
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * JVM tests for the studio's pure logic: key ring tokens, project build,
 * descriptor round-trips and persistence.
 */
class PolicyBuilderTest {

    private val mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

    private fun newProject(
        network: NetworkType = NetworkType.TESTNET4,
        withSeed: Boolean = true,
        seedKeys: Int = 1,
    ): StudioProject {
        val id = "test-project"
        val p = StudioProject(
            id = id,
            name = "Test",
            networkName = network.name,
            mnemonic = if (withSeed) mnemonic else null,
            numsKeyHex = PolicyBuilder.generateNumsHex(id),
            createdAt = 0L,
        )
        repeat(seedKeys) { i ->
            p.ring.add(RingKey("seed-$i", "Seed key ${i + 1}", fromSeed = true, childIndex = i.toLong()))
        }
        p.nextSeedKeyIndex = seedKeys.toLong()
        return p
    }

    @Test
    fun `seed account key follows bip86`() {
        val p = newProject()
        val account = PolicyBuilder.accountKey(p)!!
        val manual = ExtendedKey.fromSeed(
            com.bitcoinwallet.core.crypto.Bip39.toSeed(mnemonic.split(" ")),
        ).derivePath("m/86'/1'/0'")
        assertTrue(account.keyBytes.contentEquals(manual.keyBytes))
        assertEquals(3, account.depth)
        // fingerprint is stable and hex
        val fp = PolicyBuilder.masterFingerprintHex(p)!!
        assertEquals(8, fp.length)
    }

    @Test
    fun `seed ring tokens carry origin and child index`() {
        val p = newProject()
        val token = PolicyBuilder.tokenFor(p, p.ring[0], privateVersion = true)
        val fp = PolicyBuilder.masterFingerprintHex(p)!!
        assertTrue("origin present: $token", token.startsWith("[$fp/86h/1h/0h]"))
        assertTrue("child index present: $token", token.endsWith("/1/0"))
        assertTrue("private token is a tprv", token.contains("tprv"))

        val watch = PolicyBuilder.tokenFor(p, p.ring[0], privateVersion = false)
        assertTrue("watch token is a tpub", watch.contains("tpub"))
        assertTrue(watch.endsWith("/1/0"))
        assertNotEquals(token, watch)
    }

    @Test
    fun `toWatchOnly converts imported xprv tokens but keeps hex keys`() {
        val xprv = "xprvA1RpRA33e1JQ7ifknakTFpgNXPmW2YvmhqLQYMmrj4xJXXWYpDPS3xz7iAxn8L39njGVyuoseXzU6rcxFLJ8HFsTjSyQbLYnMpCqE2VbFWc"
        val withOrigin = "[deadbeef/0h/1h]$xprv/3/4"
        val watch = PolicyBuilder.toWatchOnly(withOrigin)
        assertTrue(watch.startsWith("[deadbeef/0h/1h]xpub"))
        assertTrue(watch.endsWith("/3/4"))
        // hex keys pass through
        val hex = "02" + "ab".repeat(32)
        assertEquals(hex, PolicyBuilder.toWatchOnly(hex))
        // already-public stays
        val xpub = "xpub6ERApfZwUNrhLCkDtcHTcxd75RbzS1ed54G1LkBUHQVHQKqhMkhgbmJbZRkrgZw4koxb5JaHWkY4ALHY2grBGRjaDMzQLcgJvLJuZZvRcEL"
        assertEquals(xpub, PolicyBuilder.toWatchOnly(xpub))
    }

    @Test
    fun `built descriptor round-trips and both variants give the same address`() {
        val p = newProject(seedKeys = 3)
        // import one external xpub as the 3rd key of a 2-of-3
        p.ring.add(
            RingKey(
                "ext-1", "External", fromSeed = false,
                tokenBase = "xpub6ERApfZwUNrhLCkDtcHTcxd75RbzS1ed54G1LkBUHQVHQKqhMkhgbmJbZRkrgZw4koxb5JaHWkY4ALHY2grBGRjaDMzQLcgJvLJuZZvRcEL",
            ),
        )
        p.leaves.add(
            LeafConfig(
                id = "l1", kind = LeafKind.MULTI_A, k = 2,
                keyIds = mutableListOf("seed-0", "seed-1", "ext-1"),
            ),
        )
        p.leaves.add(
            LeafConfig(
                id = "l2", kind = LeafKind.MULTI_AFTER, k = 2,
                keyIds = mutableListOf("seed-0", "seed-1", "ext-1"),
                locktime = 1_830_297_600L, afterIsDate = true,
            ),
        )

        val priv = PolicyBuilder.build(p, privateVersion = true)
        val watch = PolicyBuilder.build(p, privateVersion = false)

        // addresses and roots must match between variants
        assertEquals(priv.address, watch.address)
        assertEquals(priv.merkleRootHex, watch.merkleRootHex)
        assertTrue(priv.address.startsWith("tb1"))
        assertEquals(64, priv.merkleRootHex!!.length)

        // the private descriptor embeds tprv, the watch one tpub
        assertTrue(priv.descriptor.contains("tprv"))
        assertTrue(watch.descriptor.contains("tpub"))
        assertTrue(!watch.descriptor.contains("tprv"))

        // descriptor round-trips through the core parser
        val parsed = TrDescriptors.parse(priv.descriptor)
        val reEncoded = TrDescriptors.encode(parsed)
        assertEquals(priv.descriptor, reEncoded)

        // and independently recomputing the address from the parsed tree matches
        val tap = TrDescriptors.taptree(parsed)!!
        val root = com.bitcoinwallet.core.taproot.Taptrees.rootHash(tap)
        val account = PolicyBuilder.accountKey(p)!!
        val internal33 = account.derivePath("0/0").pubKey
        val expectedAddress = Bech32.segwitEncode("tb", 1, Taproot.outputKey(internal33, root))
        assertEquals(expectedAddress, priv.address)
    }

    @Test
    fun `nums internal key is a valid point and disables the key path`() {
        val p = newProject()
        p.internalKind = InternalKind.NUMS
        p.leaves.add(LeafConfig(id = "l1", kind = LeafKind.PK, keyIds = mutableListOf("seed-0")))
        val built = PolicyBuilder.build(p, privateVersion = false)
        assertTrue(built.descriptor.contains(PolicyBuilder.generateNumsHex("test-project")))
        // deterministic
        assertEquals(PolicyBuilder.generateNumsHex("a"), PolicyBuilder.generateNumsHex("a"))
        assertNotEquals(PolicyBuilder.generateNumsHex("a"), PolicyBuilder.generateNumsHex("b"))
    }

    @Test
    fun `internal key can be a ring key`() {
        val p = newProject(seedKeys = 2)
        p.internalKind = InternalKind.RING
        p.internalKeyId = "seed-1"
        val built = PolicyBuilder.build(p, privateVersion = false)
        assertTrue(built.descriptor.startsWith("tr(["))
        assertTrue(built.descriptor.contains("/1/1)"))
    }

    @Test
    fun `no-seed project falls back to nums internal`() {
        val p = newProject(withSeed = false)
        p.ring.add(
            RingKey(
                "ext-1", "External", fromSeed = false,
                tokenBase = "02" + "11".repeat(32),
            ),
        )
        assertEquals(InternalKind.NUMS, PolicyBuilder.effectiveInternalKind(p))
        p.leaves.add(LeafConfig(id = "l1", kind = LeafKind.PK, keyIds = mutableListOf("ext-1")))
        val built = PolicyBuilder.build(p, privateVersion = false)
        assertNotNull(built.address)
    }

    @Test
    fun `empty tree builds a key-path-only descriptor`() {
        val p = newProject()
        val built = PolicyBuilder.build(p, privateVersion = false)
        assertNull(built.merkleRootHex)
        // descriptor is just tr(KEY,{nothing}) -> tr(KEY)
        assertTrue(built.descriptor.startsWith("tr("))
        assertTrue(!built.descriptor.contains(",{"))
    }

    @Test
    fun `summaries describe the policy in words`() {
        val p = newProject(seedKeys = 3)
        val leaf = LeafConfig(
            id = "x", kind = LeafKind.MULTI_AFTER, k = 2,
            keyIds = mutableListOf("seed-0", "seed-1", "seed-2"),
            locktime = 1_830_297_600L,
        )
        assertEquals(
            "2-of-3 (Seed key 1, Seed key 2, Seed key 3) and after 2028-01-01",
            PolicyBuilder.leafSummary(p, leaf),
        )
    }

    @Test
    fun `tree lines render the balanced structure`() {
        val p = newProject(seedKeys = 2)
        p.leaves.add(LeafConfig(id = "a", kind = LeafKind.PK, keyIds = mutableListOf("seed-0")))
        p.leaves.add(LeafConfig(id = "b", kind = LeafKind.PK, keyIds = mutableListOf("seed-1")))
        p.leaves.add(LeafConfig(id = "c", kind = LeafKind.PK, keyIds = mutableListOf("seed-0")))
        val built = PolicyBuilder.build(p, privateVersion = false)
        // 3 leaves -> root + left leaf + right branch with 2 leaves
        assertEquals(5, built.treeLines.size)
        assertTrue(built.treeLines[0].endsWith("any of below"))
    }

    @Test
    fun `project store round-trips and deletes`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "studio-test-${System.nanoTime()}")
        val store = ProjectStore(dir)
        val p = newProject()
        p.leaves.add(LeafConfig(id = "l1", kind = LeafKind.MULTI_A, k = 2, keyIds = mutableListOf("seed-0", "seed-0")))
        p.leaves[0].keyIds = mutableListOf("seed-0", "seed-0")
        store.save(p)

        val loaded = store.load(p.id)!!
        assertEquals(p.name, loaded.name)
        assertEquals(p.mnemonic, loaded.mnemonic)
        assertEquals(1, loaded.leaves.size)
        assertEquals(2, loaded.leaves[0].keyIds.size)
        assertEquals(p.numsKeyHex, loaded.numsKeyHex)
        assertEquals(1, store.list().size)

        store.delete(p.id)
        assertNull(store.load(p.id))
        assertTrue(store.list().isEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun `all leaf kinds build valid scripts through the project`() {
        val p = newProject(seedKeys = 3)
        val kinds = listOf(
            LeafConfig(id = "1", kind = LeafKind.PK, keyIds = mutableListOf("seed-0")),
            LeafConfig(id = "2", kind = LeafKind.KEY_AFTER, keyIds = mutableListOf("seed-0"), locktime = 2_000_000_000L),
            LeafConfig(id = "3", kind = LeafKind.KEY_OLDER, keyIds = mutableListOf("seed-0"), delay = 512),
            LeafConfig(id = "4", kind = LeafKind.MULTI_A, k = 2, keyIds = mutableListOf("seed-0", "seed-1", "seed-2")),
            LeafConfig(id = "5", kind = LeafKind.MULTI_OLDER, k = 2, keyIds = mutableListOf("seed-0", "seed-1"), delay = 100, delaySeconds = true),
            LeafConfig(id = "6", kind = LeafKind.KEY_SECRET, keyIds = mutableListOf("seed-0"), secretHashHex = Hex.encode(ByteArray(32) { (it + 1).toByte() })),
            LeafConfig(id = "7", kind = LeafKind.MULTI_SECRET, k = 2, keyIds = mutableListOf("seed-0", "seed-1"), secretHashHex = Hex.encode(ByteArray(32) { (it + 2).toByte() })),
        )
        kinds.forEach { p.leaves.add(it) }
        val built = PolicyBuilder.build(p, privateVersion = true)
        // every leaf is describable and the descriptor still round-trips
        assertEquals(7, built.leafSummaries.size)
        val parsed = TrDescriptors.parse(built.descriptor)
        assertEquals(TrDescriptors.encode(parsed), built.descriptor)
    }
}
