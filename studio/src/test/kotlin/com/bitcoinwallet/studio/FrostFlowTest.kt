package com.bitcoinwallet.studio

import com.bitcoinwallet.core.crypto.Frost
import com.bitcoinwallet.core.crypto.FrostCodec
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.SecureRandom

/**
 * The complete multi-device FROST choreography through the exact texts the
 * UI exchanges: invite → packages → finish → store → signing request →
 * nonces → partials → verified aggregate.
 */
class FrostFlowTest {

    private val passphrase = "family vault passphrase"
    private val rng = SecureRandom()

    private class Device(val id: Int) {
        var invite: FrostCodec.Invite? = null
        var state: Frost.DkgState? = null
        var config: FrostGroupConfig? = null
    }

    /** Runs a full 2-of-3 DKG across three simulated devices, text-only. */
    private fun dkg(): List<Device> {
        val (invite, inviteText) = FrostFlow.createInvite("Family vault", 3, 2)
        val devices = listOf(1, 2, 3).map { Device(it) }

        // each device joins from the invite text
        devices.forEach { d ->
            d.invite = FrostFlow.parseInvite(inviteText)
            d.state = FrostFlow.startKeygen(d.invite!!, d.id, passphrase)
        }

        // everyone broadcasts their package
        val packages = devices.associate { d ->
            d.id to FrostFlow.myPackage(d.state!!, d.invite!!, passphrase)
        }

        // everyone collects the other two
        devices.forEach { d ->
            val imported = (devices - d).map { other ->
                FrostFlow.importPackage(packages[other.id]!!, d.invite!!, d.id, passphrase)
            }
            val share = FrostFlow.finishKeygen(d.state!!, d.invite!!, imported)
            val sharePubs = FrostFlow.sharePubsFor(d.state!!, imported, share)
            d.config = FrostFlow.storeConfig(
                share, d.invite!!, passphrase,
                sharePubs + (d.id to share.sharePub),
                System.currentTimeMillis(),
            )
        }
        return devices
    }

    @Test
    fun `all devices derive the same group key and consistent share pubs`() {
        val devices = dkg()
        val keys = devices.map { it.config!!.groupPubX }.toSet()
        assertEquals(1, keys.size)
        // each device's stored sharePubs cover all participants and are consistent
        devices.forEach { d ->
            assertEquals(3, d.config!!.sharePubs.size)
            assertEquals(
                d.config!!.sharePubs[d.id.toString()],
                Hex.encode(FrostFlow.loadShare(d.config!!, passphrase).sharePub),
            )
        }
        // share pubs agree across devices
        assertEquals(
            devices[0].config!!.sharePubs,
            devices[2].config!!.sharePubs,
        )
    }

    @Test
    fun `wrong passphrase cannot load the share or import packages`() {
        val devices = dkg()
        try {
            FrostFlow.loadShare(devices[0].config!!, "nope")
            fail("wrong passphrase accepted for stored share")
        } catch (e: FrostFlow.FlowException) { }

        val (invite, inviteText) = FrostFlow.createInvite("x", 2, 2)
        val a = Device(1); val b = Device(2)
        a.invite = FrostFlow.parseInvite(inviteText)
        a.state = FrostFlow.startKeygen(a.invite!!, 1, "pass A")
        b.invite = a.invite
        b.state = FrostFlow.startKeygen(b.invite!!, 2, "pass B") // mismatched passphrase
        val pkgA = FrostFlow.myPackage(a.state!!, a.invite!!, "pass A")
        try {
            FrostFlow.importPackage(pkgA, b.invite!!, 2, "pass B")
            fail("mismatched passphrase accepted")
        } catch (e: FrostFlow.FlowException) {
            assertTrue(e.message!!.contains("passphrase"))
        }
    }

    @Test
    fun `full signing session over texts verifies and aggregates`() {
        val devices = dkg()
        val config = devices[0].config!!
        val internal33 = byteArrayOf(0x02) + Hex.decode(config.groupPubX)
        val tweak = Taproot.tweakInt(Hex.decode(config.groupPubX), null)
        val tweaked = Taproot.outputKey(internal33, null)
        val message = Hex.decode(SchnorrTaggedHex())

        // the wallet would build this request
        val request = FrostCodec.SignRequest(
            label = "Send 0.5 BTC",
            group = config.groupName,
            message = Hex.encode(message),
            internalKey = config.groupPubX,
            merkleRoot = null,
            tweakedKey = Hex.encode(tweaked),
            signers = listOf(1, 3),
        )
        val requestText = FrostCodec.encodeInvitelessRequest(request)

        // devices 1 and 3 run the session
        val signers = listOf(1, 3).map { id -> devices[id - 1] }
        val nonces = signers.associate { d ->
            d.id to Frost.newNonce(rng)
        }
        val nonceTexts = signers.map { d -> FrostCodec.encodeNonce(d.id, nonces[d.id]!!) }

        val partialTexts = signers.map { d ->
            val r = FrostFlow.parseRequest(requestText)
            val ns = nonceTexts.map { FrostFlow.parseNonce(it) }
            val session = FrostCodec.sessionFromRequest(r, ns)
            val share = FrostFlow.loadShare(d.config!!, passphrase)
            val z = Frost.partialSign(share, nonces[d.id]!!, session)
            FrostCodec.encodePartial(d.id, z)
        }

        // any device aggregates and verifies
        val r = FrostFlow.parseRequest(requestText)
        val ns = nonceTexts.map { FrostFlow.parseNonce(it) }
        val ps = partialTexts.map { FrostFlow.parsePartial(it) }
        val sharePubs = config.sharePubs.mapKeys { it.key.toInt() }
            .mapValues { Hex.decode(it.value) }
        val sig = FrostFlow.verifyAndAggregate(r, ns, ps, sharePubs)
        assertTrue(FrostFlow.signatureValid(r, sig))

        // and the signature is one ordinary taproot signature
        assertEquals(64, sig.size)
        assertTrue(
            com.bitcoinwallet.core.crypto.Schnorr.verify(tweaked, message, sig),
        )
    }

    @Test
    fun `tampered partial is caught by verification`() {
        val devices = dkg()
        val config = devices[0].config!!
        val internal33 = byteArrayOf(0x02) + Hex.decode(config.groupPubX)
        val tweak = Taproot.tweakInt(Hex.decode(config.groupPubX), null)
        val tweaked = Taproot.outputKey(internal33, null)
        val message = ByteArray(32) { (it * 3).toByte() }
        val request = FrostCodec.SignRequest(
            label = "x", message = Hex.encode(message), internalKey = config.groupPubX,
            merkleRoot = null, tweakedKey = Hex.encode(tweaked), signers = listOf(1, 2),
        )
        val nonces = listOf(1, 2).associateWith { Frost.newNonce(rng) }
        val nonceMsgs = listOf(1, 2).map { FrostCodec.encodeNonce(it, nonces[it]!!) }
            .map { FrostFlow.parseNonce(it) }
        val session = FrostCodec.sessionFromRequest(request, nonceMsgs)
        val good1 = Frost.partialSign(FrostFlow.loadShare(devices[0].config!!, passphrase), nonces[1]!!, session)
        val good2 = Frost.partialSign(FrostFlow.loadShare(devices[1].config!!, passphrase), nonces[2]!!, session)

        val sharePubs = config.sharePubs.mapKeys { it.key.toInt() }.mapValues { Hex.decode(it.value) }
        val ok = FrostFlow.verifyAndAggregate(
            request, nonceMsgs,
            listOf(
                FrostCodec.PartialMsg(1, good1.toString(16)),
                FrostCodec.PartialMsg(2, good2.toString(16)),
            ),
            sharePubs,
        )
        assertTrue(FrostFlow.signatureValid(request, ok))

        try {
            FrostFlow.verifyAndAggregate(
                request, nonceMsgs,
                listOf(
                    FrostCodec.PartialMsg(1, good1.toString(16)),
                    FrostCodec.PartialMsg(2, good2.add(java.math.BigInteger.ONE).toString(16)),
                ),
                sharePubs,
            )
            fail("tampered partial accepted")
        } catch (e: FrostFlow.FlowException) {
            assertTrue(e.message!!.contains("Participant 2"))
        }
    }

    @Test
    fun `threshold validation on group creation`() {
        try {
            FrostFlow.createInvite("x", 3, 1)
            fail("1-of-n accepted")
        } catch (e: FrostFlow.FlowException) { }
        try {
            FrostFlow.createInvite("x", 3, 4)
            fail("t > n accepted")
        } catch (e: FrostFlow.FlowException) { }
    }

    private fun SchnorrTaggedHex(): String =
        Hex.encode(com.bitcoinwallet.core.crypto.Schnorr.taggedHash("T/msg", ByteArray(32) { (it * 5).toByte() }))
}
