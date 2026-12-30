package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.Schnorr
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.crypto.Wif
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtInput
import com.bitcoinwallet.core.psbt.PsbtOutput
import com.bitcoinwallet.core.taproot.Tapscript
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.BuildSpec
import com.bitcoinwallet.core.wallet.Descriptors
import com.bitcoinwallet.core.wallet.FixedKeyAccount
import com.bitcoinwallet.core.wallet.OutSpec
import com.bitcoinwallet.core.wallet.PsbtSigner
import com.bitcoinwallet.core.wallet.SendBuildResult
import com.bitcoinwallet.core.wallet.Spendable
import com.bitcoinwallet.core.wallet.TxBuilder
import com.bitcoinwallet.core.wallet.UtxoSet
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import com.bitcoinwallet.core.wallet.ScriptType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * Importing a descriptor whose INTERNAL key is private (WIF, or a fixed-path
 * xprv like the studio's ring keys export) makes the taproot KEY PATH
 * spendable on the importing device.
 */
class InternalKeyImportTest {
    private val net = NetworkType.MAINNET

    private fun wallet(account: FixedKeyAccount) = WalletData(
        id = "w", name = "w", network = net,
        kind = if (account.internalKeyPriv != null) WalletKind.SINGLE_SIG else WalletKind.WATCH_ONLY,
        scriptType = ScriptType.P2TR, createdAt = 0,
        fixedInternalKey = Hex.encode(account.internalKey33),
        taprootTree = account.taprootTreeFragment ?: "",
        internalKeyPrivHex = account.internalKeyPrivHex,
    )

    private fun leafKeys() = listOf(1L, 2L).map {
        Taproot.xonly(Ecc.pubKeyFromPriv(BigInteger.valueOf(50_000 + it)))
    }

    private fun assertKeyPathSigns(account: FixedKeyAccount) {
        // TxBuilder path (the app's send flow): local signing must complete.
        val w = wallet(account)
        val utxos = UtxoSet(
            listOf(Spendable("ee".repeat(32), 0, 100_000, 0, 0, confirmed = true)),
            confirmedSats = 100_000, totalSats = 100_000,
        )
        val result = TxBuilder.build(
            account, w, utxos,
            BuildSpec(
                outputs = listOf(
                    OutSpec.Payment("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", 50_000),
                    OutSpec.Change,
                ),
                selectedUtxoIds = listOf("ee".repeat(32) + ":0"),
                feeRateSatVb = 3,
                signLocally = true,
            ),
        )
        assertTrue("expected a fully signed tx", result is SendBuildResult.ReadyToBroadcast)
        val tx = (result as SendBuildResult.ReadyToBroadcast).tx
        val sig = tx.inputs[0].witness!![0]
        assertEquals(64, sig.size) // SIGHASH_DEFAULT: no sighash byte

        // The signature verifies against the tweaked output key.
        val outKey = Taproot.outputKey(account.internalKey33, account.taprootMerkleRoot)
        val sighash = Sighash.bip341SigHash(
            tx, 0, listOf(100_000L), listOf(account.scriptPubKey(0, 0)), Sighash.SIGHASH_DEFAULT_TAPROOT,
        )
        assertTrue("key-path signature must verify", Schnorr.verify(outKey, sighash, sig))

        // PsbtSigner path (the app's review-then-sign flow).
        val psbt = Psbt(unsignedTx = tx.copy().also { it.inputs[0].witness = null })
        psbt.inputs.add(
            PsbtInput(
                witnessUtxo = Bytes.uint64LE(100_000) + Bytes.varbytes(account.scriptPubKey(0, 0)),
                tapInternalKey = com.bitcoinwallet.core.crypto.Taproot.xonly(account.internalKey33),
                tapMerkleRoot = account.taprootMerkleRoot,
            ),
        )
        psbt.outputs.add(PsbtOutput())
        assertEquals(1, PsbtSigner.sign(psbt, Accounts.fromWallet(w)))
        assertNotNull(psbt.inputs[0].tapKeySig)
    }

    @Test
    fun `WIF internal key imports spendable and round-trips`() {
        val priv = BigInteger(1, Hex.decode("6b973d88838f27366ed61c9ad6367663045cb456e28335c109e30717ae0c6baa"))
        val leaf = Tapscript.multiA(2, leafKeys())
        val desc = "tr(${Wif.encode(priv, net)},{raw(${Hex.encode(leaf)})})"
        val account = Descriptors.parse(desc, net) as FixedKeyAccount

        assertNotNull("private internal key must be recovered", account.internalKeyPriv)
        assertEquals(priv, account.internalKeyPriv)
        assertEquals(1, account.localSigners)
        assertTrue(account.canSign)

        // The WIF wallet has the same address as the hex-pub version.
        val watch = Descriptors.parse(
            "tr(${Hex.encode(Taproot.xonly(Ecc.pubKeyFromPriv(priv)))},{raw(${Hex.encode(leaf)})})", net,
        ) as FixedKeyAccount
        assertEquals(watch.address(0, 0), account.address(0, 0))

        assertKeyPathSigns(account)

        // And re-encoding keeps a WIF token that parses back to the same key.
        val encoded = TrDescriptors.encode(
            TrDescriptors.parse(desc).let { com.bitcoinwallet.core.taproot.TrPolicy(it.internalKey, it.tree!!) },
        )
        assertTrue(encoded.contains(Wif.encode(priv, net).take(8)))
        val again = Descriptors.parse(encoded, net) as FixedKeyAccount
        assertEquals(priv, again.internalKeyPriv)
    }

    @Test
    fun `fixed-path xprv internal key (studio ring key style) imports spendable`() {
        val seed = com.bitcoinwallet.core.crypto.Bip39.toSeed(
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about".split(" "),
        )
        val master = com.bitcoinwallet.core.crypto.ExtendedKey.fromSeed(seed)
        val acct = master.derivePath("m/86'/0'/0'")
        val fp = Hex.encode(master.fingerprint)
        val ring = acct.derivePath("1/7")
        val leaf = Tapscript.multiA(2, leafKeys())

        val privDesc = "tr([$fp/86h/0h/0h]${acct.serializeXprv(net.xprvVersion)}/1/7,{raw(${Hex.encode(leaf)})})"
        val account = Descriptors.parse(privDesc, net) as FixedKeyAccount
        assertNotNull(account.internalKeyPriv)
        // the account stores the EVEN-Y scalar: d or n-d, whichever lifts to 02…
        val d = ring.privKey!!
        assertTrue(
            account.internalKeyPriv == d ||
                account.internalKeyPriv == com.bitcoinwallet.core.crypto.Ecc.CURVE_ORDER.subtract(d),
        )
        org.junit.Assert.assertArrayEquals(
            com.bitcoinwallet.core.crypto.Taproot.xonly(Ecc.pubKeyFromPriv(d)),
            com.bitcoinwallet.core.crypto.Taproot.xonly(Ecc.pubKeyFromPriv(account.internalKeyPriv!!)),
        )

        // Same address as the watch-only export of the same project.
        val watchDesc = "tr([$fp/86h/0h/0h]${acct.serializeXpub(net.xpubVersion)}/1/7,{raw(${Hex.encode(leaf)})})"
        val watch = Descriptors.parse(watchDesc, net) as FixedKeyAccount
        assertEquals(watch.address(0, 0), account.address(0, 0))
        assertEquals(null, watch.internalKeyPriv)

        assertKeyPathSigns(account)
    }

    @Test
    fun `NUMS internal key stays watch-only`() {
        val nums = "50929b74c1a04954b78b4b6035e97a5e078a5a0f28ec96d547bfee9ace803ac0"
        val leaf = Tapscript.multiA(2, leafKeys())
        val account = Descriptors.parse("tr($nums,{raw(${Hex.encode(leaf)})})", net) as FixedKeyAccount
        assertEquals(null, account.internalKeyPriv)
        assertEquals(0, account.localSigners)
    }
}
