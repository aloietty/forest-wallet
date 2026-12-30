package com.bitcoinwallet.core.qr

import com.bitcoinwallet.core.qr.Fountain.Cbor
import com.bitcoinwallet.core.qr.Fountain.Encoder as FountainEncoder
import com.bitcoinwallet.core.qr.Fountain.Part

/**
 * Uniform Resources (BC-UR 1.0 / BCR-2020-005) — the animated-QR format used
 * by BlueWallet, Sparrow, Keystone, Nunchuk and most hardware wallets.
 *
 * Wire format (case-insensitive, emitted uppercase for QR density):
 * ```
 * UR:BYTES/BODY                          single part
 * UR:CRYPTO-PSBT/3-9/BODY                part 3 of 9
 * ```
 * BODY is bytewords-minimal over the CBOR of the payload; for multi-part URs
 * the CBOR is the fountain part [seqNum, seqLen, messageLen, checksum, data].
 */
object Ur {

    const val TYPE_BYTES = "bytes"
    const val TYPE_CRYPTO_PSBT = "crypto-psbt"

    class UrException(message: String) : Exception(message)

    private val SEQUENCE = Regex("^(\\d+)-(\\d+)$")

    fun isUrType(type: String): Boolean =
        type.isNotEmpty() && type.all { (it in 'a'..'z') || (it in '0'..'9') || it == '-' }

    /** True when [text] looks like a UR string (any type, single or multi-part). */
    fun isUr(text: String): Boolean = text.trim().lowercase().startsWith("ur:")

    /**
     * Encodes [message] as a UR of [type]. Returns a single "UR:..." string
     * when small enough, else an endless stream of fountain parts.
     */
    class Encoder(
        message: ByteArray,
        val type: String,
        maxFragmentLen: Int = 400,
        minFragmentLen: Int = 10,
        firstSeqNum: Long = 0,
    ) {
        private val payloadCbor: ByteArray = Cbor.encodeBytes(message)
        private val fountain = FountainEncoder(payloadCbor, maxFragmentLen, minFragmentLen, firstSeqNum)

        init {
            if (!isUrType(type)) throw UrException("invalid UR type '$type'")
        }

        val seqLen: Int get() = fountain.seqLen
        fun isSinglePart(): Boolean = fountain.isSinglePart()

        /** The next animated-QR frame. Parts 1..seqLen are the pure fragments, then mixed parts forever. */
        fun nextPart(): String {
            if (fountain.isSinglePart()) {
                fountain.nextPart() // keep reference-compatible part sequencing
                return "UR:" + type.uppercase() + "/" + Bytewords.encodeMinimal(payloadCbor)
            }
            val part = fountain.nextPart()
            val body = Bytewords.encodeMinimal(part.cborBytes)
            return "UR:" + type.uppercase() + "/" + part.seqNum + "-" + part.seqLen + "/" + body
        }
    }

    /**
     * Incremental decoder: feed each scanned "UR:..." string; when enough parts
     * have been collected the message bytes become available in [result].
     */
    class Decoder {
        private val fountain = Fountain.Decoder()
        private var expectedType: String? = null

        data class Result(val type: String, val message: ByteArray)

        var result: Result? = null
            private set

        val expectedPartCount: Int get() = fountain.expectedPartCount
        val processedPartsCount: Int get() = fountain.processedPartsCount

        /** Forget everything and start a fresh UR. */
        fun reset() {
            fountain.reset()
            expectedType = null
            result = null
        }

        /** @return true when the part was accepted (possibly completing the UR). */
        fun receivePart(text: String): Boolean {
            if (result != null) return false
            val parsed = try {
                parse(text)
            } catch (e: UrException) {
                return false
            }
            val type = parsed.type
            if (!isUrType(type)) return false
            val expected = expectedType
            if (expected == null) expectedType = type else if (expected != type) return false

            return try {
                if (parsed.components.size == 1) {
                    val message = unwrapPayload(Bytewords.decodeMinimal(parsed.components[0]))
                    result = Result(type, message)
                    true
                } else if (parsed.components.size == 2) {
                    val m = SEQUENCE.matchEntire(parsed.components[0]) ?: return false
                    val seqNum = m.groupValues[1].toIntOrNull() ?: return false
                    val seqLen = m.groupValues[2].toIntOrNull() ?: return false
                    val cbor = Bytewords.decodeMinimal(parsed.components[1])
                    val part = Part.fromCborBytes(cbor)
                    if (seqNum.toLong() != part.seqNum || seqLen != part.seqLen) return false
                    if (!fountain.receivePart(part)) return false
                    val fr = fountain.result
                    if (fr != null && fr.error == null) {
                        result = Result(type, unwrapPayload(fr.data))
                    }
                    true
                } else {
                    false
                }
            } catch (e: Exception) {
                false
            }
        }

        /** Pulls the byte string out of the payload CBOR (plain or tag-37 wrapped). */
        private fun unwrapPayload(cbor: ByteArray): ByteArray {
            val item = Cbor.Reader(cbor).readItem() ?: throw UrException("bad UR payload CBOR")
            val target = if (item is Cbor.Item.Tagged) item.inner else item
            if (target !is Cbor.Item.Bytes) throw UrException("UR payload is not a byte string")
            return target.value
        }
    }

    private data class Parsed(val type: String, val components: List<String>)

    private fun parse(text: String): Parsed {
        val lower = text.trim().lowercase()
        if (!lower.startsWith("ur:")) throw UrException("not a UR")
        val components = lower.substring(3).split("/")
        if (components.size <= 1) throw UrException("UR path too short")
        val type = components[0]
        if (!isUrType(type)) throw UrException("invalid UR type '$type'")
        return Parsed(type, components.subList(1, components.size))
    }

    /** Decodes a complete single-part UR string in one call (e.g. from a file). */
    fun decodeSingle(text: String): Decoder.Result {
        val decoder = Decoder()
        if (!decoder.receivePart(text) || decoder.result == null) {
            throw UrException("could not decode UR")
        }
        return decoder.result!!
    }
}
