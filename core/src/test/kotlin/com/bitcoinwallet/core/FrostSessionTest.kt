package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Frost
import com.bitcoinwallet.core.crypto.FrostCodec
import com.bitcoinwallet.core.crypto.Schnorr
import org.junit.Assert.assertNotNull
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtInput
import com.bitcoinwallet.core.psbt.PsbtOutput
import com.bitcoinwallet.core.taproot.Tapscript
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.SecureRandom

/**
 * FROST transport formats and the wallet PSBT bridge: request from a real
 * PSBT, multi-device rounds as serialized texts, signature applied back.
 */
class FrostSessionTest {

    private val rng = SecureRandom()
    private val passphrase = "correct horse battery staple"

    /** Runs a 2-of-3 DKG entirely through encoded/decoded texts. */
    private fun dkg3(): List<Frost.FrostShare> {
        val invite = FrostCodec.Invite("vault", 3, 2, "cafebabe")
        val states = (1..3).map { Frost.startDkg(it, 2, Hex.decode(invite.sessionId), rng) }
        val packages = states.map { s ->
            val shares = (1..3).filter { it != s.participantId }.map { it to s.shareFor(it).secretShare }
            FrostCodec.encodeDkgPackage(s.public, invite.group, 2, invite.sessionId, shares, passphrase)
        }
        return states.mapIndexed { i, s ->
            val others = packages.filterIndexed { j, _ -> j != i }
                .map { txt ->
                    val decoded = FrostCodec.decodeDkgPackage(txt)
                    val share = FrostCodec.decryptShare(decoded.encShares, s.participantId, passphrase)!!
                    Frost.DkgShare(decoded.public.participantId, s.participantId, share.secretShare)
                }
            s.finish(others, states.map { it.public }.sortedBy { it.participantId })
        }
    }

    @Test
    fun `invite and package round-trip, shares stay encrypted`() {
        val invite = FrostCodec.Invite("vault", 3, 2, "cafebabe")
        val inviteText = FrostCodec.encodeInvite(invite)
        assertTrue(inviteText.contains("\"type\":\"frost-invite\""))
        assertEquals(invite, FrostCodec.decodeInvite(inviteText))

        val state = Frost.startDkg(1, 2, Hex.decode("cafebabe"), rng)
        val pkgText = FrostCodec.encodeDkgPackage(
            state.public, "vault", 2, "cafebabe",
            listOf(2 to java.math.BigInteger.TEN, 3 to java.math.BigInteger("1234567890abcdef", 16)),
            passphrase,
        )
        // no share appears in the clear
        assertFalse(pkgText.contains("1234567890abcdef"))
        val decoded = FrostCodec.decodeDkgPackage(pkgText)
        assertEquals(1, decoded.public.participantId)
        assertEquals(2, decoded.threshold)
        assertEquals("vault", decoded.group)
        // decrypting the share for 2 with the wrong passphrase fails
        try {
            FrostCodec.decryptShare(decoded.encShares, 2, "wrong")
            fail("wrong passphrase accepted")
        } catch (e: Exception) { }
        val share = FrostCodec.decryptShare(decoded.encShares, 2, passphrase)!!
        assertEquals(java.math.BigInteger.TEN, share.secretShare)
        assertEquals(2, share.toId)
        // there is no share for 1 (self)
        assertEquals(null, FrostCodec.decryptShare(decoded.encShares, 1, passphrase))
    }

    @Test
    fun `request from psbt - full bridge to a signed transaction`() {
        val shares = dkg3()
        val internal33 = byteArrayOf(0x02) + shares[0].groupPubX
        // group key inside a policy tree (worst case)
        val tree = com.bitcoinwallet.core.taproot.TapLeaf(
            script = Tapscript.multiA(2, (0..1).map { Taproot.xonly(internal33) }),
        )
        val root = Taptrees.rootHash(tree)
        val spk = Taproot.outputScript(internal33, root)

        val tx = Transaction(
            2,
            mutableListOf(TxInput(ByteArray(32) { 0xaa.toByte() }, 0)),
            mutableListOf(TxOutput(90_000, Hex.decode("5120" + "11".repeat(32)))),
        )
        val psbt = Psbt(unsignedTx = tx)
        psbt.outputs.add(PsbtOutput())
        psbt.inputs.add(
            PsbtInput(
                witnessUtxo = Bytes.uint64LE(100_000) + Bytes.varbytes(spk),
                tapInternalKey = Taproot.xonly(internal33),
                tapMerkleRoot = root,
            ),
        )

        // wallet builds the request for signers 1 and 3
        val request = FrostCodec.signRequestFromPsbt(psbt, 0, listOf(1, 3), "vault spend")
        val requestText = FrostCodec.encodeInvitelessRequest(request)
        val parsed = FrostCodec.decodeSignRequest(requestText)
        assertEquals(request, parsed)
        assertEquals(Hex.encode(Taproot.xonly(internal33)), parsed.internalKey)
        assertEquals(Hex.encode(root), parsed.merkleRoot)

        // signers run their rounds via texts
        val nonces = listOf(1, 3).associateWith { Frost.newNonce(rng) }
        val nonceMsgs = listOf(1, 3).map { FrostCodec.encodeNonce(it, nonces[it]!!) }
            .map { FrostCodec.decodeNonce(it) }
        val session = FrostCodec.sessionFromRequest(parsed, nonceMsgs)
        val partials = listOf(1, 3).associateWith { id ->
            Frost.partialSign(shares[id - 1], nonces[id]!!, session)
        }
        val partialTexts = partials.map { (id, z) -> FrostCodec.encodePartial(id, z) }
            .map { FrostCodec.decodePartial(it) }
        val sig = Frost.aggregate(partials, session)
        assertTrue(Schnorr.verify(Taproot.outputKey(internal33, root), Hex.decode(parsed.message), sig))
        assertEquals(64, sig.size)

        // and the signature text applies back into the PSBT
        val sigText = FrostCodec.encodeSignature(sig)
        FrostCodec.applySignature(psbt, 0, FrostCodec.decodeSignature(sigText))
        assertTrue(psbt.isComplete())
        val finalTx = psbt.extract()
        assertEquals(1, finalTx.inputs[0].witness!!.size)
        assertTrue(finalTx.inputs[0].witness!![0].contentEquals(sig))
    }

    @Test
    fun `request rejects non-taproot and incomplete inputs`() {
        val tx = Transaction(
            2,
            mutableListOf(TxInput(ByteArray(32) { 0x01 }, 0)),
            mutableListOf(TxOutput(1, Hex.decode("76a914" + "00".repeat(20) + "88ac"))),
        )
        val psbt = Psbt(unsignedTx = tx)
        psbt.outputs.add(PsbtOutput())
        psbt.inputs.add(
            PsbtInput(witnessUtxo = Bytes.uint64LE(1) + Bytes.varbytes(Hex.decode("76a914" + "00".repeat(20) + "88ac"))),
        )
        try {
            FrostCodec.signRequestFromPsbt(psbt, 0, listOf(1, 2), "x")
            fail("non-taproot input accepted")
        } catch (e: Exception) { }
        try {
            FrostCodec.signRequestFromPsbt(psbt, 5, listOf(1, 2), "x")
            fail("bad index accepted")
        } catch (e: Exception) { }
    }

    @Test
    fun `frost signs a script path - untweaked group key over a leaf script`() {
        val rng = SecureRandom()
        val sid = ByteArray(16); rng.nextBytes(sid)
        val states = listOf(1, 2, 3).map { Frost.startDkg(it, 2, sid, rng) }
        val publics = states.map { it.public }
        val shares2 = states.mapIndexed { i, s ->
            s.finish(states.filterIndexed { j, _ -> j != i }.map { it.shareFor(s.participantId) }, publics)
        }
        val groupX = shares2[0].groupPubX

        // a leaf committing the group key: pk(GROUP)
        val leafScript = Tapscript.pk(groupX)
        assertTrue(Tapscript.groupKeyOf(leafScript)!!.contentEquals(groupX))

        // a spending transaction (shapes only) and its script-path message
        val tx = Transaction(
            2,
            mutableListOf(
                TxInput(ByteArray(32) { 0x0a }, 0).let { inp ->
                    inp.sequence = 0xFFFFFFFE
                    inp
                },
            ),
            mutableListOf(TxOutput(90_000, Hex.decode("5120" + "11".repeat(32)))),
        )
        val amounts = listOf(100_000L)
        val spks = listOf(Hex.decode("5120" + "22".repeat(32)))
        val msg = Sighash.bip341ScriptSigHash(tx, 0, amounts, spks, Sighash.SIGHASH_ALL, leafScript)

        // request -> texts -> session -> partials -> aggregate
        val psbt = Psbt(unsignedTx = tx)
        psbt.inputs.add(
            PsbtInput(
                witnessUtxo = run {
                    val spk = spks[0]
                    val wu = ByteArray(8 + 1 + spk.size)
                    var v = amounts[0]
                    for (b in 0 until 8) { wu[b] = (v and 0xff).toByte(); v = v shr 8 }
                    wu[8] = spk.size.toByte()
                    spk.copyInto(wu, 9)
                    wu
                },
            ),
        )
        psbt.outputs.add(PsbtOutput())
        val request = FrostCodec.scriptPathSignRequestFromPsbt(
            psbt, 0, leafScript, groupX, listOf(2, 3), "timelocked group fallback",
        )
        val requestText = FrostCodec.encodeInvitelessRequest(request)
        val parsed = FrostCodec.decodeSignRequest(requestText)
        assertNotNull(parsed.scriptPath)
        assertEquals(Hex.encode(leafScript), parsed.scriptPath!!.leafScript)

        val nonces = listOf(2, 3).associateWith { Frost.newNonce(rng) }
        val nonceMsgs = listOf(2, 3).map { FrostCodec.encodeNonce(it, nonces[it]!!) }
            .map { FrostCodec.decodeNonce(it) }
        val session = FrostCodec.sessionFromRequest(parsed, nonceMsgs)
        val partials = listOf(2, 3).associateWith { id ->
            Frost.partialSign(shares2[id - 1], nonces[id]!!, session)
        }
        val sig = Frost.aggregate(partials, session)

        // BIP-342 verification: the x-only group key (even-Y lift) over the leaf message
        assertTrue("FROST script-path signature must verify", Schnorr.verify(groupX, msg, sig))

        // applying yields the script-path witness [sig+hashtype, script, control]
        val control = byteArrayOf(0xC0.toByte()) + groupX // single-leaf control block shape
        FrostCodec.applyScriptPathSignature(psbt, 0, sig, leafScript, control)
        assertTrue(psbt.isComplete())
        val finalTx = psbt.extract()
        assertEquals(3, finalTx.inputs[0].witness!!.size)
        assert(finalTx.inputs[0].witness!![1].contentEquals(leafScript))
        assert(finalTx.inputs[0].witness!![0].size == 65) // 64-byte sig + sighash byte
    }

}

