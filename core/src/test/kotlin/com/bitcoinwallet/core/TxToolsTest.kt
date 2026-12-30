package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.MessageSigner
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.OutputType
import com.bitcoinwallet.core.script.TxDcd
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.BuildSpec
import com.bitcoinwallet.core.wallet.CosignerConfig
import com.bitcoinwallet.core.wallet.DescriptorException
import com.bitcoinwallet.core.wallet.Descriptors
import com.bitcoinwallet.core.wallet.MultisigAccount
import com.bitcoinwallet.core.wallet.OutSpec
import com.bitcoinwallet.core.wallet.PsbtSigner
import com.bitcoinwallet.core.wallet.SendBuildResult
import com.bitcoinwallet.core.wallet.SendException
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.wallet.Spendable
import com.bitcoinwallet.core.wallet.TxBuilder
import com.bitcoinwallet.core.wallet.UtxoSet
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TxToolsTest {

    private fun utxoSet(vararg s: Spendable) = UtxoSet(s.toList(), s.filter { it.confirmed }.sumOf { it.valueSats }, s.sumOf { it.valueSats })
    private fun wallet(net: NetworkType, kind: WalletKind) = WalletData("t", "t", net, kind, 0L)

    private fun spendingAccount() =
        SingleSigAccount.fromMnemonic(Vectors.BIP84_MNEMONIC.split(" "), "", NetworkType.MAINNET)

    private fun watchOnlyAccount() =
        SingleSigAccount.fromAccountXkey(Vectors.BIP84_ZPUB, NetworkType.MAINNET)

    private val recipient1 = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    // Real P2WSH address from BIP-173 test vectors.
    private val recipient2 = "bc1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3qccfmv3"

    // ------------------------------------------------------------ TxBuilder

    @Test
    fun `tx builder supports multiple outputs, OP_RETURN, locktime and RBF`() {
        val account = spendingAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG).copy(mnemonic = "x")
        val utxo = Spendable("cc".repeat(32), 0, 200_000, 0, 0, confirmed = true)
        val result = TxBuilder.build(
            account, w, utxoSet(utxo),
            BuildSpec(
                outputs = listOf(
                    OutSpec.Payment(recipient1, 20_000),
                    OutSpec.Payment(recipient2, 10_000),
                    OutSpec.OpReturnData("Hello Bitcoin".toByteArray()),
                    OutSpec.Change,
                ),

                feeRateSatVb = 5,
                rbf = true,
                locktime = 900_000,
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val ready = result as SendBuildResult.ReadyToBroadcast
        // 2 payments + OP_RETURN + change = 4 outputs
        assertEquals(4, ready.tx.outputs.size)
        assertEquals(900_000, ready.tx.lockTime)
        assertTrue("RBF signalled", ready.tx.inputs[0].sequence < 0xfffffffeL)
        val decoded = TxDcd.decode(ready.tx)
        val opReturnOut = decoded.outputs.first { it.type == OutputType.OP_RETURN }
        assertEquals("Hello Bitcoin", opReturnOut.opReturn?.utf8)
        assertEquals(13, opReturnOut.opReturn?.byteSize)
        assertEquals("48656c6c6f20426974636f696e", opReturnOut.opReturn?.hex)
        assertEquals(30_000, ready.amountSats)
    }

    @Test
    fun `RBF off uses final sequence, locktime still effective`() {
        val account = spendingAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG).copy(mnemonic = "x")
        val utxo = Spendable("cc".repeat(32), 0, 200_000, 0, 0, confirmed = true)
        val result = TxBuilder.build(
            account, w, utxoSet(utxo),
            BuildSpec(outputs = listOf(OutSpec.Payment(recipient1, 20_000)), feeRateSatVb = 2, rbf = false, locktime = 750_000),
        ) as SendBuildResult.ReadyToBroadcast
        assertEquals(0xfffffffeL, result.tx.inputs[0].sequence)
        assertEquals(750_000, result.tx.lockTime)

        val noLock = TxBuilder.build(
            account, w, utxoSet(utxo),
            BuildSpec(outputs = listOf(OutSpec.Payment(recipient1, 20_000)), feeRateSatVb = 2, rbf = false),
        ) as SendBuildResult.ReadyToBroadcast
        assertEquals(0xffffffffL, noLock.tx.inputs[0].sequence)
    }

    @Test
    fun `coin control spends exactly the chosen UTXO`() {
        val account = spendingAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG).copy(mnemonic = "x")
        val big = Spendable("aa".repeat(32), 0, 500_000, 0, 3, confirmed = true)
        val small = Spendable("bb".repeat(32), 1, 50_000, 0, 7, confirmed = true)
        val result = TxBuilder.build(
            account, w, utxoSet(big, small),
            BuildSpec(
                outputs = listOf(OutSpec.Payment(recipient1, 20_000)),
                feeRateSatVb = 3,
                selectedUtxoIds = listOf("${"bb".repeat(32)}:1"),
            ),
        ) as SendBuildResult.ReadyToBroadcast
        assertEquals(1, result.tx.inputs.size)
        assertEquals("bb".repeat(32), Hex.encode(com.bitcoinwallet.core.util.Bytes.reversed(result.tx.inputs[0].prevTxid)))
        assertEquals(1, result.tx.inputs[0].prevIndex)
    }

    @Test(expected = SendException::class)
    fun `insufficient selected inputs throw a friendly error`() {
        val account = spendingAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG).copy(mnemonic = "x")
        val small = Spendable("bb".repeat(32), 1, 5_000, 0, 7, confirmed = true)
        TxBuilder.build(
            account, w, utxoSet(small),
            BuildSpec(outputs = listOf(OutSpec.Payment(recipient1, 20_000)), feeRateSatVb = 3),
        )
    }

    // ------------------------------------------------------------ PsbtSigner (offline)

    @Test
    fun `watch-only builds PSBT offline, spender signs it with PsbtSigner`() {
        val watch = watchOnlyAccount()
        val spender = spendingAccount()
        assertTrue(!watch.canSign)
        val w = wallet(NetworkType.MAINNET, WalletKind.WATCH_ONLY)
        val utxo = Spendable("cc".repeat(32), 0, 150_000, 0, 0, confirmed = true)
        val result = TxBuilder.build(
            watch, w, utxoSet(utxo),
            BuildSpec(outputs = listOf(OutSpec.Payment(recipient1, 40_000)), feeRateSatVb = 5),
        )
        assertTrue(result is SendBuildResult.RequiresSignatures)
        val req = result as SendBuildResult.RequiresSignatures
        assertEquals(0, req.signaturesHave)

        // Offline round trip: base64 → parse → sign → verify.
        val psbt = Psbt.parseText(req.psbtBase64)
        val added = PsbtSigner.sign(psbt, spender)
        assertEquals(1, added)
        assertTrue(psbt.isComplete())
        psbt.tryFinalizeAll()
        val tx = psbt.extract()
        assertEquals(2, tx.inputs[0].witness!!.size) // sig + pubkey
    }

    @Test
    fun `multisig PSBT collects signatures from two devices via PsbtSigner`() {
        val acc1 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V0_MNEMONIC.split(" "), "", NetworkType.MAINNET)
        val acc2 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V1_MNEMONIC.split(" "), "", NetworkType.MAINNET)
        val acc3 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V0_MNEMONIC.split(" "), "third", NetworkType.MAINNET)
        val local = MultisigAccount(
            NetworkType.MAINNET, 2,
            listOf(
                ExtendedKey.parse(acc1.accountKey.serializeXprv(NetworkType.MAINNET.xprvVersion)).key,
                ExtendedKey.parse(acc2.accountXpub).key,
                ExtendedKey.parse(acc3.accountXpub).key,
            ),
        )
        val external = MultisigAccount(
            NetworkType.MAINNET, 2,
            listOf(
                ExtendedKey.parse(acc1.accountXpub).key,
                ExtendedKey.parse(acc2.accountKey.serializeXprv(NetworkType.MAINNET.xprvVersion)).key,
                ExtendedKey.parse(acc3.accountXpub).key,
            ),
        )
        assertEquals(local.address(0, 0), external.address(0, 0))

        val w = wallet(NetworkType.MAINNET, WalletKind.MULTISIG).copy(m = 2)
        val utxo = Spendable("dd".repeat(32), 2, 300_000, 1, 4, confirmed = true)
        val result = TxBuilder.build(
            local, w, utxoSet(utxo),
            BuildSpec(outputs = listOf(OutSpec.Payment(recipient1, 100_000)), feeRateSatVb = 4),
        ) as SendBuildResult.RequiresSignatures
        assertEquals(1, result.signaturesHave)
        assertEquals(2, result.signaturesRequired)

        val psbt = Psbt.parseText(result.psbtBase64)
        val added = PsbtSigner.sign(psbt, external)
        assertEquals(1, added)
        assertTrue(psbt.isComplete())
        psbt.tryFinalizeAll()
        val tx = psbt.extract()
        assertEquals(4, tx.inputs[0].witness!!.size) // dummy + 2 sigs + script
    }

    // ------------------------------------------------------------ MessageSigner

    @Test
    fun `message sign and verify round trip`() {
        val account = spendingAccount()
        val priv = account.privateKey(0, 0)!!
        val address = account.address(0, 0)
        val sig = MessageSigner.sign("I own this Bitcoin address.", priv)
        assertNotNull(sig)
        assertTrue(MessageSigner.verify("I own this Bitcoin address.", address, sig, NetworkType.MAINNET) == true)
        assertTrue(MessageSigner.verify("Different message", address, sig, NetworkType.MAINNET) == false)
        // Also works for the legacy P2PKH form of the same key.
        val legacy = MessageSigner.legacyP2pkh(Ecc.pubKeyFromPriv(priv), NetworkType.MAINNET)
        assertTrue(MessageSigner.verify("I own this Bitcoin address.", legacy, sig, NetworkType.MAINNET) == true)
        // Cross-network rejection: same address text on testnet won't parse.
        assertNull(MessageSigner.verify("I own this Bitcoin address.", address, sig, NetworkType.TESTNET4))
    }

    // ------------------------------------------------------------ Descriptors

    @Test
    fun `single-sig descriptor round trip`() {
        val account = spendingAccount()
        val descriptor = Descriptors.forSingleSig(account)
        assertTrue(descriptor.startsWith("wpkh(["))
        val parsed = Descriptors.parse(descriptor, NetworkType.MAINNET) as SingleSigAccount
        assertEquals(account.address(0, 0), parsed.address(0, 0))
        assertEquals(account.address(1, 5), parsed.address(1, 5))
    }

    @Test
    fun `multisig descriptor round trip`() {
        val acc1 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V0_MNEMONIC.split(" "), "", NetworkType.MAINNET)
        val acc2 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V1_MNEMONIC.split(" "), "", NetworkType.MAINNET)
        val ms = MultisigAccount(
            NetworkType.MAINNET, 2,
            listOf(
                ExtendedKey.parse(acc1.accountXpub).key,
                ExtendedKey.parse(acc2.accountXpub).key,
            ),
        )
        val descriptor = ms.descriptor()
        val parsed = Descriptors.parse(descriptor, NetworkType.MAINNET) as MultisigAccount
        assertEquals(ms.address(0, 0), parsed.address(0, 0))
        assertEquals(ms.address(1, 2), parsed.address(1, 2))
    }

    @Test(expected = DescriptorException::class)
    fun `unsupported descriptor rejected`() {
        Descriptors.parse("sh(multi(1,xpub661MyMwAqRbcFW31YEwpkMuc5THy2PSt5bDMsktWQcFF8syAmRUapSCGu8ED9W6oDMSgv6Zz8idoc4a6mr8BDzTJY47LJhkJ8UB7WEGuduB))", NetworkType.MAINNET)
    }

    // ------------------------------------------------------------ Decoder

    @Test
    fun `decodes the BIP143 signed transaction`() {
        val tx = Transaction.parse(Hex.decode(Vectors.BIP143_SIGNED_TX))
        val decoded = TxDcd.decode(tx, NetworkType.MAINNET)
        assertEquals(2, decoded.inputs.size)
        assertEquals(2, decoded.outputs.size)
        assertEquals(OutputType.P2PKH, decoded.outputs[0].type)
        assertEquals(OutputType.P2PKH, decoded.outputs[1].type)
        assertTrue(decoded.outputs[0].address!!.startsWith("1"))
        assertTrue(decoded.outputs[1].address!!.startsWith("1"))
        assertTrue(decoded.segwit)
        assertTrue(decoded.vsize > 200 && decoded.vsize < 300)
        assertNull(decoded.outputs.firstOrNull { it.opReturn != null })
    }

    @Test
    fun `decodes a PSBT with fee, progress and prevouts`() {
        val watch = watchOnlyAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.WATCH_ONLY)
        val utxo = Spendable("cc".repeat(32), 0, 150_000, 0, 0, confirmed = true)
        val result = TxBuilder.build(
            watch, w, utxoSet(utxo),
            BuildSpec(
                outputs = listOf(
                    OutSpec.Payment(recipient1, 40_000),
                    OutSpec.OpReturnData(byteArrayOf(1, 2, 3)),
                ),
                feeRateSatVb = 5,
            ),
        ) as SendBuildResult.RequiresSignatures
        val decoded = TxDcd.decodePsbt(Psbt.parseText(result.psbtBase64), NetworkType.MAINNET)
        assertEquals(1, decoded.inputs.size)
        assertEquals(150_000L, decoded.inputs[0].base.prevValueSats)
        assertNotNull(decoded.inputs[0].base.prevAddress)
        assertEquals(0, decoded.signaturesHave)
        assertEquals(1, decoded.signaturesRequired)
        assertNotNull(decoded.feeSats)
        assertTrue(decoded.feeSats!! > 0)
        assertTrue(decoded.tx.outputs.any { it.type == OutputType.OP_RETURN })
    }

    @Test
    fun `address inspector decodes all address types`() {
        for ((address, expected) in listOf(
            "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2" to OutputType.P2PKH,
            "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy" to OutputType.P2SH,
            "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4" to OutputType.P2WPKH,
            "bc1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3qccfmv3" to OutputType.P2WSH,
            "bc1p0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqzk5jj0" to OutputType.P2TR,
        )) {
            val parsed = Addresses.parse(address, NetworkType.MAINNET)
            val type = TxDcd.classify(parsed.scriptPubKey)
            assertEquals("type of $address", expected, type)
            assertEquals("round trip address", address, TxDcd.addressFor(parsed.scriptPubKey, NetworkType.MAINNET))
        }
    }
}
