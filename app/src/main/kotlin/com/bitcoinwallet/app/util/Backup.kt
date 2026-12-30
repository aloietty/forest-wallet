package com.bitcoinwallet.app.util

import com.bitcoinwallet.app.AddressBookEntry
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.SavedTransaction
import com.bitcoinwallet.core.util.WalletCrypto
import com.bitcoinwallet.core.wallet.WalletData
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One encrypted document holding EVERYTHING the app knows: all wallets
 * (including their secrets — recovery phrases and private keys), the address
 * book, given-out address records, broadcast history, saved transaction
 * templates and app settings.
 *
 * The payload is JSON-encrypted with AES-256-GCM under a PBKDF2-derived key
 * (same crypto as encrypted wallet files), wrapped in a small envelope that
 * carries the salt. Without the backup password the file is unreadable.
 */
@Serializable
data class WalletBackup(
    val version: Int = 1,
    val createdAt: Long,
    val wallets: List<WalletData> = emptyList(),
    val addressBook: List<AddressBookEntry> = emptyList(),
    val givenOut: List<MainViewModel.GivenOutEntry> = emptyList(),
    val broadcastRecords: List<MainViewModel.BroadcastRecord> = emptyList(),
    val savedTransactions: List<SavedTransaction> = emptyList(),
    val fiatCurrency: String = "USD",
    val defaultNetwork: String = "TESTNET4",
    val autoSyncOnOpen: Boolean = true,
)

/** The on-disk / on-QR format: salt + encrypted payload, both base64. */
@Serializable
data class BackupEnvelope(
    val v: Int = 1,
    val app: String = "BitcoinWallet",
    val salt: String,
    val data: String,
)

object BackupCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(backup: WalletBackup, password: String): String {
        require(password.length >= 4) { "Choose a backup password of at least 4 characters" }
        val salt = WalletCrypto.newSaltB64()
        val plain = json.encodeToString(WalletBackup.serializer(), backup)
        val blob = WalletCrypto.encrypt(plain, password, salt)
        return json.encodeToString(BackupEnvelope.serializer(), BackupEnvelope(salt = salt, data = blob))
    }

    /** Throws with a readable message on wrong password, tampering or foreign input. */
    fun decode(text: String, password: String): WalletBackup {
        val envelope = try {
            json.decodeFromString(BackupEnvelope.serializer(), text.trim())
        } catch (e: Exception) {
            throw IllegalArgumentException("This is not a backup made by this app")
        }
        if (envelope.data.isBlank()) throw IllegalArgumentException("This backup file is empty or corrupted")
        val plain = WalletCrypto.decrypt(envelope.data, password, envelope.salt)
        return try {
            json.decodeFromString(WalletBackup.serializer(), plain)
        } catch (e: Exception) {
            throw IllegalArgumentException("The backup was decrypted but its contents are unreadable (wrong app version?)")
        }
    }

    /** Cheap shape check without knowing the password — used when staging an import. */
    fun looksLikeBackup(text: String): Boolean = try {
        val envelope = json.decodeFromString(BackupEnvelope.serializer(), text.trim())
        envelope.data.isNotBlank()
    } catch (e: Exception) {
        false
    }
}
