package com.bitcoinwallet.studio

import com.bitcoinwallet.core.util.WalletCrypto
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Studio-wide security: an app lock (PIN or password, verified via
 * PBKDF2 + AES-256-GCM machinery shared with the wallet) and encrypted
 * project backups. The lock settings live in `security.json` next to the
 * projects — never inside the projects themselves, and never in backups.
 */
object StudioSecurity {

    @Serializable
    private data class PersistedLock(
        val type: String = "none", // none | pin | password
        val salt: String? = null,
        val hash: String? = null,
        val lockOnBackground: Boolean = true,
    )

    /** Live state for the UI: what is configured and whether it is engaged. */
    data class LockState(
        val type: String,
        val lockOnBackground: Boolean,
        val locked: Boolean,
    ) {
        val enabled: Boolean get() = type != "none"
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun file(baseDir: File): File = File(baseDir, "security.json")

    private fun read(baseDir: File): PersistedLock =
        runCatching { json.decodeFromString<PersistedLock>(file(baseDir).readText()) }
            .getOrDefault(PersistedLock())

    private fun write(baseDir: File, lock: PersistedLock) {
        file(baseDir).writeText(json.encodeToString(lock))
    }

    /** Fresh state on start: locked whenever a lock is configured. */
    fun initialLockState(baseDir: File): LockState {
        val p = read(baseDir)
        return LockState(type = p.type, lockOnBackground = p.lockOnBackground, locked = p.type != "none")
    }

    /** Sets or replaces the lock. Returns an error string, or null on success. */
    fun setLock(baseDir: File, type: String, secret: String): String? {
        if (type != "pin" && type != "password") return "Unknown lock type"
        if (type == "pin" && !secret.all { it.isDigit() }) return "A PIN contains digits only"
        if (secret.length < 4) return "Must be at least 4 characters"
        val salt = WalletCrypto.newSaltB64()
        write(
            baseDir,
            PersistedLock(type = type, salt = salt, hash = WalletCrypto.hashPassword(secret, salt)),
        )
        return null
    }

    fun verify(baseDir: File, secret: String): Boolean {
        val p = read(baseDir)
        val salt = p.salt ?: return false
        val hash = p.hash ?: return false
        return WalletCrypto.verifyPassword(secret, salt, hash)
    }

    fun removeLock(baseDir: File, currentSecret: String): Boolean {
        if (!verify(baseDir, currentSecret)) return false
        write(baseDir, PersistedLock())
        return true
    }

    fun setLockOnBackground(baseDir: File, enabled: Boolean) {
        write(baseDir, read(baseDir).copy(lockOnBackground = enabled))
    }
}

/**
 * Encrypted, portable backup of every studio project. The payload (all
 * projects, INCLUDING their seed recovery phrases) is AES-256-GCM encrypted
 * under a PBKDF2-derived key; the envelope only carries the salt. Without
 * the backup password the file is unreadable.
 */
object StudioBackup {

    @Serializable
    private data class BackupDoc(
        val version: Int = 1,
        val createdAt: Long,
        val projects: List<StudioProject> = emptyList(),
    )

    @Serializable
    private data class Envelope(
        val v: Int = 1,
        val app: String = "TaprootStudio",
        val salt: String,
        val data: String,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(projects: List<StudioProject>, password: String): String {
        require(password.length >= 4) { "Choose a backup password of at least 4 characters" }
        val salt = WalletCrypto.newSaltB64()
        val plain = json.encodeToString(BackupDoc(createdAt = System.currentTimeMillis(), projects = projects))
        return json.encodeToString(Envelope(salt = salt, data = WalletCrypto.encrypt(plain, password, salt)))
    }

    /** Throws with a readable message on wrong password, tampering or foreign input. */
    fun decode(text: String, password: String): List<StudioProject> {
        val envelope = try {
            json.decodeFromString<Envelope>(text.trim())
        } catch (e: Exception) {
            throw IllegalArgumentException("This is not a Taproot Studio backup")
        }
        if (envelope.app != "TaprootStudio") {
            throw IllegalArgumentException("This backup was made by another app")
        }
        val plain = try {
            WalletCrypto.decrypt(envelope.data, password, envelope.salt)
        } catch (e: Exception) {
            throw IllegalArgumentException("Wrong backup password (or a corrupted file)")
        }
        return try {
            json.decodeFromString<BackupDoc>(plain).projects
        } catch (e: Exception) {
            throw IllegalArgumentException("The backup was decrypted but its contents are unreadable")
        }
    }

    /** Cheap shape check without knowing the password. */
    fun looksLike(text: String): Boolean = try {
        json.decodeFromString<Envelope>(text.trim()).app == "TaprootStudio"
    } catch (e: Exception) {
        false
    }
}
