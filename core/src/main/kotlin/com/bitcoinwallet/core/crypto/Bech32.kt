package com.bitcoinwallet.core.crypto

/**
 * Bech32 / Bech32m (BIP-173 / BIP-350) and SegWit address encoding/decoding.
 */
object Bech32 {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val CHARSET_REV = CHARSET.mapIndexed { i, c -> c to i }.toMap()
    private val GEN = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    const val BECH32_CONST = 1
    const val BECH32M_CONST = 0x2bc830a3

    data class SegwitAddress(val hrp: String, val witnessVersion: Int, val program: ByteArray)

    private fun polymod(values: IntArray): Int {
        var chk = 1
        for (v in values) {
            val top = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor v
            for (i in 0..4) {
                if ((top ushr i) and 1 == 1) chk = chk xor GEN[i]
            }
        }
        return chk
    }

    private fun hrpExpand(hrp: String): IntArray {
        val out = IntArray(hrp.length * 2 + 1)
        for (i in hrp.indices) {
            out[i] = hrp[i].code ushr 5
            out[i + hrp.length + 1] = hrp[i].code and 31
        }
        return out
    }

    /** Returns the checksum constant the data verifies with, or null if invalid. */
    private fun verifyChecksum(hrp: String, data: IntArray): Int? {
        val check = polymod(hrpExpand(hrp) + data)
        return when (check) {
            BECH32_CONST -> BECH32_CONST
            BECH32M_CONST -> BECH32M_CONST
            else -> null
        }
    }

    private fun createChecksum(hrp: String, data: IntArray, const: Int): IntArray {
        val values = hrpExpand(hrp) + data + IntArray(6)
        val mod = polymod(values) xor const
        return IntArray(6) { i -> (mod ushr (5 * (5 - i))) and 31 }
    }

    private fun charsetEncode(data: IntArray): String = StringBuilder(data.size).apply {
        for (v in data) append(CHARSET[v])
    }.toString()

    private fun charsetDecode(chars: String): IntArray? {
        val out = IntArray(chars.length)
        for (i in chars.indices) {
            val v = CHARSET_REV[chars[i]] ?: return null
            out[i] = v
        }
        return out
    }

    /** Generic bech32 encode (hrp + 5-bit data + checksum). */
    fun encode(hrp: String, data: IntArray, const: Int): String {
        require(hrp == hrp.lowercase()) { "hrp must be lowercase" }
        val combined = data + createChecksum(hrp, data, const)
        return hrp + "1" + charsetEncode(combined)
    }

    /** Generic bech32 decode. Returns hrp and 5-bit data (checksum-stripped) or null. */
    fun decode(encoded: String): Pair<String, IntArray>? {
        if (encoded.isEmpty() || encoded.length > 90) return null
        if (encoded.any { it.code < 33 || it.code > 126 }) return null
        val isLower = encoded == encoded.lowercase()
        val isUpper = encoded == encoded.uppercase()
        if (!isLower && !isUpper) return null
        val lowered = encoded.lowercase()
        val sep = lowered.lastIndexOf('1')
        if (sep < 1 || sep + 7 > lowered.length) return null
        val hrp = lowered.substring(0, sep)
        val data = charsetDecode(lowered.substring(sep + 1)) ?: return null
        val const = verifyChecksum(hrp, data) ?: return null
        // data includes 6 checksum chars
        return Pair(hrp, data.copyOfRange(0, data.size - 6))
    }

    /** Converts between bit groups (e.g. 8->5 for encoding, 5->8 for decoding). */
    fun convertBits(data: IntArray, fromBits: Int, toBits: Int, pad: Boolean): IntArray {
        var acc = 0
        var bits = 0
        val out = ArrayList<Int>()
        val maxv = (1 shl toBits) - 1
        for (value in data) {
            require(value in 0 until (1 shl fromBits)) { "Invalid value for $fromBits-bit group" }
            acc = (acc shl fromBits) or value
            bits += fromBits
            while (bits >= toBits) {
                bits -= toBits
                out.add((acc ushr bits) and maxv)
            }
        }
        if (pad) {
            if (bits > 0) out.add((acc shl (toBits - bits)) and maxv)
        } else {
            require(bits < fromBits) { "Illegal zero padding" }
            require(((acc shl (toBits - bits)) and maxv) == 0) { "Non-zero padding" }
        }
        return out.toIntArray()
    }

    /** Encodes a segwit address (BIP-173 for v0, BIP-350 for v1+). */
    fun segwitEncode(hrp: String, witnessVersion: Int, program: ByteArray): String {
        val const = if (witnessVersion == 0) BECH32_CONST else BECH32M_CONST
        val data = intArrayOf(witnessVersion) + convertBits(program.map { it.toInt() and 0xff }.toIntArray(), 8, 5, true)
        return encode(hrp, data, const)
    }

    private val KNOWN_HRPS = setOf("bc", "tb", "bcrt")

    /** Decodes and fully validates a segwit address. */
    fun segwitDecode(address: String): SegwitAddress? {
        val decoded = decode(address) ?: return null
        val (hrp, data) = decoded
        if (hrp !in KNOWN_HRPS) return null
        if (data.isEmpty()) return null
        val version = data[0]
        if (version > 16) return null
        val program = try {
            convertBits(data.copyOfRange(1, data.size), 5, 8, false)
        } catch (e: IllegalArgumentException) {
            return null
        }
        when {
            version == 0 && program.size != 20 && program.size != 32 -> return null
            version == 0 && program.size == 32 -> { /* P2WSH */ }
            version != 0 && (program.size < 2 || program.size > 40) -> return null
        }
        // Re-verify the right checksum variant was used (decode() returns data for either).
        val expectedConst = if (version == 0) BECH32_CONST else BECH32M_CONST
        val chars = address.lowercase().substring(address.lowercase().lastIndexOf('1') + 1)
        val fullData = charsetDecode(chars) ?: return null
        if (verifyChecksum(hrp, fullData) != expectedConst) return null
        return SegwitAddress(hrp, version, program.map { it.toByte() }.toByteArray())
    }
}
