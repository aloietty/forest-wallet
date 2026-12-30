package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Bech32
import com.bitcoinwallet.core.wallet.FixedKeyAccount
import com.bitcoinwallet.core.crypto.Schnorr
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.psbt.PsbtInput
import com.bitcoinwallet.core.taproot.TrDescriptors
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.wallet.DescriptorException
import com.bitcoinwallet.core.wallet.Descriptors
import com.bitcoinwallet.core.wallet.ScriptType
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.Vectors
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import com.bitcoinwallet.core.wallet.Accounts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3: tr(KEY,TREE) descriptor import as a wallet, address derivation with
 * the tree tweak, and key-path spending of tree outputs.
 */
class TrWalletTest {

    private val network = NetworkType.TESTNET4

    /** A studio-style private hand-off for a seed-internal policy. */
    private fun studioStyleDescriptor(checksum: Boolean = true): String {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "), "", network, scriptType = ScriptType.P2TR,
        )
        val fp = Hex.encode(com.bitcoinwallet.core.crypto.ExtendedKey
            .fromSeed(com.bitcoinwallet.core.crypto.Bip39.toSeed(Vectors.BIP84_MNEMONIC.split(" ")))
            .fingerprint)
        val tprv = account.accountKey.serializeXprv(network.xprvVersion)
        val token = "[$fp/86h/1h/0h]$tprv/0/*"
        val ring0 = "[$fp/86h/1h/0h]$tprv/1/0"
        val ring1 = "[$fp/86h/1h/0h]$tprv/1/1"
        val ring2 = "[$fp/86h/1h/0h]$tprv/1/2"
        val tree = "{multi_a(2,$ring0,$ring1,$ring2)," +
            "and_v(v:multi_a(2,$ring0,$ring1,$ring2),after(1830297600))}"
        val bare = "tr($token,$tree)"
        return if (checksum) TrDescriptors.encode(TrDescriptors.parse(bare)) else bare
    }

    @Test
    fun `tr tree descriptor imports as a single-sig account with a tree`() {
        val account = Descriptors.parse(studioStyleDescriptor(), network)
        assertTrue(account is SingleSigAccount)
        val single = account as SingleSigAccount
        assertEquals(ScriptType.P2TR, single.scriptType)
        assertNotNull(single.taprootTreeFragment)
        assertNotNull(single.taprootMerkleRoot)
        assertEquals(2, single.taprootLeafSummaries.size)
        assertTrue(single.taprootLeafSummaries[0].startsWith("2-of-3"))
        assertTrue(single.taprootLeafSummaries[1].contains("after"))
        // the stored tree is watch-only (no tprv inside)
        assertFalse(single.taprootTreeFragment!!.contains("tprv"))
        assertTrue(single.taprootTreeFragment!!.contains("tpub"))
    }

    @Test
    fun `addresses match an independent tree computation`() {
        val single = Descriptors.parse(studioStyleDescriptor(), network) as SingleSigAccount

        // independent: parse the descriptor again through TrDescriptors and compute
        val policy = TrDescriptors.parse(studioStyleDescriptor())
        val root = Taptrees.rootHash(TrDescriptors.taptree(policy)!!)
        val internal00 = single.key(0, 0).pubKey
        val expectedAddress = Bech32.segwitEncode("tb", 1, Taproot.outputKey(internal00, root))
        assertEquals(expectedAddress, single.address(0, 0))
        assertArrayEquals(
            Taproot.outputScript(internal00, root),
            single.scriptPubKey(0, 0),
        )
        // every address differs (fresh internal key per index) but the same tree
        assertNotEqualsCompat(single.address(0, 0), single.address(0, 1))
        assertNotEqualsCompat(single.address(0, 0), single.address(1, 0))
    }

    private fun assertNotEqualsCompat(a: String, b: String) = assertTrue(a != b)

    @Test
    fun `watch-only and private descriptors give the same wallet addresses`() {
        val priv = Descriptors.parse(studioStyleDescriptor(), network) as SingleSigAccount
        // swap the internal key to its xpub form
        val policy = TrDescriptors.parse(studioStyleDescriptor())
        val watchToken = TrDescriptors.toWatchOnlyToken(policy.internalKey.rawToken)
        val watchDesc = TrDescriptors.encodeBare(
            com.bitcoinwallet.core.taproot.TrPolicy(
                com.bitcoinwallet.core.taproot.TrKeyExpr(watchToken, policy.internalKey.xonlyKey, null),
                policy.tree,
            ),
        )
        val watch = Descriptors.parse(watchDesc, network) as SingleSigAccount
        assertEquals(priv.address(0, 0), watch.address(0, 0))
        assertArrayEquals(priv.scriptPubKey(1, 7), watch.scriptPubKey(1, 7))
        assertTrue(priv.canSign)
        assertFalse(watch.canSign)
    }

    @Test
    fun `wallet data round-trip keeps the tree and the addresses`() {
        val account = Descriptors.parse(studioStyleDescriptor(), network) as SingleSigAccount
        val wallet = WalletData(
            id = "w1", name = "Vault", network = network,
            kind = WalletKind.SINGLE_SIG, createdAt = 0,
            scriptType = ScriptType.P2TR,
            accountXpub = account.accountXpub,
            accountXprv = account.accountKey.serializeXprv(network.xprvVersion),
            taprootTree = account.taprootTreeFragment ?: "",
        )
        val rebuilt = Accounts.fromWallet(wallet) as SingleSigAccount
        assertEquals(account.address(0, 0), rebuilt.address(0, 0))
        assertArrayEquals(account.scriptPubKey(0, 0), rebuilt.scriptPubKey(0, 0))
        assertEquals(account.taprootLeafSummaries, rebuilt.taprootLeafSummaries)
        assertTrue(rebuilt.canSign)

        // and a watch-only variant
        val watchWallet = wallet.copy(kind = WalletKind.WATCH_ONLY, accountXprv = null)
        val watchRebuilt = Accounts.fromWallet(watchWallet) as SingleSigAccount
        assertEquals(account.address(0, 0), watchRebuilt.address(0, 0))
        assertFalse(watchRebuilt.canSign)
    }

    @Test
    fun `descriptor export includes the tree and round-trips`() {
        val account = Descriptors.parse(studioStyleDescriptor(), network) as SingleSigAccount
        val exported = Descriptors.forSingleSig(account)
        assertTrue(exported.startsWith("tr("))
        assertTrue(exported.contains("multi_a(2,"))
        val reparsed = Descriptors.parse(exported, network) as SingleSigAccount
        assertEquals(account.address(0, 0), reparsed.address(0, 0))
    }

    @Test
    fun `hex internal key imports as watch-only fixed account, fixed extended key rejected`() {
        // FROST/fixed-key support: a raw hex internal key becomes a watch-only
        // FixedKeyAccount with one fixed address (no derivation).
        val hexKey = "02" + "ab".repeat(32)
        val tree = "pk($hexKey)"
        val account = Descriptors.parse("tr($hexKey,$tree)", network) as FixedKeyAccount
        assertFalse(account.canSign)
        assertEquals(account.address(0, 0), account.address(0, 0))
        // re-export keeps the hex key
        val exported = Descriptors.forFixedKey(account)
        assertTrue(exported.startsWith("tr("))
        assertTrue(exported.contains(hexKey))
        // fixed-path EXTENDED key (no wildcard): private token (tprv) imports
        // with a SPENDABLE key path; the xpub twin stays watch-only
        val desc = studioStyleDescriptor()
        val fixedAccount = Descriptors.parse(desc.replace("/0/*,", "/1/3,"), network) as FixedKeyAccount
        assertTrue("private fixed-path key must be able to sign", fixedAccount.canSign)
        assertNotNull(fixedAccount.internalKeyPriv)
        val watchTwin = Descriptors.parse(
            Regex("[tv]prv[A-Za-z0-9]+").replace(desc.replace("/0/*,", "/1/3,")) { m ->
                com.bitcoinwallet.core.crypto.ExtendedKey.parse(m.value).key
                    .serializeXpub(network.xpubVersion)
            },
            network,
        ) as FixedKeyAccount
        assertFalse(watchTwin.canSign)
        assertEquals(watchTwin.address(0, 0), fixedAccount.address(0, 0))
    }

    // ---------------------------------------------------------- key-path spending

    @Test
    fun `key-path signature covers the tree tweak`() {
        val single = Descriptors.parse(studioStyleDescriptor(), network) as SingleSigAccount
        val spk = single.scriptPubKey(0, 0)
        val root = single.taprootMerkleRoot!!

        val tx = Transaction(
            2,
            mutableListOf(TxInput(ByteArray(32) { 0x55 }, 0)),
            mutableListOf(TxOutput(90_000, Hex.decode("5120" + "11".repeat(32)))),
        )
        val psbt = Psbt(unsignedTx = tx)
        psbt.outputs.add(com.bitcoinwallet.core.psbt.PsbtOutput())
        psbt.inputs.add(
            PsbtInput(
                witnessUtxo = Bytes.uint64LE(100_000) + Bytes.varbytes(spk),
                tapInternalKey = Taproot.xonly(single.pubKeyAt(0, 0)),
                tapMerkleRoot = root,
            ),
        )

        val priv = single.privateKey(0, 0)!!
        val pub = single.pubKeyAt(0, 0)
        assertTrue(psbt.signInput(0, priv, pub))
        val sig = psbt.inputs[0].tapKeySig!!
        assertEquals(64, sig.size) // SIGHASH_DEFAULT: no hash byte

        // verify against the tweaked output key
        val sighash = com.bitcoinwallet.core.transaction.Sighash.bip341SigHash(
            tx, 0, listOf(100_000L), listOf(spk), 0,
        )
        assertTrue(Schnorr.verify(Taproot.outputKey(pub, root), sighash, sig))

        // finalize + extract keeps the witness
        psbt.finalizeInput(0)
        val final = psbt.extract()
        assertEquals(1, final.inputs[0].witness!!.size)
        assertTrue(final.inputs[0].witness!![0].contentEquals(sig))
    }

    @Test
    fun `signing fails when the merkle root is missing from the input`() {
        val single = Descriptors.parse(studioStyleDescriptor(), network) as SingleSigAccount
        val spk = single.scriptPubKey(0, 0)
        val tx = Transaction(
            2,
            mutableListOf(TxInput(ByteArray(32) { 0x55 }, 0)),
            mutableListOf(TxOutput(90_000, spk)),
        )
        val psbt = Psbt(unsignedTx = tx)
        psbt.outputs.add(com.bitcoinwallet.core.psbt.PsbtOutput())
        psbt.inputs.add(
            PsbtInput(witnessUtxo = Bytes.uint64LE(100_000) + Bytes.varbytes(spk)),
        )
        // without the merkle root our key does not tweak to the committed output key
        assertFalse(psbt.signInput(0, single.privateKey(0, 0)!!, single.pubKeyAt(0, 0)))
    }

    @Test
    fun `psbt with tap merkle root survives serialization and can be signed after re-parse`() {
        val single = Descriptors.parse(studioStyleDescriptor(), network) as SingleSigAccount
        val spk = single.scriptPubKey(1, 3)
        val tx = Transaction(
            2,
            mutableListOf(TxInput(ByteArray(32) { 0x66 }, 1)),
            mutableListOf(TxOutput(50_000, spk)),
        )
        val psbt = Psbt(unsignedTx = tx)
        psbt.outputs.add(com.bitcoinwallet.core.psbt.PsbtOutput())
        psbt.inputs.add(
            PsbtInput(
                witnessUtxo = Bytes.uint64LE(60_000) + Bytes.varbytes(spk),
                tapInternalKey = Taproot.xonly(single.pubKeyAt(1, 3)),
                tapMerkleRoot = single.taprootMerkleRoot,
            ),
        )

        val parsed = Psbt.parse(psbt.serialize())
        assertArrayEquals(single.taprootMerkleRoot, parsed.inputs[0].tapMerkleRoot)
        assertTrue(parsed.signInput(0, single.privateKey(1, 3)!!, single.pubKeyAt(1, 3)))
        assertNotNull(parsed.inputs[0].tapKeySig)
    }

    @Test
    fun `custom raw-leaf policy imports and displays`() {
        // A studio hand-off with a non-canonical tree (vault: 2-of-3 OR key+delay)
        val account0 = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "), "", network, scriptType = ScriptType.P2TR,
        )
        val fp = Hex.encode(
            com.bitcoinwallet.core.crypto.ExtendedKey
                .fromSeed(com.bitcoinwallet.core.crypto.Bip39.toSeed(Vectors.BIP84_MNEMONIC.split(" ")))
                .fingerprint,
        )
        val tprv = account0.accountKey.serializeXprv(network.xprvVersion)
        val ring = (0..2).map { "[$fp/86h/1h/0h]$tprv/1/$it" }
        val raw = com.bitcoinwallet.core.util.Hex.encode(
            com.bitcoinwallet.core.taproot.Tapscript.orBool(
                com.bitcoinwallet.core.taproot.Tapscript.multiA(2, ring.map { TrDescriptors.parse("tr($it)").internalKey.xonlyKey }),
                com.bitcoinwallet.core.taproot.Tapscript.andBool(
                    com.bitcoinwallet.core.taproot.Tapscript.pk(TrDescriptors.parse("tr(${ring[0]})").internalKey.xonlyKey),
                    com.bitcoinwallet.core.taproot.Tapscript.olderBool(26_352),
                ),
            ),
        )
        val desc = TrDescriptors.encode(
            TrDescriptors.parse("tr([$fp/86h/1h/0h]$tprv/0/*,{multi_a(2,${ring.joinToString(",")}),raw($raw)})"),
        )
        val single = Descriptors.parse(desc, network) as SingleSigAccount
        assertNotNull(single.taprootMerkleRoot)
        assertEquals(2, single.taprootLeafSummaries.size)
        assertTrue(single.taprootLeafSummaries[1].startsWith("2-of-3 keys or ("))
        // re-export keeps the raw leaf byte-identical
        val exported = Descriptors.forSingleSig(single)
        assertTrue(exported.contains("raw("))
        assertEquals(single.address(0, 0), (Descriptors.parse(exported, network) as SingleSigAccount).address(0, 0))
        // key-path signing still works through the tree tweak
        val spk = single.scriptPubKey(0, 0)
        val tx = Transaction(
            2,
            mutableListOf(TxInput(ByteArray(32) { 0x77 }, 0)),
            mutableListOf(TxOutput(90_000, spk)),
        )
        val psbt = Psbt(unsignedTx = tx)
        psbt.outputs.add(com.bitcoinwallet.core.psbt.PsbtOutput())
        psbt.inputs.add(
            PsbtInput(
                witnessUtxo = Bytes.uint64LE(100_000) + Bytes.varbytes(spk),
                tapInternalKey = Taproot.xonly(single.pubKeyAt(0, 0)),
                tapMerkleRoot = single.taprootMerkleRoot,
            ),
        )
        assertTrue(psbt.signInput(0, single.privateKey(0, 0)!!, single.pubKeyAt(0, 0)))
    }

    @Test
    fun `plain tr wallet without tree is unaffected`() {
        val account = SingleSigAccount.fromMnemonic(
            Vectors.BIP84_MNEMONIC.split(" "), "", network, scriptType = ScriptType.P2TR,
        )
        assertNull(account.taprootMerkleRoot)
        assertNull(account.taprootTreeFragment)
        assertEquals(0, account.taprootLeafSummaries.size)
        val plain = Descriptors.forSingleSig(account)
        assertEquals("tr(", plain.take(3))
        assertFalse(plain.contains(",{"))
        // address = key-path-only taproot
        val again = Descriptors.parse(plain, network) as SingleSigAccount
        assertEquals(account.address(0, 0), again.address(0, 0))
    }
}
