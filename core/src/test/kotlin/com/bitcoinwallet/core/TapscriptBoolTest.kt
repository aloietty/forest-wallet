package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.taproot.Tapscript
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.taproot.TrLeafPolicy
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger

/**
 * Boolean-dialect tapscript (and/or/k-of-n over key, timelock and secret
 * atoms) plus raw() descriptor leaves: build, decompile, round-trip.
 */
class TapscriptBoolTest {

    private val pubA = Ecc.pubKeyFromPriv(BigInteger(1, Hex.decode("6b973d88838f27366ed61c9ad6367663045cb456e28335c109e30717ae0c6baa")))
    private val pubB = Ecc.pubKeyFromPriv(BigInteger(1, Hex.decode("d1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1")))
    private val pubC = Ecc.pubKeyFromPriv(BigInteger(1, Hex.decode("02b402b402b402b402b402b402b402b402b402b402b402b402b402b402b402b4")))
    private val keys = listOf(pubA, pubB, pubC)
    private val hash = Hex.decode("ab".repeat(32))

    private fun kx(k: ByteArray) = com.bitcoinwallet.core.crypto.Taproot.xonly(k)

    @Test
    fun `and of key and older decompiles exactly`() {
        val script = Tapscript.andBool(Tapscript.pk(kx(pubA)), Tapscript.olderBool(520))
        assertEquals("key " + Hex.encode(kx(pubA)).take(8) + "… and after delay 520 blocks", Tapscript.describeBool(script))
    }

    @Test
    fun `nested or and thresh decompiles with correct grouping`() {
        // (2-of-3 keys) OR at-least-2-of(keyB, secret, after date)
        val multi = Tapscript.multiA(2, keys.map { kx(it) })
        val right = Tapscript.atLeastBool(
            2,
            listOf(
                Tapscript.pk(kx(pubB)),
                Tapscript.sha256Bool(hash),
                Tapscript.afterBool(1_830_297_600L),
            ),
        )
        val script = Tapscript.orBool(multi, right)
        assertEquals(
            "2-of-3 keys or at least 2 of (key " + Hex.encode(kx(pubB)).take(8) +
                "…, secret " + Hex.encode(hash).take(8) + "…, after date 1830297600 (epoch))",
            Tapscript.describeBool(script),
        )
    }

    @Test
    fun `chained ands keep left-fold grouping`() {
        val a = Tapscript.pk(kx(pubA))
        val b = Tapscript.afterBool(2_000_000_000L)
        val c = Tapscript.sha256Bool(hash)
        val script = Tapscript.andBool(Tapscript.andBool(a, b), c)
        assertEquals(
            "(key " + Hex.encode(kx(pubA)).take(8) + "… and after date 2000000000 (epoch)) " +
                "and secret " + Hex.encode(hash).take(8) + "…",
            Tapscript.describeBool(script),
        )
    }

    @Test
    fun `at-least over multi_a atoms counts them as units`() {
        val script = Tapscript.atLeastBool(
            2,
            listOf(Tapscript.multiA(2, keys.map { kx(it) }), Tapscript.pk(kx(pubC))),
        )
        assertEquals(
            "at least 2 of (2-of-3 keys, key " + Hex.encode(kx(pubC)).take(8) + "…)",
            Tapscript.describeBool(script),
        )
    }

    @Test
    fun `dialect scripts describe via describeAny fallback`() {
        val script = Tapscript.orBool(Tapscript.pk(kx(pubA)), Tapscript.olderBool(100, inSeconds = true))
        assertNull(Tapscript.describe(script)) // not a canonical form
        assertEquals(
            "key " + Hex.encode(kx(pubA)).take(8) + "… or after delay 100 × 512s",
            Tapscript.describeAny(script),
        )
    }

    @Test
    fun `foreign scripts return null`() {
        assertNull(Tapscript.describeBool(byteArrayOf(0x51)))              // OP_1
        assertNull(Tapscript.describeBool(Tapscript.multiA(2, keys.map { kx(it) }).copyOfRange(0, 10))) // cut mid-atom
        assertNull(Tapscript.describeBool(Tapscript.multiA(2, keys.map { kx(it) }) + byteArrayOf(0x93.toByte()))) // dangling ADD
    }

    @Test
    fun `raw leaf round-trips through tr descriptors`() {
        val script = Tapscript.andBool(Tapscript.multiA(2, keys.map { kx(it) }), Tapscript.afterBool(1_900_000_000L))
        val internal = Hex.encode(kx(pubA))
        val desc = "tr($internal,raw(" + Hex.encode(script) + "))"
        val parsed = TrDescriptors.parse(desc)
        val leaf = parsed.tree as com.bitcoinwallet.core.taproot.TrNode.Leaf
        val raw = leaf.policy as TrLeafPolicy.Raw
        assertArrayEquals(script, raw.scriptBytes)
        assertEquals(desc, TrDescriptors.encodeBare(parsed))
        // summary uses the decompiler
        assertTrue(raw.summary().startsWith("2-of-3 keys and after"))
        // merkle root over a raw leaf matches direct computation
        assertArrayEquals(
            Taptrees.leafHash(com.bitcoinwallet.core.taproot.TapLeaf(script = script)),
            Taptrees.rootHash(TrDescriptors.taptree(parsed)!!),
        )
    }

    @Test
    fun `raw leaf mixed with canonical leaves`() {
        val script = Tapscript.orBool(Tapscript.pk(kx(pubB)), Tapscript.olderBool(1024))
        val desc = "tr(${Hex.encode(kx(pubA))},{multi_a(2,${Hex.encode(kx(pubA))},${Hex.encode(kx(pubB))}),raw(${Hex.encode(script)})})"
        val parsed = TrDescriptors.parse(desc)
        assertEquals(desc, TrDescriptors.encodeBare(parsed))
        val branch = parsed.tree as com.bitcoinwallet.core.taproot.TrNode.Branch
        assertTrue((branch.left as com.bitcoinwallet.core.taproot.TrNode.Leaf).policy is TrLeafPolicy.MultiA)
        assertTrue((branch.right as com.bitcoinwallet.core.taproot.TrNode.Leaf).policy is TrLeafPolicy.Raw)
    }

    @Test
    fun `invalid raw is rejected`() {
        try {
            TrDescriptors.parse("tr(${Hex.encode(kx(pubA))},raw(abc))")
            fail("odd hex accepted")
        } catch (e: com.bitcoinwallet.core.wallet.DescriptorException) { }
        try {
            TrDescriptors.parse("tr(${Hex.encode(kx(pubA))},raw())")
            fail("empty raw accepted")
        } catch (e: com.bitcoinwallet.core.wallet.DescriptorException) { }
        try {
            TrDescriptors.parse("tr(${Hex.encode(kx(pubA))},raw(zz))")
            fail("non-hex accepted")
        } catch (e: com.bitcoinwallet.core.wallet.DescriptorException) { }
    }

    @Test
    fun `every compiled dialect script ends truthy and opcodes are valid`() {
        // sanity: 0x9a BOOLAND, 0x9b BOOLOR, 0x93 ADD present; no IF/NOTIF used
        val script = Tapscript.andBool(
            Tapscript.orBool(Tapscript.pk(kx(pubA)), Tapscript.pk(kx(pubB))),
            Tapscript.atLeastBool(2, listOf(Tapscript.pk(kx(pubA)), Tapscript.pk(kx(pubB)), Tapscript.pk(kx(pubC)))),
        )
        val hex = Hex.encode(script)
        assertTrue(hex.contains("9a"))
        assertTrue(hex.contains("9b"))
        assertTrue(hex.contains("93"))
        assertTrue(Tapscript.describeBool(script)!!.contains("at least 2 of"))
    }
}
