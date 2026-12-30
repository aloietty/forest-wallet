package com.bitcoinwallet.core

import com.bitcoinwallet.core.crypto.Bip39
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.Hashes
import com.bitcoinwallet.core.explorer.ElectrumApi
import com.bitcoinwallet.core.explorer.ExplorerException
import com.bitcoinwallet.core.explorer.OfflineApi
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.Scripts
import com.bitcoinwallet.core.util.WalletCrypto
import com.bitcoinwallet.core.util.AppLockRateLimit
import com.bitcoinwallet.core.wallet.ConnectionConfig
import com.bitcoinwallet.core.wallet.Descriptors
import com.bitcoinwallet.core.wallet.MultisigAccount
import com.bitcoinwallet.core.wallet.ScriptType
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.wallet.ConnectionMode
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import com.bitcoinwallet.core.wallet.WalletRepository
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WalletSecurityAndElectrumTest {

    @Test
    fun `app lock rate limit applies bounded exponential backoff`() {
        assertEquals(0L, AppLockRateLimit.lockoutDurationMs(0))
        assertEquals(0L, AppLockRateLimit.lockoutDurationMs(4))
        assertEquals(30_000L, AppLockRateLimit.lockoutDurationMs(5))
        assertEquals(60_000L, AppLockRateLimit.lockoutDurationMs(6))
        assertEquals(120_000L, AppLockRateLimit.lockoutDurationMs(7))
        assertEquals(15 * 60_000L, AppLockRateLimit.lockoutDurationMs(20))
    }

    @Test
    fun `app lock rate limit computes remaining time without going negative`() {
        assertEquals(5_000L, AppLockRateLimit.remainingMs(10_000L, 15_000L))
        assertEquals(0L, AppLockRateLimit.remainingMs(20_000L, 15_000L))
    }

    // ---------------------------------------------------------------- crypto

    @Test
    fun `password hash verifies and rejects`() {
        val salt = WalletCrypto.newSaltB64()
        val hash = WalletCrypto.hashPassword("correct horse", salt)
        assertTrue(WalletCrypto.verifyPassword("correct horse", salt, hash))
        assertFalse(WalletCrypto.verifyPassword("wrong horse", salt, hash))
        assertFalse(WalletCrypto.verifyPassword("correct horse", WalletCrypto.newSaltB64(), hash))
    }

    @Test
    fun `wallet encryption roundtrips and rejects wrong password`() {
        val salt = WalletCrypto.newSaltB64()
        val secret = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        val blob = WalletCrypto.encrypt(secret, "hunter2", salt)
        assertEquals(secret, WalletCrypto.decrypt(blob, "hunter2", salt))
        assertFailsWith<Exception> { WalletCrypto.decrypt(blob, "hunter3", salt) }
        // tampering with the ciphertext must fail (GCM auth tag)
        val tampered = blob.dropLast(4) + "AAA="
        assertFailsWith<Exception> { WalletCrypto.decrypt(tampered, "hunter2", salt) }
    }

    /**
     * Regression test: a stored verifier must not be reusable as the AES key.
     * Before the fix, the verifier and encryption key were the same PBKDF2 output.
     */
    @Test
    fun `stored password verifier cannot decrypt wallet secrets`() {
        val salt = WalletCrypto.newSaltB64()
        val hash = WalletCrypto.hashPassword("hunter2", salt)
        val blob = WalletCrypto.encrypt("wallet secret", "hunter2", salt)

        assertTrue(hash.startsWith("v3:"))
        assertTrue(blob.startsWith("v3:"))
        val rawVerifier = java.util.Base64.getDecoder().decode(hash.removePrefix("v3:"))
        val all = java.util.Base64.getDecoder().decode(blob.removePrefix("v3:"))
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(rawVerifier, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, all.copyOfRange(0, 12)),
        )
        assertFailsWith<Exception> { cipher.doFinal(all.copyOfRange(12, all.size)) }
    }

    @Test
    fun `closed password session rejects further key use`() {
        val salt = WalletCrypto.newSaltB64()
        val session = WalletCrypto.newSession("session-password", salt)
        val hash = session.hashPassword()
        assertTrue(session.verifyPassword(hash))

        session.close()
        session.close() // close is intentionally idempotent
        assertFailsWith<IllegalStateException> { session.hashPassword() }
        assertFailsWith<IllegalStateException> { session.encrypt("secret") }
    }

    @Test
    fun `unknown future crypto versions fail closed`() {
        val salt = WalletCrypto.newSaltB64()
        assertFalse(WalletCrypto.verifyPassword("password", salt, "v4:AAAA"))
        assertFailsWith<IllegalArgumentException> {
            WalletCrypto.decrypt("v4:AAAA", "password", salt)
        }
    }

    @Test
    fun `empty secret values still follow the selected encryption mode`() {
        val salt = WalletCrypto.newSaltB64()
        val encryptedEmpty = WalletCrypto.encrypt("", "wallet-password", salt)
        assertTrue(encryptedEmpty.startsWith("v3:"))
        assertEquals("", WalletCrypto.decrypt(encryptedEmpty, "wallet-password", salt))

        val explicitlyPlainEmpty = WalletCrypto.encrypt("", "", salt)
        assertTrue(explicitlyPlainEmpty.startsWith("plain:"))
        assertEquals("", WalletCrypto.decrypt(explicitlyPlainEmpty, "", salt))
    }

    @Test
    fun `version two wallet ciphertext and verifier remain readable`() {
        val salt = WalletCrypto.newSaltB64()
        val password = "hunter2"
        val verifyKey = versionTwoKey(password, salt, "wallet-crypto/verify")
        val encKey = versionTwoKey(password, salt, "wallet-crypto/enc")
        val hash = "v2:" + java.util.Base64.getEncoder().encodeToString(verifyKey)

        val iv = ByteArray(12)
        java.security.SecureRandom().nextBytes(iv)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(encKey, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, iv),
        )
        val secret = "version two wallet secret"
        val blob = "v2:" + java.util.Base64.getEncoder()
            .encodeToString(iv + cipher.doFinal(secret.toByteArray(Charsets.UTF_8)))

        assertTrue(WalletCrypto.verifyPassword(password, salt, hash))
        assertFalse(WalletCrypto.verifyPassword("wrong", salt, hash))
        assertEquals(secret, WalletCrypto.decrypt(blob, password, salt))
        assertFailsWith<Exception> { WalletCrypto.decrypt(blob, "wrong", salt) }
        assertTrue(WalletCrypto.needsUpgrade(hash, blob))
    }

    @Test
    fun `version one wallet ciphertext and verifier remain readable`() {
        val salt = WalletCrypto.newSaltB64()
        val password = "legacy-password"
        val key = legacyV1Key(password, salt)
        val hash = java.util.Base64.getEncoder().encodeToString(key)

        val iv = ByteArray(12)
        java.security.SecureRandom().nextBytes(iv)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, iv),
        )
        val secret = "legacy version one wallet secret"
        val blob = java.util.Base64.getEncoder()
            .encodeToString(iv + cipher.doFinal(secret.toByteArray(Charsets.UTF_8)))

        assertTrue(WalletCrypto.verifyPassword(password, salt, hash))
        assertFalse(WalletCrypto.verifyPassword("wrong-password", salt, hash))
        assertEquals(secret, WalletCrypto.decrypt(blob, password, salt))
        assertFailsWith<Exception> { WalletCrypto.decrypt(blob, "wrong-password", salt) }
        assertTrue(WalletCrypto.needsUpgrade(hash, blob))
    }

    @Test
    fun `v3 uses Argon2id and v1 v2 formats are marked for migration`() {
        val salt = WalletCrypto.newSaltB64()
        val hash = WalletCrypto.hashPassword("hunter2", salt)
        val blob = WalletCrypto.encrypt("secret", "hunter2", salt)
        assertTrue(hash.startsWith("v3:"))
        assertTrue(blob.startsWith("v3:"))
        assertTrue(WalletCrypto.verifyPassword("hunter2", salt, hash))
        assertFalse(WalletCrypto.verifyPassword("hunter3", salt, hash))
        assertFalse(WalletCrypto.needsUpgrade(hash, blob))
        assertTrue(WalletCrypto.needsUpgrade("legacy-hash", null))
        assertTrue(WalletCrypto.needsUpgrade("v2:old-hash", null))
        assertTrue(WalletCrypto.needsUpgrade(hash, "v2:old-ciphertext"))
        assertTrue(WalletCrypto.needsUpgrade(hash, null, null, null, null, null, "legacy-cosigner"))
        assertFalse(WalletCrypto.needsUpgrade(hash, "plain:c2VjcmV0"))
        assertFalse(WalletCrypto.needsUpgrade(null, null))
    }

    private fun versionTwoKey(password: String, saltB64: String, domain: String): ByteArray {
        val salt = java.util.Base64.getDecoder().decode(saltB64)
        val domainSalt = domain.toByteArray(Charsets.UTF_8) + salt
        val spec = javax.crypto.spec.PBEKeySpec(password.toCharArray(), domainSalt, 120_000, 256)
        return try {
            javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun legacyV1Key(password: String, saltB64: String): ByteArray {
        val salt = java.util.Base64.getDecoder().decode(saltB64)
        val spec = javax.crypto.spec.PBEKeySpec(password.toCharArray(), salt, 120_000, 256)
        return javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
    }

    // ---------------------------------------------------------------- config compat

    @Test
    fun `old wallet json loads with connection defaults`() {
        val oldJson = """
            {"id":"w1","name":"Old","network":"MAINNET","kind":"SINGLE_SIG","createdAt":1,
             "scriptType":"P2WPKH","accountXpub":"xpub123"}
        """.trimIndent()
        val json = Json { ignoreUnknownKeys = true }
        val w = json.decodeFromString(WalletData.serializer(), oldJson)
        assertEquals(ConnectionMode.PUBLIC_SERVER, w.connection.mode)
        assertFalse(w.encrypted)
        assertNull(w.passwordHash)
    }

    @Test
    fun `failed wallet persistence does not publish or overwrite existing data`() {
        val dir = Files.createTempDirectory("wallet-repository-test").toFile()
        try {
            val repo = WalletRepository(dir)
            val original = WalletData(
                id = "persist-test",
                name = "Original",
                network = NetworkType.MAINNET,
                kind = WalletKind.WATCH_ONLY,
                createdAt = 1L,
            )
            repo.add(original)
            val file = File(dir, "wallets.json")
            val before = file.readBytes()

            // Block creation of the temporary file so the write fails before
            // the repository can replace the existing wallet document.
            assertTrue(File(dir, "wallets.json.tmp").mkdir())
            assertFailsWith<Exception> {
                repo.update(original.copy(name = "Uncommitted"))
            }

            assertEquals(original, repo.byId("persist-test"))
            assertContentEquals(before, file.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `connection config serializes electrum settings`() {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val cfg = ConnectionConfig(
            mode = ConnectionMode.ELECTRUM,
            electrumHost = "192.168.1.5",
            electrumPort = 50002,
            electrumTls = true,
        )
        val w = WalletData("w2", "E", NetworkType.MAINNET, WalletKind.MULTISIG, 2, connection = cfg)
        val back = json.decodeFromString(WalletData.serializer(), json.encodeToString(WalletData.serializer(), w))
        assertEquals(cfg, back.connection)
    }

    // ---------------------------------------------------------------- electrum decoding

    @Test
    fun `scripthash matches known value`() {
        // Golden: scripthash of the P2PKH script for 1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2,
        // computed independently (sha256 of the script, byte-reversed).
        val spk = Addresses.parse("1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", NetworkType.MAINNET).scriptPubKey
        assertEquals(
            "eafd9bc024177ba93572c1cc3a83f555dadbb81ca94cd9761ef5211ce794cea9",
            ElectrumApi.scripthashOf(spk),
        )
    }

    // The first Bitcoin transaction (block 170, Satoshi -> Hal Finney), raw hex
    // fetched from a live Electrum server.
    private val block170Tx =
        "0100000001c997a5e56e104102fa209c6a852dd90660a20b2d9c352423edce25857fcd3704000000004847304402204e45e16932b8af514961a1d3a1a25fdf3f4f7732e9d624c6c61548ab5fb8cd410220181522ec8eca07de4860a4acdd12909d831cc56cbbac4622082221a8768d1d0901ffffffff0200ca9a3b00000000434104ae1a62fe09c5f51b13905f07f06b99a2f7159b2225f374cd378d71302fa28414e7aab37397f554a7df5f142c21c1b7303b8a0626f1baded5c72a704f7e6cd84cac00286bee0000000043410411db93e1dcdb8a016b49840f8c53bc1eb68a382e97b1482ecad7b148a6909a5cb2e0eaddfb84ccf9744464f82e160bfa9b8b64f9d4c03f999b8643f656b412a3ac00000000"

    private val block170Parent =
        "01000000010000000000000000000000000000000000000000000000000000000000000000ffffffff0704ffff001d0134ffffffff0100f2052a0100000043410411db93e1dcdb8a016b49840f8c53bc1eb68a382e97b1482ecad7b148a6909a5cb2e0eaddfb84ccf9744464f82e160bfa9b8b64f9d4c03f999b8643f656b412a3ac00000000"

    @Test
    fun `decode raw transaction into esplora shape`() {
        val txid = "f4184fc596403b9d638783cf57adfe4c75c605f6356fbc91338530e9831e9e16"
        val tx = ElectrumApi.decodeTx(block170Tx, txid, height = 170, blockTime = 1231731025)
        assertEquals(txid, tx.txid)
        assertEquals(1L, tx.version)
        assertEquals(0L, tx.locktime)
        assertEquals(275L, tx.size)
        assertEquals(275L, tx.vsize)
        assertTrue(tx.status!!.confirmed)
        assertEquals(170L, tx.status!!.block_height)
        assertEquals(1, tx.vin.size)
        assertEquals("0437cd7f8525ceed2324359c2d0ba26006d92d856a9c20fa0241106ee5a597c9", tx.vin[0].txid)
        assertEquals(0L, tx.vin[0].vout)
        assertEquals(0xffffffffL, tx.vin[0].sequence)
        assertFalse(tx.vin[0].is_coinbase)
        assertEquals(2, tx.vout.size)
        assertEquals(1000000000L, tx.vout[0].value)
        assertEquals(4000000000L, tx.vout[1].value)
        assertNull(tx.fee) // parents not resolved at decode time
        assertNull(tx.vout[0].scriptpubkey_address) // P2PK outputs have no address
    }

    @Test
    fun `decoded coinbase parent flags coinbase`() {
        val parentTxid = "0437cd7f8525ceed2324359c2d0ba26006d92d856a9c20fa0241106ee5a597c9"
        val parent = ElectrumApi.decodeTx(block170Parent, parentTxid, 9, 1231006505)
        assertTrue(parent.vin[0].is_coinbase)
        assertEquals(5000000000L, parent.vout[0].value)
        assertEquals(134L, parent.vsize)
        assertEquals(134L, parent.size)
    }

    @Test
    fun `script to address covers the standard types`() {
        // A real compressed pubkey (Hal Finney's, from the block-170 tx).
        val pub = com.bitcoinwallet.core.util.Hex.decode(
            "02ae1a62fe09c5f51b13905f07f06b99a2f7159b2225f374cd378d71302fa28414",
        )
        val main = NetworkType.MAINNET
        assertEquals(
            Addresses.p2pkh(pub, main),
            Addresses.scriptToAddress(Scripts.p2pkhScriptPubKey(Hashes.hash160(pub)), main),
        )
        assertEquals(
            Addresses.p2shP2wpkh(pub, main),
            Addresses.scriptToAddress(Scripts.p2shScriptPubKey(Hashes.hash160(Addresses.p2shP2wpkhRedeemScript(pub))), main),
        )
        assertEquals(
            Addresses.p2wpkh(pub, main),
            Addresses.scriptToAddress(Scripts.p2wpkhScriptPubKey(Hashes.hash160(pub)), main),
        )
        assertEquals(
            Addresses.p2wsh(ByteArray(34) { 1 }, main),
            Addresses.scriptToAddress(Scripts.p2wshScriptPubKey(ByteArray(34) { 1 }), main),
        )
        val tweaked = com.bitcoinwallet.core.crypto.Taproot.outputKey(pub)
        assertEquals(
            Addresses.p2tr(pub, main),
            Addresses.scriptToAddress(byteArrayOf(0x51, 32) + tweaked, main),
        )
        // A hash160 carries no network marker, so decoding for testnet yields a
        // testnet-style (m/n…) address — same behavior as any script decoder.
        val tAddr = Addresses.scriptToAddress(Scripts.p2pkhScriptPubKey(Hashes.hash160(pub)), NetworkType.TESTNET4)
        assertTrue(tAddr != null && (tAddr.startsWith("m") || tAddr.startsWith("n")))
    }

    @Test
    fun `script to address returns null for p2pk`() {
        // The block-170 outputs are P2PK (pay-to-pubkey) — no address form.
        val spk = com.bitcoinwallet.core.util.Hex.decode("4104ae1a62fe09c5f51b13905f07f06b99a2f7159b2225f374cd378d71302fa28414e7aab37397f554a7df5f142c21c1b7303b8a0626f1baded5c72a704f7e6cd84cac")
        assertNull(Addresses.scriptToAddress(spk, NetworkType.MAINNET))
    }

    // ---------------------------------------------------------------- private descriptors

    private val testWords = listOf(
        "abandon", "abandon", "abandon", "abandon", "abandon", "abandon",
        "abandon", "abandon", "abandon", "abandon", "abandon", "about",
    )

    @Test
    fun `private descriptor roundtrips for single sig`() {
        val account = SingleSigAccount.fromMnemonic(testWords, "", NetworkType.TESTNET4, scriptType = ScriptType.P2WPKH)
        val pub = Descriptors.forSingleSig(account)
        val priv = Descriptors.forSingleSig(account, includePrivate = true)
        assertTrue(pub.contains("vpub"))
        assertTrue(priv.contains("vprv"))
        assertTrue(priv.startsWith("wpkh(["))
        val parsed = Descriptors.parse(priv, NetworkType.TESTNET4) as SingleSigAccount
        assertEquals(account.address(0, 0), parsed.address(0, 0))
        // the re-imported descriptor can spend
        assertTrue(parsed.accountKey.isPrivate)
    }

    @Test
    fun `multisig descriptor substitutes xprv only for local keys`() {
        val master = ExtendedKey.fromSeed(Bip39.toSeed(testWords, ""))
        val local = master.derivePath("m/48'/1'/0'/2'")
        // the remote cosigner shares only its public side
        val remotePub = ExtendedKey.parse(
            master.derivePath("m/48'/1'/1'/2'").serializeXpub(NetworkType.TESTNET4.xpubVersion),
        ).key
        val ms = MultisigAccount(NetworkType.TESTNET4, 2, listOf(local, remotePub))
        val pub = ms.descriptor()
        val priv = ms.descriptor(includePrivate = true)
        assertFalse(pub.contains("tprv"))
        assertTrue(priv.contains("tprv"))
        assertTrue(priv.contains("tpub"))
        val parsed = Descriptors.parse(priv, NetworkType.TESTNET4) as MultisigAccount
        assertEquals(ms.address(0, 0), parsed.address(0, 0))
        assertEquals(1, parsed.localSigners)
    }

    // ---------------------------------------------------------------- slip-132 version roundtrip

    @Test
    fun `slip132 versions roundtrip to their script type`() {
        // A nested-segwit account must serialize as upub/ypub and parse back to
        // the nested hint — this is what makes auto-detection work for versioned
        // keys. (Taproot has no SLIP-132 version and uses plain xpub.)
        for (t in listOf(ScriptType.P2PKH, ScriptType.P2SH_P2WPKH, ScriptType.P2WPKH)) {
            for (network in listOf(NetworkType.MAINNET, NetworkType.TESTNET4)) {
                val acct = SingleSigAccount.fromMnemonic(testWords, "", network, scriptType = t)
                val xpub = acct.accountXpub
                val parsedPub = ExtendedKey.parse(xpub)
                assertEquals(t, ScriptType.fromKeyHint(parsedPub.scriptHint), "$t $network pub: $xpub")
                val xprv = acct.accountKey.serializeXprv(t.xprvVersion(network))
                val parsedPriv = ExtendedKey.parse(xprv)
                assertEquals(t, ScriptType.fromKeyHint(parsedPriv.scriptHint), "$t $network priv")
            }
        }
    }

    @Test
    fun `same account key generates different addresses per script type`() {
        // Why blockchain type detection works: one account key, four address sets.
        val acct = SingleSigAccount.fromMnemonic(testWords, "", NetworkType.TESTNET4, scriptType = ScriptType.P2WPKH)
        val key = acct.accountXpub // plain-versioned export of this account key
        val addresses = ScriptType.entries.map { t ->
            SingleSigAccount.fromAccountXkey(key, NetworkType.TESTNET4, t).address(0, 0)
        }
        assertEquals(ScriptType.entries.size, addresses.distinct().size)
    }

    // ---------------------------------------------------------------- offline mode

    @Test
    fun `offline api refuses every call`() {
        val api = OfflineApi()
        val message = assertFailsWith<ExplorerException> { runBlocking { api.addressInfo("x") } }.message ?: ""
        assertTrue(message.contains("offline", ignoreCase = true))
        assertFailsWith<ExplorerException> { runBlocking { api.addressUtxos("x") } }
        assertFailsWith<ExplorerException> { runBlocking { api.addressTxs("x") } }
        assertFailsWith<ExplorerException> { runBlocking { api.broadcast("00") } }
        assertFailsWith<ExplorerException> { runBlocking { api.feeEstimates() } }
    }

    @Test
    fun `esplora tx dto holds decoded prevouts`() {
        val prevout = com.bitcoinwallet.core.explorer.EsploraPrevout(
            scriptpubkey_address = "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2",
            value = 1000L,
        )
        val vin = com.bitcoinwallet.core.explorer.EsploraVin(txid = "ab", vout = 0L, prevout = prevout)
        assertEquals("1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", vin.prevout?.scriptpubkey_address)
        assertEquals(1000L, vin.prevout?.value)
    }
}
