package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Bip39
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Bip39Test {

    @Test
    fun `official vector 0 - entropy to mnemonic`() {
        val words = Bip39.entropyToMnemonic(Hex.decode(Vectors.BIP39_V0_ENTROPY))
        assertEquals(Vectors.BIP39_V0_MNEMONIC.split(" "), words)
    }

    @Test
    fun `official vector 0 - seed derivation with passphrase TREZOR`() {
        val seed = Bip39.toSeed(Vectors.BIP39_V0_MNEMONIC.split(" "), "TREZOR")
        assertEquals(Vectors.BIP39_V0_SEED, Hex.encode(seed))
    }

    @Test
    fun `official vector 0 - master xprv from seed`() {
        val seed = Bip39.toSeed(Vectors.BIP39_V0_MNEMONIC.split(" "), "TREZOR")
        val master = ExtendedKey.fromSeed(seed)
        assertEquals(Vectors.BIP39_V0_XPRV, master.serializeXprv(NetworkType.MAINNET.xprvVersion))
    }

    @Test
    fun `official vector 1 - mnemonic to entropy`() {
        val entropy = Bip39.mnemonicToEntropy(Vectors.BIP39_V1_MNEMONIC.split(" "))
        assertEquals(Vectors.BIP39_V1_ENTROPY, Hex.encode(entropy))
        val words = Bip39.entropyToMnemonic(entropy)
        assertEquals(Vectors.BIP39_V1_MNEMONIC.split(" "), words)
    }

    @Test
    fun `seed is empty passphrase by default and passphrase changes seed`() {
        val words = Vectors.BIP39_V1_MNEMONIC.split(" ")
        val noPass = Bip39.toSeed(words)
        val withPass = Bip39.toSeed(words, "secret")
        assertTrue(!noPass.contentEquals(withPass))
        assertEquals(64, noPass.size)
    }

    @Test
    fun `every word count 12 15 18 21 24 round-trips`() {
        // deterministic entropy of each legal size: 16/20/24/28/32 bytes
        for (entropyLen in intArrayOf(16, 20, 24, 28, 32)) {
            val entropy = ByteArray(entropyLen) { (it * 7 + 3).toByte() }
            val words = Bip39.entropyToMnemonic(entropy)
            assertEquals(entropyLen * 3 / 4, words.size) // 16→12, 20→15, 24→18, 28→21, 32→24
            Bip39.validate(words) // word membership + checksum
            val back = Bip39.mnemonicToEntropy(words)
            assertEquals(Hex.encode(entropy), Hex.encode(back))
            // and the seed derivation accepts it
            assertEquals(64, Bip39.toSeed(words).size)
        }
    }

    @Test
    fun `checksum mutation is rejected`() {
        val words = Vectors.BIP39_V0_MNEMONIC.split(" ").toMutableList()
        words[0] = "zoo"
        assertThrows(IllegalArgumentException::class.java) { Bip39.validate(words) }
    }

    @Test
    fun `unknown word is rejected`() {
        val words = Vectors.BIP39_V0_MNEMONIC.split(" ").toMutableList()
        words[1] = "notaword"
        assertThrows(IllegalArgumentException::class.java) { Bip39.validate(words) }
    }

    @Test
    fun `wrong word count is rejected`() {
        val words = Vectors.BIP39_V0_MNEMONIC.split(" ").drop(1)
        assertThrows(IllegalArgumentException::class.java) { Bip39.validate(words) }
    }

    @Test
    fun `generation produces valid mnemonics of the right length`() {
        assertEquals(12, Bip39.generate(128).size)
        assertEquals(24, Bip39.generate(256).size)
        val words = Bip39.generate(128)
        Bip39.validate(words)
    }

    @Test
    fun `normalizeAndSplit handles messy input`() {
        val words = Bip39.normalizeAndSplit("  ABANDON   abandon\nabandon\t")
        assertEquals(listOf("abandon", "abandon", "abandon"), words)
    }
}
