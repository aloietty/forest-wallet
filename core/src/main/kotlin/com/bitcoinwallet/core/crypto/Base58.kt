package com.bitcoinwallet.core.crypto

import java.math.BigInteger

/** Base58 and Base58Check encoding (used for WIF-style extended keys and legacy addresses). */
object Base58 {
    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val ALPHABET_INDEX = ALPHABET.mapIndexed { i, c -> c to i }.toMap()

    fun encode(input: ByteArray): String {
        var zeros = 0
        while (zeros < input.size && input[zeros].toInt() == 0) zeros++
        val value = BigInteger(1, input)
        val sb = StringBuilder()
        var v = value
        val base = BigInteger.valueOf(58)
        while (v.signum() > 0) {
            val rem = v.mod(base)
            sb.append(ALPHABET[rem.toInt()])
            v = v.divide(base)
        }
        repeat(zeros) { sb.append('1') }
        return sb.reverse().toString()
    }

    fun decode(input: String): ByteArray {
        require(input.isNotEmpty()) { "Empty Base58 string" }
        var zeros = 0
        while (zeros < input.length && input[zeros] == '1') zeros++
        val base = BigInteger.valueOf(58)
        var value = BigInteger.ZERO
        for (c in input) {
            val digit = ALPHABET_INDEX[c] ?: throw IllegalArgumentException("Invalid Base58 character: $c")
            value = value.multiply(base).add(BigInteger.valueOf(digit.toLong()))
        }
        val body = if (value.signum() == 0) ByteArray(0) else value.toByteArray().let {
            if (it[0].toInt() == 0) it.copyOfRange(1, it.size) else it
        }
        return ByteArray(zeros) + body
    }
}

object Base58Check {
    fun checksum(payload: ByteArray): ByteArray = Hashes.sha256d(payload).copyOf(4)

    fun encode(payload: ByteArray): String = Base58.encode(payload + checksum(payload))

    fun decode(input: String): ByteArray {
        val raw = Base58.decode(input)
        require(raw.size >= 5) { "Base58Check input too short" }
        val payload = raw.copyOfRange(0, raw.size - 4)
        val checksum = raw.copyOfRange(raw.size - 4, raw.size)
        require(checksum.contentEquals(checksum(payload))) { "Base58Check checksum mismatch" }
        return payload
    }
}
