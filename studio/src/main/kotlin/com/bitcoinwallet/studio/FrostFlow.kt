package com.bitcoinwallet.studio

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Frost
import com.bitcoinwallet.core.crypto.FrostCodec
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.WalletCrypto
import java.math.BigInteger
import java.security.SecureRandom

/**
 * Orchestrates FROST sessions for the studio UI: the DKG wizard (invite →
 * packages → finish) and the two-round signing flow. Pure logic — every input
 * and output is a string or a small data class, so the whole multi-device
 * dance is unit-testable on the JVM.
 */
object FrostFlow {

    class FlowException(message: String) : Exception(message)

    /** One imported keygen package: the sender's public material + my share from them. */
    class ImportedPackage(
        val packageText: String,
        val public: Frost.DkgPublic,
        val myShare: Frost.DkgShare?,
    )

    // ------------------------------------------------------------ DKG

    /** Creates the group invite (deterministic fields + fresh session id). */
    fun createInvite(group: String, participants: Int, threshold: Int): Pair<FrostCodec.Invite, String> {
        if (group.isBlank()) throw FlowException("Name the group")
        if (participants < 2) throw FlowException("A group needs at least 2 participants")
        if (participants > 100) throw FlowException("A group supports at most 100 participants")
        if (threshold < 2 || threshold > participants) {
            throw FlowException("Threshold must be between 2 and $participants (1-of-n has no collaboration to protect)")
        }
        val sid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val invite = FrostCodec.Invite(
            group = group.trim(),
            participants = participants,
            threshold = threshold,
            sessionId = Hex.encode(sid),
        )
        return invite to FrostCodec.encodeInvite(invite)
    }

    fun parseInvite(text: String): FrostCodec.Invite = try {
        FrostCodec.decodeInvite(text)
    } catch (e: Exception) {
        throw FlowException("Not a valid invite: ${e.message}")
    }

    /** Starts our keygen state under this invite. Keep it until finish; lost = restart. */
    fun startKeygen(invite: FrostCodec.Invite, myId: Int, passphrase: String): Frost.DkgState {
        if (myId !in 1..invite.participants) throw FlowException("Participant id must be 1..${invite.participants}")
        return Frost.startDkg(myId, invite.threshold, Hex.decode(invite.sessionId), SecureRandom())
    }

    /** Our keygen package to broadcast: public commitments + encrypted shares for everyone else. */
    fun myPackage(state: Frost.DkgState, invite: FrostCodec.Invite, passphrase: String): String {
        val shares = (1..invite.participants).filter { it != state.participantId }.map { other ->
            other to state.shareFor(other).secretShare
        }
        return FrostCodec.encodeDkgPackage(state.public, invite.group, invite.threshold, invite.sessionId, shares, passphrase)
    }

    /** Imports another participant's package, decrypting the share addressed to us. */
    fun importPackage(
        text: String,
        invite: FrostCodec.Invite,
        myId: Int,
        passphrase: String,
    ): ImportedPackage {
        val decoded = try {
            FrostCodec.decodeDkgPackage(text)
        } catch (e: Exception) {
            throw FlowException(e.message ?: "bad package")
        }
        if (decoded.group != invite.group) throw FlowException("Package is for group '${decoded.group}', not '${invite.group}'")
        if (decoded.sessionId != invite.sessionId) throw FlowException("Package is from a different keygen run")
        if (decoded.threshold != invite.threshold) throw FlowException("Package threshold ${decoded.threshold} != ${invite.threshold}")
        if (decoded.public.participantId == myId) throw FlowException("That's our own package")
        val share = try {
            FrostCodec.decryptShare(decoded.encShares, myId, passphrase)
        } catch (e: Exception) {
            throw FlowException("Wrong group passphrase (could not decrypt the share for us)")
        }
        if (share == null) throw FlowException("Package has no share for participant $myId")
        // rebind the true sender id (the ciphertext doesn't carry it)
        return ImportedPackage(
            packageText = text,
            public = decoded.public,
            myShare = Frost.DkgShare(decoded.public.participantId, myId, share.secretShare),
        )
    }

    /** Verifies everything and produces our share. Call once all n-1 packages are in. */
    fun finishKeygen(
        state: Frost.DkgState,
        invite: FrostCodec.Invite,
        imported: List<ImportedPackage>,
    ): Frost.FrostShare {
        if (imported.size != invite.participants - 1) {
            throw FlowException("Need ${invite.participants - 1} packages, have ${imported.size}")
        }
        if (imported.map { it.public.participantId }.toSet().size != imported.size) {
            throw FlowException("Duplicate packages")
        }
        val publics = imported.map { it.public } + state.public
        return state.finish(imported.mapNotNull { it.myShare }, publics.sortedBy { it.participantId })
    }

    /**
     * The group's public shares Y_j for every participant, each one the
     * PRODUCT over all participants' Feldman commitments evaluated at j
     * (a secret share is the sum of everyone's polynomial at j), negated
     * together iff the aggregate key point landed on odd Y — mirroring the
     * share negation applied at finish. Every device computing this from the
     * same n packages gets the identical map, and each participant's own
     * entry equals their FrostShare.sharePub.
     */
    fun sharePubsFor(
        state: Frost.DkgState,
        imported: List<ImportedPackage>,
        share: Frost.FrostShare,
    ): Map<Int, ByteArray> {
        val publics = imported.map { it.public } + state.public
        val group = publics.map { it.coefficientCommitments[0] }
            .reduce { a, b -> Ecc.pointAdd(a, b)!! }
        val negated = group[0] != 0x02.toByte()
        fun fit(y: ByteArray): ByteArray =
            if (!negated) y
            else byteArrayOf((if (y[0] == 0x02.toByte()) 0x03 else 0x02).toByte()) + y.copyOfRange(1, y.size)
        return share.participants.associateWith { j ->
            fit(publics.map { evalCommitments(it, j) }.reduce { a, b -> Ecc.pointAdd(a, b)!! })
        }
    }

    /** g^{f_p(j)} = Π_k (C_{p,k})^{j^k mod q} from p's public commitments. */
    private fun evalCommitments(public: Frost.DkgPublic, j: Int): ByteArray {
        var out: ByteArray? = null
        public.coefficientCommitments.forEachIndexed { k, c ->
            val factor = BigInteger.valueOf(j.toLong()).pow(k).mod(Ecc.CURVE_ORDER)
            if (factor.signum() != 0) {
                val term = Ecc.multiplyPoint(c, factor)
                out = if (out == null) term else Ecc.pointAdd(out, term)
            }
        }
        return out ?: throw FlowException("Invalid commitments in package")
    }

    /**
     * Snapshots a mid-ceremony DKG state for resuming later: the state JSON
     * (which contains the secret polynomial) encrypted with the group
     * passphrase — or plain-marked when the group uses none.
     */
    fun snapshotState(state: Frost.DkgState, passphrase: String): Pair<String, String> {
        val salt = WalletCrypto.newSaltB64()
        return WalletCrypto.encrypt(state.encode(), passphrase, salt) to salt
    }

    /** Restores a snapshotted DKG state; throws on a wrong passphrase. */
    fun restoreState(encState: String, salt: String, passphrase: String): Frost.DkgState = try {
        Frost.stateFrom(WalletCrypto.decrypt(encState, passphrase, salt))
    } catch (e: FlowException) {
        throw e
    } catch (e: Exception) {
        throw FlowException(e.message?.takeIf { it.contains("WITHOUT") } ?: "Wrong group passphrase")
    }

    /** Persists a finished share (encrypted at rest with the group passphrase). */
    fun storeConfig(
        share: Frost.FrostShare,
        invite: FrostCodec.Invite,
        passphrase: String,
        sharePubs: Map<Int, ByteArray>,
        createdAt: Long,
    ): FrostGroupConfig {
        val salt = WalletCrypto.newSaltB64()
        return FrostGroupConfig(
            groupName = invite.group,
            participantId = share.participantId,
            threshold = share.threshold,
            participants = share.participants,
            groupPubX = Hex.encode(share.groupPubX),
            encShare = WalletCrypto.encrypt(share.secret.toString(16), passphrase, salt),
            encShareSalt = salt,
            sharePubs = sharePubs.mapKeys { it.key.toString() }.mapValues { Hex.encode(it.value) },
            createdAt = createdAt,
        )
    }

    /** Decrypts our share for a signing session. */
    fun loadShare(config: FrostGroupConfig, passphrase: String): Frost.FrostShare = try {
        Frost.FrostShare(
            participantId = config.participantId,
            secret = BigInteger(WalletCrypto.decrypt(config.encShare, passphrase, config.encShareSalt), 16),
            sharePub = Hex.decode(config.sharePubs[config.participantId.toString()] ?: ""),
            groupPubX = Hex.decode(config.groupPubX),
            threshold = config.threshold,
            participants = config.participants,
        )
    } catch (e: Exception) {
        throw FlowException(e.message?.takeIf { it.contains("WITHOUT") } ?: "Wrong group passphrase")
    }

    // ------------------------------------------------------------ signing

    fun parseRequest(text: String): FrostCodec.SignRequest = try {
        val r = FrostCodec.decodeSignRequest(text)
        if (r.signers.size < 2) throw FlowException("A signing set needs at least 2 participants")
        r
    } catch (e: FlowException) {
        throw e
    } catch (e: Exception) {
        throw FlowException("Not a valid signing request: ${e.message}")
    }

    fun parseNonce(text: String): FrostCodec.NonceMsg = try {
        FrostCodec.decodeNonce(text)
    } catch (e: Exception) {
        throw FlowException("Not a valid nonce: ${e.message}")
    }

    fun parsePartial(text: String): FrostCodec.PartialMsg = try {
        FrostCodec.decodePartial(text)
    } catch (e: Exception) {
        throw FlowException("Not a valid partial signature: ${e.message}")
    }

    /** Verifies every partial against its signer's public share, then aggregates. */
    fun verifyAndAggregate(
        request: FrostCodec.SignRequest,
        nonces: List<FrostCodec.NonceMsg>,
        partials: List<FrostCodec.PartialMsg>,
        sharePubs: Map<Int, ByteArray>,
    ): ByteArray {
        val session = FrostCodec.sessionFromRequest(request, nonces)
        val byId = partials.associateBy { it.participant }
        if (byId.keys != request.signers.toSet()) {
            throw FlowException("Partials must cover exactly the signing set ${request.signers}")
        }
        for (id in request.signers) {
            val pub = sharePubs[id] ?: throw FlowException("No public share stored for participant $id")
            val z = BigInteger(byId[id]!!.z, 16)
            if (!Frost.verifyPartial(id, z, pub, session)) {
                throw FlowException("Participant $id's partial signature is invalid — collect a fresh one")
            }
        }
        return Frost.aggregate(byId.mapValues { BigInteger(it.value.z, 16) }, session)
    }

    /** Final check: the aggregate signature verifies under the request's tweaked key. */
    fun signatureValid(request: FrostCodec.SignRequest, signature: ByteArray): Boolean =
        com.bitcoinwallet.core.crypto.Schnorr.verify(
            Hex.decode(request.tweakedKey),
            Hex.decode(request.message),
            signature,
        )
}
