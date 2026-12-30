package com.bitcoinwallet.core.qr

import com.bitcoinwallet.core.transaction.Transaction
import java.util.Base64

/**
 * Universal animated-QR collector for the scanner: accepts frames in any of
 * the formats this wallet understands and calls back once the full payload is
 * assembled. Frames may arrive in any order and may be re-scanned.
 *
 * Supported frame formats:
 *  - BBQr  (B$HP0500…) — Sparrow, Nunchuk, Coldcard, bbqr.org tools
 *  - UR    (UR:CRYPTO-PSBT/2-9/…) — BlueWallet, Keystone, Sparrow, hardware wallets
 *  - Forest frames (P1/3:…) — this wallet's own format (v1.8 and earlier)
 *  - anything else — a single-QR payload (address, xpub, base64/hex PSBT, …)
 */
object QrIngest {

    enum class PayloadKind { PSBT_B64, TX_HEX, BYTES_B64, TEXT }

    sealed class Result {
        /** More frames needed; [status] is shown on the scan button. */
        data class NeedMore(val status: String) : Result()

        /** The complete payload, as text, in a form downstream parsers accept. */
        data class Done(val payload: String, val kind: PayloadKind) : Result()

        /** Unrecoverable (conflicting frames); the user should start over. */
        data class Invalid(val message: String) : Result()
    }

    private val PSBT_MAGIC = byteArrayOf(0x70, 0x73, 0x62, 0x74, 0xFF.toByte())
    private val P_FRAME = Regex("^P(\\d+)/(\\d+):(.*)$", RegexOption.DOT_MATCHES_ALL)

    class Collector {
        private var bbqrCount: Int? = null
        private val bbqrParts = LinkedHashMap<Int, String>()
        private val bbqrHave = mutableSetOf<Int>()
        private val urDecoder = Ur.Decoder()
        private var urStarted = false
        private val pFrames = HashMap<Int, Pair<Int, String>>()
        private var pTotal = -1

        /** Feed one scanned QR. Idempotent for duplicate frames. */
        fun feed(raw: String): Result {
            val text = raw.trim()
            if (text.isEmpty()) return Result.NeedMore("nothing scanned")

            // ---- UR (case-insensitive)
            if (text.lowercase().startsWith("ur:")) {
                urStarted = true
                val accepted = urDecoder.receivePart(text)
                val done = urDecoder.result
                if (done != null) {
                    return Result.Done(bytesToPayload(done.message), kindOf(done.message))
                }
                if (!accepted) return Result.NeedMore("UR part ignored — wrong type or mis-scanned")
                val expected = urDecoder.expectedPartCount
                val got = urDecoder.processedPartsCount
                return Result.NeedMore(
                    if (expected > 0) "UR: $got part(s) in, needs ~$expected" else "UR part 1 collected…",
                )
            }

            // ---- BBQr (case-insensitive)
            if (text.length >= 8 && text.uppercase().startsWith("B$")) {
                val upper = text.uppercase()
                val d4 = B36.indexOf(upper[4])
                val d5 = B36.indexOf(upper[5])
                val d6 = B36.indexOf(upper[6])
                val d7 = B36.indexOf(upper[7])
                val enc = upper[2]
                if (d4 < 0 || d5 < 0 || d6 < 0 || d7 < 0 || enc !in "H2Z") {
                    return Result.Invalid("not a valid BBQr frame")
                }
                val count = d4 * 36 + d5
                val idx = d6 * 36 + d7
                if (count < 1 || idx < 0 || idx >= count) {
                    return Result.Invalid("not a valid BBQr frame")
                }
                bbqrCount?.let {
                    if (it != count) return Result.Invalid("conflicting BBQr sequences — start over")
                }
                bbqrCount = count
                bbqrParts[idx] = upper
                bbqrHave.add(idx)
                if (bbqrHave.size < count) {
                    return Result.NeedMore("BBQr: ${bbqrHave.size}/$count parts")
                }
                return try {
                    val joined = Bbqr.join(bbqrParts.values.toList())
                    when (joined.fileType) {
                        Bbqr.TYPE_PSBT -> Result.Done(b64(joined.bytes), PayloadKind.PSBT_B64)
                        Bbqr.TYPE_TRANSACTION -> Result.Done(hex(joined.bytes), PayloadKind.TX_HEX)
                        Bbqr.TYPE_UNICODE -> Result.Done(String(joined.bytes, Charsets.UTF_8), PayloadKind.TEXT)
                        else -> Result.Done(b64(joined.bytes), PayloadKind.BYTES_B64)
                    }
                } catch (e: Exception) {
                    Result.Invalid(e.message ?: "BBQr decode failed")
                }
            }

            // ---- legacy Forest P-frames (P1/3:…)
            val m = P_FRAME.matchEntire(text)
            if (m != null) {
                val idx = m.groupValues[1].toIntOrNull() ?: return Result.Invalid("bad frame")
                val total = m.groupValues[2].toIntOrNull() ?: return Result.Invalid("bad frame")
                if (idx < 1 || total < 1 || idx > total) return Result.Invalid("bad frame")
                if (pTotal != -1 && pTotal != total) return Result.Invalid("conflicting frames — start over")
                pTotal = total
                pFrames[idx] = total to m.groupValues[3]
                val have = pFrames.keys.filter { it <= total }.distinct().size
                if (have < total) return Result.NeedMore("$have/$total frames")
                val joined = (1..total).mapNotNull { pFrames[it]?.second }.joinToString("")
                return Result.Done(joined, PayloadKind.TEXT)
            }

            // ---- plain single-QR payload
            return Result.Done(text, PayloadKind.TEXT)
        }

        /** Forget everything collected so far. */
        fun reset() {
            bbqrCount = null
            bbqrParts.clear()
            bbqrHave.clear()
            pFrames.clear()
            pTotal = -1
            urStarted = false
            urDecoder.reset()
        }
    }

    // ---------------------------------------------------------------- helpers

    private const val B36 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append("0123456789abcdef"[b.toInt() ushr 4 and 0xF])
            sb.append("0123456789abcdef"[b.toInt() and 0xF])
        }
        return sb.toString()
    }

    internal fun kindOf(bytes: ByteArray): PayloadKind = when {
        bytes.size > 5 && bytes.copyOfRange(0, 5).contentEquals(PSBT_MAGIC) -> PayloadKind.PSBT_B64
        runCatching { Transaction.parse(bytes) }.isSuccess -> PayloadKind.TX_HEX
        else -> PayloadKind.BYTES_B64
    }

    internal fun bytesToPayload(bytes: ByteArray): String = when (kindOf(bytes)) {
        PayloadKind.TX_HEX -> hex(bytes)
        else -> b64(bytes)
    }
}
