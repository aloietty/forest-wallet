package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Schnorr
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtInput
import com.bitcoinwallet.core.psbt.TapDerivation
import com.bitcoinwallet.core.taproot.TapLeaf
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.taproot.Tapscript
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger

/**
 * Self-consistency tests for the curated tapscript builders, the BIP-342
 * script-path sighash, and the BIP-371 taproot PSBT fields.
 */
class TapscriptTest {

    private val privA = BigInteger(1, Hex.decode("6b973d88838f27366ed61c9ad6367663045cb456e28335c109e30717ae0c6baa"))
    private val privB = BigInteger(1, Hex.decode("d1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1"))
    private val privC = BigInteger(1, Hex.decode("02b402b402b402b402b402b402b402b402b402b402b402b402b402b402b402b4"))
    private val pubA = Ecc.pubKeyFromPriv(privA)
    private val pubB = Ecc.pubKeyFromPriv(privB)
    private val pubC = Ecc.pubKeyFromPriv(privC)
    private val keys3 = listOf(pubA, pubB, pubC)
    private val xA = Taproot.xonly(pubA)
    private val xB = Taproot.xonly(pubB)
    private val xC = Taproot.xonly(pubC)

    // ------------------------------------------------ tapscript byte layout

    @Test
    fun `multiA is canonical CHECKSIGADD form with x-only keys`() {
        // push32(xA) CHECKSIG, push32(xB) CHECKSIGADD, push32(xC) CHECKSIGADD, OP_2, NUMEQUAL
        val expected = "20" + Hex.encode(xA) + "ac" +
            "20" + Hex.encode(xB) + "ba" +
            "20" + Hex.encode(xC) + "ba" +
            "529c"
        assertEquals(expected, Hex.encode(Tapscript.multiA(2, keys3)))
        assertEquals("2-of-3 keys", Tapscript.describe(Tapscript.multiA(2, keys3)))
        // 33-byte compressed keys are accepted and converted to x-only
        assertEquals(expected, Hex.encode(Tapscript.multiA(2, listOf(xA, xB, xC))))
        // bare pk(K) leaf: push32(xk) CHECKSIG
        assertEquals(
            "key " + Hex.encode(xA).take(8) + "…",
            Tapscript.describe(Tapscript.multiA(1, listOf(pubA)).copyOfRange(0, 34)),
        )
        // k = 16 uses the OP_16 opcode, not a data push
        val many = (1..16).map { i -> Ecc.pubKeyFromPriv(privA.add(BigInteger.valueOf(i.toLong()))) }
        assertEquals("16-of-16 keys", Tapscript.describe(Tapscript.multiA(16, many)))
    }

    @Test
    fun `multiAAfter embeds minimal little-endian CScriptNum locktime`() {
        // 1830297600 = 2028-01-01, minimal LE = 00 20 18 6d; CLTV leaves the truthy value (no DROP)
        val script = Tapscript.multiAAfter(2, keys3, 1_830_297_600L)
        val tail = Hex.encode(script.copyOfRange(script.size - 8, script.size))
        assertEquals("529d" + "04" + "0020186d" + "b1", tail)
        assertEquals("2-of-3 keys after date 1830297600 (epoch)", Tapscript.describe(script))
    }

    @Test
    fun `multiAOlder encodes CSV with 512-second bit`() {
        // 100 × 512s -> sequence 100 | (1 << 22) = 4194404, minimal LE = 64 00 40
        val script = Tapscript.multiAOlder(2, keys3, 100, inSeconds = true)
        val tail = Hex.encode(script.copyOfRange(script.size - 7, script.size))
        assertEquals("529d" + "03" + "640040" + "b2", tail)
        assertEquals("2-of-3 keys after delay 100 × 512s", Tapscript.describe(script))
        // plain block delay keeps bit 22 clear
        assertEquals(
            "2-of-3 keys after delay 100 blocks",
            Tapscript.describe(Tapscript.multiAOlder(2, keys3, 100)),
        )
    }

    @Test
    fun `single key timelock and secret forms`() {
        assertEquals(
            "key " + Hex.encode(xA).take(8) + "… after date 1830297600 (epoch)",
            Tapscript.describe(Tapscript.keyAfter(pubA, 1_830_297_600L)),
        )
        // and_v(v:pk(K),after(T)): push32(xk) ACV push(T) CLTV
        assertEquals(
            "20" + Hex.encode(xA) + "ad" + "04" + "0020186d" + "b1",
            Hex.encode(Tapscript.keyAfter(pubA, 1_830_297_600L)),
        )
        assertEquals(
            "key " + Hex.encode(xA).take(8) + "… after delay 512 blocks",
            Tapscript.describe(Tapscript.keyOlder(pubA, 512)),
        )
        val hash32 = Schnorr.taggedHash("Test", ByteArray(32) { it.toByte() })
        // and_v(v:pk(K),sha256(h)): push32(xk) ACV SIZE 0x20 EQV SHA256 push32(h) EQUAL
        val expected = "20" + Hex.encode(xA) + "ad" +
            "82" + "0120" + "88" + "a8" + "20" + Hex.encode(hash32) + "87"
        assertEquals(expected, Hex.encode(Tapscript.keyAndSecret(pubA, hash32)))
        assertEquals(
            "key " + Hex.encode(xA).take(8) + "… with secret",
            Tapscript.describe(Tapscript.keyAndSecret(pubA, hash32)),
        )
        assertEquals(
            "2-of-3 keys with secret",
            Tapscript.describe(Tapscript.multiAAndSecret(2, keys3, hash32)),
        )
    }

    @Test
    fun `describe rejects foreign scripts`() {
        assertNull(Tapscript.describe(byteArrayOf(0x51))) // OP_1
        assertNull(Tapscript.describe(ByteArray(0))) // empty
        assertNull(Tapscript.describe(Hex.decode("21" + Hex.encode(pubA) + "ac51"))) // trailing junk
    }

    @Test
    fun `k bounds are enforced`() {
        try {
            Tapscript.multiA(0, keys3); fail("k=0 accepted")
        } catch (e: IllegalArgumentException) { }
        try {
            Tapscript.multiA(4, keys3); fail("k>n accepted")
        } catch (e: IllegalArgumentException) { }
        try {
            Tapscript.keyAndSecret(pubA, ByteArray(31)); fail("31-byte hash accepted")
        } catch (e: IllegalArgumentException) { }
    }

    // ------------------------------------------------ BIP-342 script-path sighash

    @Test
    fun `script-path sighash has ext_flag set and script suffix`() {
        val leaf1 = TapLeaf(script = Tapscript.multiA(1, listOf(pubA)))
        val leaf2 = TapLeaf(script = Tapscript.multiA(2, listOf(pubA, pubB)))
        val tree = Taptrees.balanced(listOf(leaf1, leaf2))
        val root = Taptrees.rootHash(tree)
        val spk = Taproot.outputScript(pubA, root)

        val tx = Transaction(
            2,
            mutableListOf(
                TxInput(ByteArray(32) { 0x11 }, 0),
                TxInput(ByteArray(32) { 0x22 }, 1),
            ),
            mutableListOf(TxOutput(50_000, spk)),
        )
        val amounts = listOf(100_000L, 100_000L)
        val spks = listOf(spk, spk)

        val msg = Sighash.bip341ScriptSigMsg(tx, 0, amounts, spks, 0x01, leaf1.script)

        // spend_type byte at offset 1+1+4+4+32*5
        assertEquals(0x02, msg[170].toInt() and 0xff)
        // input_index (4 LE) follows spend_type for non-ACP sighashes
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), msg.copyOfRange(171, 175))
        // then the script-path suffix: varbytes(script) + leaf version
        val suffix = Bytes.varbytes(leaf1.script) + byteArrayOf(0xC0.toByte())
        assertArrayEquals(suffix, msg.copyOfRange(175, msg.size))

        // key-path message shares the prefix but has spend_type 0
        val keyMsg = Sighash.bip341SigMsg(tx, 0, amounts, spks, 0x01)
        assertArrayEquals(keyMsg.copyOfRange(0, 170), msg.copyOfRange(0, 170))
        assertEquals(0x00, keyMsg[170].toInt() and 0xff)

        // the script-path challenge is a valid BIP-340 message we can sign
        val digest = Sighash.bip341ScriptSigHash(tx, 0, amounts, spks, 0x01, leaf1.script)
        val sig = Schnorr.sign(digest, privA)
        assertTrue(Schnorr.verify(Taproot.xonly(pubA), digest, sig))

        // SIGHASH_DEFAULT is invalid on the script path
        try {
            Sighash.bip341ScriptSigHash(tx, 0, amounts, spks, 0x00, leaf1.script)
            fail("SIGHASH_DEFAULT accepted on script path")
        } catch (e: IllegalArgumentException) { }
    }

    // ------------------------------------------------ BIP-371 PSBT fields

    @Test
    fun `taproot PSBT fields round-trip and merge`() {
        val leaf = TapLeaf(script = Tapscript.multiA(2, listOf(pubA, pubB)))
        val root = Taptrees.rootHash(leaf)
        val spk = Taproot.outputScript(pubA, root)
        val xA = Taproot.xonly(pubA)

        val tx = Transaction(
            2,
            mutableListOf(TxInput(ByteArray(32) { 0x33 }, 0)),
            mutableListOf(TxOutput(90_000, spk)),
        )
        val psbt = Psbt(unsignedTx = tx)
        psbt.outputs.add(com.bitcoinwallet.core.psbt.PsbtOutput())
        psbt.inputs.add(
            PsbtInput(
                witnessUtxo = Bytes.uint64LE(100_000) + Bytes.varbytes(spk),
                tapInternalKey = xA,
                tapMerkleRoot = root,
            ),
        )
        val leafHash = Taptrees.leafHash(leaf)
        val sig = Schnorr.sign(ByteArray(32) { (it * 3).toByte() }, privA) + byteArrayOf(1)
        psbt.inputs[0].tapScriptSigs[Hex.encode(xA) + Hex.encode(leafHash)] = sig
        psbt.inputs[0].tapBip32Derivations[Hex.encode(xA)] =
            TapDerivation(ByteArray(4) { it.toByte() }, listOf(0L, 1L), listOf(leafHash))

        val parsed = Psbt.parse(psbt.serialize())
        assertArrayEquals(xA, parsed.inputs[0].tapInternalKey)
        assertArrayEquals(root, parsed.inputs[0].tapMerkleRoot)
        assertEquals(1, parsed.inputs[0].tapScriptSigs.size)
        assertArrayEquals(sig, parsed.inputs[0].tapScriptSigs.values.first())
        assertEquals(1, parsed.inputs[0].tapBip32Derivations.size)
        val der = parsed.inputs[0].tapBip32Derivations.values.first()
        assertArrayEquals(leafHash, der.leafHashes.first())
        assertEquals(listOf(0L, 1L), der.path)

        // merge fills only missing fields, keeps existing script sigs
        val other = Psbt.parse(psbt.serialize())
        psbt.inputs[0].tapInternalKey = null
        psbt.inputs[0].tapMerkleRoot = null
        psbt.merge(other)
        assertArrayEquals(xA, psbt.inputs[0].tapInternalKey)
        assertArrayEquals(root, psbt.inputs[0].tapMerkleRoot)
        assertEquals(1, psbt.inputs[0].tapScriptSigs.size)
    }
}
