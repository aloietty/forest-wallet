package com.bitcoinwallet.core.wallet

import com.bitcoinwallet.core.NetworkType
import kotlinx.serialization.Serializable

@Serializable
enum class WalletKind(val displayName: String) {
    SINGLE_SIG("Single-key"),
    MULTISIG("Multisig"),
    WATCH_ONLY("Watch-only"),
}

/** A cosigner of a multisig wallet. [xprv] is present only when this device can sign for it. */
@Serializable
data class CosignerConfig(
    val xpub: String,
    val label: String = "",
    val xprv: String? = null,
    /** Encrypted xprv (base64 AES-GCM) when the wallet file is encrypted. */
    val encXprv: String? = null,
)

/** How a wallet reaches the blockchain (Sparrow-style server choice, per wallet). */
@Serializable
enum class ConnectionMode(val displayName: String) {
    PUBLIC_SERVER("Public server"),
    ELECTRUM("Electrum server"),
    OFFLINE("Offline"),
}

/** Per-wallet blockchain connection settings. */
@Serializable
data class ConnectionConfig(
    val mode: ConnectionMode = ConnectionMode.PUBLIC_SERVER,
    /** Empty = this network's default public explorer (mempool.space). */
    val esploraUrl: String = "",
    val electrumHost: String = "",
    val electrumPort: Int = 50001,
    val electrumTls: Boolean = false,
)

/** Actions that can be individually protected by the wallet password. */
@Serializable
enum class ProtectedAction(val label: String) {
    SIGN_TRANSACTION("Sign a transaction"),
    SHOW_SEED("Show the recovery seed"),
    SHOW_PRIVATE_KEYS("Show private keys / xprv"),
    DELETE_WALLET("Delete this wallet"),
}

/**
 * Persisted wallet configuration. Secret material (mnemonic / xprv) is stored in the app's
 * private storage and never leaves the device except when the user explicitly exports it.
 */
@Serializable
data class WalletData(
    val id: String,
    val name: String,
    val network: NetworkType,
    val kind: WalletKind,
    val createdAt: Long,
    /** Address/script type for single-key wallets (multisig is always P2WSH). */
    val scriptType: ScriptType = ScriptType.P2WPKH,
    // Single-key / watch-only
    val mnemonic: String? = null,
    val passphrase: String? = null,
    /** Account-level extended public key (xpub/zpub) — always set for single & watch-only. */
    val accountXpub: String = "",
    /** Account-level extended PRIVATE key (xprv/zprv) when imported directly. */
    val accountXprv: String? = null,
    /** Taproot script tree fragment (tr(KEY,TREE)) for P2TR wallets; empty = no tree. */
    val taprootTree: String = "",
    /** Tree fragment with PRIVATE key tokens, when imported that way — enables script-path signing. */
    val taprootTreePrivate: String? = null,
    /** 32-byte hex private key of the fixed internal key, when imported privately — enables key-path signing. */
    val internalKeyPrivHex: String? = null,
    /** Fixed taproot internal key (33-byte hex, 02…) — FROST group wallets; empty = derived. */
    val fixedInternalKey: String = "",
    /** Absolute account derivation path (m/84'/coin'/account') when created here; informational. */
    val accountPath: String = "",
    // Multisig
    val m: Int = 0,
    val cosigners: List<CosignerConfig> = emptyList(),
    /** "txid:vout" ids of UTXOs the user froze — never auto-selected for spending. */
    val frozenUtxos: List<String> = emptyList(),
    /** Transaction ids hidden from the history list on this device (user delete). */
    val hiddenTxids: List<String> = emptyList(),
    // Address bookkeeping (gap-limit scan state)
    val lastUsedReceive: Int = -1,
    val lastUsedChange: Int = -1,
    /** Cursor so the user can always move to a fresh receive address. */
    val receiveCursor: Int = 0,
    // Security
    /** Random salt (base64) for the wallet password hash. */
    val passwordSalt: String? = null,
    /** PBKDF2 hash (base64) of the wallet password — the password itself is never stored. */
    val passwordHash: String? = null,
    /** ProtectedAction names that require the wallet password. */
    val protectedActions: List<String> = emptyList(),
    /** True when secret material is stored AES-GCM encrypted in the wallet file. */
    val encrypted: Boolean = false,
    val encMnemonic: String? = null,
    val encPassphrase: String? = null,
    val encAccountXprv: String? = null,
    val encTaprootTreePrivate: String? = null,
    val encInternalKeyPriv: String? = null,
    // Connectivity
    val connection: ConnectionConfig = ConnectionConfig(),
) {
    val passwordProtected: Boolean get() = passwordHash != null
    val canSign: Boolean
        get() = when (kind) {
            WalletKind.SINGLE_SIG -> mnemonic != null || accountXprv != null ||
                taprootTreePrivate != null || internalKeyPrivHex != null
            WalletKind.MULTISIG -> cosigners.any { it.xprv != null }
            WalletKind.WATCH_ONLY -> false
        }

    fun localSignerCount(): Int = cosigners.count { it.xprv != null }
}
