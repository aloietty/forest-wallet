package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Ecc
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.Schnorr
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.crypto.Wif
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.BuildSpec
import com.bitcoinwallet.core.wallet.Descriptors
import com.bitcoinwallet.core.wallet.OutSpec
import com.bitcoinwallet.core.wallet.RawInput
import com.bitcoinwallet.core.wallet.ScriptType
import com.bitcoinwallet.core.wallet.SendBuildResult
import com.bitcoinwallet.core.wallet.SendException
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.wallet.Spendable
import com.bitcoinwallet.core.wallet.TxBuilder
import com.bitcoinwallet.core.wallet.UtxoSet
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger

/**
 * Script-type support: Schnorr (BIP-340), taproot tweaks + sighash (BIP-341/86),
 * legacy and nested-segwit derivation/signing (BIP-44/49/143), WIF and descriptors.
 */
class ScriptTypesTest {

    private val words = Vectors.BIP84_MNEMONIC.split(" ")

    private fun hex(s: String): ByteArray = Hex.decode(s)

    // ------------------------------------------------------------ BIP-340 Schnorr

    @Test
    fun `absolute fee overrides the rate`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(
                outputs = listOf(OutSpec.Payment(account.address(0, 5), 40_000L), OutSpec.Change),
                feeRateSatVb = 5,
                feeSats = 245L,
                selectedUtxoIds = listOf(utxoId),
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val ready = result as SendBuildResult.ReadyToBroadcast
        assertEquals(245L, ready.feeSats)
        // input minus payment minus exact fee lands in the change output
        assertEquals(100_000L - 40_000L - 245L, ready.tx.outputs.first { it.value != 40_000L }.value)
    }

    @Test
    fun `sweep output takes everything minus the fee`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        val dest = account.address(0, 9)
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(
                outputs = listOf(OutSpec.Sweep(dest)),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf(utxoId),
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val ready = result as SendBuildResult.ReadyToBroadcast
        assertEquals(1, ready.tx.outputs.size)
        assertEquals(100_000L - ready.feeSats, ready.tx.outputs[0].value)
        val parsed = Addresses.parse(dest, NetworkType.MAINNET)
        assertTrue(ready.tx.outputs[0].scriptPubKey.contentEquals(parsed.scriptPubKey))
    }

    @Test
    fun `absolute fee of zero is allowed`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(
                outputs = listOf(OutSpec.Payment(account.address(0, 5), 40_000L), OutSpec.Change),
                feeRateSatVb = 5,
                feeSats = 0L,
                selectedUtxoIds = listOf(utxoId),
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val ready = result as SendBuildResult.ReadyToBroadcast
        assertEquals(0L, ready.feeSats)
        assertEquals(100_000L - 40_000L, ready.tx.outputs.first { it.value != 40_000L }.value)
    }

    @Test
    fun `address families per script type`() {
        val expected = mapOf(
            ScriptType.P2PKH to "1",
            ScriptType.P2SH_P2WPKH to "3",
            ScriptType.P2WPKH to "bc1q",
            ScriptType.P2TR to "bc1p",
        )
        for (t in expected.keys) {
            val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = t)
            val a = account.address(0, 0)
            assertTrue("${t.displayName} produced $a", a.startsWith(expected.getValue(t)))
        }
    }

    @Test
    fun `schnorr sign vectors`() {
        val cases = listOf(
            Triple(Vectors.SCHNORR_0_SK, Vectors.SCHNORR_0_AUX, Pair(Vectors.SCHNORR_0_MSG, Vectors.SCHNORR_0_SIG)),
            Triple(Vectors.SCHNORR_1_SK, Vectors.SCHNORR_1_AUX, Pair(Vectors.SCHNORR_1_MSG, Vectors.SCHNORR_1_SIG)),
            Triple(Vectors.SCHNORR_2_SK, Vectors.SCHNORR_2_AUX, Pair(Vectors.SCHNORR_2_MSG, Vectors.SCHNORR_2_SIG)),
            Triple(Vectors.SCHNORR_3_SK, Vectors.SCHNORR_3_AUX, Pair(Vectors.SCHNORR_3_MSG, Vectors.SCHNORR_3_SIG)),
        )
        for ((i, c) in cases.withIndex()) {
            val sig = Schnorr.sign(
                hex(c.third.first),          // message
                BigInteger(1, hex(c.first)), // secret key
                hex(c.second),               // aux randomness
            )
            assertEquals("vector $i signature", c.third.second.lowercase(), Hex.encode(sig))
        }
    }

    @Test
    fun `schnorr verify vectors`() {
        val msg = hex("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89")
        // valid signature (vector 4)
        assertTrue(
            Schnorr.verify(hex(Vectors.SCHNORR_V4_PUB), hex(Vectors.SCHNORR_V4_MSG), hex(Vectors.SCHNORR_V4_SIG)),
        )
        // public key not on the curve (vector 5)
        assertFalse(Schnorr.verify(hex(Vectors.SCHNORR_V5_PUB), msg, hex(Vectors.SCHNORR_V5_SIG)))
        // negated s value (vector 8)
        val dff1 = "DFF1D77F2A671C5F36183726DB2341BE58FEAE1DA2DECED843240F7B502BA659"
        assertFalse(Schnorr.verify(hex(dff1), msg, hex(Vectors.SCHNORR_V8_SIG)))
        // sG - eP is infinite (vector 9)
        assertFalse(Schnorr.verify(hex(dff1), msg, hex(Vectors.SCHNORR_V9_SIG)))
    }

    // ------------------------------------------------------------ BIP-341 tweak

    @Test
    fun `taproot tweak vector`() {
        val internal = hex(Vectors.TR_TWEAK_INTERNAL)
        // lift_x of the internal key; recompute its compressed form to use Taproot.outputKey
        val compressed = byteArrayOf(0x02) + internal
        val output = Taproot.outputKey(compressed)
        assertEquals(Vectors.TR_TWEAK_OUTPUT, Hex.encode(output))
        val spk = Taproot.outputScript(compressed)
        assertEquals(Vectors.TR_TWEAK_SPK, Hex.encode(spk))
        assertEquals(
            Vectors.TR_TWEAK_TWEAK,
            Hex.encode(Taproot.tweakInt(internal).toByteArray().let {
                if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it
            }).padStart(64, '0'),
        )
        val parsed = Addresses.parse(Vectors.TR_TWEAK_ADDRESS, NetworkType.MAINNET)
        assertTrue(parsed.scriptPubKey.contentEquals(spk))
    }

    // ------------------------------------------------------------ BIP-341 sighash

    private fun bip341Utxos(): Pair<List<Long>, List<ByteArray>> {
        val spks = Vectors.BIP341_UTXO_SPKS.split(",").map { hex(it) }
        val amounts = Vectors.BIP341_UTXO_AMOUNTS.split(",").map { it.toLong() }
        return Pair(amounts, spks)
    }

    @Test
    fun `bip341 sighash vectors`() {
        val tx = Transaction.fromHex(Vectors.BIP341_RAW_TX)
        val (amounts, spks) = bip341Utxos()

        // ANYONECANPAY|SINGLE (0x83)
        assertEquals(
            Vectors.BIP341_IN1_SIGHASH,
            Hex.encode(Sighash.bip341SigHash(tx, 1, amounts, spks, 0x83)),
        )
        // SIGHASH_ALL (0x01)
        assertEquals(
            Vectors.BIP341_IN3_SIGHASH,
            Hex.encode(Sighash.bip341SigHash(tx, 3, amounts, spks, 0x01)),
        )
        // SIGHASH_DEFAULT (0x00)
        assertEquals(
            Vectors.BIP341_IN4_SIGHASH,
            Hex.encode(Sighash.bip341SigHash(tx, 4, amounts, spks, 0x00)),
        )
        // SIGHASH_NONE (0x02)
        assertEquals(
            Vectors.BIP341_IN6_SIGHASH,
            Hex.encode(Sighash.bip341SigHash(tx, 6, amounts, spks, 0x02)),
        )
    }

    @Test
    fun `bip341 key path signing vectors`() {
        val tx = Transaction.fromHex(Vectors.BIP341_RAW_TX)
        val (amounts, spks) = bip341Utxos()

        // Input 4: SIGHASH_DEFAULT, 64-byte signature, zero aux randomness
        run {
            val priv = BigInteger(1, hex(Vectors.BIP341_IN4_PRIV))
            val internalPub = Ecc.pubKeyFromPriv(priv)
            val merkle = hex(Vectors.BIP341_IN4_MERKLE)
            val sighash = Sighash.bip341SigHash(tx, 4, amounts, spks, 0x00)
            val sig = Taproot.signKeyPath(sighash, priv, internalPub, 0x00, merkle)
            assertEquals(Vectors.BIP341_IN4_WITNESS, Hex.encode(sig))
        }
        // Input 3: SIGHASH_ALL, 65-byte signature ending in 0x01
        run {
            val priv = BigInteger(1, hex(Vectors.BIP341_IN3_PRIV))
            val internalPub = Ecc.pubKeyFromPriv(priv)
            val merkle = hex(Vectors.BIP341_IN3_MERKLE)
            val sighash = Sighash.bip341SigHash(tx, 3, amounts, spks, 0x01)
            val sig = Taproot.signKeyPath(sighash, priv, internalPub, 0x01, merkle)
            assertEquals(Vectors.BIP341_IN3_WITNESS, Hex.encode(sig))
        }
    }

    // ------------------------------------------------------------ BIP-86 derivation

    @Test
    fun `bip86 taproot account derivation`() {
        val account = SingleSigAccount.fromMnemonic(
            words, "", NetworkType.MAINNET, scriptType = ScriptType.P2TR,
        )
        assertEquals(Vectors.BIP86_XPRV, account.accountKey.serializeXprv("0488ade4"))
        assertEquals(Vectors.BIP86_ADDR_0_0, account.address(0, 0))
        assertEquals(
            Vectors.BIP86_INTERNAL_0_0,
            Hex.encode(Taproot.xonly(account.pubKeyAt(0, 0))),
        )
        assertEquals(
            Vectors.BIP86_OUTPUT_0_0,
            Hex.encode(Taproot.outputKey(account.pubKeyAt(0, 0))),
        )
        assertEquals(Vectors.BIP86_ADDR_0_1, account.address(0, 1))
        assertEquals(Vectors.BIP86_ADDR_1_0, account.address(1, 0))
    }

    // ------------------------------------------------------------ BIP-49 / BIP-44

    @Test
    fun `bip49 nested segwit testnet vector`() {
        val account = SingleSigAccount.fromMnemonic(
            words, "", NetworkType.TESTNET4, scriptType = ScriptType.P2SH_P2WPKH,
        )
        assertEquals(Vectors.BIP49_UPUB, account.accountXpub)
        assertEquals(Vectors.BIP49_PUB_0_0, Hex.encode(account.pubKeyAt(0, 0)))
        assertEquals(Vectors.BIP49_ADDR_0_0, account.address(0, 0))
        val priv = account.privateKey(0, 0)!!
        assertEquals(Vectors.BIP49_PRIV_0_0_HEX, Hex.encode(Bytes32(priv)))
        assertEquals(Vectors.BIP49_WIF_0_0, Wif.encode(priv, NetworkType.TESTNET4))
        assertEquals(BigInteger(1, hex(Vectors.BIP49_PRIV_0_0_HEX)), Wif.decode(Vectors.BIP49_WIF_0_0))
    }

    @Test
    fun `bip44 legacy mainnet vector`() {
        val account = SingleSigAccount.fromMnemonic(
            words, "", NetworkType.MAINNET, scriptType = ScriptType.P2PKH,
        )
        // xpub/tpub serialization for legacy
        assertEquals(
            "xpub6BosfCnifzxcFwrSzQiqu2DBVTshkCXacvNsWGYJVVhhawA7d4R5WSWGFNbi8Aw6ZRc1brxMyWMzG3DSSSSoekkudhUd9yLb6qx39T9nMdj",
            account.accountXpub,
        )
        assertEquals(Vectors.BIP44_ADDR_0_0, account.address(0, 0))
    }

    private fun Bytes32(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        return if (raw.size == 32) raw else raw.copyOfRange(raw.size - 32, raw.size)
    }

    // ------------------------------------------------------------ BIP-143 nested sighash + finalize

    @Test
    fun `nested segwit bip143 sighash and full signing`() {
        val tx = Transaction.fromHex(Vectors.BIP143_NESTED_TX)
        val priv = BigInteger(1, hex(Vectors.BIP143_NESTED_PRIV))
        val pub = hex(Vectors.BIP143_NESTED_PUB)

        val psbt = Psbt(unsignedTx = tx.copy())
        val input = com.bitcoinwallet.core.psbt.PsbtInput(
            witnessUtxo = com.bitcoinwallet.core.util.Bytes.uint64LE(Vectors.BIP143_NESTED_AMOUNT) +
                com.bitcoinwallet.core.util.Bytes.varbytes(hex(Vectors.BIP143_NESTED_SPK)),
            redeemScript = hex(Vectors.BIP143_NESTED_REDEEM),
            sigHashType = Sighash.SIGHASH_ALL,
        )
        psbt.inputs.add(input)

        assertTrue(psbt.signInput(0, priv, pub))
        assertTrue(psbt.isComplete())
        psbt.tryFinalizeAll()
        val signed = psbt.extract()
        assertEquals(Vectors.BIP143_NESTED_SIGNED, signed.toHex())
    }

    // ------------------------------------------------------------ legacy sighash

    @Test
    fun `legacy sighash matches a real P2PK signature`() {
        val tx = Transaction.fromHex(Vectors.LEGACY_P2PK_TX)
        val subscript = hex(Vectors.LEGACY_P2PK_SCRIPT)
        val sighash = Sighash.legacySigHash(tx, 0, subscript, Sighash.SIGHASH_ALL)
        assertTrue(Vectors.LEGACY_P2PK_SIG.endsWith("01")) // trailing SIGHASH_ALL byte
        val sig = Ecc.Signature.fromDer(hex(Vectors.LEGACY_P2PK_SIG.dropLast(2)))
        // The BIP-143 example's first input signature must verify against our legacy sighash.
        assertTrue(Ecc.verify(sighash, sig, hex(Vectors.LEGACY_P2PK_PUB)))
    }

    // ------------------------------------------------------------ full build round trips

    private fun synthWallet(account: SingleSigAccount, kind: WalletKind = WalletKind.SINGLE_SIG): WalletData =
        WalletData(
            id = "test",
            name = "test",
            network = account.network,
            kind = kind,
            createdAt = 0,
            scriptType = account.scriptType,
            mnemonic = if (kind == WalletKind.SINGLE_SIG) Vectors.BIP84_MNEMONIC else null,
            accountXpub = account.accountXpub,
        )

    private fun oneUtxo(value: Long, chain: Int = 0, index: Int = 0): UtxoSet =
        UtxoSet(
            spendables = listOf(Spendable("11".repeat(32), 0, value, chain, index, confirmed = true)),
            confirmedSats = value,
            totalSats = value,
        )

    @Test
    fun `taproot wallet build sign and finalize`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2TR)
        val wallet = synthWallet(account)
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(
                outputs = listOf(OutSpec.Payment(Vectors.BIP86_ADDR_0_1, 40_000L)),
                feeRateSatVb = 5,
                rbf = true,
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val tx = (result as SendBuildResult.ReadyToBroadcast).tx
        // key-path spend: empty scriptSig, single 64-byte witness item
        assertTrue(tx.inputs[0].scriptSig.isEmpty())
        assertEquals(1, tx.inputs[0].witness?.size)
        assertEquals(64, tx.inputs[0].witness!![0].size)
        // serialized tx must round trip
        assertEquals(tx.toHex(), Transaction.fromHex(tx.toHex()).toHex())
    }

    @Test
    fun `legacy and nested wallets build sign and finalize`() {
        for (type in listOf(ScriptType.P2PKH, ScriptType.P2SH_P2WPKH)) {
            val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = type)
            val wallet = synthWallet(account)
            val result = TxBuilder.build(
                account, wallet, oneUtxo(100_000L),
                BuildSpec(
                    outputs = listOf(OutSpec.Payment(Vectors.BIP44_ADDR_0_0, 30_000L)),
                    feeRateSatVb = 5,
                    rbf = false,
                ),
            )
            assertTrue("build failed for $type", result is SendBuildResult.ReadyToBroadcast)
            val tx = (result as SendBuildResult.ReadyToBroadcast).tx
            when (type) {
                ScriptType.P2PKH -> {
                    // legacy: scriptSig carries sig+pub, no witness
                    assertTrue(tx.inputs[0].scriptSig.isNotEmpty())
                    assertFalse(tx.hasWitness())
                }
                ScriptType.P2SH_P2WPKH -> {
                    // nested: scriptSig carries the redeem script, witness sig+pub
                    assertTrue(tx.inputs[0].scriptSig.isNotEmpty())
                    assertEquals(23, tx.inputs[0].scriptSig.size)
                    assertEquals(2, tx.inputs[0].witness?.size)
                }
                else -> {}
            }
            assertEquals(tx.toHex(), Transaction.fromHex(tx.toHex()).toHex())
        }
    }

    @Test
    fun `taproot psbt survives serialization round trip with tap fields`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2TR)
        val wallet = synthWallet(account)
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(outputs = listOf(OutSpec.Payment(Vectors.BIP86_ADDR_0_1, 40_000L)), feeRateSatVb = 3),
        )
        // Watch-only build is not possible here (we have the seed); use a psbt built
        // from the same spec but with a watch-only account to force RequiresSignatures.
        val watchAccount = SingleSigAccount.fromAccountXkey(account.accountXpub, NetworkType.MAINNET, ScriptType.P2TR)
        val watchWallet = synthWallet(watchAccount, kind = WalletKind.WATCH_ONLY)
        val watchResult = TxBuilder.build(
            watchAccount, watchWallet, oneUtxo(100_000L),
            BuildSpec(outputs = listOf(OutSpec.Payment(Vectors.BIP86_ADDR_0_1, 40_000L)), feeRateSatVb = 3),
        )
        assertTrue(watchResult is SendBuildResult.RequiresSignatures)
        val psbt = (watchResult as SendBuildResult.RequiresSignatures).psbt
        assertNotNull(psbt.inputs[0].tapInternalKey)

        val reloaded = Psbt.parse(psbt.serialize())
        assertNotNull(reloaded.inputs[0].tapInternalKey)
        assertTrue(reloaded.inputs[0].tapBip32Derivations.isNotEmpty())

        // The spending account can sign the reloaded PSBT via the offline signer.
        val added = com.bitcoinwallet.core.wallet.PsbtSigner.sign(reloaded, account, scanLimit = 5)
        assertEquals(1, added)
        assertTrue(reloaded.isComplete())
        reloaded.tryFinalizeAll()
        val tx = reloaded.extract()
        assertEquals(64, tx.inputs[0].witness!![0].size)
        val signedTxid = result.let { (it as SendBuildResult.ReadyToBroadcast).txid }
        assertEquals(signedTxid, tx.txid())
    }

    @Test
    fun `raw builder with external input produces unsigned psbt`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        // one wallet input + one external P2TR input with a known script
        val externalSpk = Vectors.TR_TWEAK_SPK
        val result = TxBuilder.build(
            account, wallet, oneUtxo(50_000L),
            BuildSpec(
                outputs = listOf(OutSpec.Payment(Vectors.BIP44_ADDR_0_0, 30_000L)),
                feeRateSatVb = 5,
                extraInputs = listOf(
                    RawInput("22".repeat(32), 1, 50_000L, externalSpk, chain = 0, index = 0),
                    RawInput("33".repeat(32), 0, 50_000L, externalSpk), // external, unsigned here
                ),
            ),
        )
        assertTrue(result is SendBuildResult.RequiresSignatures)
        val psbt = (result as SendBuildResult.RequiresSignatures).psbt
        assertEquals(2, psbt.inputs.size)
        // our input is signed, the external one is not
        assertEquals(1, psbt.inputs[0].partialSigs.size)
        assertTrue(psbt.inputs[1].partialSigs.isEmpty())
        assertFalse(psbt.isComplete())
    }

    // ------------------------------------------------------------ descriptors

    @Test
    fun `descriptor round trips for all script types`() {
        for (type in listOf(ScriptType.P2PKH, ScriptType.P2SH_P2WPKH, ScriptType.P2WPKH, ScriptType.P2TR)) {
            val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = type)
            val descriptor = Descriptors.forSingleSig(account)
            val reloaded = Descriptors.parse(descriptor, NetworkType.MAINNET) as SingleSigAccount
            assertEquals("xpub mismatch for $type", account.accountXpub, reloaded.accountXpub)
            assertEquals("address mismatch for $type", account.address(0, 0), reloaded.address(0, 0))
            assertEquals("change mismatch for $type", account.address(1, 0), reloaded.address(1, 0))
            assertEquals(type, reloaded.scriptType)
        }
    }

    @Test
    fun `descriptor import with key origin keeps the path`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2TR)
        val fp = Hex.encode(account.rootFingerprint)
        val descriptor = "tr([$fp/86h/0h/0h]${account.accountXpub}/0/*)"
        val reloaded = Descriptors.parse(descriptor, NetworkType.MAINNET) as SingleSigAccount
        assertEquals(account.address(0, 0), reloaded.address(0, 0))
        assertEquals("m/86'/0'/0'", reloaded.accountPath)
    }

    @Test
    fun `legacy xpub import maps to legacy script type`() {
        val legacy = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2PKH)
        val imported = SingleSigAccount.fromAccountXkey(legacy.accountXpub, NetworkType.MAINNET)
        assertEquals(ScriptType.P2PKH, imported.scriptType)
        assertEquals(legacy.address(0, 0), imported.address(0, 0))
    }

    // ------------------------------------------------------------ DER canonicity (BIP-66)

    private fun assertCanonicalDer(der: ByteArray) {
        assertTrue("sig too short", der.size >= 8)
        assertEquals("sequence marker", 0x30, der[0].toInt() and 0xff)
        assertEquals("length byte must cover the whole signature", der.size - 2, der[1].toInt() and 0xff)
        var pos = 2
        for (label in listOf("r", "s")) {
            assertEquals("$label marker", 0x02, der[pos].toInt() and 0xff)
            pos++
            val len = der[pos].toInt() and 0xff
            pos++
            assertTrue("$label length sane (1..33)", len in 1..33)
            val content = der.copyOfRange(pos, pos + len)
            pos += len
            // integer must be positive: top bit clear (0x00 pad present when needed)
            assertTrue(
                "$label must not look negative (high bit set without 0x00 pad)",
                content[0].toInt() and 0x80 == 0,
            )
            // minimal: a pad byte is only allowed when the next byte needs it
            if (content.size > 1 && content[0].toInt() == 0) {
                assertTrue("$label has unnecessary 0x00 padding", content[1].toInt() and 0x80 != 0)
            }
            assertFalse("$label is zero", content.all { it.toInt() == 0 })
        }
        assertEquals("trailing bytes after signature", der.size, pos)
    }

    @Test
    fun `ecdsa signatures are always canonically DER encoded`() {
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        var highBitR = 0
        for (i in 1..60) {
            val priv = BigInteger(256, java.security.SecureRandom())
                .mod(Ecc.CURVE_ORDER.subtract(BigInteger.ONE))
                .add(BigInteger.ONE)
            val msg = sha.digest("der canonicity fuzz $i".toByteArray())
            val sig = Ecc.sign(msg, priv)
            assertCanonicalDer(sig.toDer())
            // low-S is mandatory under standardness rules
            assertTrue("s must be low-S", sig.s <= Ecc.CURVE_ORDER.shiftRight(1))
            // the signature must actually verify
            assertTrue("signature must verify", Ecc.verify(msg, sig, Ecc.pubKeyFromPriv(priv)))
            if (sig.r.toByteArray().size == 33) highBitR++
        }
        // Make sure the fuzz actually exercised values whose top byte has the
        // high bit set (the case that produced non-canonical DER before the fix).
        assertTrue("fuzz never produced a high-bit r value", highBitR > 0)
    }

    // ------------------------------------------------------------ frozen UTXOs & RBF replacement

    private val utxoId = "11".repeat(32) + ":0"

    @Test
    fun `frozen utxos are excluded from automatic selection`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        try {
            TxBuilder.build(
                account, wallet, oneUtxo(100_000L),
                BuildSpec(
                    outputs = listOf(OutSpec.Payment(Vectors.BIP44_ADDR_0_0, 30_000L)),
                    feeRateSatVb = 5,
                    frozenUtxoIds = setOf(utxoId),
                ),
            )
            fail("expected the build to fail: the only UTXO is frozen")
        } catch (e: SendException) {
            assertTrue(e.message!!.contains("No UTXOs to spend"))
        }
    }

    @Test
    fun `frozen utxos cannot be forced through coin control`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        try {
            TxBuilder.build(
                account, wallet, oneUtxo(100_000L),
                BuildSpec(
                    outputs = listOf(OutSpec.Payment(Vectors.BIP44_ADDR_0_0, 30_000L)),
                    feeRateSatVb = 5,
                    selectedUtxoIds = listOf(utxoId),
                    frozenUtxoIds = setOf(utxoId),
                ),
            )
            fail("expected the frozen selection to be rejected")
        } catch (e: Exception) {
            assertTrue("message was: ${e.message}", e.message!!.contains("frozen"))
        }
    }

    @Test
    fun `replacement with empty outputs returns everything as change`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(
                outputs = listOf(OutSpec.Change),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf(utxoId),
                rbf = true,
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val tx = (result as SendBuildResult.ReadyToBroadcast).tx
        // exactly one output: the change back to our wallet
        assertEquals(1, tx.outputs.size)
        assertTrue(tx.outputs[0].value in 1 until 100_000L)
        assertTrue(
            tx.outputs[0].scriptPubKey.contentEquals(account.scriptPubKey(1, wallet.lastUsedChange + 1)),
        )
        // RBF must be signalled on a replacement
        assertTrue(tx.inputs[0].sequence < 0xfffffffeL)
    }

    fun `burn build spends the whole input value on fee with zero outputs`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(
                outputs = emptyList(),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf(utxoId),
                rbf = true,
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val ready = result as SendBuildResult.ReadyToBroadcast
        // zero outputs: everything the inputs held is spent on the fee
        assertEquals(0, ready.tx.outputs.size)
        assertEquals(100_000L, ready.feeSats)
    }

    fun `signLocally false builds an unsigned psbt even with our own inputs`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(
                outputs = listOf(OutSpec.Payment(account.address(0, 5), 50_000L)),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf(utxoId),
                signLocally = false,
            ),
        )
        assertTrue(result is SendBuildResult.RequiresSignatures)
        val psbt = (result as SendBuildResult.RequiresSignatures).psbt
        assertEquals(0, result.signaturesHave)
        assertFalse(psbt.isComplete())
    }

    fun `outputs and change follow the exact order given in the spec`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(
                outputs = listOf(
                    OutSpec.OpReturnData("marker".toByteArray()),
                    OutSpec.Payment(account.address(0, 5), 30_000L),
                    OutSpec.Change,
                    OutSpec.Payment(account.address(0, 6), 20_000L),
                ),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf(utxoId),
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val tx = (result as SendBuildResult.ReadyToBroadcast).tx
        assertEquals(4, tx.outputs.size)
        // 1st: OP_RETURN, 2nd: payment, 3rd: change, 4th: payment
        assertTrue(tx.outputs[0].scriptPubKey[0] == 0x6a.toByte())
        assertEquals(30_000L, tx.outputs[1].value)
        assertTrue(tx.outputs[2].scriptPubKey.contentEquals(account.scriptPubKey(1, wallet.lastUsedChange + 1)))
        assertEquals(20_000L, tx.outputs[3].value)
    }

    fun `coin control inputs keep the callers ordering`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        val u1 = Spendable("aa".repeat(32), 0, 60_000L, 0, 0, confirmed = true)
        val u2 = Spendable("bb".repeat(32), 1, 40_000L, 0, 1, confirmed = true)
        val utxos = UtxoSet(listOf(u1, u2), 100_000L, 100_000L)
        val result = TxBuilder.build(
            account, wallet, utxos,
            BuildSpec(
                outputs = listOf(OutSpec.Payment(account.address(0, 5), 30_000L), OutSpec.Change),
                feeRateSatVb = 5,
                // deliberately NOT value order
                selectedUtxoIds = listOf("${"bb".repeat(32)}:1", "${"aa".repeat(32)}:0"),
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val tx = (result as SendBuildResult.ReadyToBroadcast).tx
        assertEquals("bb".repeat(32), Hex.encode(Bytes.reversed(tx.inputs[0].prevTxid)))
        assertEquals("aa".repeat(32), Hex.encode(Bytes.reversed(tx.inputs[1].prevTxid)))
    }

    fun `multiple op_return outputs are appended in order`() {
        val account = SingleSigAccount.fromMnemonic(words, "", NetworkType.MAINNET, scriptType = ScriptType.P2WPKH)
        val wallet = synthWallet(account)
        val d1 = "first".toByteArray()
        val d2 = "second-data".toByteArray()
        val result = TxBuilder.build(
            account, wallet, oneUtxo(100_000L),
            BuildSpec(
                outputs = listOf(
                    OutSpec.Payment(account.address(0, 5), 40_000L),
                    OutSpec.OpReturnData(d1),
                    OutSpec.OpReturnData(d2),
                ),
                feeRateSatVb = 5,
                selectedUtxoIds = listOf(utxoId),
            ),
        )
        assertTrue(result is SendBuildResult.ReadyToBroadcast)
        val tx = (result as SendBuildResult.ReadyToBroadcast).tx
        val ops = tx.outputs.filter { it.scriptPubKey.isNotEmpty() && it.scriptPubKey[0] == 0x6a.toByte() }
        assertEquals(2, ops.size)
        assertEquals(0L, ops[0].value)
        assertTrue(ops[0].scriptPubKey.contentEquals(byteArrayOf(0x6a.toByte(), d1.size.toByte()) + d1))
        assertTrue(ops[1].scriptPubKey.contentEquals(byteArrayOf(0x6a.toByte(), d2.size.toByte()) + d2))
    }
}
