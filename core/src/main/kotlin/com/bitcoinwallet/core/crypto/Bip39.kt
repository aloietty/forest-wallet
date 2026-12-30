package com.bitcoinwallet.core.crypto

import java.security.SecureRandom
import java.text.Normalizer

/**
 * BIP-39 mnemonic sentences: generation, validation and seed derivation.
 */
object Bip39 {
    val ENGLISH: List<String> = Bip39Words.WORDS
    private val WORD_INDEX: Map<String, Int> = ENGLISH.mapIndexed { i, w -> w to i }.toMap()

    private val VALID_WORD_COUNTS = setOf(12, 15, 18, 21, 24)

    /** Generates a fresh mnemonic. [strengthBits] = 128/160/192/224/256 bits → 12/15/18/21/24 words. */
    fun generate(strengthBits: Int = 128, random: SecureRandom = SecureRandom()): List<String> {
        require(strengthBits % 32 == 0 && strengthBits in 128..256) { "Invalid entropy strength" }
        val entropy = ByteArray(strengthBits / 8)
        random.nextBytes(entropy)
        return entropyToMnemonic(entropy)
    }

    fun entropyToMnemonic(entropy: ByteArray): List<String> {
        require(entropy.size in intArrayOf(16, 20, 24, 28, 32)) { "Invalid entropy length" }
        val checksumBits = entropy.size * 8 / 32
        val bits = StringBuilder()
        for (b in entropy) bits.append(Integer.toBinaryString((b.toInt() and 0xff) or 0x100).substring(1))
        val hash = Hashes.sha256(entropy)
        val hashBits = Integer.toBinaryString((hash[0].toInt() and 0xff) or 0x100).substring(1)
        // max checksum bits is 8 (for 32-byte entropy), so the first hash byte always suffices
        bits.append(hashBits.substring(0, checksumBits))
        return bits.toString().chunked(11).map { ENGLISH[Integer.parseInt(it, 2)] }
    }

    /** Splits and normalizes free-form user input into a word list. */
    fun normalizeAndSplit(input: String): List<String> =
        Normalizer.normalize(input.trim().lowercase(), Normalizer.Form.NFKD)
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }

    /** Validates word membership, length and checksum. Throws [IllegalArgumentException]. */
    fun validate(words: List<String>) {
        require(words.size in VALID_WORD_COUNTS) {
            "Mnemonic must have 12, 15, 18, 21 or 24 words (got ${words.size})"
        }
        mnemonicToEntropy(words)
    }

    fun isValid(words: List<String>): Boolean = try {
        validate(words)
        true
    } catch (e: IllegalArgumentException) {
        false
    }

    /** Returns the entropy bytes, verifying the checksum. Throws on any invalidity. */
    fun mnemonicToEntropy(words: List<String>): ByteArray {
        require(words.size in VALID_WORD_COUNTS) { "Invalid mnemonic length: ${words.size}" }
        val bits = StringBuilder()
        for (w in words) {
            val idx = WORD_INDEX[w.lowercase()]
                ?: throw IllegalArgumentException("Unknown word in mnemonic: \"$w\"")
            bits.append(Integer.toBinaryString(idx or 0x800).substring(1))
        }
        val totalBits = bits.length
        val entropyBits = totalBits / 33 * 32
        val checksumBits = totalBits - entropyBits
        val entropy = ByteArray(entropyBits / 8)
        for (i in entropy.indices) {
            entropy[i] = Integer.parseInt(bits.substring(i * 8, i * 8 + 8), 2).toByte()
        }
        val expected = Hashes.sha256(entropy)
        val expectedBits = Integer.toBinaryString((expected[0].toInt() and 0xff) or 0x100).substring(1)
            .substring(0, checksumBits)
        val actualBits = bits.substring(entropyBits)
        require(actualBits == expectedBits) { "Mnemonic checksum is invalid" }
        return entropy
    }

    /** BIP-39 seed: PBKDF2-HMAC-SHA512(mnemonic, "mnemonic"+passphrase, 2048). */
    fun toSeed(words: List<String>, passphrase: String = ""): ByteArray {
        val sentence = Normalizer.normalize(words.joinToString(" "), Normalizer.Form.NFKD)
        val salt = "mnemonic" + Normalizer.normalize(passphrase, Normalizer.Form.NFKD)
        return Hashes.pbkdf2HmacSha512(
            sentence.toByteArray(Charsets.UTF_8),
            salt.toByteArray(Charsets.UTF_8),
            2048,
            64,
        )
    }
}
