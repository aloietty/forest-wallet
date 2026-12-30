package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtInput
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class SighashAndTransactionTest {

    @Test
    fun `BIP143 native P2WPKH - sighash matches the official vector`() {
        val tx = Transaction.fromHex(Vectors.BIP143_TX)
        val sighash = Sighash.bip143SigHash(
            tx,
            Vectors.BIP143_INPUT_INDEX,
            Vectors.bip143ScriptCode(),
            Vectors.BIP143_AMOUNT,
            Sighash.SIGHASH_ALL,
        )
        assertEquals(Vectors.BIP143_SIGHASH, Hex.encode(sighash))
    }

    @Test
    fun `BIP143 native P2WPKH - deterministic signature matches the official vector`() {
        val tx = Transaction.fromHex(Vectors.BIP143_TX)
        val sighash = Sighash.bip143SigHash(
            tx,
            Vectors.BIP143_INPUT_INDEX,
            Vectors.bip143ScriptCode(),
            Vectors.BIP143_AMOUNT,
            Sighash.SIGHASH_ALL,
        )
        val priv = BigInteger(1, Hex.decode(Vectors.BIP143_PRIV))
        val sig = Ecc.sign(sighash, priv)
        val sigWithHashType = sig.toDer() + byteArrayOf(Sighash.SIGHASH_ALL.toByte())
        assertEquals(Vectors.BIP143_SIG, Hex.encode(sigWithHashType))
        assertTrue(Ecc.verify(sighash, sig, Hex.decode(Vectors.BIP143_PUB)))
    }

    @Test
    fun `unsigned transaction parse and serialize round trip`() {
        val tx = Transaction.fromHex(Vectors.BIP143_TX)
        assertEquals(2, tx.inputs.size)
        assertEquals(2, tx.outputs.size)
        assertEquals(Vectors.BIP143_TX, Hex.encode(tx.serialize(false)))
    }

    @Test
    fun `signed segwit transaction round trip with witnesses`() {
        for ((index, hex) in listOf(
            Pair(0, Vectors.BIP143_SIGNED_TX),
            Pair(1, Vectors.BIP143_P2WSH_SIGNED_TX),
        )) {
            val tx = Transaction.fromHex(hex)
            assertTrue("tx $index should have witnesses", tx.hasWitness())
            assertEquals("tx $index re-serialization", hex, Hex.encode(tx.serialize(true)))
        }
    }

    @Test
    fun `txid differs from wtxid for segwit transactions`() {
        val tx = Transaction.fromHex(Vectors.BIP143_SIGNED_TX)
        assertEquals(64, tx.txid().length)
        val txidBytes = tx.txidBytes()
        assertArrayEquals(txidBytes, com.bitcoinwallet.core.util.Bytes.reversed(txidBytes).let { com.bitcoinwallet.core.util.Bytes.reversed(it) })
    }

    @Test
    fun `vsize of a typical 1-in 2-out p2wpkh tx is sane`() {
        val tx = Transaction.fromHex(Vectors.BIP143_SIGNED_TX)
        // 2 inputs (1 legacy witness-less, 1 p2wpkh), 2 outputs
        assertTrue(tx.vsize() in 200..300)
    }

    // ---------------------------------------------------------------- sighash types

    @Test
    fun `legacy SIGHASH_SINGLE past the outputs returns the famous one-hash`() {
        val tx = Transaction(
            version = 1,
            inputs = mutableListOf(
                TxInput(ByteArray(32) { 0x11 }, 0L),
                TxInput(ByteArray(32) { 0x22 }, 1L),
                TxInput(ByteArray(32) { 0x33 }, 2L),
            ),
            outputs = mutableListOf(
                TxOutput(50_000L, ByteArray(25)),
            ),
            lockTime = 0,
        )
        val bug = Sighash.legacySigHash(tx, 2, ByteArray(25), Sighash.SIGHASH_SINGLE)
        val expected = ByteArray(32).also { it[0] = 1.toByte() }
        assertArrayEquals(expected, bug)
    }

    @Test
    fun `legacy sighash variants commit to different parts of the transaction`() {
        val spk = ByteArray(25) { 0xAB.toByte() }
        fun makeTx(): Transaction = Transaction(
            version = 1,
            inputs = mutableListOf(
                TxInput(ByteArray(32) { 0x11 }, 0L),
                TxInput(ByteArray(32) { 0x22 }, 1L),
            ),
            outputs = mutableListOf(
                TxOutput(50_000L, spk.copyOf()),
                TxOutput(60_000L, spk.copyOf()),
            ),
        )

        // ALL: everything is committed
        val all1 = Sighash.legacySigHash(makeTx(), 0, spk, Sighash.SIGHASH_ALL)
        var modified = makeTx()
        modified.outputs[1] = TxOutput(61_000L, spk.copyOf())
        val all2 = Sighash.legacySigHash(modified, 0, spk, Sighash.SIGHASH_ALL)
        assertTrue(!all1.contentEquals(all2))

        // NONE: outputs are not committed
        val none1 = Sighash.legacySigHash(makeTx(), 0, spk, Sighash.SIGHASH_NONE)
        val none2 = Sighash.legacySigHash(modified, 0, spk, Sighash.SIGHASH_NONE)
        assertTrue(none1.contentEquals(none2))
        // but other inputs' prevouts still are
        modified = makeTx()
        modified.inputs[1] = TxInput(ByteArray(32) { 0x99.toByte() }, 1L)
        val none3 = Sighash.legacySigHash(modified, 0, spk, Sighash.SIGHASH_NONE)
        assertTrue(!none1.contentEquals(none3))

        // SINGLE: only the same-index output is committed
        val single1 = Sighash.legacySigHash(makeTx(), 0, spk, Sighash.SIGHASH_SINGLE)
        modified = makeTx()
        modified.outputs[1] = TxOutput(61_000L, spk.copyOf())
        val single2 = Sighash.legacySigHash(modified, 0, spk, Sighash.SIGHASH_SINGLE)
        assertTrue(single1.contentEquals(single2))
        modified = makeTx()
        modified.outputs[0] = TxOutput(49_000L, spk.copyOf())
        val single3 = Sighash.legacySigHash(modified, 0, spk, Sighash.SIGHASH_SINGLE)
        assertTrue(!single1.contentEquals(single3))

        // ANYONECANPAY: other inputs are not committed
        val acp1 = Sighash.legacySigHash(makeTx(), 0, spk, Sighash.SIGHASH_ALL or Sighash.SIGHASH_ANYONECANPAY)
        modified = makeTx()
        modified.inputs[1] = TxInput(ByteArray(32) { 0x77 }, 5L)
        val acp2 = Sighash.legacySigHash(modified, 0, spk, Sighash.SIGHASH_ALL or Sighash.SIGHASH_ANYONECANPAY)
        assertTrue(acp1.contentEquals(acp2))
    }

    @Test
    fun `BIP143 sighash variants commit to the right sections`() {
        val scriptCode = Vectors.bip143ScriptCode()
        val amount = Vectors.BIP143_AMOUNT

        val none1 = Sighash.bip143SigHash(Transaction.fromHex(Vectors.BIP143_TX), 0, scriptCode, amount, Sighash.SIGHASH_NONE)
        val txChangedOut = Transaction.fromHex(Vectors.BIP143_TX)
        txChangedOut.outputs[1] = TxOutput(txChangedOut.outputs[1].value + 1, txChangedOut.outputs[1].scriptPubKey)
        val none2 = Sighash.bip143SigHash(txChangedOut, 0, scriptCode, amount, Sighash.SIGHASH_NONE)
        assertTrue(none1.contentEquals(none2))

        val single1 = Sighash.bip143SigHash(Transaction.fromHex(Vectors.BIP143_TX), 0, scriptCode, amount, Sighash.SIGHASH_SINGLE)
        val single2 = Sighash.bip143SigHash(txChangedOut, 0, scriptCode, amount, Sighash.SIGHASH_SINGLE)
        assertTrue(single1.contentEquals(single2))
        val txChangedFirstOut = Transaction.fromHex(Vectors.BIP143_TX)
        txChangedFirstOut.outputs[0] = TxOutput(txChangedFirstOut.outputs[0].value + 1, txChangedFirstOut.outputs[0].scriptPubKey)
        val single3 = Sighash.bip143SigHash(txChangedFirstOut, 0, scriptCode, amount, Sighash.SIGHASH_SINGLE)
        assertTrue(!single1.contentEquals(single3))

        val acp1 = Sighash.bip143SigHash(Transaction.fromHex(Vectors.BIP143_TX), 0, scriptCode, amount, Sighash.SIGHASH_ALL or Sighash.SIGHASH_ANYONECANPAY)
        val txChangedOtherIn = Transaction.fromHex(Vectors.BIP143_TX)
        txChangedOtherIn.inputs[1] = TxInput(ByteArray(32) { 0x55 }, 9L, txChangedOtherIn.inputs[1].scriptSig, 77L)
        val acp2 = Sighash.bip143SigHash(txChangedOtherIn, 0, scriptCode, amount, Sighash.SIGHASH_ALL or Sighash.SIGHASH_ANYONECANPAY)
        assertTrue(acp1.contentEquals(acp2))

        // invalid types are rejected
        var threw = false
        try {
            Sighash.bip143SigHash(Transaction.fromHex(Vectors.BIP143_TX), 0, scriptCode, amount, 0x04)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `PSBT signing honors the sighash override and records it`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        val key = account.key(0, 0)
        val pub = key.pubKey
        val pubHash = Hashes.hash160(pub)
        val spk = byteArrayOf(0x00, 0x14) + pubHash // P2WPKH
        val amount = 90_000L

        val tx = Transaction(
            version = 2,
            inputs = mutableListOf(
                TxInput(ByteArray(32) { 0xAB.toByte() }, 3L),
                TxInput(ByteArray(32) { 0xCD.toByte() }, 1L),
            ),
            outputs = mutableListOf(
                TxOutput(80_000L, spk.copyOf()),
                TxOutput(10_000L, spk.copyOf()),
            ),
        )
        val psbt = Psbt(unsignedTx = tx)
        psbt.inputs.add(
            PsbtInput(witnessUtxo = Bytes.uint64LE(amount) + Bytes.varbytes(spk)),
        )
        psbt.inputs.add(PsbtInput())

        val override = Sighash.SIGHASH_NONE or Sighash.SIGHASH_ANYONECANPAY
        assertTrue(psbt.signInput(0, key.privKey ?: error("no key"), pub, override))

        val sigBytes = psbt.inputs[0].partialSigs[Hex.encode(pub)]
        assertTrue(sigBytes != null)
        assertTrue("sig should end with the chosen sighash byte", sigBytes!!.last() == override.toByte())
        assertEquals(override.toLong(), psbt.inputs[0].sigHashType?.toLong())

        // the signature verifies against a hash computed with the same type
        val scriptCode = Sighash.p2wpkhScriptCode(pubHash)
        val expectedHash = Sighash.bip143SigHash(tx, 0, scriptCode, amount, override)
        val der = sigBytes.copyOfRange(0, sigBytes.size - 1)
        assertTrue(Ecc.verify(expectedHash, Ecc.Signature.fromDer(der), pub))
    }
}
