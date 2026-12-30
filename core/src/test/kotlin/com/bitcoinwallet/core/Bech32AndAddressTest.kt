package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Base58Check
import com.bitcoinwallet.core.crypto.Bech32
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.Scripts
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Bech32AndAddressTest {

    @Test
    fun `BIP173-350 - all valid segwit addresses decode to the exact scriptPubKey`() {
        for ((address, spkHex) in Vectors.VALID_ADDRESSES) {
            val decoded = Bech32.segwitDecode(address)
            assertTrue("failed to decode $address", decoded != null)
            val versionOp = if (decoded!!.witnessVersion == 0) 0x00 else 0x50 + decoded.witnessVersion
            val spk = byteArrayOf(versionOp.toByte()) + Bytes.varbytes(decoded.program)
            assertEquals("spk mismatch for $address", spkHex.lowercase(), Hex.encode(spk))
        }
    }

    @Test
    fun `BIP173-350 - all invalid segwit addresses are rejected`() {
        for (address in Vectors.INVALID_ADDRESSES) {
            assertNull("should have been rejected: $address", Bech32.segwitDecode(address))
        }
    }

    @Test
    fun `bech32m test strings decode generically`() {
        for (s in Vectors.VALID_BECH32M) {
            val decoded = Bech32.decode(s)
            assertTrue("should decode: $s", decoded != null)
        }
    }

    @Test
    fun `bech32 decode rejects mixed case`() {
        assertNull(Bech32.decode("tb1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3q0sL5k7"))
    }

    @Test
    fun `segwit encode round trip for p2wpkh and p2wsh`() {
        val pub = Hex.decode("025476c2e83188368da1ff3e292e7acafcdb3566bb0ad253f62fc70f07aeee6357")
        val addr = Addresses.p2wpkh(pub, NetworkType.MAINNET)
        val parsed = Addresses.parse(addr, NetworkType.MAINNET)
        assertEquals(Scripts.p2wpkhScriptPubKey(Hashes.hash160(pub)).toList(), parsed.scriptPubKey.toList())

        val witnessScript = Hex.decode(Vectors.BIP67_SCRIPT)
        val wshAddr = Addresses.p2wsh(witnessScript, NetworkType.MAINNET)
        val parsedWsh = Addresses.parse(wshAddr, NetworkType.MAINNET)
        assertEquals(Scripts.p2wshScriptPubKey(witnessScript).toList(), parsedWsh.scriptPubKey.toList())
    }

    @Test
    fun `BIP67 vector 1 - sorted multisig script and P2SH address`() {
        val keys = Vectors.BIP67_KEYS.map { Hex.decode(it) }
        val sorted = Scripts.bip67Sort(keys)
        val script = Scripts.multisigWitnessScript(2, sorted)
        assertEquals(Vectors.BIP67_SCRIPT, Hex.encode(script))
        // The BIP67 vector address is a P2SH(mainnet) embedding of that script.
        val scriptHash = Hashes.hash160(script)
        val address = Base58Check.encode(byteArrayOf(0x05) + scriptHash)
        assertEquals(Vectors.BIP67_ADDRESS, address)
        val parsed = Addresses.parse(address, NetworkType.MAINNET)
        assertEquals(Scripts.p2shScriptPubKey(scriptHash).toList(), parsed.scriptPubKey.toList())
    }

    @Test
    fun `parse rejects cross-network addresses with friendly errors`() {
        val ex1 = assertThrows(com.bitcoinwallet.core.script.AddressException::class.java) {
            Addresses.parse("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", NetworkType.TESTNET3)
        }
        assertTrue(ex1.message!!.contains("Mainnet"))
        val ex2 = assertThrows(com.bitcoinwallet.core.script.AddressException::class.java) {
            Addresses.parse("tb1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3q0sl5k7", NetworkType.MAINNET)
        }
        assertTrue(ex2.message!!.contains("Testnet"))
    }

    @Test
    fun `parse accepts taproot and segwit v0 destinations`() {
        val taproot = Vectors.VALID_ADDRESSES.last { it.first.startsWith("bc1p") }
        val parsed = Addresses.parse(taproot.first, NetworkType.MAINNET)
        assertEquals(taproot.second.lowercase(), Hex.encode(parsed.scriptPubKey))
    }

    @Test
    fun `legacy address parse round trip on both networks`() {
        val hash = Hex.decode("751e76e8199196d454941c45d1b3a323f1433bd6")
        for ((version, network) in listOf(
            Pair(0x00, NetworkType.MAINNET),
            Pair(0x6f, NetworkType.TESTNET3),
        )) {
            val address = Base58Check.encode(byteArrayOf(version.toByte()) + hash)
            val parsed = Addresses.parse(address, network)
            assertEquals(Scripts.p2pkhScriptPubKey(hash).toList(), parsed.scriptPubKey.toList())
        }
    }
}
