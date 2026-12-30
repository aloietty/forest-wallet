package com.bitcoinwallet.core.crypto

import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.WalletCrypto
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigInteger

/**
 * Portable JSON formats and PSBT glue for FROST sessions — the texts two (or
 * more) devices exchange to run a distributed key generation or a threshold
 * signing, and the wallet-side bridge that turns a PSBT input into a signing
 * request and a finished aggregate signature back into a valid transaction.
 *
 * All messages are plain JSON, self-describing via "type", and small enough
 * for QR / file / manual transfer. Secret shares are ALWAYS encrypted with
 * the group passphrase (AES-256-GCM) before they leave a device.
 */
object FrostCodec {

    class FrostFormatException(message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private const val TYPE = "type"
    private const val TYPE_PREFIX_SIGN_REQUEST = "{\"type\":\"frost-sign-request\","

    // ------------------------------------------------------------ formats

    @Serializable
    data class Invite(
        val group: String,
        val participants: Int,
        val threshold: Int,
        /** Binds every participant's proof of possession to this run. */
        val sessionId: String,
    )

    @Serializable
    private data class EncShare(val to: Int, val salt: String, val ct: String)

    @Serializable
    private data class DkgPackage(
        val participant: Int,
        val group: String,
        val threshold: Int,
        val sessionId: String,
        val commitments: List<String>,
        val attestation: String,
        val shares: List<EncShare> = emptyList(),
    )

    @Serializable
    data class SignRequest(
        val label: String,
        val group: String? = null,
        /** The BIP-341 signature hash (hex) of the transaction input. */
        val message: String,
        /** X-only internal (group) key, hex. */
        val internalKey: String,
        val merkleRoot: String? = null,
        /** X-only tweaked output key the signature verifies under, hex. */
        val tweakedKey: String,
        val signers: List<Int>,
        val hashType: Int = 0,
        /**
         * Set for a SCRIPT-PATH spend: the ceremony signs the leaf's BIP-342
         * message with the UNTWEAKED group key (tweak is zero — the challenge
         * key is the x-only key as it appears in the leaf script).
         */
        val scriptPath: ScriptPath? = null,
    )

    @Serializable
    data class ScriptPath(
        /** The leaf script (hex) — displayed to the signers for review. */
        val leafScript: String,
        /** The x-only group key committed in the leaf script, hex. */
        val groupKey: String,
    )

    @Serializable
    data class NonceMsg(val participant: Int, val d: String, val e: String)

    @Serializable
    data class PartialMsg(val participant: Int, val z: String)

    @Serializable
    data class SignatureMsg(val signature: String, val label: String = "")

    // ------------------------------------------------------------ encode

    fun encodeInvite(invite: Invite): String =
        """{"type":"frost-invite",""" + json.encodeToString(invite).removePrefix("{")

    /** One participant's public keygen material + their encrypted shares for the others. */
    fun encodeDkgPackage(
        public: Frost.DkgPublic,
        group: String,
        threshold: Int,
        sessionId: String,
        shares: List<Pair<Int, BigInteger>>, // (recipientId, secret share)
        passphrase: String,
    ): String {
        val enc = shares.map { (to, secret) ->
            val salt = WalletCrypto.newSaltB64()
            EncShare(to, salt, WalletCrypto.encrypt(secret.toString(16), passphrase, salt))
        }
        val pkg = DkgPackage(
            participant = public.participantId,
            group = group,
            threshold = threshold,
            sessionId = sessionId,
            commitments = public.coefficientCommitments.map { Hex.encode(it) },
            attestation = Hex.encode(public.attestation),
            shares = enc,
        )
        return """{"type":"frost-dkg-package",""" + json.encodeToString(pkg).removePrefix("{")
    }

    fun encodeNonce(participant: Int, nonce: Frost.Nonce): String =
        """{"type":"frost-nonce",""" +
            json.encodeToString(
                NonceMsg(participant, Hex.encode(nonce.commitmentD), Hex.encode(nonce.commitmentE)),
            ).removePrefix("{")

    fun encodePartial(participant: Int, z: BigInteger): String =
        """{"type":"frost-partial",""" +
            json.encodeToString(PartialMsg(participant, z.toString(16))).removePrefix("{")

    fun encodeInvitelessRequest(request: SignRequest): String =
        TYPE_PREFIX_SIGN_REQUEST + json.encodeToString(request).removePrefix("{")
    fun encodeSignature(sig: ByteArray, label: String = ""): String =
        """{"type":"frost-signature",""" +
            json.encodeToString(SignatureMsg(Hex.encode(sig), label)).removePrefix("{")

    // ------------------------------------------------------------ decode

    private fun head(text: String): String {
        val t = text.trim()
        require(t.startsWith("{")) { "Not a FROST JSON message" }
        return t
    }

    fun decodeInvite(text: String): Invite = try {
        json.decodeFromString<Invite>("{" + head(text).substringAfter("\"type\":\"frost-invite\","))
    } catch (e: Exception) {
        throw FrostFormatException("Not a FROST invite: ${e.message}")
    }

    class DecodedPackage(
        val public: Frost.DkgPublic,
        val group: String,
        val threshold: Int,
        val sessionId: String,
        /** Encrypted shares in the package (decrypt only the one addressed to you). */
        val encShares: List<Pair<Int, String>>, // (to, "salt:ct")
    )

    fun decodeDkgPackage(text: String): DecodedPackage = try {
        val pkg = json.decodeFromString<DkgPackage>("{" + head(text).substringAfter("\"type\":\"frost-dkg-package\","))
        DecodedPackage(
            public = Frost.DkgPublic(
                participantId = pkg.participant,
                coefficientCommitments = pkg.commitments.map { Hex.decode(it) },
                attestation = Hex.decode(pkg.attestation),
            ),
            group = pkg.group,
            threshold = pkg.threshold,
            sessionId = pkg.sessionId,
            encShares = pkg.shares.map { it.to to (it.salt + ":" + it.ct) },
        )
    } catch (e: FrostFormatException) {
        throw e
    } catch (e: Exception) {
        throw FrostFormatException("Not a FROST keygen package: ${e.message}")
    }

    /** Decrypts the share addressed to [me] inside a package; null when there is none. */
    fun decryptShare(encShares: List<Pair<Int, String>>, me: Int, passphrase: String): Frost.DkgShare? {
        val mine = encShares.firstOrNull { it.first == me } ?: return null
        val (salt, ct) = mine.second.split(":", limit = 2)
        val hex = WalletCrypto.decrypt(ct, passphrase, salt)
        return Frost.DkgShare(fromId = -1, toId = me, secretShare = BigInteger(hex, 16))
    }

    fun decodeSignRequest(text: String): SignRequest = try {
        json.decodeFromString<SignRequest>("{" + head(text).substringAfter(TYPE_PREFIX_SIGN_REQUEST))
    } catch (e: Exception) {
        throw FrostFormatException("Not a FROST signing request: ${e.message}")
    }
    fun decodeNonce(text: String): NonceMsg = try {
        json.decodeFromString<NonceMsg>("{" + head(text).substringAfter("\"type\":\"frost-nonce\","))
    } catch (e: Exception) {
        throw FrostFormatException("Not a FROST nonce: ${e.message}")
    }

    fun decodePartial(text: String): PartialMsg = try {
        json.decodeFromString<PartialMsg>("{" + head(text).substringAfter("\"type\":\"frost-partial\","))
    } catch (e: Exception) {
        throw FrostFormatException("Not a FROST partial: ${e.message}")
    }

    fun decodeSignature(text: String): ByteArray = try {
        Hex.decode(
            json.decodeFromString<SignatureMsg>("{" + head(text).substringAfter("\"type\":\"frost-signature\",")).signature,
        )
    } catch (e: Exception) {
        throw FrostFormatException("Not a FROST signature: ${e.message}")
    }

    // ------------------------------------------------------------ PSBT bridge

    /**
     * Builds a [SignRequest] for the given PSBT input: computes its BIP-341
     * signature hash, pulls the internal key / merkle root / sighash type from
     * the input, and names the [signers] who will collaborate. The resulting
     * text goes to every signer.
     */
    fun signRequestFromPsbt(
        psbt: Psbt,
        inputIndex: Int,
        signers: List<Int>,
        label: String,
        group: String? = null,
    ): SignRequest {
        val tx = psbt.unsignedTx ?: throw FrostFormatException("PSBT has no transaction")
        require(inputIndex in psbt.inputs.indices) { "input index out of range" }
        val input = psbt.inputs[inputIndex]

        val amounts = ArrayList<Long>()
        val spks = ArrayList<ByteArray>()
        for (i in psbt.inputs.indices) {
            val wu = psbt.inputs[i].witnessUtxo
                ?: throw FrostFormatException("Input $i has no witness utxo (required for taproot signing)")
            // witnessUtxo = uint64 amount LE + varbytes(spk)
            var pos = 0
            var amount = 0L
            for (b in 0 until 8) {
                amount = amount or ((wu[b].toLong() and 0xff) shl (8 * b))
            }
            pos = 8
            val spkLen = wu[pos].toInt() and 0xff
            val spk = wu.copyOfRange(pos + 1, pos + 1 + spkLen)
            amounts.add(amount)
            spks.add(spk)
        }
        val spk = spks[inputIndex]
        require(spk.size == 34 && spk[0] == 0x51.toByte() && spk[1] == 32.toByte()) {
            "Input $inputIndex is not a taproot output"
        }
        val internalKey = input.tapInternalKey
            ?: throw FrostFormatException("Input $inputIndex has no taproot internal key")
        val hashType = input.sigHashType ?: Sighash.SIGHASH_DEFAULT_TAPROOT
        val message = Sighash.bip341SigHash(tx, inputIndex, amounts, spks, hashType)
        return SignRequest(
            label = label,
            group = group,
            message = Hex.encode(message),
            internalKey = Hex.encode(internalKey),
            merkleRoot = input.tapMerkleRoot?.let { Hex.encode(it) },
            tweakedKey = Hex.encode(spk.copyOfRange(2, 34)),
            signers = signers,
            hashType = hashType,
        )
    }

    /**
     * Builds a SCRIPT-PATH FROST signing request: the group key sits in a leaf
     * script (e.g. a timelocked fallback), so the ceremony signs the leaf's
     * BIP-342 signature hash with the untweaked group key. [leafScript] is the
     * tapscript (pk(GROUP) possibly combined with timelocks); [groupPubX] the
     * x-only group key committed inside it.
     */
    fun scriptPathSignRequestFromPsbt(
        psbt: Psbt,
        inputIndex: Int,
        leafScript: ByteArray,
        groupPubX: ByteArray,
        signers: List<Int>,
        label: String,
        group: String? = null,
        hashType: Int = Sighash.SIGHASH_ALL,
    ): SignRequest {
        val tx = psbt.unsignedTx ?: throw FrostFormatException("PSBT has no transaction")
        require(inputIndex in psbt.inputs.indices) { "input index out of range" }
        val amounts = ArrayList<Long>()
        val spks = ArrayList<ByteArray>()
        for (i in psbt.inputs.indices) {
            val wu = psbt.inputs[i].witnessUtxo
                ?: throw FrostFormatException("Input $i has no witness utxo (required for taproot signing)")
            var amount = 0L
            for (b in 0 until 8) {
                amount = amount or ((wu[b].toLong() and 0xff) shl (8 * b))
            }
            val spkLen = wu[8].toInt() and 0xff
            spks.add(wu.copyOfRange(9, 9 + spkLen))
            amounts.add(amount)
        }
        val message = Sighash.bip341ScriptSigHash(tx, inputIndex, amounts, spks, hashType, leafScript)
        return SignRequest(
            label = label,
            group = group,
            message = Hex.encode(message),
            internalKey = Hex.encode(groupPubX),
            merkleRoot = null,
            tweakedKey = Hex.encode(groupPubX),
            signers = signers,
            hashType = hashType,
            scriptPath = ScriptPath(
                leafScript = Hex.encode(leafScript),
                groupKey = Hex.encode(groupPubX),
            ),
        )
    }

    /**
     * Applies a finished script-path FROST signature: the input's witness
     * becomes [signature, leafScript, controlBlock] per BIP-341 script-path
     * spending, and the PSBT input is finalized.
     */
    fun applyScriptPathSignature(
        psbt: Psbt,
        inputIndex: Int,
        signature: ByteArray,
        leafScript: ByteArray,
        controlBlock: ByteArray,
        hashType: Int = Sighash.SIGHASH_ALL,
    ) {
        val input = psbt.inputs[inputIndex]
        val sigItem = if (hashType == Sighash.SIGHASH_DEFAULT_TAPROOT) {
            signature // invalid for script path, but kept verbatim for clarity
        } else {
            signature + byteArrayOf(hashType.toByte())
        }
        input.finalScriptWitness = listOf(sigItem, leafScript, controlBlock)
        psbt.finalizeInput(inputIndex)
    }

    /** Rebuilds the signing session from a request plus every signer's nonce commitments. */
    fun sessionFromRequest(request: SignRequest, nonces: List<NonceMsg>): Frost.SignSession {
        val signers = request.signers
        require(nonces.map { it.participant }.toSet() == signers.toSet()) {
            "Nonce commitments must cover exactly the signing set $signers"
        }
        val internalKey = Hex.decode(request.internalKey)
        return if (request.scriptPath != null) {
            // Script path: no merkle tweak — the challenge key is the x-only
            // group key lifted to even Y, exactly as BIP-342 verifies it.
            val scriptKey = Hex.decode(request.scriptPath.groupKey)
            Frost.SignSession(
                message = Hex.decode(request.message),
                signingIds = signers,
                commitments = nonces.associate {
                    it.participant to (Hex.decode(it.d) to Hex.decode(it.e))
                },
                groupPubX = scriptKey,
                tweakedGroupPub = scriptKey,
                tweak = java.math.BigInteger.ZERO,
            )
        } else {
            val tweak = Taproot.tweakInt(internalKey, request.merkleRoot?.let { Hex.decode(it) })
            Frost.SignSession(
                message = Hex.decode(request.message),
                signingIds = signers,
                commitments = nonces.associate {
                    it.participant to (Hex.decode(it.d) to Hex.decode(it.e))
                },
                groupPubX = internalKey,
                tweakedGroupPub = Hex.decode(request.tweakedKey),
                tweak = tweak,
            )
        }
    }

    /**
     * Applies a finished FROST signature to the PSBT input and finalizes it —
     * the result is an ordinary signed, broadcastable transaction.
     */
    fun applySignature(psbt: Psbt, inputIndex: Int, signature: ByteArray) {
        val input = psbt.inputs[inputIndex]
        val hashType = input.sigHashType ?: Sighash.SIGHASH_DEFAULT_TAPROOT
        input.tapKeySig = if (hashType == Sighash.SIGHASH_DEFAULT_TAPROOT) {
            signature
        } else {
            signature + byteArrayOf(hashType.toByte())
        }
        psbt.finalizeInput(inputIndex)
    }
}
