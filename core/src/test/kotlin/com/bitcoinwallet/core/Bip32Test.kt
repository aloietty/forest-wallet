package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.wallet.SingleSigAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Bip32Test {

    private val xprvVer = NetworkType.MAINNET.xprvVersion
    private val xpubVer = NetworkType.MAINNET.xpubVersion

    @Test
    fun `BIP32 vector 1 - all chains, private and public serialization`() {
        val master = ExtendedKey.fromSeed(Hex.decode(Vectors.BIP32_V1_SEED))
        for ((path, expectedXpub, expectedXprv) in Vectors.BIP32_V1) {
            val derived = master.derivePath(path)
            assertEquals("xprv mismatch at $path", expectedXprv, derived.serializeXprv(xprvVer))
            assertEquals("xpub mismatch at $path", expectedXpub, derived.serializeXpub(xpubVer))
        }
    }

    @Test
    fun `BIP32 vector 1 - public (neutered) derivation from xpub`() {
        val master = ExtendedKey.fromSeed(Hex.decode(Vectors.BIP32_V1_SEED))
        // m/0'/1/2' as xpub -> derive child 2 publicly; must match vector xpub of m/0'/1/2'/2
        val parentXpub = master.derivePath("m/0'/1/2'").serializeXpub(xpubVer)
        val parsed = ExtendedKey.parse(parentXpub)
        assertTrue(!parsed.isPrivate)
        val child = parsed.key.deriveChild(2, false)
        val (_, expectedXpub, _) = Vectors.BIP32_V1.first { it.first == "m/0'/1/2'/2" }
        assertEquals(expectedXpub, child.serializeXpub(xpubVer))
    }

    @Test
    fun `parse and re-serialize round trips all vector keys`() {
        for ((path, expectedXpub, expectedXprv) in Vectors.BIP32_V1) {
            assertEquals(expectedXprv, ExtendedKey.parse(expectedXprv).key.serializeXprv(xprvVer))
            assertEquals(expectedXpub, ExtendedKey.parse(expectedXpub).key.serializeXpub(xpubVer))
        }
    }

    @Test
    fun `hardened derivation from a public key is rejected`() {
        val xpub = Vectors.BIP32_V1[0].second
        val parsed = ExtendedKey.parse(xpub)
        val ex = kotlin.test.assertFailsWith<com.bitcoinwallet.core.crypto.ExtendedKeyException> {
            parsed.key.deriveChild(0, true)
        }
        assertTrue(ex.message!!.contains("hardened", ignoreCase = true))
    }

    @Test
    fun `testnet keys serialize with tprv-tpub versions`() {
        val master = ExtendedKey.fromSeed(Hex.decode(Vectors.BIP32_V1_SEED))
        val tprv = master.serializeXprv(NetworkType.TESTNET3.xprvVersion)
        assertTrue(tprv.startsWith("tprv"))
        val parsed = ExtendedKey.parse(tprv)
        assertEquals(tprv, parsed.key.serializeXprv(NetworkType.TESTNET3.xprvVersion))
    }

    @Test
    fun `BIP84 vector - account derivation, zpub and addresses`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        assertEquals(Vectors.BIP84_ZPRV, account.accountKey.serializeXprv("04b2430c"))
        assertEquals(Vectors.BIP84_ZPUB, account.accountKey.serializeXpub("04b24746"))
        assertEquals(Vectors.BIP84_ADDR_0_0, account.address(0, 0))
        assertEquals(Vectors.BIP84_ADDR_0_1, account.address(0, 1))
        assertEquals(Vectors.BIP84_ADDR_1_0, account.address(1, 0))
        assertTrue(account.canSign)
    }

    @Test
    fun `watch-only account from xpub cannot sign but derives addresses`() {
        val account = SingleSigAccount.fromAccountXkey(Vectors.BIP84_ZPUB, NetworkType.MAINNET)
        assertFalse(account.canSign)
        assertEquals(Vectors.BIP84_ADDR_0_0, account.address(0, 0))
        assertEquals(Vectors.BIP84_ADDR_0_1, account.address(0, 1))
    }
}
