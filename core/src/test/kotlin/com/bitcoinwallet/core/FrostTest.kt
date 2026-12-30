package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Frost
import com.bitcoinwallet.core.crypto.Schnorr
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.transaction.Sighash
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
import java.math.BigInteger
import java.security.SecureRandom

/**
 * FROST threshold Schnorr: distributed key generation (no dealer, no full key),
 * two-round signing, partial verification, taproot key-path integration.
 */
class FrostTest {

    private val rng = SecureRandom()
    private val network = NetworkType.TESTNET4

    private val sighashMsg = Schnorr.taggedHash("Test/msg", ByteArray(32) { (it * 7).toByte() })

    /** Runs a full DKG among [ids] at [threshold]; returns everyone's shares. */
    private fun runDkg(ids: List<Int>, threshold: Int): List<Frost.FrostShare> {
        val sid = "dkg-test".toByteArray()
        val states = ids.map { Frost.startDkg(it, threshold, sid, rng) }
        val publics = states.map { it.public }
        // everyone sends everyone their share (over the "encrypted channel")
        val shares = states.flatMap { s -> ids.filter { it != s.participantId }.map { s.shareFor(it) } }
        return states.map { s -> s.finish(shares.filter { it.toId == s.participantId }, publics) }
    }

    private fun signWith(
        shares: List<Frost.FrostShare>,
        signingIds: List<Int>,
        message: ByteArray,
        tweak: BigInteger,
        tweakedPub: ByteArray,
        corrupt: ((Int, BigInteger) -> BigInteger)? = null,
    ): Pair<List<Pair<Int, BigInteger>>, ByteArray> {
        val byId = shares.associateBy { it.participantId }
        val nonces = signingIds.associateWith { Frost.newNonce(rng) }
        val session = Frost.SignSession(
            message = message,
            signingIds = signingIds,
            commitments = signingIds.associateWith { nonces[it]!!.let { n -> n.commitmentD to n.commitmentE } },
            groupPubX = byId[signingIds.first()]!!.groupPubX,
            tweakedGroupPub = tweakedPub,
            tweak = tweak,
        )
        val partials = signingIds.associateWith { id ->
            val z = Frost.partialSign(byId[id]!!, nonces[id]!!, session)
            corrupt?.let { it(id, z) } ?: z
        }
        return partials.map { it.key to it.value } to Frost.aggregate(partials, session)
    }

    // ================================================================ keygen

    @Test
    fun `mid-ceremony DKG state survives an encode-restore roundtrip`() {
        val rng = SecureRandom()
        val state = Frost.startDkg(participantId = 3, threshold = 2, sessionId = ByteArray(16) { it.toByte() }, rng = rng)
        val restored = Frost.stateFrom(state.encode())
        // same polynomial => same shares for everyone, same commitments
        for (other in listOf(1, 2, 4)) {
            assertEquals(state.shareFor(other).secretShare, restored.shareFor(other).secretShare)
        }
        assertTrue(state.public.coefficientCommitments.zip(restored.public.coefficientCommitments).all { (a, b) -> a.contentEquals(b) })
        assertEquals(state.public.attestation.size, restored.public.attestation.size)
    }

    @Test
    fun `dkg gives everyone the same group key and consistent shares`() {
        val shares = runDkg(listOf(1, 2, 3), 2)
        assertEquals(3, shares.map { Hex.encode(it.groupPubX) }.toSet().size.let { 3 - it + 1 }.let { shares.size - (3 - it) }) // same key => set size 1
        assertEquals(1, shares.map { Hex.encode(it.groupPubX) }.toSet().size)
        // every share's public matches its secret
        shares.forEach {
            assertArrayEquals(EccPub(it.secret), it.sharePub)
        }
        // the group key is a valid x-only point (address derivation works)
        val addr = com.bitcoinwallet.core.crypto.Bech32.segwitEncode(
            network.bech32Hrp, 1, Taproot.outputKey(byteArrayOf(0x02) + shares[0].groupPubX),
        )
        assertTrue(addr.startsWith("tb1p"))
    }

    private fun EccPub(d: BigInteger): ByteArray = com.bitcoinwallet.core.crypto.Ecc.pubKeyFromPriv(d)

    @Test
    fun `tampered share is rejected`() {
        val sid = "tamper".toByteArray()
        val states = listOf(1, 2, 3).map { Frost.startDkg(it, 2, sid, rng) }
        val publics = states.map { it.public }
        val shares = states.flatMap { s -> listOf(1, 2, 3).filter { it != s.participantId }.map { s.shareFor(it) } }
        val toOne = shares.filter { it.toId == 1 }
        val bad = toOne[0].let { Frost.DkgShare(it.fromId, it.toId, it.secretShare.add(BigInteger.ONE)) }
        val mixed = shares.filter { it.toId != 1 } + bad + toOne.drop(1)
        try {
            states[0].finish(mixed.filter { it.toId == 1 }, publics)
            fail("tampered share accepted")
        } catch (e: Frost.FrostException) { }
    }

    @Test
    fun `bad proof of possession is rejected`() {
        val sid = "pop".toByteArray()
        val states = listOf(1, 2, 3).map { Frost.startDkg(it, 2, sid, rng) }
        val publics = states.map { it.public }.toMutableList()
        // participant 2 "attests" with a signature over a different session
        val imposter = Frost.startDkg(2, 2, "other-session".toByteArray(), rng)
        publics[1] = Frost.DkgPublic(2, publics[1].coefficientCommitments, imposter.public.attestation)
        val shares = states.flatMap { s -> listOf(1, 2, 3).filter { it != s.participantId }.map { s.shareFor(it) } }
        try {
            states[0].finish(shares.filter { it.toId == 1 }, publics)
            fail("bad proof of possession accepted")
        } catch (e: Frost.FrostException) { }
    }

    // ================================================================ signing

    @Test
    fun `2-of-3 signing produces one valid taproot key-path signature`() {
        val shares = runDkg(listOf(1, 2, 3), 2)
        val internal33 = byteArrayOf(0x02) + shares[0].groupPubX
        val tweak = Taproot.tweakInt(shares[0].groupPubX, null) // key path, no tree
        val tweaked = Taproot.outputKey(internal33, null)

        val (partials, sig) = signWith(shares, listOf(1, 2), sighashMsg, tweak, tweaked)
        assertEquals(64, sig.size)
        assertTrue(Schnorr.verify(tweaked, sighashMsg, sig))
        assertEquals(2, partials.size)
    }

    @Test
    fun `any threshold subset can sign — 2-of-3 combinations`() {
        val shares = runDkg(listOf(1, 2, 3), 2)
        val internal33 = byteArrayOf(0x02) + shares[0].groupPubX
        val tweak = Taproot.tweakInt(shares[0].groupPubX, null)
        val tweaked = Taproot.outputKey(internal33, null)
        for (subset in listOf(listOf(1, 2), listOf(1, 3), listOf(2, 3))) {
            val (_, sig) = signWith(shares, subset, sighashMsg, tweak, tweaked)
            assertTrue("subset $subset", Schnorr.verify(tweaked, sighashMsg, sig))
        }
    }

    @Test
    fun `3-of-5 threshold subsets`() {
        val shares = runDkg((1..5).toList(), 3)
        val internal33 = byteArrayOf(0x02) + shares[0].groupPubX
        val tweak = Taproot.tweakInt(shares[0].groupPubX, null)
        val tweaked = Taproot.outputKey(internal33, null)
        for (subset in listOf(listOf(1, 2, 3), listOf(2, 4, 5), listOf(1, 3, 5))) {
            val (_, sig) = signWith(shares, subset, sighashMsg, tweak, tweaked)
            assertTrue("subset $subset", Schnorr.verify(tweaked, sighashMsg, sig))
        }
    }

    @Test
    fun `frost key inside a script tree still verifies as normal key path`() {
        // The FROST group key is the internal key of a studio-style policy tree
        val shares = runDkg(listOf(1, 2, 3), 2)
        val internal33 = byteArrayOf(0x02) + shares[0].groupPubX
        val treeScript = com.bitcoinwallet.core.taproot.Tapscript.multiA(
            2,
            (0..1).map { Taproot.xonly(EccPub(BigInteger.valueOf(1000L + it))) },
        )
        val root = com.bitcoinwallet.core.taproot.Taptrees.rootHash(
            com.bitcoinwallet.core.taproot.TapLeaf(script = treeScript),
        )
        val tweak = Taproot.tweakInt(shares[0].groupPubX, root)
        val tweaked = Taproot.outputKey(internal33, root)
        // address is a normal bech32m taproot address
        val addr = com.bitcoinwallet.core.crypto.Bech32.segwitEncode(network.bech32Hrp, 1, tweaked)
        assertTrue(addr.startsWith("tb1p"))

        // spend it: BIP-341 sighash for a real transaction spending that output
        val spk = Taproot.outputScript(internal33, root)
        val tx = Transaction(
            2,
            mutableListOf(TxInput(ByteArray(32) { 0x99.toByte() }, 0)),
            mutableListOf(TxOutput(90_000, spk)),
        )
        val sighash = Sighash.bip341SigHash(tx, 0, listOf(100_000L), listOf(spk), 0x01)
        val (_, sig) = signWith(shares, listOf(1, 3), sighash, tweak, tweaked)
        // single signature, verifies under the tweaked key — a normal key-path spend
        assertTrue(Schnorr.verify(tweaked, sighash, sig))
    }

    @Test
    fun `below threshold cannot sign`() {
        val shares = runDkg(listOf(1, 2, 3), 2)
        val internal33 = byteArrayOf(0x02) + shares[0].groupPubX
        val tweak = Taproot.tweakInt(shares[0].groupPubX, null)
        val tweaked = Taproot.outputKey(internal33, null)
        try {
            signWith(shares, listOf(1), sighashMsg, tweak, tweaked)
            fail("below-threshold signing allowed")
        } catch (e: IllegalArgumentException) { }
    }

    @Test
    fun `single participant signature is not valid under the group key`() {
        // A lone partial signature presented as the whole thing must not verify:
        // s = z_1 ≠ r + c(x + t) since the other shares are missing.
        val shares = runDkg(listOf(1, 2, 3), 2)
        val tweak = Taproot.tweakInt(shares[0].groupPubX, null)
        val tweaked = Taproot.outputKey(byteArrayOf(0x02) + shares[0].groupPubX, null)
        val byId = shares.associateBy { it.participantId }
        val nonces = listOf(1, 2).associateWith { Frost.newNonce(rng) }
        val session = Frost.SignSession(
            message = sighashMsg,
            signingIds = listOf(1, 2),
            commitments = listOf(1, 2).associateWith { nonces[it]!!.let { n -> n.commitmentD to n.commitmentE } },
            groupPubX = shares[0].groupPubX,
            tweakedGroupPub = tweaked,
            tweak = tweak,
        )
        val z1 = Frost.partialSign(byId[1]!!, nonces[1]!!, session)
        val loneSig = Taproot.xonly(session.groupCommitmentPoint()) + to32(z1)
        assertFalse(Schnorr.verify(tweaked, sighashMsg, loneSig))
    }

    private fun EccOrder(): BigInteger = com.bitcoinwallet.core.crypto.Ecc.CURVE_ORDER

    private fun to32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    @Test
    fun `corrupted partial fails verification and aggregation`() {
        val shares = runDkg(listOf(1, 2, 3), 2)
        val internal33 = byteArrayOf(0x02) + shares[0].groupPubX
        val tweak = Taproot.tweakInt(shares[0].groupPubX, null)
        val tweaked = Taproot.outputKey(internal33, null)

        val (_, sig) = signWith(shares, listOf(1, 2), sighashMsg, tweak, tweaked) { id, z ->
            if (id == 2) z.add(BigInteger.ONE) else z
        }
        assertFalse("corrupted aggregate must not verify", Schnorr.verify(tweaked, sighashMsg, sig))

        // verifyPartial catches the culprit
        val byId = shares.associateBy { it.participantId }
        val nonces = listOf(1, 2).associateWith { Frost.newNonce(rng) }
        val session = Frost.SignSession(
            message = sighashMsg,
            signingIds = listOf(1, 2),
            commitments = listOf(1, 2).associateWith { nonces[it]!!.let { n -> n.commitmentD to n.commitmentE } },
            groupPubX = shares[0].groupPubX,
            tweakedGroupPub = tweaked,
            tweak = tweak,
        )
        val good = Frost.partialSign(byId[1]!!, nonces[1]!!, session)
        val bad = Frost.partialSign(byId[2]!!, nonces[2]!!, session).add(BigInteger.ONE)
        assertTrue(Frost.verifyPartial(1, good, byId[1]!!.sharePub, session))
        assertFalse(Frost.verifyPartial(2, bad, byId[2]!!.sharePub, session))
        assertTrue(Frost.verifyPartial(2, Frost.partialSign(byId[2]!!, nonces[2]!!, session), byId[2]!!.sharePub, session))
    }

    @Test
    fun `partials for a different message cannot be mixed`() {
        val shares = runDkg(listOf(1, 2), 2)
        val internal33 = byteArrayOf(0x02) + shares[0].groupPubX
        val tweak = Taproot.tweakInt(shares[0].groupPubX, null)
        val tweaked = Taproot.outputKey(internal33, null)

        val msg1 = Schnorr.taggedHash("Test/a", ByteArray(32))
        val msg2 = Schnorr.taggedHash("Test/b", ByteArray(32))
        val byId = shares.associateBy { it.participantId }
        val nonces = listOf(1, 2).associateWith { Frost.newNonce(rng) }
        val comms = listOf(1, 2).associateWith { nonces[it]!!.let { n -> n.commitmentD to n.commitmentE } }
        val s1 = Frost.SignSession(msg1, listOf(1, 2), comms, shares[0].groupPubX, tweaked, tweak)
        val s2 = Frost.SignSession(msg2, listOf(1, 2), comms, shares[0].groupPubX, tweaked, tweak)

        // participant 1 signs msg1, participant 2 signs msg2 (mixed session)
        val z1 = Frost.partialSign(byId[1]!!, nonces[1]!!, s1)
        val z2 = Frost.partialSign(byId[2]!!, nonces[2]!!, s2)
        val mixed = mapOf(1 to z1, 2 to z2)
        // verifying z2 in session 1 exposes the mismatch
        assertFalse(Frost.verifyPartial(2, z2, byId[2]!!.sharePub, s1))
        // and the mixed aggregate does not verify under either message
        val sig = Frost.aggregate(mixed, s1)
        assertFalse(Schnorr.verify(tweaked, msg1, sig))
        assertFalse(Schnorr.verify(tweaked, msg2, sig))
    }
}
