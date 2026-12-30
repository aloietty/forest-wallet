package com.bitcoinwallet.core.crypto

import com.bitcoinwallet.core.util.Hex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import java.math.BigInteger
import java.security.SecureRandom

/**
 * FROST2-style threshold Schnorr signatures (FROST: Flexible Round-Optimized
 * Schnorr Threshold signatures, adapted to BIP-340 like the IETF CFRG draft),
 * with taproot key-path integration.
 *
 * What this gives a wallet:
 *  - n participants, threshold t: any t of them produce ONE valid BIP-340
 *    signature under ONE aggregate public key. On-chain it is an ordinary
 *    taproot key-path spend — no script leaf, no signers visible.
 *  - The full private key NEVER exists anywhere: key generation is a
 *    distributed Pedersen/Feldman VSS (each participant contributes a random
 *    polynomial; the aggregate secret is the sum of all contributions and is
 *    never assembled). A single participant — or any group below t — cannot
 *    sign, by construction.
 *
 * Protocol shape (moved by the application layer via any transport — QR,
 * file, PSBT-like relay):
 *
 *   KEYGEN (once):
 *     1. everyone: [startDkg] -> publishes DkgPublic (commitments + proof of
 *        possession), sends each other participant their secret share over an
 *        ENCRYPTED side channel (the transport's job — shares must not pass
 *        through the coordinator in the clear).
 *     2. everyone: [DkgState.finish] verifies all received shares and
 *        attestations -> FrostShare (share secret, share public, group pubkey).
 *
 *   SIGNING (per spend):
 *     1. the t participants: [newNonce] -> publish nonce commitments (D_i, E_i).
 *     2. after everyone's commitments are known: [SignSession] over the
 *        BIP-341 sighash; each participant [partialSign]s.
 *     3. anyone: [verifyPartial] each contribution, then [aggregate] -> a
 *        single 64-byte BIP-340 signature.
 *
 * Security notes:
 *  - Nonces MUST be fresh SecureRandom draws per signing attempt. Never reuse
 *    a nonce for two sessions; the binding factor mitigates cross-message
 *    nonce reuse but does not make it safe.
 *  - Round 1 commitments must be collected BEFORE the message binds the
 *    session (do not let a coordinator "preview" partials early).
 *  - [verifyPartial] MUST be run on every partial signature before
 *    aggregation; it catches malicious or broken signers.
 */
object Frost {

    class FrostException(message: String) : Exception(message)

    private val Q: BigInteger get() = Ecc.CURVE_ORDER

    // ================================================================ keygen

    /** Public keygen material of one participant. */
    class DkgPublic(
        val participantId: Int,
        /** Compressed points a_0·G … a_{t-1}·G of this participant's polynomial. */
        val coefficientCommitments: List<ByteArray>,
        /** Schnorr proof of possession of a_0 (prevents rogue-key games). */
        val attestation: ByteArray,
    )

    /** One secret share handed from one participant to another (private!). */
    class DkgShare(
        val fromId: Int,
        val toId: Int,
        val secretShare: BigInteger,
    )

    /** A participant's keygen state between round 1 and finish. */
    class DkgState constructor(
        val participantId: Int,
        val threshold: Int,
        private val sessionId: ByteArray,
        private val polynomial: List<BigInteger>,
        val public: DkgPublic,
    ) {
        /** The secret share this participant hands to [otherId] — send encrypted. */
        fun shareFor(otherId: Int): DkgShare =
            DkgShare(participantId, otherId, evalPoly(polynomial, otherId))

        /**
         * Serializes this mid-ceremony state (INCLUDING the secret polynomial)
         * as JSON. The caller is responsible for encrypting the result before
         * it touches storage — see [stateFrom] for the inverse.
         */
        fun encode(): String = buildJsonObject {
            put("id", JsonPrimitive(participantId))
            put("t", JsonPrimitive(threshold))
            put("sid", JsonPrimitive(Hex.encode(sessionId)))
            put("poly", buildJsonArray { polynomial.forEach { add(JsonPrimitive(it.toString(16))) } })
            put("comms", buildJsonArray { public.coefficientCommitments.forEach { add(JsonPrimitive(Hex.encode(it))) } })
            put("att", JsonPrimitive(Hex.encode(public.attestation)))
        }.toString()


        /**
         * Verifies every received share against its sender's commitments plus
         * every participant's proof of possession, then computes this
         * participant's aggregate share. Throws [FrostException] on any
         * inconsistency — do NOT proceed with a partially-verified state.
         *
         * [received] shares addressed to us; [allPublics] every participant's
         * [DkgPublic] including our own.
         */
        fun finish(received: List<DkgShare>, allPublics: List<DkgPublic>): FrostShare {
            val byId = allPublics.associateBy { it.participantId }
            if (byId.size != allPublics.size) throw FrostException("Duplicate participant id in keygen")
            if (participantId !in byId) throw FrostException("Our keygen material is missing")

            // 1. every participant's proof of possession over (sessionId, id)
            for (pub in allPublics) {
                val msg = attestationMessage(sessionId, pub.participantId)
                val keyX = Taproot.xonly(pub.coefficientCommitments[0])
                if (!Schnorr.verify(keyX, msg, pub.attestation)) {
                    throw FrostException(
                        "Participant ${pub.participantId} failed the proof of possession",
                    )
                }
            }

            // 2. every received share matches its sender's Feldman commitments
            for (share in received) {
                if (share.toId != participantId) throw FrostException("Share addressed to someone else")
                val sender = byId[share.fromId]
                    ?: throw FrostException("Share from unknown participant ${share.fromId}")
                val expected = sharePubFor(sender.coefficientCommitments, participantId)
                val actual = Ecc.pubKeyFromPriv(share.secretShare.mod(Q))
                if (!expected.contentEquals(actual)) {
                    throw FrostException(
                        "Participant ${share.fromId} sent a share that does not match its commitments",
                    )
                }
            }
            if (received.size != allPublics.size - 1) {
                throw FrostException("Missing shares: got ${received.size} of ${allPublics.size - 1}")
            }

            // 3. aggregate: x_i = Σ_p f_p(i);  X = Σ_p C_{p,0}
            val secret = received.fold(BigInteger.ZERO) { acc, s -> acc.add(s.secretShare) }
                .add(evalPoly(polynomial, participantId)).mod(Q)
            val group = allPublics.map { it.coefficientCommitments[0] }
                .reduce { a, b -> Ecc.pointAdd(a, b)!! }
            // BIP-340 lifts the internal key to even-Y. If the group point we
            // produced has an odd Y, the signing secret is effectively -x, so
            // every participant negates their share: the shares then sum (via
            // Lagrange) to the scalar of the even-lift key.
            val evenShare = group[0] == 0x02.toByte()
            val shareSecret = if (evenShare) secret else Q.subtract(secret).mod(Q)
            return FrostShare(
                participantId = participantId,
                secret = shareSecret,
                sharePub = Ecc.pubKeyFromPriv(shareSecret),
                groupPubX = Taproot.xonly(group),
                threshold = threshold,
                participants = allPublics.map { it.participantId }.sorted(),
            )
        }
    }

    /** A verified FROST share: what one participant holds after keygen. */
    class FrostShare(
        val participantId: Int,
        val secret: BigInteger,
        val sharePub: ByteArray,
        /** X-only aggregate public key — the taproot INTERNAL key. */
        val groupPubX: ByteArray,
        val threshold: Int,
        val participants: List<Int>,
    )

    /**
     * Starts distributed key generation: picks a random polynomial of degree
     * threshold-1. [sessionId] binds the proof of possession to this run
     * (e.g. a hash of the participant list and a timestamp).
     */
    /** Rebuilds a mid-ceremony [DkgState] from [DkgState.encode] JSON. */
    fun stateFrom(encoded: String): DkgState {
        val o = Json.parseToJsonElement(encoded).jsonObject
        fun str(k: String) = o.getValue(k).jsonPrimitive.content
        fun int(k: String) = o.getValue(k).jsonPrimitive.int
        return DkgState(
            participantId = int("id"),
            threshold = int("t"),
            sessionId = Hex.decode(str("sid")),
            polynomial = o.getValue("poly").jsonArray.map { BigInteger(it.jsonPrimitive.contentOrNull ?: "0", 16) },
            public = DkgPublic(
                participantId = int("id"),
                coefficientCommitments = o.getValue("comms").jsonArray.map { Hex.decode(it.jsonPrimitive.content) },
                attestation = Hex.decode(str("att")),
            ),
        )
    }

    fun startDkg(participantId: Int, threshold: Int, sessionId: ByteArray, rng: SecureRandom): DkgState {
        require(participantId >= 1) { "Participant ids start at 1" }
        require(threshold >= 1) { "Threshold must be at least 1" }
        val poly = (0 until threshold).map {
            val bytes = ByteArray(32).also(rng::nextBytes)
            BigInteger(1, bytes).mod(Q - BigInteger.ONE) + BigInteger.ONE
        }
        val commitments = poly.map { Ecc.pubKeyFromPriv(it) }
        val attestation = Schnorr.sign(attestationMessage(sessionId, participantId), poly[0])
        return DkgState(
            participantId = participantId,
            threshold = threshold,
            sessionId = sessionId,
            polynomial = poly,
            public = DkgPublic(participantId, commitments, attestation),
        )
    }

    private fun attestationMessage(sessionId: ByteArray, id: Int): ByteArray =
        "FROST/DKG".toByteArray() + sessionId + byteArrayOf(id.toByte())

    /** Π_k C_k^{id^k} — the public key share implied by commitments. */
    private fun sharePubFor(commitments: List<ByteArray>, id: Int): ByteArray {
        var out: ByteArray? = null
        commitments.forEachIndexed { k, c ->
            val factor = BigInteger.valueOf(id.toLong()).pow(k).mod(Q)
            val term = if (factor.signum() == 0) null else Ecc.multiplyPoint(c, factor)
            if (term != null) out = if (out == null) term else Ecc.pointAdd(out!!, term)
        }
        return out ?: throw FrostException("Degenerate commitments")
    }

    private fun evalPoly(poly: List<BigInteger>, x: Int): BigInteger {
        var acc = BigInteger.ZERO
        for (c in poly.asReversed()) {
            acc = acc.multiply(BigInteger.valueOf(x.toLong())).add(c).mod(Q)
        }
        return acc
    }

    // ================================================================ signing

    /** One participant's nonces for one signing session. Keep secret; never reuse. */
    class Nonce(
        val d: BigInteger,
        val e: BigInteger,
        val commitmentD: ByteArray,
        val commitmentE: ByteArray,
    )

    fun newNonce(rng: SecureRandom): Nonce {
        fun fresh(): BigInteger {
            val bytes = ByteArray(32).also(rng::nextBytes)
            return BigInteger(1, bytes).mod(Q - BigInteger.ONE) + BigInteger.ONE
        }
        val d = fresh()
        val e = fresh()
        return Nonce(d, e, Ecc.pubKeyFromPriv(d), Ecc.pubKeyFromPriv(e))
    }

    /**
     * One signing session. [message] is the BIP-341 signature hash of the
     * transaction being spent. [groupPubX] is the aggregate internal key and
     * [tweakedGroupPub] the OUTPUT key it produces (with the merkle root, or
     * the plain key-path tweak when there is no tree) — the BIP-340 challenge
     * commits to the tweaked key.
     */
    class SignSession(
        val message: ByteArray,
        val signingIds: List<Int>,
        /** participantId -> (D_i, E_i) for exactly the signing set. */
        val commitments: Map<Int, Pair<ByteArray, ByteArray>>,
        val groupPubX: ByteArray,
        val tweakedGroupPub: ByteArray,
        val tweak: BigInteger,
    ) {
        /** R has odd Y: every partial (and the tweak term) flip sign. */
        val negate: Boolean by lazy {
            val r = groupCommitmentPoint()
            r[0] == 0x03.toByte()
        }

        /**
         * Parity of the actual tweaked output point Q = X_lift + tG. When Q has
         * an odd Y, BIP-340 verification lifts it to -Q, so the effective
         * signing secret is -(x + t): partials negate their secret term and the
         * aggregator negates its tweak term. (Both parities are public.)
         */
        val outputEven: Boolean by lazy {
            val q = Ecc.pointAdd(byteArrayOf(0x02) + groupPubX, Ecc.multiplyG(tweak))
                ?: throw FrostException("Degenerate group key")
            q[0] == 0x02.toByte()
        }

        /** Lagrange coefficient of [id] over the signing set. */
        fun lagrange(id: Int): BigInteger {
            var num = BigInteger.ONE
            var den = BigInteger.ONE
            for (j in signingIds) {
                if (j == id) continue
                num = num.multiply(BigInteger.valueOf(j.toLong()))
                den = den.multiply(BigInteger.valueOf(j.toLong() - id))
            }
            return num.multiply(den.modInverse(Q)).mod(Q)
        }

        fun bindingFactor(id: Int): BigInteger {
            var ser = byteArrayOf(id.toByte())
            ser += message
            for (pid in signingIds.sorted()) {
                val (d, e) = commitments[pid] ?: throw FrostException("Missing commitments of $pid")
                ser += d + e
            }
            return BigInteger(1, Schnorr.taggedHash("FROST/binding", ser)).mod(Q)
        }

        /** R = Σ_i (D_i + ρ_i·E_i). */
        fun groupCommitmentPoint(): ByteArray {
            var out: ByteArray? = null
            for (id in signingIds) {
                val (d, e) = commitments[id] ?: throw FrostException("Missing commitments of $id")
                val rho = bindingFactor(id)
                val de = Ecc.pointAdd(d, Ecc.multiplyPoint(e, rho))
                    ?: throw FrostException("Degenerate nonce commitment")
                out = if (out == null) de else Ecc.pointAdd(out, de)
            }
            return out ?: throw FrostException("No commitments")
        }

        /** c = taggedHash("BIP0340/challenge", R_x || Q_x || m) mod q. */
        fun challenge(): BigInteger {
            val r = groupCommitmentPoint()
            val c = BigInteger(
                1,
                Schnorr.taggedHash("BIP0340/challenge", Taproot.xonly(r) + tweakedGroupPub + message),
            )
            return c.mod(Q)
        }
    }

    /**
     * A participant's partial signature. Anyone can verify it with
     * [verifyPartial] before aggregating.
     */
    fun partialSign(share: FrostShare, nonce: Nonce, session: SignSession): BigInteger {
        require(share.participantId in session.signingIds) { "We are not in the signing set" }
        require(session.signingIds.size >= share.threshold) {
            "Below threshold: ${session.signingIds.size} of ${share.threshold} required"
        }
        val lambda = session.lagrange(share.participantId)
        val rho = session.bindingFactor(share.participantId)
        val c = session.challenge()
        // s = a·r + b·c·x + b·c·t — each signer contributes their nonce part
        // (negated when R has odd Y) and their share part (negated when the
        // tweaked output point has odd Y). The tweak term is added at
        // aggregation; both parity factors are public.
        var secretTerm = lambda.multiply(c).multiply(share.secret).mod(Q)
        if (!session.outputEven) secretTerm = Q.subtract(secretTerm)
        val nonceTerm = nonce.d.add(nonce.e.multiply(rho)).mod(Q)
        val signedNonce = if (session.negate) Q.subtract(nonceTerm) else nonceTerm
        return signedNonce.add(secretTerm).mod(Q)
    }

    /**
     * Verifies a partial signature against its signer's nonce commitments and
     * PUBLIC share: z_i·G = ±(D_i + ρ_i·E_i + λ_i·c·Y_i).
     */
    fun verifyPartial(
        participantId: Int,
        z: BigInteger,
        sharePub: ByteArray,
        session: SignSession,
    ): Boolean {
        if (participantId !in session.signingIds) return false
        val (d, e) = session.commitments[participantId] ?: return false
        val lambda = session.lagrange(participantId)
        val rho = session.bindingFactor(participantId)
        val c = session.challenge()
        var nonceTerm = Ecc.pointAdd(d, Ecc.multiplyPoint(e, rho)) ?: return false
        if (session.negate) nonceTerm = negatePoint(nonceTerm)
        var shareTerm = Ecc.multiplyPoint(sharePub, lambda.multiply(c).mod(Q)) ?: return false
        if (!session.outputEven) shareTerm = negatePoint(shareTerm)
        val rhs = Ecc.pointAdd(nonceTerm, shareTerm) ?: return false
        return Ecc.multiplyG(z.mod(Q)).contentEquals(rhs)
    }

    /**
     * Aggregates verified partials into ONE BIP-340 signature over the session
     * message, valid under the TWEAKED group key — i.e. a normal taproot
     * key-path signature.
     */
    fun aggregate(partials: Map<Int, BigInteger>, session: SignSession): ByteArray {
        if (partials.keys != session.commitments.keys) {
            throw FrostException("Partials don't cover the signing set exactly")
        }
        val tweakTerm = session.challenge().multiply(session.tweak).mod(Q)
        val s = partials.values.fold(BigInteger.ZERO) { acc, z -> acc.add(z) }
            .let { sum ->
                if (session.outputEven) sum.add(tweakTerm) else sum.subtract(tweakTerm)
            }.mod(Q)
        val rX = Taproot.xonly(session.groupCommitmentPoint())
        return rX + BytesBigInt.to32(s)
    }

    // ================================================================ helpers

    private fun negatePoint(p: ByteArray): ByteArray = when (p[0]) {
        0x02.toByte() -> byteArrayOf(0x03) + p.copyOfRange(1, p.size)
        0x03.toByte() -> byteArrayOf(0x02) + p.copyOfRange(1, p.size)
        else -> p
    }

    private object BytesBigInt {
        fun to32(v: BigInteger): ByteArray {
            val b = v.toByteArray()
            return when {
                b.size == 32 -> b
                b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
                else -> ByteArray(32 - b.size) + b
            }
        }
    }
}
