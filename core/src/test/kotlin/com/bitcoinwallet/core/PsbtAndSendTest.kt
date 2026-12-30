package com.bitcoinwallet.core

import kotlin.test.assertFailsWith
import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.explorer.EsploraApi
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtInput
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.Scripts
import com.bitcoinwallet.core.script.TxDcd
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.Units
import com.bitcoinwallet.core.wallet.BuildSpec
import com.bitcoinwallet.core.wallet.ModeBRow
import com.bitcoinwallet.core.wallet.MultisigAccount
import com.bitcoinwallet.core.wallet.OutSpec
import com.bitcoinwallet.core.wallet.TxBuilder
import com.bitcoinwallet.core.wallet.TxSizes
import com.bitcoinwallet.core.wallet.SendException
import com.bitcoinwallet.core.wallet.SendBuildResult
import com.bitcoinwallet.core.wallet.SendService
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.wallet.Spendable
import com.bitcoinwallet.core.wallet.UtxoSet
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class PsbtAndSendTest {

    private val sendService = SendService(EsploraApi(NetworkType.MAINNET))

    private fun wallet(network: NetworkType, kind: WalletKind) = WalletData(
        id = "test",
        name = "Test",
        network = network,
        kind = kind,
        createdAt = 0L,
    )

    private fun utxoSet(vararg spendables: Spendable) = UtxoSet(
        spendables = spendables.toList(),
        confirmedSats = spendables.filter { it.confirmed }.sumOf { it.valueSats },
        totalSats = spendables.sumOf { it.valueSats },
    )

    // ---------------------------------------------------------------------
    // Single-sig end-to-end: build -> sign -> broadcast-ready tx
    // ---------------------------------------------------------------------

    @Test
    fun `single-sig send builds, signs and produces a verifiable transaction`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        val utxo = Spendable(
            txid = "ff".repeat(32),
            vout = 0,
            valueSats = 100_000,
            chain = 0,
            index = 0,
            confirmed = true,
        )
        val recipient = Addresses.parse(
            "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu",
            NetworkType.MAINNET,
        )
        val result = sendService.buildSend(
            account = account,
            utxos = utxoSet(utxo),
            recipient = recipient,
            amountSats = 50_000,
            feeRateSatVb = 3,
            wallet = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val ready = result as SendBuildResult.ReadyToBroadcast

        assertEquals(1, ready.tx.inputs.size)
        assertEquals(2, ready.tx.outputs.size) // recipient + change
        val fee = ready.feeSats
        assertTrue("fee sanity: $fee", fee in 350..600)
        assertTrue("vsize sanity: ${ready.vsize}", ready.vsize in 130..150)
        assertEquals(50_000 + fee + ready.tx.outputs[1].value, 100_000)


        // Verify the signature against BIP-143 rules.
        val pub = account.key(0, 0).pubKey
        val witness = ready.tx.inputs[0].witness!!
        assertEquals(2, witness.size)
        assertTrue(witness[1].contentEquals(pub))
        val scriptCode = Sighash.p2wpkhScriptCode(com.bitcoinwallet.core.crypto.Hashes.hash160(pub))
        val sighash = Sighash.bip143SigHash(ready.tx, 0, scriptCode, 100_000, Sighash.SIGHASH_ALL)
        val sigBytes = witness[0].copyOfRange(0, witness[0].size - 1)
        val sig = Ecc.Signature.fromDer(sigBytes)
        assertTrue("signature must verify", Ecc.verify(sighash, sig, pub))

        // The tx parses/round-trips.
        assertEquals(ready.hex, Hex.encode(Transaction.fromHex(ready.hex).serialize(true)))
    }

    @Test
    fun `finalized single-sig psbt reports exactly 1 of 1 signatures`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        val tx = Transaction(
            2,
            mutableListOf(TxInput(Bytes.reversed(Hex.decode("ff".repeat(32))), 0)),
            mutableListOf(TxOutput(90_000, Hex.decode("76a914000000000000000000000000000000000000000088ac"))),
        )
        val psbt = Psbt(unsignedTx = tx)
        psbt.inputs.add(
            PsbtInput(witnessUtxo = Bytes.uint64LE(100_000) + Bytes.varbytes(account.scriptPubKey(0, 0))),
        )
        val priv = account.privateKey(0, 0)!!
        val pub = account.key(0, 0).pubKey
        assertTrue(psbt.signInput(0, priv, pub))
        assertEquals(1, psbt.signatureProgress().first)
        assertEquals(1, psbt.signatureProgress().second)

        // Finalizing must not double-count (partial sig + final witness used to read "2/1").
        psbt.finalizeInput(0)
        assertEquals(1, psbt.signatureProgress().first)
        assertEquals(1, psbt.signatureProgress().second)
        assertTrue(psbt.isComplete())

        // The decoder shows the same on the re-parsed signed PSBT.
        val decoded = TxDcd.decodePsbt(psbt, NetworkType.MAINNET)
        assertEquals(1, decoded.signaturesHave)
        assertEquals(1, decoded.signaturesRequired)
        assertTrue(decoded.complete)
    }

    @Test
    fun `absolute locktime warns only when every sequence would be final`() {
        fun warningsFor(locktime: Long, rbf: Boolean) = TxBuilder.warnings(
            feeSats = 500, vsize = 200, amountSats = 50_000, walletBalanceSats = 100_000,
            inputCount = 1, outputCount = 2, opReturnPresent = false,
            locktime = locktime, rbf = rbf,
        )

        // No locktime — nothing about locktimes.
        assertTrue(warningsFor(0, rbf = false).none { it.startsWith("Locktime") })
        // Locktime with all-final sequences: consensus ignores it — warn.
        assertTrue(warningsFor(800_000_000L, rbf = false).any { it.startsWith("Locktime is set") })
        // RBF on (non-final sequence) makes the locktime effective — no warning.
        assertTrue(warningsFor(800_000_000L, rbf = true).none { it.startsWith("Locktime is set") })
    }

    @Test
    fun `MAX spend pays no fee for a change output that does not exist`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        // 4 confirmed P2WPKH inputs of 100k sats each.
        val utxos = (0 until 4).map {
            Spendable("ee".repeat(31) + "%02x".format(it), 0, 100_000, 0, it, confirmed = true)
        }
        val set = utxoSet(*utxos.toTypedArray())
        val rate = 1L

        val max = sendService.estimateMaxSpend(account, set, rate)
        // one payment output reserved at the largest standard size (43 vB):
        // 11 + 4*69 + 43 = 330 — and NO change output on a max spend.
        assertEquals(400_000 - 330 * rate, max)

        // The builder must actually be able to spend it: single payment, no
        // change, effective rate within 2% of the requested one.
        val recipient = Addresses.parse(
            "bc1p2wsldez5mud2yam29q22wgfh9439spgduvct83k3pm50fcxa5dps59h4z5",
            NetworkType.MAINNET,
        )
        val result = sendService.buildSend(
            account = account,
            utxos = set,
            recipient = recipient,
            amountSats = max,
            feeRateSatVb = rate,
            wallet = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val ready = result as SendBuildResult.ReadyToBroadcast
        assertEquals(1, ready.tx.outputs.size) // no change output on a MAX spend
        assertEquals(400_000 - max, ready.feeSats)
        assertTrue(
            "effective rate ${ready.feeSats}/${ready.vsize} too far above $rate",
            ready.feeSats * 100 <= ready.vsize * 102,
        )
    }

    @Test
    fun `cpfp child fee covers its own rate and the parent's shortfall`() {
        // Parent 140 vB paying 140 sats (1 sat/vB), child 110 vB, target 5 sat/vB:
        // the package needs (140+110)*5 = 1250 sats, the parent pays 140, so the
        // child must pay 1110 — more than its own 110*5 = 550.
        assertEquals(1110L, TxBuilder.cpfpChildFee(parentVsize = 140, parentFee = 140, childVsize = 110, targetRateSatVb = 5))
        // Already-fat parent (600 sats): package needs 1250, parent covers 600 →
        // child pays 650, which still beats its own-rate floor of 550.
        assertEquals(650L, TxBuilder.cpfpChildFee(140, 600, 110, 5))
        // The child's own-rate floor applies when the parent overpays a lot.
        assertEquals(550L, TxBuilder.cpfpChildFee(140, 1250, 110, 5))
        // A tiny parent at a high target: package shortfall dominates.
        assertEquals(1790L, TxBuilder.cpfpChildFee(100, 100, 110, 9))
        // Target rate must be at least 1 sat/vB.
        assertFailsWith<IllegalArgumentException> { TxBuilder.cpfpChildFee(140, 140, 110, 0) }
    }

    @Test
    fun `multisig with several local keys signs with all of them and completes`() {
        val acc1 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V0_MNEMONIC.split(" "), "one", NetworkType.MAINNET)
        val acc2 = SingleSigAccount.fromMnemonic(Vectors.BIP84_MNEMONIC.split(" "), "two", NetworkType.MAINNET)
        val acc3 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V0_MNEMONIC.split(" "), "three", NetworkType.MAINNET)
        // Two of the three cosigner keys are private (on this device);
        // the third is external — public key only.
        val ext = acc3.accountKey
        val external = ExtendedKey(ext.pubKey, ext.chainCode, ext.depth, ext.parentFingerprint, ext.childNumber)
        val ms = MultisigAccount(
            network = NetworkType.MAINNET,
            m = 2,
            cosignerKeys = listOf(acc1.accountKey, acc2.accountKey, external),
        )
        val utxo = Spendable("cc".repeat(32), 0, 200_000, 0, 0, confirmed = true)
        val recipient = Addresses.parse("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", NetworkType.MAINNET)
        val result = sendService.buildSend(
            account = ms,
            utxos = utxoSet(utxo),
            recipient = recipient,
            amountSats = 50_000,
            feeRateSatVb = 3,
            wallet = wallet(NetworkType.MAINNET, WalletKind.MULTISIG),
        )
        // Both local keys sign in one pass — no external signature needed.
        assertTrue("expected ReadyToBroadcast, got $result", result is SendBuildResult.ReadyToBroadcast)
        val tx = (result as SendBuildResult.ReadyToBroadcast).tx
        // 2-of-3 P2WSH witness: dummy + sig1 + sig2 + witness script.
        assertEquals(4, tx.inputs[0].witness!!.size)
    }

    @Test
    fun `1-of-1 multisig builds signs and spends`() {
        val acc = SingleSigAccount.fromMnemonic(Vectors.BIP84_MNEMONIC.split(" "), "", NetworkType.MAINNET)
        val ms = MultisigAccount(
            network = NetworkType.MAINNET,
            m = 1,
            cosignerKeys = listOf(acc.accountKey),
        )
        // OP_1 <33-byte key> OP_1 OP_CHECKMULTISIG
        assertEquals(37, ms.witnessScript(0, 0).size)
        val utxo = Spendable("dd".repeat(32), 1, 100_000, 0, 0, confirmed = true)
        val recipient = Addresses.parse("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", NetworkType.MAINNET)
        val result = sendService.buildSend(
            account = ms,
            utxos = utxoSet(utxo),
            recipient = recipient,
            amountSats = 50_000,
            feeRateSatVb = 3,
            wallet = wallet(NetworkType.MAINNET, WalletKind.MULTISIG),
        )
        assertTrue("expected ReadyToBroadcast, got $result", result is SendBuildResult.ReadyToBroadcast)
        val tx = (result as SendBuildResult.ReadyToBroadcast).tx
        // 1-of-1 witness: dummy + sig + witness script.
        assertEquals(3, tx.inputs[0].witness!!.size)
    }

    @Test
    fun `unconfirmed utxos are spendable when nothing is confirmed`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        val utxo = Spendable("ee".repeat(32), 0, 100_000, 0, 0, confirmed = false)
        val recipient = Addresses.parse(
            "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu",
            NetworkType.MAINNET,
        )
        val result = sendService.buildSend(
            account = account,
            utxos = utxoSet(utxo),
            recipient = recipient,
            amountSats = 50_000,
            feeRateSatVb = 3,
            wallet = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        assertEquals(1, (result as SendBuildResult.ReadyToBroadcast).tx.inputs.size)

        // Max-spendable also counts unconfirmed coins.
        assertTrue(sendService.estimateMaxSpend(account, utxoSet(utxo), 3) > 50_000)
    }

    @Test
    fun `confirmed coins are preferred over unconfirmed ones`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        val confirmed = Spendable("aa".repeat(32), 0, 100_000, 0, 0, confirmed = true)
        val pending = Spendable("bb".repeat(32), 1, 100_000, 0, 1, confirmed = false)
        val recipient = Addresses.parse(
            "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu",
            NetworkType.MAINNET,
        )
        val result = sendService.buildSend(
            account = account,
            // pending listed FIRST on purpose — selection must still take the confirmed one
            utxos = utxoSet(pending, confirmed),
            recipient = recipient,
            amountSats = 90_000,
            feeRateSatVb = 3,
            wallet = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG),
        )
        val ready = result as SendBuildResult.ReadyToBroadcast
        assertEquals(1, ready.tx.inputs.size)
        assertEquals("aa".repeat(32), Hex.encode(Bytes.reversed(ready.tx.inputs[0].prevTxid)))
    }

    @Test
    fun `unconfirmed coins fill the gap when confirmed funds fall short`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        val confirmed = Spendable("aa".repeat(32), 0, 30_000, 0, 0, confirmed = true)
        val pending = Spendable("bb".repeat(32), 1, 90_000, 0, 1, confirmed = false)
        val recipient = Addresses.parse(
            "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu",
            NetworkType.MAINNET,
        )
        val result = sendService.buildSend(
            account = account,
            utxos = utxoSet(confirmed, pending),
            recipient = recipient,
            amountSats = 100_000,
            feeRateSatVb = 3,
            wallet = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG),
        )
        assertEquals(2, (result as SendBuildResult.ReadyToBroadcast).tx.inputs.size)
    }

    @Test
    fun `insufficient funds throws a helpful error`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        val utxo = Spendable("aa".repeat(32), 1, 1_000, 0, 0, confirmed = true)
        val recipient = Addresses.parse("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", NetworkType.MAINNET)
        val ex = kotlin.test.assertFailsWith<SendException> {
            sendService.buildSend(
                account, utxoSet(utxo), recipient, 1_000, 1,
                wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG),
            )
        }
        assertTrue(ex.message!!.contains("Not enough"))
    }

    @Test
    fun `dust amounts are rejected`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "),
            "",
            NetworkType.MAINNET,
        )
        val utxo = Spendable("aa".repeat(32), 1, 100_000, 0, 0, confirmed = true)
        val recipient = Addresses.parse("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", NetworkType.MAINNET)
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            sendService.buildSend(
                account, utxoSet(utxo), recipient, 100, 1,
                wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG),
            )
        }
    }

    // ---------------------------------------------------------------------
    // Multisig end-to-end: PSBT -> local sign -> external sign -> merge ->
    // finalize -> broadcast-ready tx
    // ---------------------------------------------------------------------

    private fun multisigPair(): Pair<MultisigAccount, MultisigAccount> {
        val acc1 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V0_MNEMONIC.split(" "), "", NetworkType.MAINNET)
        val acc2 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V1_MNEMONIC.split(" "), "", NetworkType.MAINNET)
        // Distinct third cosigner: same words as vector 0 but a different BIP-39 passphrase.
        val acc3 = SingleSigAccount.fromMnemonic(Vectors.BIP39_V0_MNEMONIC.split(" "), "third-cosigner", NetworkType.MAINNET)

        val xpub1 = acc1.accountXpub
        val xpub2 = acc2.accountXpub
        val xpub3 = acc3.accountXpub
        val xprv1 = acc1.accountKey.serializeXprv(NetworkType.MAINNET.xprvVersion)
        val xprv2 = acc2.accountKey.serializeXprv(NetworkType.MAINNET.xprvVersion)

        // This device holds cosigner 1's key; cosigner 2 is "external" in a second wallet.
        val local = MultisigAccount(NetworkType.MAINNET, 2, listOf(
            com.bitcoinwallet.core.crypto.ExtendedKey.parse(xprv1).key,
            com.bitcoinwallet.core.crypto.ExtendedKey.parse(xpub2).key,
            com.bitcoinwallet.core.crypto.ExtendedKey.parse(xpub3).key,
        ))
        val external = MultisigAccount(NetworkType.MAINNET, 2, listOf(
            com.bitcoinwallet.core.crypto.ExtendedKey.parse(xpub1).key,
            com.bitcoinwallet.core.crypto.ExtendedKey.parse(xprv2).key,
            com.bitcoinwallet.core.crypto.ExtendedKey.parse(xpub3).key,
        ))
        return Pair(local, external)
    }

    @Test
    fun `multisig accounts on different devices derive identical addresses`() {
        val (a, b) = multisigPair()
        assertEquals(a.address(0, 0), b.address(0, 0))
        assertEquals(a.address(0, 3), b.address(0, 3))
        assertEquals(a.address(1, 2), b.address(1, 2))
        assertTrue(a.witnessScript(0, 0).contentEquals(b.witnessScript(0, 0)))
    }

    @Test
    fun `multisig witness scripts are BIP67 sorted`() {
        val (a, _) = multisigPair()
        val ms = Scripts.parseMultisigScript(a.witnessScript(0, 5))!!
        assertEquals(2, ms.m)
        assertEquals(3, ms.n)
        val pubs = ms.pubKeys.map { Hex.encode(it) }
        assertEquals(pubs.sorted(), pubs)
    }

    @Test
    fun `multisig 2-of-3 full PSBT flow`() {
        val (local, external) = multisigPair()
        val utxo = Spendable(
            txid = "ab".repeat(32),
            vout = 1,
            valueSats = 90_000,
            chain = 0,
            index = 0,
            confirmed = true,
        )
        val recipient = Addresses.parse(
            "BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4".lowercase(),
            NetworkType.MAINNET,
        )
        val result = sendService.buildSend(
            account = local,
            utxos = utxoSet(utxo),
            recipient = recipient,
            amountSats = 40_000,
            feeRateSatVb = 5,
            wallet = wallet(NetworkType.MAINNET, WalletKind.MULTISIG),
        )
        assertTrue(result is SendBuildResult.RequiresSignatures)
        var req = result as SendBuildResult.RequiresSignatures
        assertEquals(1, req.signaturesHave)
        assertEquals(2, req.signaturesRequired)
        assertTrue(req.feeSats in 800..1400)

        // Not finalizable yet.
        assertTrue(!req.psbt.tryFinalizeAll())

        // PSBT round trip: parse(base64) -> serialize -> same bytes.
        val parsed = Psbt.parseText(req.psbtBase64)
        assertTrue(parsed.serialize().contentEquals(req.psbt.serialize()))
        assertEquals(req.psbt.txid(), parsed.txid())

        // "External" cosigner parses our PSBT and signs it with their key.
        val externalPsbt = Psbt.parseText(req.psbtBase64)
        val priv2 = external.privateKey(0, 0)!!
        val pub2 = Ecc.pubKeyFromPriv(priv2)
        assertTrue(externalPsbt.signInput(0, priv2, pub2))
        assertEquals(2, externalPsbt.signatureProgress().first)

        // Merge back into our PSBT and finalize.
        val merged = sendService.mergeSignedPsbt(req.psbt, externalPsbt)
        assertTrue(merged is SendBuildResult.ReadyToBroadcast)
        val ready = merged as SendBuildResult.ReadyToBroadcast
        assertEquals(40_000, ready.tx.outputs[0].value)

        // Fee recomputed from witness utxos matches the estimate.
        assertTrue(ready.feeSats in 800..1400)

        // Verify the complete witness: [dummy, sig1, sig2, witnessScript].
        val witness = ready.tx.inputs[0].witness!!
        assertEquals(4, witness.size)
        assertEquals(0, witness[0].size)
        val witnessScript = witness[3]
        val ms = Scripts.parseMultisigScript(witnessScript)!!
        assertEquals(2, ms.m)
        val scriptCode = Sighash.p2wshScriptCode(witnessScript)
        val sighash = Sighash.bip143SigHash(ready.tx, 0, scriptCode, 90_000, Sighash.SIGHASH_ALL)
        // Each witness sig must verify against one of the script's pubkeys, and the
        // signatures must appear in the same relative order as those pubkeys
        // (the CHECKMULTISIG consensus rule).
        var lastMatch = -1
        for ((i, sigItem) in listOf(witness[1], witness[2]).withIndex()) {
            val sigBytes = sigItem.copyOfRange(0, sigItem.size - 1)
            val sig = Ecc.Signature.fromDer(sigBytes)
            val matchIdx = ms.pubKeys.indexOfFirst { Ecc.verify(sighash, sig, it) }
            assertTrue("witness sig $i must verify against a script pubkey", matchIdx >= 0)
            assertTrue("witness sig $i breaks CHECKMULTISIG ordering", matchIdx > lastMatch)
            lastMatch = matchIdx
        }

        // vsize estimate was within a few vbytes of the actual.
        assertTrue(Math.abs(req.vsizeEstimate - ready.tx.vsize()) <= 4)

        // RBF signalling is on.
        assertEquals(0xfffffffdL, ready.tx.inputs[0].sequence)
    }

    @Test
    fun `watch-only account produces an unsigned PSBT`() {
        val account = SingleSigAccount.fromAccountXkey(Vectors.BIP84_ZPUB, NetworkType.MAINNET)
        assertTrue(!account.canSign)
        val utxo = Spendable("cc".repeat(32), 0, 100_000, 0, 0, confirmed = true)
        val recipient = Addresses.parse("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", NetworkType.MAINNET)
        val result = sendService.buildSend(
            account, utxoSet(utxo), recipient, 10_000, 2,
            wallet(NetworkType.MAINNET, WalletKind.WATCH_ONLY),
        )
        assertTrue(result is SendBuildResult.RequiresSignatures)
        val req = result as SendBuildResult.RequiresSignatures
        assertEquals(0, req.signaturesHave)
        assertEquals(1, req.signaturesRequired)
        // An external signer with the private key can complete it.
        val signing = SingleSigAccount.fromMnemonic(Vectors.BIP84_MNEMONIC.split(" "), "", NetworkType.MAINNET)
        val psbt = Psbt.parseText(req.psbtBase64)
        val priv = signing.privateKey(0, 0)!!
        val pub = signing.key(0, 0).pubKey
        assertTrue(psbt.signInput(0, priv, pub))
        assertTrue(psbt.tryFinalizeAll())
        val tx = psbt.extract()
        assertEquals(2, tx.inputs[0].witness!!.size)
    }

    @Test
    fun `merge rejects a PSBT for a different transaction`() {
        val (local, external) = multisigPair()
        val utxo = Spendable("ab".repeat(32), 1, 90_000, 0, 0, confirmed = true)
        val recipient = Addresses.parse("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", NetworkType.MAINNET)
        val r1 = sendService.buildSend(local, utxoSet(utxo), recipient, 40_000, 5, wallet(NetworkType.MAINNET, WalletKind.MULTISIG))
        val r2 = sendService.buildSend(local, utxoSet(utxo), recipient, 30_000, 5, wallet(NetworkType.MAINNET, WalletKind.MULTISIG))
        val p1 = (r1 as SendBuildResult.RequiresSignatures).psbt
        val p2 = (r2 as SendBuildResult.RequiresSignatures).psbt
        val ex = kotlin.test.assertFailsWith<com.bitcoinwallet.core.psbt.PsbtException> {
            p1.merge(p2)
        }
        assertTrue(ex.message!!.contains("different transaction"))
    }

    @Test
    fun `units and amount parsing`() {
        assertEquals("0.000482", Units.toBtcString(48_200))
        assertEquals("1", Units.toBtcString(100_000_000))
        assertEquals("1.5", Units.toBtcString(150_000_000))
        assertEquals("0", Units.toBtcString(0))
        assertEquals(48_200L, Units.parseBtcToSats("0.000482"))
        assertEquals(150_000_000L, Units.parseBtcToSats("1.5"))
        assertEquals(150_000_000L, Units.parseBtcToSats("1,5"))
        assertEquals(null, Units.parseBtcToSats("1.123456789"))
        assertEquals(null, Units.parseBtcToSats("abc"))
        assertEquals(null, Units.parseBtcToSats("-1"))
    }

    // ---------------------------------------------------------------------
    // Mode B (per-output UTXO) amount resolution — "send everything" fix
    // ---------------------------------------------------------------------

    private fun mainnetAccount() = SingleSigAccount.fromMnemonic(
        Vectors.BIP84_MNEMONIC.split(" "),
        "",
        NetworkType.MAINNET,
    )

    @Test
    fun `mode B - one UTXO funds both the output and the fee (fee-backed)`() {
        val account = mainnetAccount()
        val id = "aa".repeat(32) + ":0"
        val recipient = account.address(0, 5)
        val amounts = TxBuilder.resolveModeB(
            account, NetworkType.MAINNET, mapOf(id to 100_000L),
            rows = listOf(ModeBRow(recipient, null, listOf(id))),
            opReturnScripts = emptyList(),
            feeUtxoIds = listOf(id),
            changeNone = false, feeRateSatVb = 5, feeSats = null,
        )
        val expectedFee = (TxSizes.TX_OVERHEAD_VB + account.scriptType.inputVb() +
            TxSizes.outputVb(Addresses.parse(recipient, NetworkType.MAINNET).scriptPubKey.size) +
            account.scriptType.changeVb()) * 5
        assertEquals(100_000L - expectedFee, amounts[0])
        assertTrue(amounts[0] > Units.DUST_LIMIT)
    }

    @Test
    fun `mode B - one UTXO, change none, blank amount takes all after fee`() {
        val account = mainnetAccount()
        val id = "bb".repeat(32) + ":1"
        val recipient = account.address(0, 5)
        val amounts = TxBuilder.resolveModeB(
            account, NetworkType.MAINNET, mapOf(id to 100_000L),
            rows = listOf(ModeBRow(recipient, null, listOf(id))),
            opReturnScripts = emptyList(),
            feeUtxoIds = emptyList(),
            changeNone = true, feeRateSatVb = 5, feeSats = null,
        )
        // no change output in the fee estimate
        val expectedFee = (TxSizes.TX_OVERHEAD_VB + account.scriptType.inputVb() +
            TxSizes.outputVb(Addresses.parse(recipient, NetworkType.MAINNET).scriptPubKey.size)) * 5
        assertEquals(100_000L - expectedFee, amounts[0])
    }

    @Test
    fun `mode B - blank row with a disjoint fee UTXO keeps its full value`() {
        val account = mainnetAccount()
        val x = "cc".repeat(32) + ":0"
        val y = "dd".repeat(32) + ":0"
        val recipient = account.address(0, 5)
        val amounts = TxBuilder.resolveModeB(
            account, NetworkType.MAINNET, mapOf(x to 100_000L, y to 50_000L),
            rows = listOf(ModeBRow(recipient, null, listOf(x))),
            opReturnScripts = emptyList(),
            feeUtxoIds = listOf(y),
            changeNone = false, feeRateSatVb = 5, feeSats = null,
        )
        assertEquals(100_000L, amounts[0])
    }

    @Test
    fun `mode B - explicit row plus blank row sharing the same UTXOs`() {
        val account = mainnetAccount()
        val x = "ee".repeat(32) + ":0"
        val a = account.address(0, 5)
        val b = account.address(0, 6)
        val amounts = TxBuilder.resolveModeB(
            account, NetworkType.MAINNET, mapOf(x to 100_000L),
            rows = listOf(ModeBRow(a, 40_000L, listOf(x)), ModeBRow(b, null, listOf(x))),
            opReturnScripts = emptyList(),
            feeUtxoIds = listOf(x),
            changeNone = false, feeRateSatVb = 5, feeSats = null,
        )
        val expectedFee = (TxSizes.TX_OVERHEAD_VB + account.scriptType.inputVb() +
            2 * TxSizes.outputVb(Addresses.parse(a, NetworkType.MAINNET).scriptPubKey.size) +
            account.scriptType.changeVb()) * 5
        assertEquals(40_000L, amounts[0])
        assertEquals(100_000L - 40_000L - expectedFee, amounts[1])
    }

    @Test
    fun `mode B - absolute fee is respected`() {
        val account = mainnetAccount()
        val id = "ff".repeat(32) + ":0"
        val amounts = TxBuilder.resolveModeB(
            account, NetworkType.MAINNET, mapOf(id to 100_000L),
            rows = listOf(ModeBRow(account.address(0, 5), null, listOf(id))),
            opReturnScripts = emptyList(),
            feeUtxoIds = listOf(id),
            changeNone = false, feeRateSatVb = 5, feeSats = 1000L,
        )
        assertEquals(99_000L, amounts[0])
    }

    @Test
    fun `mode B - tiny UTXO that cannot cover fee plus dust fails clearly`() {
        val account = mainnetAccount()
        val id = "ab".repeat(32) + ":0"
        var message: String? = null
        try {
            TxBuilder.resolveModeB(
                account, NetworkType.MAINNET, mapOf(id to 600L),
                rows = listOf(ModeBRow(account.address(0, 5), null, listOf(id))),
                opReturnScripts = emptyList(),
                feeUtxoIds = listOf(id),
                changeNone = false, feeRateSatVb = 50, feeSats = null,
            )
        } catch (e: SendException) {
            message = e.message
        }
        assertTrue(message != null && message.contains("after the fee"))
    }

    @Test
    fun `mode B - resolved single-UTXO send builds without not-enough-funds`() {
        val account = mainnetAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG)
        val txid = "ff".repeat(32)
        val id = "$txid:0"
        val set = utxoSet(Spendable(txid, 0L, 100_000L, 0, 0, true))
        val recipient = account.address(0, 5)
        val amounts = TxBuilder.resolveModeB(
            account, NetworkType.MAINNET, mapOf(id to 100_000L),
            rows = listOf(ModeBRow(recipient, null, listOf(id))),
            opReturnScripts = emptyList(),
            feeUtxoIds = listOf(id),
            changeNone = false, feeRateSatVb = 5, feeSats = null,
        )
        val result = TxBuilder.build(
            account, w, set,
            BuildSpec(
                outputs = listOf(OutSpec.Payment(recipient, amounts[0]), OutSpec.Change),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf(id),
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val tx = (result as SendBuildResult.ReadyToBroadcast).tx
        // fee = inputs - outputs, and it is positive
        val outSum = tx.outputs.sumOf { it.value }
        assertTrue(100_000L - outSum > 0)
        assertTrue(outSum >= Units.DUST_LIMIT)
    }

    @Test
    fun `estimateMaxSpend reserves one payment output and no change`() {
        val account = mainnetAccount()
        val spendables = listOf(
            Spendable("11".repeat(32), 0L, 60_000L, 0, 0, true),
            Spendable("22".repeat(32), 0L, 40_000L, 1, 1, true),
        )
        val max = sendService.estimateMaxSpend(
            account,
            UtxoSet(spendables, 100_000L, 100_000L),
            5,
        )
        // A MAX spend has one payment output (reserved at the largest standard
        // size, 43 vB) and NO change output — reserving change vbytes inflated
        // the effective fee rate of every max spend.
        val expectedVsize = TxSizes.TX_OVERHEAD_VB + 2 * account.scriptType.inputVb() +
            TxSizes.p2trOutputVb()
        assertEquals(100_000L - expectedVsize * 5, max)
    }

    @Test
    fun `transaction version 1 or 2 is honored in the built transaction`() {
        val account = mainnetAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG)
        val txid = "ab".repeat(32)
        val set = utxoSet(Spendable(txid, 0L, 100_000L, 0, 0, true))
        for (v in listOf(1L, 2L)) {
            val result = TxBuilder.build(
                account, w, set,
                BuildSpec(
                    outputs = listOf(OutSpec.Payment(account.address(0, 5), 50_000L), OutSpec.Change),
                    feeRateSatVb = 5,
                    selectedUtxoIds = listOf("$txid:0"),
                    signLocally = false,
                    version = v,
                ),
            )
            val req = result as SendBuildResult.RequiresSignatures
            assertEquals(v, req.psbt.unsignedTx!!.version)
            assertEquals(
                if (v == 1L) "01000000" else "02000000",
                req.psbt.unsignedTx!!.toHex().take(8),
            )
        }
    }

    @Test
    fun `bip68 relative locktime encodes sequence numbers`() {
        val account = mainnetAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG)
        val txid = "cb".repeat(32)
        val set = utxoSet(Spendable(txid, 0L, 100_000L, 0, 0, true))

        // blocks mode: sequence = value
        val byBlocks = TxBuilder.build(
            account, w, set,
            BuildSpec(
                outputs = listOf(OutSpec.Payment(account.address(0, 5), 50_000L), OutSpec.Change),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf("$txid:0"),
                signLocally = false,
                version = 2,
                relativeLocktimeBlocks = 10,
            ),
        ) as SendBuildResult.RequiresSignatures
        assertEquals(10L, byBlocks.psbt.unsignedTx!!.inputs[0].sequence)

        // time mode: sequence = 0x00400000 | value (70 -> 0x00400046)
        val byTime = TxBuilder.build(
            account, w, set,
            BuildSpec(
                outputs = listOf(OutSpec.Payment(account.address(0, 5), 50_000L), OutSpec.Change),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf("$txid:0"),
                signLocally = false,
                version = 2,
                relativeLocktime512s = 70,
            ),
        ) as SendBuildResult.RequiresSignatures
        assertEquals(0x00400046L, byTime.psbt.unsignedTx!!.inputs[0].sequence)
        // the warning is surfaced for the review screen
        assertTrue(
            TxBuilder.warnings(
                feeSats = 500, vsize = 100, amountSats = 50_000, walletBalanceSats = 100_000,
                inputCount = 1, outputCount = 2, opReturnPresent = false,
                relativeLocktime512s = 70,
            ).any { it.contains("Relative timelock") },
        )
    }

    @Test
    fun `bip68 relative locktime requires version 2`() {
        val account = mainnetAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG)
        val txid = "db".repeat(32)
        val set = utxoSet(Spendable(txid, 0L, 100_000L, 0, 0, true))
        val ex = assertFailsWith<IllegalArgumentException> {
            TxBuilder.build(
                account, w, set,
                BuildSpec(
                    outputs = listOf(OutSpec.Payment(account.address(0, 5), 50_000L), OutSpec.Change),
                    feeRateSatVb = 5,
                    selectedUtxoIds = listOf("$txid:0"),
                    signLocally = false,
                    version = 1,
                    relativeLocktimeBlocks = 5,
                ),
            )
        }
        assertTrue(ex.message!!.contains("version 2"))
    }

    @Test
    fun `build without local signing returns a fully unsigned psbt for review`() {
        val account = mainnetAccount()
        val w = wallet(NetworkType.MAINNET, WalletKind.SINGLE_SIG)
        val txid = "ac".repeat(32)
        val set = utxoSet(Spendable(txid, 0L, 100_000L, 0, 0, true))
        val result = TxBuilder.build(
            account, w, set,
            BuildSpec(
                outputs = listOf(OutSpec.Payment(account.address(0, 5), 50_000L), OutSpec.Change),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf("$txid:0"),
                signLocally = false,
            ),
        )
        assertTrue(result is SendBuildResult.RequiresSignatures)
        val req = result as SendBuildResult.RequiresSignatures
        assertEquals(0, req.signaturesHave)
        assertTrue(req.psbt.inputs.all { it.partialSigs.isEmpty() && it.tapKeySig == null })
        // and signing it afterwards completes locally
        val key = account.key(0, 0)
        assertTrue(req.psbt.signInput(0, key.privKey ?: error("no key"), key.pubKey))
        assertTrue(req.psbt.isComplete())
    }
}
