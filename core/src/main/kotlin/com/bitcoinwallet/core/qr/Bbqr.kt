package com.bitcoinwallet.core.qr

import java.util.zip.Inflater

/**
 * BBQr — "Better Bitcoin QR" (Coinkite, public domain spec).
 *
 * Splits binary data (PSBTs, transactions) into a series of QR-friendly text
 * frames that any BBQr-compatible wallet (Sparrow, Nunchuk, Coldcard, …) can
 * scan, and joins scanned frames back into bytes — in any order.
 *
 * Frame format (8-char header + data):
 * ```
 * B$          fixed magic
 * 2           encoding: H = hex, 2 = base32 (RFC 4648, no padding), Z = raw-deflate + base32
 * P           file type: P = PSBT, T = transaction, U = unicode text, B = binary, …
 * 05          total number of QR codes, two base36 digits (01..ZZ)
 * 00          index of this QR, two base36 digits, 0-based
 * <DATA>      encoded bytes, uppercase alnum only
 * ```
 */
object Bbqr {

    const val TYPE_PSBT = 'P'
    const val TYPE_TRANSACTION = 'T'
    const val TYPE_UNICODE = 'U'
    const val TYPE_BINARY = 'B'

    /** Uppercase alnum characters per QR (version ~20-22, ECC L). Kept a multiple of 8 so base32 parts decode independently. */
    private const val CHARS_PER_QR = 992

    class BbqrException(message: String) : Exception(message)

    data class Joined(val encoding: Char, val fileType: Char, val bytes: ByteArray)

    /** True when [text] looks like a single BBQr frame. */
    fun isBbqr(text: String): Boolean {
        val t = text.trim()
        return t.length >= 8 && (t.startsWith("B$", ignoreCase = true) || t.startsWith("b$", ignoreCase = true))
    }

    /**
     * Splits [data] into BBQr frames using base32 (encoding '2', no padding).
     * Returns a single frame when the data is small enough.
     */
    fun split(data: ByteArray, fileType: Char = TYPE_PSBT): List<String> {
        require(data.isNotEmpty()) { "nothing to encode" }
        val encoded = base32Encode(data)
        // 5 bytes -> 8 chars, so keep every non-final chunk a multiple of 8 chars
        val perPart = ((CHARS_PER_QR) / 8) * 8
        if (encoded.length <= perPart) {
            return listOf(frame('2', fileType, 1, 0, encoded))
        }
        val chunks = encoded.chunked(perPart)
        return chunks.mapIndexed { i, chunk ->
            frame('2', fileType, chunks.size, i, chunk)
        }
    }

    private fun frame(encoding: Char, fileType: Char, count: Int, index: Int, data: String): String {
        require(count in 1..1295) { "too many parts" }
        require(index in 0 until count)
        return "B$" + encoding + fileType + base36(count) + base36(index) + data
    }

    /**
     * Joins scanned frames (any order, duplicates tolerated if identical).
     * @throws BbqrException on conflicting headers, missing parts or bad data.
     */
    fun join(parts: List<String>): Joined {
        val cleaned = parts.map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) throw BbqrException("no BBQr frames")
        if (cleaned.any { it.length < 8 || !it.startsWith("B$") }) {
            throw BbqrException("not a BBQr frame")
        }
        val prefix = cleaned.map { it.substring(0, 6) }.distinct()
        if (prefix.size != 1) {
            throw BbqrException("conflicting BBQr headers (mixed files?)")
        }
        val hdr = prefix[0]
        val encoding = hdr[2]
        val fileType = hdr[3]
        val numParts = parseBase36(hdr.substring(4, 6))
        if (numParts < 1) throw BbqrException("BBQr header says zero parts")
        if (encoding != 'H' && encoding != '2' && encoding != 'Z') {
            throw BbqrException("unsupported BBQr encoding '$encoding'")
        }
        if (numParts != cleaned.size && cleaned.size < numParts) {
            throw BbqrException("missing BBQr parts: got ${cleaned.size} of $numParts")
        }
        val byIndex = HashMap<Int, String>()
        for (p in cleaned) {
            val idx = parseBase36(p.substring(6, 8))
            if (idx >= numParts) throw BbqrException("BBQr part index $idx out of range")
            val data = p.substring(8)
            val existing = byIndex[idx]
            if (existing != null && existing != data) {
                throw BbqrException("duplicate BBQr part $idx with different content")
            }
            byIndex[idx] = data
        }
        val missing = (0 until numParts).filter { it !in byIndex }
        if (missing.isNotEmpty()) {
            throw BbqrException("missing BBQr parts: ${missing.joinToString(", ")}")
        }
        val ordered = (0 until numParts).map { byIndex.getValue(it) }
        val raw = when (encoding) {
            'H' -> {
                val hex = ordered.joinToString("")
                if (hex.length % 2 != 0) throw BbqrException("odd hex length")
                hex.decodeHex()
            }
            else -> {
                val out = ByteArray(ordered.sumOf { partBytes(it) })
                var off = 0
                for (p in ordered) {
                    val b = base32Decode(p)
                    System.arraycopy(b, 0, out, off, b.size)
                    off += b.size
                }
                if (encoding == 'Z') rawInflate(out) else out
            }
        }
        return Joined(encoding, fileType, raw)
    }

    private fun partBytes(base32: String): Int = base32Decode(base32).size

    // ------------------------------------------------------------ base36

    private const val B36 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"

    private fun base36(n: Int): String {
        require(n in 0..1295) { "base36 out of range: $n" }
        return "${B36[n / 36]}${B36[n % 36]}"
    }

    private fun parseBase36(s: String): Int {
        require(s.length == 2) { "bad base36 field" }
        var v = 0
        for (c in s) {
            val d = B36.indexOf(c)
            require(d >= 0) { "bad base36 digit '$c'" }
            v = v * 36 + d
        }
        return v
    }

    // ------------------------------------------------------------ hex

    private fun String.decodeHex(): ByteArray {
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            val hi = Character.digit(this[i * 2], 16)
            val lo = Character.digit(this[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "bad hex" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    // ------------------------------------------------------------ base32 (RFC 4648, unpadded)

    private const val B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun base32Encode(data: ByteArray): String {
        val sb = StringBuilder((data.size * 8 + 4) / 5)
        var buffer = 0
        var bits = 0
        for (byte in data) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                sb.append(B32[(buffer shr (bits - 5)) and 0x1F])
                bits -= 5
            }
        }
        if (bits > 0) sb.append(B32[(buffer shl (5 - bits)) and 0x1F])
        return sb.toString()
    }

    fun base32Decode(text: String): ByteArray {
        val t = text.uppercase().filter { it != '=' }
        if (t.any { B32.indexOf(it) < 0 }) throw BbqrException("bad base32 character")
        // bits available; a multiple of 5 leftover bits is fine, dangling 1-4 bits is padding noise
        val fullBytes = t.length * 5 / 8
        val out = ByteArray(fullBytes)
        var buffer = 0
        var bits = 0
        var idx = 0
        for (c in t) {
            buffer = (buffer shl 5) or B32.indexOf(c)
            bits += 5
            if (bits >= 8 && idx < fullBytes) {
                out[idx++] = ((buffer shr (bits - 8)) and 0xFF).toByte()
                bits -= 8
            }
        }
        return out
    }

    // ------------------------------------------------------------ raw deflate (wbits = 10, no zlib header)

    private fun rawInflate(data: ByteArray): ByteArray {
        val inflater = Inflater(true)
        inflater.setInput(data)
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        try {
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0 && inflater.needsInput()) break
                out.write(buf, 0, n)
            }
        } catch (e: Exception) {
            throw BbqrException("BBQr zlib data is corrupt")
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }
}
