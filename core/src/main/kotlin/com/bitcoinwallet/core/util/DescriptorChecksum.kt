package com.bitcoinwallet.core.util

/**
 * BIP-380 descriptor checksum: an 8-character bech32-style error-detecting
 * code appended after '#'. Optional on parse, emitted on export so other
 * wallets (Bitcoin Core, Sparrow) accept our descriptors as-is.
 */
object DescriptorChecksum {

    // Exactly 95 characters, in three groups; the trailing characters are
    // ` # " \ and a space. Verified against the BIP-380 test vectors.
    private const val INPUT_CHARSET =
        "0123456789()[],'/*abcdefgh@:\$%{}IJKLMNOPQRSTUVWXYZ&+-.;<=>?!^_|~ijklmnopqrstuvwxyzABCDEFGH`#\"\\ "
    private const val CHECKSUM_CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val GENERATOR = longArrayOf(
        0xf5dee51989L, 0xa9fdca3312L, 0x1bab10e32dL, 0x3706b1677aL, 0x644d626ffdL,
    )

    init {
        require(INPUT_CHARSET.length == 95) { "INPUT_CHARSET must be 95 characters" }
        require(CHECKSUM_CHARSET.length == 32) { "CHECKSUM_CHARSET must be 32 characters" }
    }

    private fun polymod(symbols: LongArray): Long {
        var chk = 1L
        for (value in symbols) {
            val top = chk ushr 35
            chk = ((chk and 0x7ffffffffL) shl 5) xor value
            for (i in 0..4) {
                if ((top ushr i) and 1L != 0L) chk = chk xor GENERATOR[i]
            }
        }
        return chk
    }

    private fun expand(s: String): LongArray {
        val symbols = ArrayList<Long>()
        var groups = ArrayList<Int>()
        for (c in s) {
            val v = INPUT_CHARSET.indexOf(c)
            if (v < 0) throw IllegalArgumentException("Character '$c' is not allowed in descriptors")
            symbols.add((v and 31).toLong())
            groups.add(v shr 5)
            if (groups.size == 3) {
                symbols.add((groups[0] * 9 + groups[1] * 3 + groups[2]).toLong())
                groups = ArrayList()
            }
        }
        when (groups.size) {
            1 -> symbols.add(groups[0].toLong())
            2 -> symbols.add((groups[0] * 3 + groups[1]).toLong())
        }
        return symbols.toLongArray()
    }

    /** Appends a valid checksum: `desc` → `desc#checksum`. */
    fun add(descriptor: String): String {
        val symbols = expand(descriptor) + LongArray(8)
        val checksum = polymod(symbols) xor 1L
        val tail = StringBuilder()
        for (i in 0 until 8) {
            tail.append(CHECKSUM_CHARSET[((checksum ushr (5 * (7 - i))) and 31).toInt()])
        }
        return "$descriptor#$tail"
    }

    /**
     * True when [descriptorWithChecksum] ends in a syntactically valid and
     * matching '#checksum'. Descriptors without a '#' are rejected (false).
     */
    fun verify(descriptorWithChecksum: String): Boolean {
        if (descriptorWithChecksum.length < 10) return false
        if (descriptorWithChecksum[descriptorWithChecksum.length - 9] != '#') return false
        val checksumPart = descriptorWithChecksum.substring(descriptorWithChecksum.length - 8)
        if (checksumPart.any { CHECKSUM_CHARSET.indexOf(it) < 0 }) return false
        val symbols = expand(descriptorWithChecksum.substring(0, descriptorWithChecksum.length - 9)) +
            checksumPart.map { CHECKSUM_CHARSET.indexOf(it).toLong() }.toLongArray()
        return polymod(symbols) == 1L
    }

    /**
     * Strips a checksum if present, verifying it when it is. Returns the bare
     * descriptor. Throws on a malformed or wrong checksum.
     */
    fun strip(descriptor: String): String {
        if ('#' !in descriptor) return descriptor
        require(verify(descriptor)) { "Bad descriptor checksum" }
        return descriptor.substring(0, descriptor.length - 9)
    }
}
