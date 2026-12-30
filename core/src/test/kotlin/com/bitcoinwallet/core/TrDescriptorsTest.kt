package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.taproot.TrLeafPolicy
import com.bitcoinwallet.core.taproot.TrNode
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.util.DescriptorChecksum
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.wallet.DescriptorException
import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.wallet.SingleSigAccount
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger

class TrDescriptorsTest {

    private val privA = BigInteger(1, Hex.decode("6b973d88838f27366ed61c9ad6367663045cb456e28335c109e30717ae0c6baa"))
    private val privB = BigInteger(1, Hex.decode("d1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1"))
    private val privC = BigInteger(1, Hex.decode("02b402b402b402b402b402b402b402b402b402b402b402b402b402b402b402b4"))
    private val pubA = Ecc.pubKeyFromPriv(privA)
    private val pubB = Ecc.pubKeyFromPriv(privB)
    private val pubC = Ecc.pubKeyFromPriv(privC)
    private val hA = Hex.encode(pubA)
    private val hB = Hex.encode(pubB)
    private val hC = Hex.encode(pubC)

    // ---------------------------------------------------------- BIP-380 checksum

    @Test
    fun `descriptor checksum matches BIP-380 vectors`() {
        assertEquals("raw(deadbeef)#89f8spxm", DescriptorChecksum.add("raw(deadbeef)"))
        assertTrue(DescriptorChecksum.verify("raw(deadbeef)#89f8spxm"))
        assertEquals("raw(deadbeef)", DescriptorChecksum.strip("raw(deadbeef)#89f8spxm"))
        // payload error makes the checksum wrong
        try {
            DescriptorChecksum.strip("raw(deedbeef)#89f8spxm")
            fail("wrong checksum accepted")
        } catch (e: IllegalArgumentException) { }
        // no checksum: strip is a no-op
        assertEquals("raw(deadbeef)", DescriptorChecksum.strip("raw(deadbeef)"))
        // checksum characters from the wrong charset
        assertTrue(!DescriptorChecksum.verify("raw(deadbeef)#bbbpzry9"))
    }

    // ---------------------------------------------------------- parse + re-encode

    private fun roundTrip(desc: String): String {
        val policy = TrDescriptors.parse(desc)
        return TrDescriptors.encodeBare(policy)
    }

    @Test
    fun `key-path only tr descriptor`() {
        assertEquals("tr($hA)", roundTrip("tr($hA)"))
        assertNull(TrDescriptors.parse("tr($hA)").tree)
        assertNull(TrDescriptors.taptree(TrDescriptors.parse("tr($hA)")))
    }

    @Test
    fun `single leaf tree without braces`() {
        val desc = "tr($hA,multi_a(2,$hA,$hB,$hC))"
        assertEquals(desc, roundTrip(desc))
    }

    @Test
    fun `nested binary tree round-trips`() {
        val desc = "tr($hA,{pk($hB),{and_v(v:multi_a(2,$hA,$hB,$hC),after(1830297600))," +
            "and_v(v:pk($hC),older(520))}})"
        assertEquals(desc, roundTrip(desc))
        val policy = TrDescriptors.parse(desc)
        val branch = policy.tree as TrNode.Branch
        assertTrue(branch.left is TrNode.Leaf && (branch.left as TrNode.Leaf).policy is TrLeafPolicy.Pk)
        val right = branch.right as TrNode.Branch
        val after = (right.left as TrNode.Leaf).policy as TrLeafPolicy.MultiAAfter
        assertEquals(1830297600L, after.locktime)
        assertEquals(2, after.k)
        val older = (right.right as TrNode.Leaf).policy as TrLeafPolicy.KeyOlder
        assertEquals(520, older.delay)
    }

    @Test
    fun `older encodes and decodes the 512-second flag`() {
        val desc = "tr($hA,and_v(v:multi_a(2,$hA,$hB,$hC),older(4194404)))"
        assertEquals(desc, roundTrip(desc))
        val older = (TrDescriptors.parse(desc).tree as TrNode.Leaf).policy as TrLeafPolicy.MultiAOlder
        assertTrue(older.seconds)
        assertEquals(100, older.delay)
    }

    @Test
    fun `secret leaf round-trips`() {
        val hash = "a" .repeat(64)
        val desc = "tr($hA,and_v(v:pk($hB),sha256($hash)))"
        assertEquals(desc, roundTrip(desc))
        val secret = (TrDescriptors.parse(desc).tree as TrNode.Leaf).policy as TrLeafPolicy.KeyAndSecret
        assertArrayEquals(Hex.decode(hash), secret.secretSha256)
    }

    @Test
    fun `script tree hash is identical before and after descriptor round-trip`() {
        val desc = "tr($hA,{pk($hB),and_v(v:multi_a(2,$hA,$hB,$hC),after(1830297600))})"
        val policy = TrDescriptors.parse(desc)
        val tree1 = TrDescriptors.taptree(policy)!!
        val tree2 = TrDescriptors.taptree(TrDescriptors.parse(TrDescriptors.encode(policy)))!!
        assertArrayEquals(Taptrees.rootHash(tree1), Taptrees.rootHash(tree2))

        // same output key / scriptPubKey from both
        val root = Taptrees.rootHash(tree1)
        val spk1 = Taproot.outputScript(pubA, root)
        val spk2 = Taproot.outputScript(
            pubA,
            Taptrees.rootHash(TrDescriptors.taptree(TrDescriptors.parse(roundTrip(desc)))!!),
        )
        assertArrayEquals(spk1, spk2)
    }

    @Test
    fun `xpub keys with origin and derivation resolve to the right x-only keys`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        val xpub = account.accountXpub
        val token = "[deadbeef/84h/0h/0h]$xpub/0/5"
        val desc = "tr($token,{pk($token),multi_a(2,$token,$hB)})"
        val policy = TrDescriptors.parse(desc)
        val expected = Taproot.xonly(account.key(0, 5).pubKey)
        val leaf = policy.tree as TrNode.Branch
        val pkLeaf = (leaf.left as TrNode.Leaf).policy as TrLeafPolicy.Pk
        assertArrayEquals(expected, pkLeaf.keys[0].xonlyKey)
        // internal key resolves too (wildcard stripped for resolution, kept in token)
        val withWildcard = "tr([deadbeef/84h/0h/0h]$xpub/0/0/*)"
        val p2 = TrDescriptors.parse(withWildcard)
        assertArrayEquals(Taproot.xonly(account.key(0, 0).pubKey), p2.internalKey.xonlyKey)
        assertEquals(withWildcard, TrDescriptors.encodeBare(p2))
    }

    @Test
    fun `malformed descriptors are rejected`() {
        val cases = listOf(
            "tr($hA,{$hB,$hC,$hA})",                        // 3-child branch
            "tr($hA,or_b(pk($hB),s:pk($hC)))",             // unsupported fragment
            "tr($hA,multi_a(2,$hA/*,$hB))",                // wildcard in tree key
            "tr($hA,$hB,$hC)",                             // 3 top-level parts
            "wpkh($hA)",                                   // not tr()
            "tr($hA,{pk($hB)",                             // unbalanced
            "tr($hA,multi_a(4,$hA,$hB))",                  // script build fails (k > n)
            "tr($hA,and_v(v:pk($hB),hash160(" + "b".repeat(40) + ")))", // unsupported right side
        )
        cases.forEach { c ->
            try {
                TrDescriptors.parse(c)
                fail("accepted: $c")
            } catch (e: DescriptorException) { }
        }
    }

    @Test
    fun `bad descriptor checksum is rejected`() {
        val good = TrDescriptors.encode(TrDescriptors.parse("tr($hA)"))
        assertTrue(DescriptorChecksum.verify(good))
        val bad = good.dropLast(1) + if (good.last() == 'a') 'b' else 'a'
        try {
            TrDescriptors.parse(bad)
            fail("bad checksum accepted")
        } catch (e: IllegalArgumentException) { }
    }

    @Test
    fun `summary text works for a policy leaf`() {
        val policy = TrDescriptors.parse("tr($hA,multi_a(2,$hA,$hB,$hC))")
        val leaf = (policy.tree as TrNode.Leaf).policy
        assertEquals("2-of-3 keys", leaf.summary())
    }
}
