package com.bitcoinwallet.core.util

import java.io.ByteArrayOutputStream
import java.math.BigInteger

/** Hex encoding/decoding helpers. */
object Hex {
    fun encode(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append("0123456789abcdef"[v ushr 4])
            sb.append("0123456789abcdef"[v and 0x0f])
        }
        return sb.toString()
    }

    fun decode(hex: String): ByteArray {
        val h = hex.trim().replace(" ", "").replace("\n", "").replace("\r", "")
        require(h.length % 2 == 0) { "Hex string must have even length" }
        val out = ByteArray(h.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(h[i * 2], 16)
            val lo = Character.digit(h[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Invalid hex character in input" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}

/** Little helpers for byte manipulation used across the library. */
object Bytes {
    fun concat(vararg arrays: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (a in arrays) out.write(a, 0, a.size)
        return out.toByteArray()
    }

    fun uint32LE(value: Long): ByteArray = byteArrayOf(
        (value and 0xff).toByte(),
        ((value ushr 8) and 0xff).toByte(),
        ((value ushr 16) and 0xff).toByte(),
        ((value ushr 24) and 0xff).toByte(),
    )

    fun uint64LE(value: Long): ByteArray {
        val out = ByteArray(8)
        for (i in 0 until 8) out[i] = ((value ushr (8 * i)) and 0xff).toByte()
        return out
    }

    fun uint32BE(value: Long): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xff).toByte(),
        ((value ushr 16) and 0xff).toByte(),
        ((value ushr 8) and 0xff).toByte(),
        (value and 0xff).toByte(),
    )

    fun readUint32BE(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xff) shl 24) or
            ((bytes[offset + 1].toLong() and 0xff) shl 16) or
            ((bytes[offset + 2].toLong() and 0xff) shl 8) or
            (bytes[offset + 3].toLong() and 0xff)

    fun readUint32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)

    fun readUint64LE(bytes: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (bytes[offset + i].toLong() and 0xff)
        return v
    }

    /** Encodes a variable-length integer (CompactSize) as used in Bitcoin. */
    fun varint(value: Long): ByteArray = when {
        value < 0 -> throw IllegalArgumentException("varint cannot be negative")
        value < 0xfd -> byteArrayOf(value.toByte())
        value <= 0xffff -> byteArrayOf(0xfd.toByte()) + uint32LE(value).copyOf(2)
        value <= 0xffffffffL -> byteArrayOf(0xfe.toByte()) + uint32LE(value)
        else -> byteArrayOf(0xff.toByte()) + uint64LE(value)
    }

    /** Length of the varint that would encode [value]. */
    fun varintSize(value: Long): Int = when {
        value < 0xfd -> 1
        value <= 0xffff -> 3
        value <= 0xffffffffL -> 5
        else -> 9
    }

    /** Returns [value, newOffset] for the varint starting at [offset]. */
    fun readVarint(bytes: ByteArray, offset: Int): Pair<Long, Int> {
        val first = bytes[offset].toInt() and 0xff
        return when {
            first < 0xfd -> Pair(first.toLong(), offset + 1)
            first == 0xfd -> Pair(
                (bytes[offset + 1].toLong() and 0xff) or ((bytes[offset + 2].toLong() and 0xff) shl 8),
                offset + 3,
            )
            first == 0xfe -> Pair(Bytes.readUint32LE(bytes, offset + 1), offset + 5)
            else -> Pair(Bytes.readUint64LE(bytes, offset + 1), offset + 9)
        }
    }

    /** varint-prefixed payload. */
    fun varbytes(payload: ByteArray): ByteArray = varint(payload.size.toLong()) + payload

    /** Reversed copy (txid display order <-> serialization order). */
    fun reversed(bytes: ByteArray): ByteArray = bytes.reversedArray()

    /** Converts a BigInteger to a big-endian byte array of exactly [length] (left padded). */
    fun bigIntToBytes(value: BigInteger, length: Int): ByteArray {
        var raw = value.toByteArray()
        if (raw.size == length) return raw
        // Strip the leading sign byte BigInteger may add for values with the high bit set.
        if (raw.size == length + 1 && raw[0].toInt() == 0) raw = raw.copyOfRange(1, raw.size)
        require(raw.size <= length) { "BigInteger too large for $length bytes" }
        val out = ByteArray(length)
        System.arraycopy(raw, 0, out, length - raw.size, raw.size)
        return out
    }
}
