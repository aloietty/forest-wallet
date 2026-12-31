package com.bitcoinwallet.app

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bitcoinwallet.app.ui.theme.AppPalette
import com.bitcoinwallet.app.util.clearSensitiveClipboard
import com.bitcoinwallet.app.ui.theme.ThemeStore
import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Bip39
import com.bitcoinwallet.core.crypto.ExtendedKey
import com.bitcoinwallet.core.crypto.MessageSigner
import com.bitcoinwallet.core.explorer.ElectrumApi
import com.bitcoinwallet.core.explorer.EsploraApi
import com.bitcoinwallet.core.explorer.EsploraTx
import com.bitcoinwallet.core.explorer.ExplorerApi
import com.bitcoinwallet.core.explorer.FeeEstimates
import com.bitcoinwallet.core.explorer.OfflineApi
import com.bitcoinwallet.core.util.WalletCrypto
import com.bitcoinwallet.core.util.AppLockRateLimit
import com.bitcoinwallet.core.wallet.ConnectionConfig
import com.bitcoinwallet.core.wallet.ConnectionMode
import com.bitcoinwallet.core.wallet.ProtectedAction
import com.bitcoinwallet.core.psbt.Psbt
import com.bitcoinwallet.core.qr.Bbqr
import com.bitcoinwallet.core.qr.Ur
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.OutputType
import com.bitcoinwallet.core.script.DecodedPsbt
import com.bitcoinwallet.core.script.DecodedTx
import com.bitcoinwallet.core.script.OpReturnData
import com.bitcoinwallet.core.script.TxDcd
import com.bitcoinwallet.core.transaction.Sighash
import com.bitcoinwallet.core.transaction.Transaction
import com.bitcoinwallet.core.transaction.TxInput
import com.bitcoinwallet.core.transaction.TxOutput
import com.bitcoinwallet.core.util.Bytes
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.Units
import com.bitcoinwallet.core.wallet.Account
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.BuildSpec
import com.bitcoinwallet.core.wallet.CosignerConfig
import com.bitcoinwallet.core.wallet.Descriptors
import com.bitcoinwallet.core.wallet.HistoryRow
import com.bitcoinwallet.core.wallet.MultisigAccount
import com.bitcoinwallet.core.wallet.OutSpec
import com.bitcoinwallet.core.wallet.PsbtSigner
import com.bitcoinwallet.core.wallet.SendBuildResult
import com.bitcoinwallet.core.wallet.SendService
import com.bitcoinwallet.core.wallet.TapLeafKeys
import com.bitcoinwallet.core.wallet.TxSizes
import com.bitcoinwallet.core.wallet.ScanService
import com.bitcoinwallet.core.wallet.RawInput
import com.bitcoinwallet.core.wallet.ScriptType
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.wallet.Spendable
import com.bitcoinwallet.core.wallet.TxBuilder
import com.bitcoinwallet.core.crypto.Taproot
import com.bitcoinwallet.core.crypto.Wif
import com.bitcoinwallet.core.wallet.UtxoSet
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import com.bitcoinwallet.core.wallet.WalletRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** One cosigner specification while assembling a multisig wallet in the UI. */
data class CosignerSpec(
    val label: String,
    val xpub: String,
    val xprv: String? = null,
)

@Serializable
data class AddressBookEntry(
    val id: String,
    val label: String,
    val address: String,
    val networkName: String,
)

@Serializable
data class SavedOutput(
    val address: String,
    val amountSats: Long,
)

@Serializable
data class SavedTransaction(
    val id: String,
    val walletId: String,
    val name: String,
    val outputs: List<SavedOutput>,
    val opReturnHex: String? = null,
    val feeRateSatVb: Long = 5,
    val rbf: Boolean = true,
    val locktime: Long = 0,
    val version: Long = 2,
    val relLockBlocks: Int = 0,
    val relLock512s: Int = 0,
    val selectedUtxoIds: List<String> = emptyList(),
    val createdAt: Long = 0,
)

data class ReviewInput(
    val txid: String,
    val vout: Long,
    val valueSats: Long,
    val address: String,
    /** False while this input's own transaction is still unconfirmed. */
    val confirmed: Boolean = true,
)

data class ReviewOutput(
    val address: String?,
    val valueSats: Long,
    val isChange: Boolean,
    val opReturn: OpReturnData?,
)

data class ReviewData(
    val inputs: List<ReviewInput>,
    val outputs: List<ReviewOutput>,
    val amountSats: Long,
    val feeSats: Long,
    val feeRateSatVb: Long,
    /** The rate this tx will actually pay: fee / vsize. What explorers show. */
    val effectiveRateSatVb: Double = 0.0,
    val vsize: Long,
    val rbf: Boolean,
    val locktime: Long,
    val version: Long = 2,
    /** Human-readable BIP-68 summary, e.g. "144 blocks"; null when off. */
    val relativeLocktime: String? = null,
    val warnings: List<String>,
)

/** "144 blocks" / "70 × 512s (≈9 h)" or null when no relative locktime. */
private fun relLockSummary(blocks: Int, units512: Int): String? = when {
    blocks > 0 -> "$blocks block(s)"
    units512 > 0 -> "$units512 × 512-second intervals (≈${units512 * 512 / 3600} h)"
    else -> null
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = WalletRepository(File(app.filesDir, "wallets").apply { mkdirs() })
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val apis = mutableMapOf<NetworkType, ExplorerApi>()
    private fun api(network: NetworkType) = apis.getOrPut(network) { EsploraApi(network) }
    private fun sendService(network: NetworkType) = SendService(api(network))

    /** Data sources keyed by connection config (shared when identical). */
    private val walletApis = mutableMapOf<String, ExplorerApi>()

    /** The blockchain source this wallet is configured to use. */
    fun apiFor(wallet: WalletData): ExplorerApi {
        val cfg = wallet.connection
        val key = "${wallet.network}|${cfg.mode}|${cfg.esploraUrl}|${cfg.electrumHost}|${cfg.electrumPort}|${cfg.electrumTls}"
        return synchronized(walletApis) {
            walletApis.getOrPut(key) {
                when (cfg.mode) {
                    ConnectionMode.PUBLIC_SERVER -> EsploraApi(wallet.network, cfg.esploraUrl.ifBlank { null })
                    ConnectionMode.ELECTRUM -> ElectrumApi(wallet.network, cfg.electrumHost, cfg.electrumPort, cfg.electrumTls)
                    ConnectionMode.OFFLINE -> OfflineApi()
                }
            }
        }
    }

    private fun sendServiceFor(wallet: WalletData) = SendService(apiFor(wallet))

    val wallets: StateFlow<List<WalletData>> = repo.wallets

    // ------------------------------------------------------------------ sync state

    data class WalletUiState(
        val syncing: Boolean = false,
        val balanceSats: Long? = null,
        val history: List<HistoryRow> = emptyList(),
        val error: String? = null,
        val lastSyncMs: Long? = null,
        /** True when this data comes from the offline cache, not a live sync. */
        val offline: Boolean = false,
    )

    private val _walletStates = MutableStateFlow<Map<String, WalletUiState>>(emptyMap())
    val walletStates: StateFlow<Map<String, WalletUiState>> = _walletStates.asStateFlow()

    data class FeesUi(
        val fastest: Long? = null,
        val halfHour: Long? = null,
        val hour: Long? = null,
        val economy: Long? = null,
        val loading: Boolean = false,
        val error: String? = null,
    )

    private val _fees = MutableStateFlow<Map<NetworkType, FeesUi>>(emptyMap())
    val fees: StateFlow<Map<NetworkType, FeesUi>> = _fees.asStateFlow()

    private val _btcPrice = MutableStateFlow<Double?>(null)
    val btcPrice: StateFlow<Double?> = _btcPrice.asStateFlow()

    private val _fiatCurrency = MutableStateFlow(prefs.getString("fiat", "USD") ?: "USD")
    val fiatCurrency: StateFlow<String> = _fiatCurrency.asStateFlow()

    /** UI palette, one of the four Forest themes. */
    val theme: StateFlow<AppPalette> = ThemeStore.selected.asStateFlow()

    fun setTheme(palette: AppPalette) {
        prefs.edit().putString("theme", palette.id).apply()
        ThemeStore.selected.value = palette
    }

    private val _defaultNetwork = MutableStateFlow(
        NetworkType.fromName(prefs.getString("defaultNetwork", NetworkType.TESTNET4.name) ?: ""),
    )
    val defaultNetwork: StateFlow<NetworkType> = _defaultNetwork.asStateFlow()

    /**
     * When true (default) opening a wallet — or the send screen — automatically
     * checks the server for balance and new transactions. When false the user
     * refreshes manually; the last synced state is shown instantly instead.
     */
    private val _autoSyncOnOpen = MutableStateFlow(prefs.getBoolean("autoSyncOnOpen", true))
    val autoSyncOnOpen: StateFlow<Boolean> = _autoSyncOnOpen.asStateFlow()

    fun setAutoSyncOnOpen(enabled: Boolean) {
        prefs.edit().putBoolean("autoSyncOnOpen", enabled).apply()
        _autoSyncOnOpen.value = enabled
    }

    // ================================================================ backup & restore

    data class BackupUi(
        val busy: Boolean = false,
        val error: String? = null,
        /** Encrypted backup text ready to save / share / QR. */
        val exportedText: String? = null,
        /** Imported backup text waiting for its password. */
        val stagedText: String? = null,
        val lastSummary: String? = null,
    )

    private val _backup = MutableStateFlow(BackupUi())
    val backup: StateFlow<BackupUi> = _backup.asStateFlow()

    fun resetBackupUi() {
        _backup.value = BackupUi()
    }

    /**
     * Builds ONE encrypted document with everything: all wallets, the address
     * book, given-out addresses, broadcast history, saved transactions and
     * settings. Wallets that are encrypted at rest stay encrypted inside the
     * backup (their ciphertext is exported as stored, so the backup never
     * weakens their own password protection).
     */
    fun exportBackup(password: String, walletIds: Set<String>? = null) {
        if (_backup.value.busy) return
        _backup.value = BackupUi(busy = true)
        viewModelScope.launch(Dispatchers.Default) {
            try {
                // All wallets, or only the user's pick. Per-wallet app data
                // (given-out records, broadcast history, saved transactions)
                // follows the selection; the address book and settings are
                // app-level and always included.
                val chosen = walletIds?.let { ids -> repo.wallets.value.filter { it.id in ids } }
                    ?: repo.wallets.value
                require(chosen.isNotEmpty()) { "Pick at least one wallet to back up" }
                val ids = chosen.map { it.id }.toHashSet()
                val doc = com.bitcoinwallet.app.util.WalletBackup(
                    createdAt = System.currentTimeMillis(),
                    wallets = chosen,
                    addressBook = _addressBook.value,
                    givenOut = _givenOut.value.filter { it.walletId in ids },
                    broadcastRecords = _broadcastRecords.value.filter { it.walletId in ids },
                    savedTransactions = _savedTxs.value.filter { it.walletId in ids },
                    fiatCurrency = _fiatCurrency.value,
                    defaultNetwork = _defaultNetwork.value.name,
                    autoSyncOnOpen = _autoSyncOnOpen.value,
                )
                val text = com.bitcoinwallet.app.util.BackupCodec.encode(doc, password)
                _backup.value = BackupUi(exportedText = text)
            } catch (e: Exception) {
                _backup.value = BackupUi(error = friendly(e))
            }
        }
    }

    /** Stages imported backup text (file / paste / QR) for the password prompt. */
    fun stageBackup(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!com.bitcoinwallet.app.util.BackupCodec.looksLikeBackup(trimmed)) {
            _backup.value = _backup.value.copy(
                error = "That does not look like a backup made by this app",
                stagedText = null,
            )
            return
        }
        _backup.value = _backup.value.copy(stagedText = trimmed, error = null, lastSummary = null)
    }

    /**
     * Applies a staged backup. Replace-all wipes current wallets and app data
     * first; merge keeps everything and adds only what is missing.
     */
    fun restoreBackup(password: String, replaceAll: Boolean) {
        val staged = _backup.value.stagedText ?: return
        if (_backup.value.busy) return
        _backup.value = _backup.value.copy(busy = true, error = null)
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val doc = com.bitcoinwallet.app.util.BackupCodec.decode(staged, password)
                if (replaceAll) {
                    repo.wallets.value.map { it.id }.forEach { id ->
                        synchronized(this@MainViewModel) {
                            walletSecrets.remove(id)
                        }
                        repo.delete(id)
                    }
                    _unlockedWallets.value = emptySet()
                    _walletStates.value = emptyMap()
                    _sendStates.value = emptyMap()
                    _utxoStates.value = emptyMap()
                    _stateCache.value = emptyMap()
                    runCatching { stateCacheFile.writeText("[]") }
                }
                val existing = repo.wallets.value
                val existingIds = existing.map { it.id }.toHashSet()
                val existingNames = existing.map { it.name }.toHashSet()
                var added = 0
                var skipped = 0
                doc.wallets.forEach { w ->
                    if (w.id in existingIds) {
                        skipped++
                    } else {
                        val renamed = if (!replaceAll && w.name in existingNames) {
                            w.copy(name = "${w.name} (restored)")
                        } else {
                            w
                        }
                        repo.add(renamed)
                        added++
                    }
                }
                // ---- address book
                if (replaceAll) {
                    _addressBook.value = doc.addressBook
                } else {
                    val ids = _addressBook.value.map { it.id }.toHashSet()
                    _addressBook.value = _addressBook.value + doc.addressBook.filter { it.id !in ids }
                }
                runCatching {
                    addressBookFile.writeText(json.encodeToString(ListSerializer(AddressBookEntry.serializer()), _addressBook.value))
                }
                // ---- given-out address records
                if (replaceAll) {
                    _givenOut.value = doc.givenOut
                } else {
                    val pairs = _givenOut.value.map { it.walletId to it.address }.toHashSet()
                    _givenOut.value = _givenOut.value + doc.givenOut.filter { (it.walletId to it.address) !in pairs }
                }
                runCatching { persistGivenOut(_givenOut.value) }
                // ---- broadcast history
                if (replaceAll) {
                    _broadcastRecords.value = doc.broadcastRecords
                } else {
                    val ids = _broadcastRecords.value.map { it.txid }.toHashSet()
                    _broadcastRecords.value = _broadcastRecords.value + doc.broadcastRecords.filter { it.txid !in ids }
                }
                runCatching {
                    broadcastFile.writeText(json.encodeToString(ListSerializer(BroadcastRecord.serializer()), _broadcastRecords.value))
                }
                // ---- saved transaction templates
                if (replaceAll) {
                    _savedTxs.value = doc.savedTransactions
                } else {
                    val ids = _savedTxs.value.map { it.id }.toHashSet()
                    _savedTxs.value = _savedTxs.value + doc.savedTransactions.filter { it.id !in ids }
                }
                runCatching {
                    savedTxFile.writeText(json.encodeToString(ListSerializer(SavedTransaction.serializer()), _savedTxs.value))
                }
                // ---- settings (replace mode only; merge keeps this device's)
                if (replaceAll) {
                    setFiatCurrency(doc.fiatCurrency)
                    setDefaultNetwork(NetworkType.fromName(doc.defaultNetwork))
                    setAutoSyncOnOpen(doc.autoSyncOnOpen)
                }
                val summary = buildString {
                    append(if (replaceAll) "Backup restored — everything was replaced. " else "Backup merged in. ")
                    append("${doc.wallets.size} wallet(s) in the backup: $added added")
                    if (skipped > 0) append(", $skipped skipped (already on this device)")
                    append(". Address book now ${_addressBook.value.size} entr")
                    append(if (_addressBook.value.size == 1) "y" else "ies")
                    append(", ${_savedTxs.value.size} saved transaction(s).")
                }
                _backup.value = BackupUi(lastSummary = summary)
            } catch (e: Exception) {
                _backup.value = _backup.value.copy(busy = false, error = friendly(e))
            }
        }
    }

    enum class SendPhase { INPUT, CONFIRM, PSBT, SIGNED, SUCCESS }

    data class SendState(
        val phase: SendPhase = SendPhase.INPUT,
        val busy: Boolean = false,
        val broadcasting: Boolean = false,
        val error: String? = null,
        val review: ReviewData? = null,
        val txHex: String? = null,
        val psbtBase64: String? = null,
        val sigsHave: Int = 0,
        val sigsNeed: Int = 0,
        val txid: String? = null,
        /** When set, broadcasting this transaction replaces that pending txid (RBF). */
        val replacesTxid: String? = null,
        val sendLabel: String? = null,
        /** Script-path spend: chosen leaf index, when spending through a tree condition. */
        val spendLeafIndex: Int? = null,
        /** Script-path spend: the secret preimage for the chosen leaf, hex. */
        val preimageHex: String? = null,
    )

    private val _sendStates = MutableStateFlow<Map<String, SendState>>(emptyMap())
    val sendStates: StateFlow<Map<String, SendState>> = _sendStates.asStateFlow()

    fun sendState(id: String): SendState = _sendStates.value[id] ?: SendState()

    /** One taproot tree leaf, as the send screen shows it. */
    data class TapLeafUi(
        val index: Int,
        val summary: String,
        val keysHeld: Int,
        val keysTotal: Int,
        val needsPreimage: Boolean,
        val lockText: String?,
    )

    /** True when this device can sign this wallet's key path on its own. */
    @Synchronized
    fun keyPathSignable(walletId: String): Boolean {
        val wallet = repo.byId(walletId) ?: return false
        return runCatching {
            when (val account = Accounts.fromWallet(materialize(wallet))) {
                // Fixed internal key: signable only when its private key was
                // imported (WIF / fixed-path xprv token); FROST groups and NUMS
                // keys have no single private key by design.
                is com.bitcoinwallet.core.wallet.FixedKeyAccount ->
                    account.internalKeyPriv != null
                is SingleSigAccount -> account.accountKey.isPrivate
                else -> account.canSign
            }
        }.getOrDefault(false)
    }

    /** The wallet's script-path spending options (taproot tree leaves). */
    @Synchronized
    fun tapLeaves(walletId: String): List<TapLeafUi> {
        val wallet = repo.byId(walletId) ?: return emptyList()
        if (wallet.taprootTree.isBlank()) return emptyList()
        return runCatching {
            val mw = materialize(wallet)
            val account = Accounts.fromWallet(mw)
            val fragment = when (account) {
                is com.bitcoinwallet.core.wallet.FixedKeyAccount -> account.taprootTreeFragment
                is com.bitcoinwallet.core.wallet.SingleSigAccount -> account.taprootTreeFragment
                else -> null
            } ?: return emptyList()
            val leaves = TapLeafKeys.leavesOf(fragment)
            val summaries = when (account) {
                is com.bitcoinwallet.core.wallet.FixedKeyAccount -> account.taprootLeafSummaries
                is com.bitcoinwallet.core.wallet.SingleSigAccount -> account.taprootLeafSummaries
                else -> emptyList()
            }
            val held = TapLeafKeys.resolve(
                accountXprv = mw.accountXprv,
                privateTreeFragment = mw.taprootTreePrivate,
                watchOnlyTreeFragment = mw.taprootTree,
                network = wallet.network,
            ).map { it.xonlyHex }.toSet()
            leaves.mapIndexed { i, leaf ->
                val script = leaf.script
                val keys = com.bitcoinwallet.core.psbt.TapscriptSatisfier.keyXonlys(script)
                TapLeafUi(
                    index = i,
                    summary = summaries.getOrNull(i)
                        ?: com.bitcoinwallet.core.taproot.Tapscript.describeAny(script)
                        ?: "custom script (${script.size} B)",
                    keysHeld = keys.count { it in held },
                    keysTotal = keys.size,
                    needsPreimage = com.bitcoinwallet.core.psbt.TapscriptSatisfier.needsPreimage(script),
                    lockText = com.bitcoinwallet.core.psbt.TapscriptSatisfier.locksText(script),
                )
            }
        }.getOrDefault(emptyList())
    }

    private val _pendingUtxoSelection = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val pendingUtxoSelection: StateFlow<Map<String, List<String>>> = _pendingUtxoSelection.asStateFlow()

    fun setPendingUtxoSelection(walletId: String, ids: List<String>) {
        _pendingUtxoSelection.update { it + (walletId to ids) }
    }

    fun clearPendingUtxoSelection(walletId: String) {
        _pendingUtxoSelection.update { it - walletId }
    }

    private val _pendingDraft = MutableStateFlow<SavedTransaction?>(null)
    val pendingDraft: StateFlow<SavedTransaction?> = _pendingDraft.asStateFlow()

    fun setPendingDraft(tx: SavedTransaction) {
        _pendingDraft.value = tx
    }

    fun clearPendingDraft() {
        _pendingDraft.value = null
    }

    data class UtxoUi(
        val txid: String,
        val vout: Long,
        val valueSats: Long,
        val address: String,
        val confirmed: Boolean,
        val blockHeight: Long?,
        val blockTime: Long?,
        val frozen: Boolean,
        val chain: Int = 0,
        val index: Int = 0,
    )

    data class UtxoListState(
        val loading: Boolean = false,
        val utxos: List<UtxoUi> = emptyList(),
        val error: String? = null,
        /** True when this list comes from the offline cache. */
        val offline: Boolean = false,
    )

    private val _utxoStates = MutableStateFlow<Map<String, UtxoListState>>(emptyMap())
    val utxoStates: StateFlow<Map<String, UtxoListState>> = _utxoStates.asStateFlow()

    /**
     * Last-known balance / history / UTXOs per wallet, persisted so the wallet
     * stays usable offline: balances and history are viewable, and spends can
     * be built and signed against the cached UTXO set (only broadcasting needs
     * the network).
     */
    @Serializable
    data class CachedHistoryRow(
        val txid: String,
        val amountSats: Long,
        val feeSats: Long? = null,
        val timestamp: Long? = null,
        val confirmed: Boolean = false,
        val blockHeight: Long? = null,
    )

    @Serializable
    data class CachedUtxo(
        val txid: String,
        val vout: Long,
        val valueSats: Long,
        val chain: Int = 0,
        val index: Int = 0,
        val address: String = "",
        val confirmed: Boolean = false,
        val blockHeight: Long? = null,
        val blockTime: Long? = null,
    )

    @Serializable
    data class CachedWalletState(
        val balanceSats: Long = 0,
        val lastSyncMs: Long = 0,
        val history: List<CachedHistoryRow> = emptyList(),
        val utxos: List<CachedUtxo> = emptyList(),
    )

    @Serializable
    data class CachedWalletEntry(val walletId: String, val state: CachedWalletState = CachedWalletState())

    private val stateCacheFile = File(app.filesDir, "statecache.json")
    private val _stateCache = MutableStateFlow<Map<String, CachedWalletState>>(
        runCatching {
            json.decodeFromString(ListSerializer(CachedWalletEntry.serializer()), stateCacheFile.readText())
                .associate { it.walletId to it.state }
        }.getOrDefault(emptyMap()),
    )

    private fun updateStateCache(walletId: String, transform: (CachedWalletState) -> CachedWalletState) {
        _stateCache.value = _stateCache.value + (walletId to transform(_stateCache.value[walletId] ?: CachedWalletState()))
        runCatching {
            stateCacheFile.writeText(
                json.encodeToString(
                    ListSerializer(CachedWalletEntry.serializer()),
                    _stateCache.value.map { (id, s) -> CachedWalletEntry(id, s) },
                ),
            )
        }
    }

    private fun HistoryRow.toCached() = CachedHistoryRow(txid, amountSats, feeSats, timestamp, confirmed, blockHeight)
    private fun CachedHistoryRow.toRow() = HistoryRow(txid, amountSats, feeSats, timestamp, confirmed, blockHeight)
    private fun toUtxoUi(d: SendService.UtxoDetail, frozen: Set<String>) = UtxoUi(
        d.txid, d.vout, d.valueSats, d.address, d.confirmed, d.blockHeight, d.blockTime,
        frozen = "${d.txid}:${d.vout}" in frozen, chain = d.chain, index = d.index,
    )

    data class PsbtSignUi(
        val psbtText: String = "",
        val decoded: DecodedPsbt? = null,
        val error: String? = null,
        val busy: Boolean = false,
        val walletId: String? = null,
        val signedPsbtBase64: String? = null,
        val newlySigned: Int = 0,
        val complete: Boolean = false,
        val txHex: String? = null,
        val broadcastTxid: String? = null,
    )

    private val _psbtSign = MutableStateFlow(PsbtSignUi())
    val psbtSign: StateFlow<PsbtSignUi> = _psbtSign.asStateFlow()

    data class DecodeUi(
        val tx: DecodedTx? = null,
        val psbt: DecodedPsbt? = null,
        val error: String? = null,
        /** Raw transaction hex once the input is (or can be) fully signed. */
        val rawHex: String? = null,
        val broadcastable: Boolean = false,
        val broadcasting: Boolean = false,
        val broadcastTxid: String? = null,
        val broadcastError: String? = null,
    )

    private val _decode = MutableStateFlow(DecodeUi())
    val decode: StateFlow<DecodeUi> = _decode.asStateFlow()

    data class InspectUi(
        val address: String = "",
        val valid: Boolean? = null,
        val type: String? = null,
        val encoding: String? = null,
        val network: String? = null,
        val scriptPubKeyHex: String? = null,
        val error: String? = null,
    )

    private val _inspect = MutableStateFlow(InspectUi())
    val inspect: StateFlow<InspectUi> = _inspect.asStateFlow()

    data class MessageSignUi(
        val signature: String? = null,
        val signingAddress: String? = null,
        val signError: String? = null,
        val verifyResult: Boolean? = null,
        val verifyError: String? = null,
    )

    private val _message = MutableStateFlow(MessageSignUi())
    val message: StateFlow<MessageSignUi> = _message.asStateFlow()

    data class TxDetailUi(
        val loading: Boolean = false,
        val error: String? = null,
        val esplora: EsploraTx? = null,
        val ourAddresses: Set<String> = emptySet(),
        /** Our own broadcast record for this txid, when we have one. */
        val localRecord: BroadcastRecord? = null,
        /** True when the explorer no longer knows the tx and we render from the local record. */
        val offlineRecord: Boolean = false,
        /** Raw transaction hex, fetched on demand for the QR export. */
        val txHex: String? = null,
        val hexLoading: Boolean = false,
        val hexError: String? = null,
    )

    private val _txDetail = MutableStateFlow<Map<String, TxDetailUi>>(emptyMap())
    val txDetail: StateFlow<Map<String, TxDetailUi>> = _txDetail.asStateFlow()

    private val addressBookFile = File(app.filesDir, "addressbook.json")
    private val _addressBook = MutableStateFlow<List<AddressBookEntry>>(emptyList())
    val addressBook: StateFlow<List<AddressBookEntry>> = _addressBook.asStateFlow()

    /** Every transaction this device broadcasts, so replaced/evicted ones stay viewable. */
    @Serializable
    data class BroadcastRecord(
        val txid: String,
        val walletId: String,
        val rawHex: String,
        val timestamp: Long,
        val label: String = "",
        val feeSats: Long? = null,
        /** This transaction replaces that pending one (RBF). */
        val replacesTxid: String? = null,
        /** This pending transaction got replaced by that newer one. */
        val replacedByTxid: String? = null,
    )

    private val broadcastFile = File(app.filesDir, "broadcasts.json")
    private val _broadcastRecords = MutableStateFlow<List<BroadcastRecord>>(
        runCatching {
            json.decodeFromString(ListSerializer(BroadcastRecord.serializer()), broadcastFile.readText())
        }.getOrDefault(emptyList()),
    )
    val broadcastRecords: StateFlow<List<BroadcastRecord>> = _broadcastRecords.asStateFlow()

    private fun recordBroadcast(
        walletId: String,
        rawHex: String,
        txid: String,
        label: String,
        replacesTxid: String?,
        feeSats: Long?,
    ) {
        val rec = BroadcastRecord(
            txid = txid, walletId = walletId, rawHex = rawHex,
            timestamp = System.currentTimeMillis(), label = label,
            feeSats = feeSats, replacesTxid = replacesTxid,
        )
        var next = (_broadcastRecords.value + rec).takeLast(300)
        if (replacesTxid != null) {
            next = next.map { if (it.txid == replacesTxid) it.copy(replacedByTxid = txid) else it }
        }
        _broadcastRecords.value = next
        runCatching {
            broadcastFile.writeText(json.encodeToString(ListSerializer(BroadcastRecord.serializer()), next))
        }
    }

    /**
     * An address the user says they handed out (possibly far beyond the gap
     * window, e.g. "I gave someone my #514 receive address"). The scanner is
     * forced through these indices on every sync so their funds are found.
     */
    @Serializable
    data class GivenOutEntry(
        val walletId: String,
        val address: String,
        val chain: Int, // 0 = receive, 1 = change
        val index: Int,
        val addedAtMs: Long,
        val txCount: Int = 0,
        val balanceSats: Long = 0,
        val hasMempool: Boolean = false,
    )

    /** Outcome of a "track a given-out address" check, for the dialog. */
    data class TrackCheckUi(
        val busy: Boolean = false,
        val error: String? = null,
        val entry: GivenOutEntry? = null,
    )

    private val givenOutFile = File(app.filesDir, "givenaddresses.json")
    private val _givenOut = MutableStateFlow<List<GivenOutEntry>>(
        runCatching {
            json.decodeFromString(ListSerializer(GivenOutEntry.serializer()), givenOutFile.readText())
        }.getOrDefault(emptyList()),
    )
    val givenOut: StateFlow<List<GivenOutEntry>> = _givenOut.asStateFlow()

    private val _trackCheck = MutableStateFlow(TrackCheckUi())
    val trackCheck: StateFlow<TrackCheckUi> = _trackCheck.asStateFlow()

    private fun persistGivenOut(list: List<GivenOutEntry>) {
        runCatching {
            givenOutFile.writeText(json.encodeToString(ListSerializer(GivenOutEntry.serializer()), list))
        }
    }

    fun clearTrackCheck() {
        _trackCheck.value = TrackCheckUi()
    }

    /** (chain, index) of this wallet's given-out addresses — watched directly on sync and spend. */
    private fun givenOutTargets(walletId: String): List<Pair<Int, Int>> =
        _givenOut.value.filter { it.walletId == walletId }.map { it.chain to it.index }

    fun removeGivenOut(entry: GivenOutEntry) {
        val next = _givenOut.value.filterNot { it == entry }
        _givenOut.value = next
        persistGivenOut(next)
    }

    /**
     * Verifies a given-out address belongs to this wallet and starts watching it.
     * [addressInput] and [number] are mutually exclusive: either a pasted address
     * (searched for on both chains) or a 1-based address number as shown on the
     * receive screen, together with [chain] (0 receive / 1 change).
     */
    fun trackGivenAddress(walletId: String, addressInput: String?, number: Long?, chain: Int = 0) {
        val wallet = repo.byId(walletId) ?: return
        val byAddress = !addressInput.isNullOrBlank()
        if (!byAddress && number == null) {
            _trackCheck.value = TrackCheckUi(error = "Enter an address or an address number")
            return
        }
        _trackCheck.value = TrackCheckUi(busy = true)
        viewModelScope.launch {
            try {
                val account = Accounts.fromWallet(wallet)
                val resolved: Pair<Int, Int>? = if (byAddress) {
                    val target = addressInput!!.trim()
                    if (runCatching { Addresses.parse(target, wallet.network) }.isFailure) {
                        _trackCheck.value = TrackCheckUi(error = "Not a valid address for this network")
                        return@launch
                    }
                    withContext(Dispatchers.Default) {
                        // Search bound: single-sig derivation is cheap, multisig is not.
                        val bound = if (account is MultisigAccount) 3_000 else 10_000
                        var found: Pair<Int, Int>? = null
                        outer@ for (ch in 0..1) {
                            for (i in 0 until bound) {
                                if (account.address(ch, i) == target) {
                                    found = ch to i
                                    break@outer
                                }
                            }
                        }
                        found
                    }
                } else {
                    val n = number!!
                    if (n !in 1..10_000L) {
                        _trackCheck.value = TrackCheckUi(error = "Address number must be between 1 and 10,000")
                        return@launch
                    }
                    chain to (n - 1).toInt()
                }
                if (resolved == null) {
                    _trackCheck.value = TrackCheckUi(
                        error = "This address does not belong to this wallet (checked the first " +
                            "${if (account is MultisigAccount) 3_000 else 10_000} addresses of both chains)",
                    )
                    return@launch
                }
                val (ch, idx) = resolved
                val addr = account.address(ch, idx)
                val info = apiFor(wallet).addressInfo(addr)
                val entry = GivenOutEntry(
                    walletId = walletId,
                    address = addr,
                    chain = ch,
                    index = idx,
                    addedAtMs = System.currentTimeMillis(),
                    txCount = info.txCount,
                    balanceSats = info.balanceSats,
                    hasMempool = info.mempool_stats.tx_count > 0,
                )
                val next = _givenOut.value.filterNot { it.address == addr } + entry
                _givenOut.value = next
                persistGivenOut(next)
                _trackCheck.value = TrackCheckUi(entry = entry)
                // Sync now: the scan is forced through this index, so any funds
                // sitting there appear in balance, history and UTXOs immediately.
                refreshWallet(walletId)
            } catch (e: Exception) {
                _trackCheck.value = TrackCheckUi(error = friendly(e))
            }
        }
    }

    private val savedTxFile = File(app.filesDir, "savedtransactions.json")
    private val _savedTxs = MutableStateFlow<List<SavedTransaction>>(emptyList())
    val savedTxs: StateFlow<List<SavedTransaction>> = _savedTxs.asStateFlow()

    init {
        _addressBook.value = runCatching {
            json.decodeFromString(ListSerializer(AddressBookEntry.serializer()), addressBookFile.readText())
        }.getOrDefault(emptyList())
        _savedTxs.value = runCatching {
            json.decodeFromString(ListSerializer(SavedTransaction.serializer()), savedTxFile.readText())
        }.getOrDefault(emptyList())
        // Seed last-known states so balance and history are visible immediately
        // (and offline) before the first sync of this session finishes.
        _stateCache.value.forEach { (id, c) ->
            if (c.history.isNotEmpty() || c.balanceSats > 0) {
                _walletStates.value = _walletStates.value + (id to WalletUiState(
                    balanceSats = c.balanceSats,
                    history = c.history.map { it.toRow() },
                    lastSyncMs = c.lastSyncMs.takeIf { it > 0 },
                    offline = true,
                ))
            }
        }
    }

    // ================================================================ wallet CRUD

    fun createSingleSigWallet(
        name: String,
        network: NetworkType,
        mnemonicWords: List<String>,
        passphrase: String,
        scriptType: ScriptType = ScriptType.P2WPKH,
        connection: ConnectionConfig = ConnectionConfig(),
    ): WalletData {
        Bip39.validate(mnemonicWords)
        val account = SingleSigAccount.fromMnemonic(mnemonicWords, passphrase, network, scriptType = scriptType)
        val wallet = WalletData(
            id = UUID.randomUUID().toString(),
            name = name.ifBlank { "My wallet" },
            network = network,
            kind = WalletKind.SINGLE_SIG,
            createdAt = System.currentTimeMillis(),
            scriptType = scriptType,
            mnemonic = mnemonicWords.joinToString(" "),
            passphrase = passphrase.ifBlank { null },
            accountXpub = account.accountXpub,
            accountPath = account.accountPath,
            connection = connection,
        )
        repo.add(wallet)
        return wallet
    }

    fun importFromMnemonic(
        name: String,
        network: NetworkType,
        mnemonicInput: String,
        passphrase: String,
        scriptType: ScriptType = ScriptType.P2WPKH,
        connection: ConnectionConfig = ConnectionConfig(),
    ): WalletData {
        val words = Bip39.normalizeAndSplit(mnemonicInput)
        Bip39.validate(words)
        val account = SingleSigAccount.fromMnemonic(words, passphrase, network, scriptType = scriptType)
        val wallet = WalletData(
            id = UUID.randomUUID().toString(),
            name = name.ifBlank { "Imported wallet" },
            network = network,
            kind = WalletKind.SINGLE_SIG,
            createdAt = System.currentTimeMillis(),
            scriptType = scriptType,
            mnemonic = words.joinToString(" "),
            passphrase = passphrase.ifBlank { null },
            accountXpub = account.accountXpub,
            accountPath = account.accountPath,
            connection = connection,
        )
        repo.add(wallet)
        return wallet
    }

    /** Result of the blockchain-backed script-type detection for an extended key. */
    data class XkeyTypeDetection(
        /** The type whose addresses have activity; null when none did. */
        val type: ScriptType?,
        /** Human summary, e.g. "Legacy: 0 txs · Nested SegWit: 7 txs · …". */
        val note: String,
    )

    /**
     * Determines an extended key's script type by checking the blockchain: the same
     * account key (or, for a master key, the four standard account paths) yields a
     * different address per script type — only the type the wallet actually uses
     * has transactions. Fixes imports of plain xprv/xpub keys, which carry no
     * SLIP-132 script-type information (e.g. a nested-SegWit account exported as
     * a plain tpub by Electrum/Sparrow).
     */
    suspend fun detectXkeyScriptType(
        network: NetworkType,
        xkey: String,
        connection: ConnectionConfig = ConnectionConfig(),
    ): XkeyTypeDetection = coroutineScope {
        val key = xkey.trim()
        ExtendedKey.parse(key) // surface parse errors early
        if (connection.mode == ConnectionMode.OFFLINE) {
            // Never phone home for an offline-bound wallet: fall back to the
            // key-prefix hint; the user can switch types later if it's wrong.
            return@coroutineScope XkeyTypeDetection(
                type = null,
                note = "Offline import — type taken from the key prefix; verify after import.",
            )
        }
        val candidates = ScriptType.entries.mapNotNull { t ->
            runCatching { t to SingleSigAccount.fromAccountXkey(key, network, t) }.getOrNull()
        }
        if (candidates.isEmpty()) {
            // No candidate derivation worked — re-run unguarded so the real error
            // (e.g. "master PUBLIC key…") reaches the user.
            SingleSigAccount.fromAccountXkey(key, network)
            throw IllegalArgumentException("Unsupported extended key")
        }
        val detectApi = when (connection.mode) {
            ConnectionMode.ELECTRUM ->
                ElectrumApi(network, connection.electrumHost, connection.electrumPort, connection.electrumTls)
            else -> EsploraApi(network, connection.esploraUrl.ifBlank { null })
        }
        val checks = candidates.map { (t, acct) ->
            t to async {
                var txs = 0
                for (i in 0 until 5) {
                    val addr = acct.address(0, i)
                    txs += runCatching { detectApi.addressInfo(addr).txCount }.getOrDefault(0)
                }
                txs
            }
        }
        val results = checks.map { it.first to it.second.await() }
        val best = results.filter { it.second > 0 }.maxByOrNull { it.second }?.first
        XkeyTypeDetection(
            type = best,
            note = results.joinToString(" · ") { "${it.first.displayName.substringBefore(" (")}: ${it.second} txs" },
        )
    }

    fun importFromXkey(
        name: String,
        network: NetworkType,
        xkey: String,
        scriptType: ScriptType? = null,
        connection: ConnectionConfig = ConnectionConfig(),
    ): WalletData {
        val parsed = ExtendedKey.parse(xkey.trim())
        val account = SingleSigAccount.fromAccountXkey(xkey.trim(), network, scriptType)
        val kind = if (parsed.isPrivate) WalletKind.SINGLE_SIG else WalletKind.WATCH_ONLY
        val wallet = WalletData(
            id = UUID.randomUUID().toString(),
            name = name.ifBlank { if (parsed.isPrivate) "Imported wallet" else "Watch-only wallet" },
            network = network,
            kind = kind,
            createdAt = System.currentTimeMillis(),
            scriptType = account.scriptType,
            accountXpub = account.accountXpub,
            accountXprv = if (parsed.isPrivate) xkey.trim() else null,
            accountPath = "",
            connection = connection,
        )
        repo.add(wallet)
        return wallet
    }

    /** Imports an output descriptor (wpkh single-key or wsh sortedmulti). */
    fun importFromDescriptor(
        name: String,
        network: NetworkType,
        descriptor: String,
        connection: ConnectionConfig = ConnectionConfig(),
    ): WalletData {
        val account = Descriptors.parse(descriptor, network)
        // Keep the tree's private tokens when the user imported them: they are
        // what makes script-path (leaf) spending possible on this device.
        val privateTree = run {
            val d = descriptor.substringBefore("#").trim()
            if (!d.startsWith("tr(") || !d.endsWith(")") || !d.contains("prv")) null
            else {
                val inner = d.removePrefix("tr(").removeSuffix(")")
                val comma = inner.indexOf(',')
                if (comma > 0) inner.substring(comma + 1) else null
            }
        }
        val wallet = when (account) {
            is com.bitcoinwallet.core.wallet.FixedKeyAccount -> WalletData(
                id = UUID.randomUUID().toString(),
                name = name.ifBlank { "Taproot policy" },
                network = network,
                // a private tree (leaf signing) or private internal key
                // (key-path signing) makes the wallet a signer
                kind = if (privateTree != null || account.internalKeyPrivHex != null) {
                    WalletKind.SINGLE_SIG
                } else WalletKind.WATCH_ONLY,
                createdAt = System.currentTimeMillis(),
                scriptType = ScriptType.P2TR,
                fixedInternalKey = com.bitcoinwallet.core.util.Hex.encode(account.internalKey33),
                taprootTree = account.taprootTreeFragment ?: "",
                taprootTreePrivate = privateTree,
                internalKeyPrivHex = account.internalKeyPrivHex,
                connection = connection,
            )

            is SingleSigAccount -> {
                // A tr() policy with a script tree (and a private internal key)
                // becomes a spendable wallet: the key path signs through the tree
                // tweak. Everything else imports watch-only, as before.
                val tree = account.taprootTreeFragment
                val spendable = tree != null && account.accountKey.isPrivate
                WalletData(
                    id = UUID.randomUUID().toString(),
                    name = name.ifBlank { if (tree != null) "Taproot policy" else "Descriptor wallet" },
                    network = network,
                    kind = if (spendable) WalletKind.SINGLE_SIG else WalletKind.WATCH_ONLY,
                    createdAt = System.currentTimeMillis(),
                    scriptType = account.scriptType,
                    accountXpub = account.accountXpub,
                    accountXprv = if (spendable) {
                        account.accountKey.serializeXprv(account.scriptType.xprvVersion(network))
                    } else null,
                    accountPath = account.accountPath,
                    taprootTree = tree ?: "",
                    taprootTreePrivate = privateTree,
                    connection = connection,
                )
            }

            is MultisigAccount -> WalletData(
                id = UUID.randomUUID().toString(),
                name = name.ifBlank { "Multisig wallet" },
                network = network,
                kind = WalletKind.MULTISIG,
                createdAt = System.currentTimeMillis(),
                m = account.m,
                cosigners = account.cosignerKeys.mapIndexed { i, key ->
                    CosignerConfig(
                        xpub = key.serializeXpub(network.xpubVersion),
                        label = account.cosignerLabels.getOrNull(i).orEmpty(),
                    )
                },
                connection = connection,
            )

            else -> throw IllegalArgumentException("Unsupported descriptor account type")
        }
        repo.add(wallet)
        return wallet
    }

    fun createMultisigWallet(
        name: String,
        network: NetworkType,
        m: Int,
        cosigners: List<CosignerSpec>,
        connection: ConnectionConfig = ConnectionConfig(),
    ): WalletData {
        // 1-of-1 is a valid policy (a P2WSH single-key wallet); only m > n is invalid.
        require(cosigners.size >= 1) { "A multisig needs at least 1 cosigner" }
        require(m in 1..cosigners.size) { "Required signatures m must be between 1 and ${cosigners.size}" }
        val configs = cosigners.map { spec ->
            val key = ExtendedKey.parse(spec.xpub.trim()).key
            val normalizedXpub = key.serializeXpub(network.xpubVersion)
            require(
                spec.xprv == null ||
                    ExtendedKey.parse(spec.xprv).key.serializeXpub(network.xpubVersion) == normalizedXpub,
            ) {
                "Cosigner secret does not match its public key"
            }
            CosignerConfig(xpub = normalizedXpub, label = spec.label, xprv = spec.xprv)
        }
        require(configs.map { it.xpub }.distinct().size == configs.size) { "Duplicate cosigner keys" }
        val wallet = WalletData(
            id = UUID.randomUUID().toString(),
            name = name.ifBlank { "Multisig wallet" },
            network = network,
            kind = WalletKind.MULTISIG,
            createdAt = System.currentTimeMillis(),
            m = m,
            cosigners = configs,
            connection = connection,
        )
        Accounts.fromWallet(wallet).address(0, 0)
        repo.add(wallet)
        return wallet
    }

    fun multisigLocalAccountKey(words: List<String>, passphrase: String, network: NetworkType): ExtendedKey =
        ExtendedKey.fromSeed(Bip39.toSeed(words, passphrase))
            .derivePath("m/48'/${network.coinType}'/0'/2'")

    fun renameWallet(id: String, newName: String) {
        val w = repo.byId(id) ?: return
        if (newName.isNotBlank()) repo.update(w.copy(name = newName.trim()))
    }

    /** Locks every unlocked wallet (used when the app itself locks). */
    @Synchronized
    fun lockAllWallets() {
        clearSensitiveClipboard(getApplication())
        walletSecrets.clear()
        _unlockedWallets.value = emptySet()
        // WIFs are private keys, not harmless display metadata. Remove them
        // from retained UI state whenever the app locks.
        _keysStates.update { states ->
            states.mapValues { (_, state) ->
                state.copy(entries = state.entries.map { it.copy(wif = null) })
            }
        }
    }

    @Synchronized
    fun deleteWallet(id: String) {
        walletSecrets.remove(id)
        _unlockedWallets.update { it - id }
        repo.delete(id)
        _walletStates.update { it - id }
        _sendStates.update { it - id }
        _utxoStates.update { it - id }
        _keysStates.update { it - id }
        if (_stateCache.value.containsKey(id)) {
            _stateCache.value = _stateCache.value - id
            runCatching {
                stateCacheFile.writeText(
                    json.encodeToString(
                        ListSerializer(CachedWalletEntry.serializer()),
                        _stateCache.value.map { (wid, s) -> CachedWalletEntry(wid, s) },
                    ),
                )
            }
        }
    }

    fun advanceReceiveCursor(id: String) {
        val w = repo.byId(id) ?: return
        repo.update(w.copy(receiveCursor = w.receiveCursor + 1))
    }

    /** Wallet as stored on disk (secrets replaced by ciphertext when encrypted). */
    @Synchronized
    fun accountFor(wallet: WalletData): Account = Accounts.fromWallet(materialize(wallet))

    // ================================================================ wallet security

    /** Decrypted secrets of encrypted wallets, kept in memory only for this session. */
    data class WalletSecrets(
        val mnemonic: String?,
        val passphrase: String?,
        val accountXprv: String?,
        val cosignerXprvs: Map<Int, String>,
        val taprootTreePrivate: String? = null,
        val internalKeyPrivHex: String? = null,
    )

    private val walletSecrets = mutableMapOf<String, WalletSecrets>()

    private val _unlockedWallets = MutableStateFlow<Set<String>>(emptySet())
    val unlockedWallets: StateFlow<Set<String>> = _unlockedWallets.asStateFlow()

    fun isUnlocked(walletId: String): Boolean = _unlockedWallets.value.contains(walletId)

    /** Wallet with plaintext secrets restored (from the in-memory session cache). */
    @Synchronized
    fun materialize(w: WalletData): WalletData {
        if (!w.encrypted) return w
        val sec = walletSecrets[w.id] ?: return w
        return w.copy(
            mnemonic = sec.mnemonic,
            passphrase = sec.passphrase,
            accountXprv = sec.accountXprv,
            taprootTreePrivate = sec.taprootTreePrivate ?: w.taprootTreePrivate,
            internalKeyPrivHex = sec.internalKeyPrivHex ?: w.internalKeyPrivHex,
            cosigners = w.cosigners.mapIndexed { i, c ->
                sec.cosignerXprvs[i]?.let { c.copy(xprv = it) } ?: c
            },
        )
    }

    /** Decrypts an encrypted wallet's secrets with its password (session unlock). */
    @Synchronized
    fun unlockWallet(id: String, password: String): String? {
        val w = repo.byId(id) ?: return "Wallet not found"
        if (!w.encrypted) return null
        val salt = w.passwordSalt ?: return "This wallet has no password"
        // Do not retain a previously unlocked session if a fresh unlock or
        // required security migration fails.
        walletSecrets.remove(id)
        _unlockedWallets.update { it - id }
        return try {
            WalletCrypto.newSession(password, salt).use { crypto ->
                // Authenticate against the stored verifier even when the wallet has no
                // encrypted secret fields (for example, an encrypted watch-only wallet).
                // A missing verifier is malformed state: fail closed instead of allowing
                // an arbitrary password to create an unlocked session.
                val storedHash = w.passwordHash
                    ?: return@use "This encrypted wallet has no password verifier; refusing to unlock it"
                if (!crypto.verifyPassword(storedHash)) {
                    return@use "Wrong password"
                }

                // Keep decrypted material local until any required on-disk migration
                // has completed. A failed migration must not leave a legacy wallet
                // unlocked while its old ciphertext remains persisted.
                val sec = WalletSecrets(
                    // Prefer ciphertext, but preserve any plaintext-only legacy field
                    // so migration can encrypt it instead of silently discarding it.
                    mnemonic = w.encMnemonic?.let { crypto.decrypt(it) } ?: w.mnemonic,
                    passphrase = w.encPassphrase?.let { crypto.decrypt(it) } ?: w.passphrase,
                    accountXprv = w.encAccountXprv?.let { crypto.decrypt(it) } ?: w.accountXprv,
                    taprootTreePrivate = w.encTaprootTreePrivate?.let {
                        crypto.decrypt(it)
                    } ?: w.taprootTreePrivate,
                    internalKeyPrivHex = w.encInternalKeyPriv?.let {
                        crypto.decrypt(it)
                    } ?: w.internalKeyPrivHex,
                    cosignerXprvs = w.cosigners
                        .mapIndexedNotNull { i, cosigner ->
                            (cosigner.encXprv?.let { crypto.decrypt(it) } ?: cosigner.xprv)
                                ?.let { i to it }
                        }
                        .toMap(),
                )

                val hasPlaintextSecrets = w.mnemonic != null || w.passphrase != null ||
                    w.accountXprv != null || w.taprootTreePrivate != null ||
                    w.internalKeyPrivHex != null || w.cosigners.any { it.xprv != null }

                if (hasPlaintextSecrets || WalletCrypto.needsUpgrade(
                        w.passwordHash, w.encMnemonic, w.encPassphrase, w.encAccountXprv,
                        w.encTaprootTreePrivate, w.encInternalKeyPriv,
                        *w.cosigners.map { it.encXprv }.toTypedArray(),
                    )
                ) {
                    try {
                        fun enc(value: String?): String? = value?.let { crypto.encrypt(it) }
                        repo.update(
                            w.copy(
                                passwordHash = crypto.hashPassword(),
                                // An encrypted wallet must not retain duplicate plaintext secrets.
                                mnemonic = null,
                                passphrase = null,
                                accountXprv = null,
                                taprootTreePrivate = null,
                                internalKeyPrivHex = null,
                                encMnemonic = enc(sec.mnemonic),
                                encPassphrase = enc(sec.passphrase),
                                encAccountXprv = enc(sec.accountXprv),
                                encTaprootTreePrivate = enc(sec.taprootTreePrivate),
                                encInternalKeyPriv = enc(sec.internalKeyPrivHex),
                                cosigners = w.cosigners.mapIndexed { i, cosigner ->
                                    cosigner.copy(
                                        xprv = null,
                                        encXprv = sec.cosignerXprvs[i]?.let { crypto.encrypt(it) },
                                    )
                                },
                            ),
                        )
                    } catch (migrationError: Exception) {
                        return@use "The password is correct, but the wallet security upgrade could not be saved. The wallet remains locked. Check available storage and try again."
                    }
                }

                walletSecrets[id] = sec
                _unlockedWallets.update { it + id }
                null
            }
        } catch (e: Exception) {
            "Wrong password or damaged wallet data"
        }
    }

    @Synchronized
    fun lockWallet(id: String) {
        clearSensitiveClipboard(getApplication())
        walletSecrets.remove(id)
        _unlockedWallets.update { it - id }
        _keysStates.update { states ->
            val state = states[id] ?: return@update states
            states + (id to state.copy(entries = state.entries.map { it.copy(wif = null) }))
        }
    }

    fun verifyWalletPassword(id: String, password: String): Boolean {
        val w = repo.byId(id) ?: return false
        val salt = w.passwordSalt ?: return false
        val hash = w.passwordHash ?: return false
        return WalletCrypto.verifyPassword(password, salt, hash)
    }

    /** Whether [action] on this wallet requires the wallet password right now. */
    fun walletNeedsPassword(wallet: WalletData, action: ProtectedAction): Boolean {
        if (wallet.encrypted && !_unlockedWallets.value.contains(wallet.id)) return true
        return wallet.passwordHash != null && wallet.protectedActions.contains(action.name)
    }

    /** True when this device can sign for the wallet in the current session. */
    @Synchronized
    fun canSignNow(wallet: WalletData): Boolean {
        if (wallet.encrypted) {
            if (!_unlockedWallets.value.contains(wallet.id)) return false
            val sec = walletSecrets[wallet.id] ?: return false
            return sec.mnemonic != null || sec.accountXprv != null ||
                sec.taprootTreePrivate != null || sec.internalKeyPrivHex != null ||
                sec.cosignerXprvs.isNotEmpty()
        }
        return wallet.canSign
    }

    /**
     * Verifies the password for [action] and (for encrypted wallets) unlocks the
     * secrets. Returns an error string, or null when authorized.
     */
    fun authorize(wallet: WalletData, action: ProtectedAction, password: String): String? {
        if (wallet.encrypted) {
            val err = unlockWallet(wallet.id, password)
            if (err != null) return err
            if (wallet.passwordHash != null && wallet.protectedActions.contains(action.name)) {
                if (!verifyWalletPassword(wallet.id, password)) return "Wrong password"
            }
            return null
        }
        if (wallet.passwordHash != null && wallet.protectedActions.contains(action.name)) {
            return if (verifyWalletPassword(wallet.id, password)) null else "Wrong password"
        }
        return null
    }

    /** The recovery phrase, if present and unlocked (null while encrypted+locked). */
    @Synchronized
    fun mnemonicFor(wallet: WalletData): String? = materialize(wallet).mnemonic

    /** BIP-32 master private key (xprv at path m) when the seed phrase is on this device. */
    @Synchronized
    fun masterXprvFor(wallet: WalletData): String? {
        val w = materialize(wallet)
        val phrase = w.mnemonic ?: return null
        return runCatching {
            ExtendedKey.fromSeed(Bip39.toSeed(Bip39.normalizeAndSplit(phrase), w.passphrase ?: ""))
                .serializeXprv(w.network.xprvVersion)
        }.getOrNull()
    }

    /** Account-level private key (SLIP-132 xprv) for single-sig wallets this device can spend. */
    @Synchronized
    fun accountXprvFor(wallet: WalletData): String? {
        if (wallet.kind == WalletKind.MULTISIG || wallet.kind == WalletKind.WATCH_ONLY) return null
        return runCatching {
            val acct = Accounts.fromWallet(materialize(wallet)) as? SingleSigAccount ?: return null
            if (acct.accountKey.isPrivate) {
                acct.accountKey.serializeXprv(wallet.scriptType.xprvVersion(wallet.network))
            } else {
                null
            }
        }.getOrNull()
    }

    /** Local cosigner account keys of a multisig wallet: label -> xprv (m/48'/…/2'). */
    @Synchronized
    fun localCosignerKeys(wallet: WalletData): List<Pair<String, String>> =
        materialize(wallet).cosigners
            .mapIndexedNotNull { i, c -> c.xprv?.let { (c.label.ifBlank { "Cosigner ${i + 1}" }) to it } }

    // ---------------------------------------------------------------- FROST bridge

    /**
     * Builds a FROST signing request for a taproot PSBT input this wallet
     * cannot sign alone (a collaborative-key wallet). The returned text goes
     * to the threshold signers (e.g. Taproot Studio).
     */
    fun frostSigningRequest(
        psbtText: String,
        inputIndex: Int,
        signers: List<Int>,
        label: String,
    ): String {
        val psbt = com.bitcoinwallet.core.psbt.Psbt.parseText(psbtText)
        val request = com.bitcoinwallet.core.crypto.FrostCodec.signRequestFromPsbt(
            psbt, inputIndex, signers, label,
        )
        return com.bitcoinwallet.core.crypto.FrostCodec.encodeInvitelessRequest(request)
    }

    /**
     * Builds a SCRIPT-PATH FROST signing request: the group key commits inside
     * a leaf script (copy the leaf script + control block from the studio's
     * "Tap tree" inspector). The ceremony signs the leaf's BIP-342 message.
     */
    fun frostScriptPathSigningRequest(
        psbtText: String,
        inputIndex: Int,
        leafScriptHex: String,
        controlBlockHex: String,
        signers: List<Int>,
        label: String,
    ): String {
        val psbt = com.bitcoinwallet.core.psbt.Psbt.parseText(psbtText)
        val script = com.bitcoinwallet.core.util.Hex.decode(leafScriptHex.trim())
        val control = com.bitcoinwallet.core.util.Hex.decode(controlBlockHex.trim())
        val groupKey = com.bitcoinwallet.core.taproot.Tapscript.groupKeyOf(script)
            ?: throw IllegalArgumentException(
                "The leaf script does not commit a single group key (expected <key> CHECKSIG)",
            )
        val request = com.bitcoinwallet.core.crypto.FrostCodec.scriptPathSignRequestFromPsbt(
            psbt, inputIndex, script, groupKey, signers, label,
        )
        return com.bitcoinwallet.core.crypto.FrostCodec.encodeInvitelessRequest(request)
    }

    /** Applies a script-path FROST signature: witness = [sig, script, control]. */
    fun frostScriptPathApplySignature(
        psbtText: String,
        inputIndex: Int,
        signatureText: String,
        leafScriptHex: String,
        controlBlockHex: String,
    ): String {
        val psbt = com.bitcoinwallet.core.psbt.Psbt.parseText(psbtText)
        val sig = com.bitcoinwallet.core.crypto.FrostCodec.decodeSignature(signatureText)
        com.bitcoinwallet.core.crypto.FrostCodec.applyScriptPathSignature(
            psbt, inputIndex, sig,
            com.bitcoinwallet.core.util.Hex.decode(leafScriptHex.trim()),
            com.bitcoinwallet.core.util.Hex.decode(controlBlockHex.trim()),
        )
        return psbt.toBase64()
    }

    /** Applies a FROST aggregate signature to a PSBT input and finalizes it. */
    fun frostApplySignature(psbtText: String, inputIndex: Int, signatureText: String): String {
        val psbt = com.bitcoinwallet.core.psbt.Psbt.parseText(psbtText)
        val sig = com.bitcoinwallet.core.crypto.FrostCodec.decodeSignature(signatureText)
        com.bitcoinwallet.core.crypto.FrostCodec.applySignature(psbt, inputIndex, sig)
        return psbt.toBase64()
    }

    /**
     * Descriptor with private keys substituted for every key held on this device.
     * Null when this device holds no private key for the wallet.
     */
    @Synchronized
    fun privateDescriptorFor(wallet: WalletData): String? {
        if (!canSignNow(wallet)) return null
        return runCatching {
            when (wallet.kind) {
                WalletKind.MULTISIG ->
                    (Accounts.fromWallet(materialize(wallet)) as MultisigAccount).descriptor(includePrivate = true)
                else -> {
                    val mw = materialize(wallet)
                    val acct = Accounts.fromWallet(mw)
                    // Wallets whose private keys live in the TREE or the internal
                    // key itself (fixed key — FROST/NUMS/ring — with private
                    // tokens): rebuild tr(KEY,TREE) privately, with a checksum.
                    if (mw.taprootTreePrivate != null || mw.internalKeyPrivHex != null) {
                        val tree = if (mw.taprootTreePrivate.isNullOrBlank() && mw.taprootTree.isBlank()) null
                        else com.bitcoinwallet.core.taproot.TrDescriptors
                            .parseTreeFragment(mw.taprootTreePrivate ?: mw.taprootTree)
                        when (acct) {
                            is com.bitcoinwallet.core.wallet.FixedKeyAccount -> {
                                val xonly = com.bitcoinwallet.core.crypto.Taproot.xonly(acct.internalKey33)
                                // private internal key exports as WIF; otherwise hex
                                val token = acct.internalKeyPriv?.let {
                                    Wif.encode(it, wallet.network)
                                } ?: Hex.encode(xonly)
                                com.bitcoinwallet.core.taproot.TrDescriptors.encode(
                                    com.bitcoinwallet.core.taproot.TrPolicy(
                                        com.bitcoinwallet.core.taproot.TrKeyExpr(token, xonly, null), tree,
                                    ),
                                )
                            }
                            is SingleSigAccount -> {
                                val xprv = mw.accountXprv
                                    ?: return Descriptors.forSingleSig(acct, includePrivate = true)
                                val token = xprv + "/0/*"
                                val xonly = com.bitcoinwallet.core.taproot.TrDescriptors.parse("tr($token)").internalKey.xonlyKey
                                com.bitcoinwallet.core.taproot.TrDescriptors.encode(
                                    com.bitcoinwallet.core.taproot.TrPolicy(
                                        com.bitcoinwallet.core.taproot.TrKeyExpr(token, xonly, null), tree,
                                    ),
                                )
                            }
                            else -> Descriptors.forSingleSig(acct as SingleSigAccount, includePrivate = true)
                        }
                    } else {
                        val acct2 = acct as? SingleSigAccount ?: return null
                        Descriptors.forSingleSig(acct2, includePrivate = true)
                    }
                }
            }
        }.getOrNull()
    }

    /** Sets, changes or removes the wallet password; optionally encrypts the file. */
    @Synchronized
    fun setWalletPassword(
        id: String,
        currentPassword: String?,
        newPassword: String?,
        encrypt: Boolean,
        actions: List<ProtectedAction>,
    ): String? {
        val w = repo.byId(id) ?: return "Wallet not found"
        if (w.passwordHash != null) {
            if (currentPassword == null || !verifyWalletPassword(id, currentPassword)) {
                return "Current password is wrong"
            }
        }
        val source = materialize(w) // plaintext secrets (needs unlock when encrypted)
        val unlocked = !w.encrypted || _unlockedWallets.value.contains(id)

        if (newPassword == null) {
            // Remove the password only when the caller explicitly requests it.
            if (w.encrypted && !unlocked) return "Unlock the wallet first"
            repo.update(
                w.copy(
                    passwordSalt = null,
                    passwordHash = null,
                    protectedActions = emptyList(),
                    encrypted = false,
                    mnemonic = source.mnemonic,
                    passphrase = source.passphrase,
                    accountXprv = source.accountXprv,
                    taprootTreePrivate = source.taprootTreePrivate,
                    internalKeyPrivHex = source.internalKeyPrivHex,
                    encMnemonic = null,
                    encPassphrase = null,
                    encAccountXprv = null,
                    encTaprootTreePrivate = null,
                    encInternalKeyPriv = null,
                    cosigners = w.cosigners.mapIndexed { i, c ->
                        c.copy(xprv = source.cosigners.getOrNull(i)?.xprv, encXprv = null)
                    },
                ),
            )
            walletSecrets.remove(id)
            _unlockedWallets.update { it - id }
            return null
        }

        // The UI uses an empty new-password field to mean "keep the current
        // password". Removing it is a separate, explicit null request.
        val keepExistingPassword = newPassword.isBlank()
        if (keepExistingPassword && w.passwordHash == null) {
            return "Enter a new password"
        }
        val password = if (keepExistingPassword) currentPassword!! else newPassword
        if (password.length < 4) return "Password must be at least 4 characters"
        val salt = if (keepExistingPassword) {
            w.passwordSalt ?: return "This wallet has no password salt"
        } else {
            WalletCrypto.newSaltB64()
        }
        // Re-derive the current password into the newest format even when the
        // user keeps the same password. The session also reuses one Argon2 key
        // across all secret fields rather than running Argon2 once per field.
        val crypto = WalletCrypto.newSession(password, salt)
        try {
            val hash = crypto.hashPassword()
            if (encrypt) {
                if (!unlocked) return "Unlock the wallet first (enter its current password)"
                fun enc(value: String?): String? = value?.let { crypto.encrypt(it) }
                repo.update(
                    w.copy(
                        passwordSalt = salt,
                        passwordHash = hash,
                        protectedActions = actions.map { it.name },
                        encrypted = true,
                        mnemonic = null,
                        passphrase = null,
                        accountXprv = null,
                        taprootTreePrivate = null,
                        internalKeyPrivHex = null,
                        encMnemonic = enc(source.mnemonic),
                        encPassphrase = enc(source.passphrase),
                        encAccountXprv = enc(source.accountXprv),
                        encTaprootTreePrivate = enc(source.taprootTreePrivate),
                        encInternalKeyPriv = enc(source.internalKeyPrivHex),
                        cosigners = w.cosigners.mapIndexed { i, cosigner ->
                            cosigner.copy(xprv = null, encXprv = enc(source.cosigners.getOrNull(i)?.xprv))
                        },
                    ),
                )
                // Stay unlocked for this session.
                walletSecrets[id] = WalletSecrets(
                    source.mnemonic,
                    source.passphrase,
                    source.accountXprv,
                    w.cosigners.mapIndexedNotNull { i, cosigner ->
                        source.cosigners.getOrNull(i)?.xprv?.let { i to it }
                    }.toMap(),
                    source.taprootTreePrivate,
                    source.internalKeyPrivHex,
                )
                _unlockedWallets.update { it + id }
            } else {
                // Switching an encrypted wallet to password-only mode requires
                // decrypted secrets. Never clear ciphertext while the wallet is locked.
                if (w.encrypted && !unlocked) {
                    return "Unlock the wallet first (enter its current password)"
                }
                repo.update(
                    w.copy(
                        passwordSalt = salt,
                        passwordHash = hash,
                        protectedActions = actions.map { it.name },
                        encrypted = false,
                        encMnemonic = null,
                        encPassphrase = null,
                        encAccountXprv = null,
                        encTaprootTreePrivate = null,
                        encInternalKeyPriv = null,
                        // if it was encrypted before, write the plaintext back
                        mnemonic = if (w.encrypted) source.mnemonic else w.mnemonic,
                        passphrase = if (w.encrypted) source.passphrase else w.passphrase,
                        accountXprv = if (w.encrypted) source.accountXprv else w.accountXprv,
                        taprootTreePrivate = if (w.encrypted) source.taprootTreePrivate else w.taprootTreePrivate,
                        internalKeyPrivHex = if (w.encrypted) source.internalKeyPrivHex else w.internalKeyPrivHex,
                        cosigners = if (w.encrypted) {
                            w.cosigners.mapIndexed { i, cosigner ->
                                cosigner.copy(xprv = source.cosigners.getOrNull(i)?.xprv, encXprv = null)
                            }
                        } else {
                            w.cosigners.map { cosigner -> cosigner.copy(encXprv = null) }
                        },
                    ),
                )
                // The wallet is no longer encrypted; discard any cached plaintext
                // session copy so it is not retained unnecessarily in memory.
                walletSecrets.remove(id)
                _unlockedWallets.update { it - id }
            }
        } finally {
            crypto.close()
        }
        return null
    }

    // ================================================================ connection settings

    data class ConnTestUi(val busy: Boolean = false, val message: String? = null, val ok: Boolean = false)

    private val _connTest = MutableStateFlow(ConnTestUi())
    val connTest: StateFlow<ConnTestUi> = _connTest.asStateFlow()

    fun updateConnection(id: String, config: ConnectionConfig) {
        val w = repo.byId(id) ?: return
        repo.update(w.copy(connection = config))
        refreshWallet(id)
    }

    /** Probes a server configuration so the user sees it works before saving. */
    fun testConnection(network: NetworkType, config: ConnectionConfig) {
        if (config.mode == ConnectionMode.OFFLINE) {
            _connTest.value = ConnTestUi(false, "Offline mode makes no connection — that is the point.", true)
            return
        }
        _connTest.value = ConnTestUi(busy = true)
        viewModelScope.launch {
            try {
                val api = when (config.mode) {
                    ConnectionMode.ELECTRUM ->
                        ElectrumApi(network, config.electrumHost, config.electrumPort, config.electrumTls)
                    else -> EsploraApi(network, config.esploraUrl.ifBlank { null })
                }
                val t0 = System.currentTimeMillis()
                val message = if (api is ElectrumApi) {
                    "Connected: ${api.ping()}"
                } else {
                    api.feeEstimates()
                    "Connected to Esplora server"
                } + " (${System.currentTimeMillis() - t0} ms)"
                _connTest.value = ConnTestUi(false, message, true)
            } catch (e: Exception) {
                _connTest.value = ConnTestUi(false, friendly(e), false)
            }
        }
    }

    // ================================================================ app lock

    data class AppLockUi(
        val type: String = "none", // none | pin | password
        val locked: Boolean = false,
        val lockOnBackground: Boolean = true,
    ) {
        val enabled: Boolean get() = type != "none"
    }

    private val _appLock = MutableStateFlow(
        AppLockUi(
            type = prefs.getString("applock_type", "none") ?: "none",
            locked = false,
            lockOnBackground = prefs.getBoolean("applock_bg", true),
        ),
    )

    init {
        // Start locked whenever a lock is configured.
        _appLock.value = _appLock.value.copy(locked = _appLock.value.enabled)
    }

    val appLock: StateFlow<AppLockUi> = _appLock.asStateFlow()

    /** Sets or replaces the app lock. Returns an error string or null. */
    @Synchronized
    fun setAppLock(type: String, secret: String): String? {
        if (type != "pin" && type != "password") return "Unknown lock type"
        if (type == "pin" && !secret.all { it.isDigit() }) return "A PIN contains digits only"
        if (type == "pin" && secret.length < 6) return "A PIN must be at least 6 digits"
        if (type == "password" && secret.length < 8) return "A password must be at least 8 characters"
        val salt = WalletCrypto.newSaltB64()
        val saved = prefs.edit()
            .putString("applock_type", type)
            .putString("applock_salt", salt)
            .putString("applock_hash", WalletCrypto.hashPassword(secret, salt))
            .remove("applock_failed_attempts")
            .remove("applock_locked_until")
            .commit()
        if (!saved) return "Could not save app-lock settings"
        _appLock.value = _appLock.value.copy(type = type, locked = false)
        return null
    }

    fun appLockRetryAfterMs(): Long = AppLockRateLimit.remainingMs(
        System.currentTimeMillis(),
        prefs.getLong("applock_locked_until", 0L),
    )

    @Synchronized
    fun unlockApp(secret: String): Boolean {
        val now = System.currentTimeMillis()
        if (appLockRetryAfterMs() > 0L) return false
        val salt = prefs.getString("applock_salt", null) ?: return false
        val hash = prefs.getString("applock_hash", null) ?: return false
        if (!WalletCrypto.verifyPassword(secret, salt, hash)) {
            val failures = (prefs.getInt("applock_failed_attempts", 0) + 1).coerceAtMost(1000)
            val duration = AppLockRateLimit.lockoutDurationMs(failures)
            val editor = prefs.edit().putInt("applock_failed_attempts", failures)
            if (duration > 0L) {
                editor.putLong("applock_locked_until", now + duration)
            } else {
                editor.remove("applock_locked_until")
            }
            // Failed persistence must never turn a failed password into success.
            editor.commit()
            return false
        }

        // Upgrade legacy app-lock verifiers after successful authentication.
        // Do not unlock if the stronger verifier or limiter reset cannot persist.
        val editor = prefs.edit()
        if (WalletCrypto.needsUpgrade(hash)) {
            editor.putString("applock_hash", WalletCrypto.hashPassword(secret, salt))
        }
        if (!editor.remove("applock_failed_attempts").remove("applock_locked_until").commit()) {
            return false
        }
        _appLock.value = _appLock.value.copy(locked = false)
        return true
    }

    @Synchronized
    fun disableAppLock(currentSecret: String?): Boolean {
        val salt = prefs.getString("applock_salt", null)
        val hash = prefs.getString("applock_hash", null)
        if (salt == null || hash == null || currentSecret == null ||
            appLockRetryAfterMs() > 0L || !WalletCrypto.verifyPassword(currentSecret, salt, hash)
        ) {
            return false
        }
        if (!prefs.edit()
                .remove("applock_type").remove("applock_salt").remove("applock_hash")
                .remove("applock_failed_attempts").remove("applock_locked_until")
                .commit()
        ) return false
        _appLock.value = AppLockUi(type = "none", locked = false, lockOnBackground = true)
        return true
    }

    fun setLockOnBackground(enabled: Boolean) {
        prefs.edit().putBoolean("applock_bg", enabled).apply()
        _appLock.value = _appLock.value.copy(lockOnBackground = enabled)
    }

    @Synchronized
    fun lockAppIfEnabled() {
        if (_appLock.value.enabled) {
            _appLock.value = _appLock.value.copy(locked = true)
            lockAllWallets()
        }
    }

    // ================================================================ sync

    fun refreshWallet(id: String) {
        val wallet = repo.byId(id) ?: return
        if (wallet.connection.mode == ConnectionMode.OFFLINE) {
            // Offline wallets never touch the network: show the last synced state.
            serveWalletFromCache(id, wallet, offlineNote = "Offline wallet — showing the last synced state.")
            return
        }
        if (_walletStates.value[id]?.syncing == true) return
        _walletStates.update { it + (id to (it[id] ?: WalletUiState()).copy(syncing = true, error = null)) }
        viewModelScope.launch {
            try {
                val account = Accounts.fromWallet(wallet)
                // Given-out addresses are checked directly (one lookup each) —
                // never by widening the gap scan, so watching a far-out address
                // does not make every sync sweep hundreds of addresses.
                val result = ScanService(apiFor(wallet)).scan(wallet, account, givenOutTargets(id))
                repo.update(
                    wallet.copy(
                        lastUsedReceive = result.lastUsedReceive,
                        lastUsedChange = result.lastUsedChange,
                    ),
                )
                // Refresh the tracked-address list from the scan results.
                val scanned = (result.receiveAddresses + result.changeAddresses)
                    .associateBy { it.chain to it.index }
                var entriesChanged = false
                val updatedEntries = _givenOut.value.map { e ->
                    if (e.walletId == id) {
                        val s = scanned[e.chain to e.index]
                        if (s != null && (s.txCount != e.txCount || s.balanceSats != e.balanceSats)) {
                            entriesChanged = true
                            e.copy(txCount = s.txCount, balanceSats = s.balanceSats)
                        } else {
                            e
                        }
                    } else {
                        e
                    }
                }
                if (entriesChanged) {
                    _givenOut.value = updatedEntries
                    persistGivenOut(updatedEntries)
                }
                // Keep transactions the explorer no longer lists (e.g. replaced
                // by fee) visible in history: merge our own broadcast records in.
                val explorerIds = result.history.map { it.txid }.toHashSet()
                val localRows = _broadcastRecords.value
                    .filter { it.walletId == id && it.txid !in explorerIds }
                    .map {
                        HistoryRow(
                            txid = it.txid,
                            amountSats = 0L,
                            feeSats = it.feeSats,
                            timestamp = it.timestamp / 1000,
                            confirmed = false,
                            blockHeight = null,
                        )
                    }
                val finalHistory = result.history + localRows
                // User-deleted transactions stay hidden; the cache keeps them so
                // "restore hidden" works offline too.
                val visibleHistory = finalHistory.filter { it.txid !in wallet.hiddenTxids }
                val now = System.currentTimeMillis()
                _walletStates.update {
                    it + (id to WalletUiState(
                        syncing = false,
                        balanceSats = result.balanceSats,
                        history = visibleHistory,
                        lastSyncMs = now,
                    ))
                }
                // Refresh the UTXO list too (coin control stays current) and
                // persist everything for offline use.
                val freshUtxos = runCatching {
                    sendService(wallet.network).gatherDetailedUtxos(wallet, account, givenOutTargets(id))
                }.getOrNull()
                if (freshUtxos != null) {
                    _utxoStates.update {
                        it + (id to UtxoListState(
                            loading = false,
                            utxos = freshUtxos.map { d -> toUtxoUi(d, wallet.frozenUtxos.toSet()) },
                        ))
                    }
                }
                updateStateCache(id) { c ->
                    c.copy(
                        balanceSats = result.balanceSats,
                        lastSyncMs = now,
                        history = finalHistory.map { it.toCached() },
                        utxos = freshUtxos?.map { d ->
                            CachedUtxo(d.txid, d.vout, d.valueSats, d.chain, d.index, d.address, d.confirmed, d.blockHeight, d.blockTime)
                        } ?: c.utxos,
                    )
                }
            } catch (e: Exception) {
                // Offline (or explorer down): fall back to the last synced state
                // instead of blanking the wallet out.
                serveWalletFromCache(id, wallet, offlineNote = null, error = friendly(e))
            }
        }
    }

    /** Shows the cached balance/history (used for offline wallets and network failures). */
    private fun serveWalletFromCache(id: String, wallet: WalletData, offlineNote: String?, error: String? = null) {
        val c = _stateCache.value[id]
        if (c != null && (c.history.isNotEmpty() || c.balanceSats > 0)) {
            _walletStates.update {
                it + (id to (it[id] ?: WalletUiState()).copy(
                    syncing = false,
                    error = offlineNote,
                    offline = true,
                    balanceSats = c.balanceSats,
                    history = c.history.map { h -> h.toRow() }
                        .filter { h -> h.txid !in wallet.hiddenTxids },
                    lastSyncMs = c.lastSyncMs.takeIf { it > 0 } ?: it[id]?.lastSyncMs,
                ))
            }
        } else {
            val message = when {
                offlineNote != null && wallet.connection.mode == ConnectionMode.OFFLINE ->
                    "Offline wallet — nothing has been synced yet. Connect it to a server " +
                        "(⋮ → Server connection) to fetch balances and history."
                offlineNote != null -> offlineNote
                else -> error ?: "No synced data yet."
            }
            _walletStates.update {
                it + (id to (it[id] ?: WalletUiState()).copy(
                    syncing = false,
                    error = message,
                ))
            }
        }
    }

    fun refreshAll() {
        for (w in repo.wallets.value) refreshWallet(w.id)
    }

    // ================================================================ fees & price

    fun loadFees(network: NetworkType) {
        if (_fees.value[network]?.loading == true) return
        _fees.update { it + (network to (it[network] ?: FeesUi()).copy(loading = true, error = null)) }
        viewModelScope.launch {
            try {
                val f: FeeEstimates = api(network).feeEstimates()
                _fees.update {
                    it + (network to FeesUi(
                        fastest = f.fastestFee,
                        halfHour = f.halfHourFee,
                        hour = f.hourFee,
                        economy = f.economyFee,
                        loading = false,
                    ))
                }
            } catch (e: Exception) {
                _fees.update {
                    it + (network to (it[network] ?: FeesUi()).copy(loading = false, error = e.message))
                }
            }
        }
    }

    fun loadPrice() {
        if (_btcPrice.value != null) return
        viewModelScope.launch {
            try {
                val p = api(NetworkType.MAINNET).prices()[_fiatCurrency.value]
                if (p != null) _btcPrice.value = p
            } catch (e: Exception) {
                // nice-to-have only
            }
        }
    }

    fun setFiatCurrency(code: String) {
        prefs.edit().putString("fiat", code).apply()
        _fiatCurrency.value = code
        _btcPrice.value = null
        loadPrice()
    }

    fun setDefaultNetwork(network: NetworkType) {
        prefs.edit().putString("defaultNetwork", network.name).apply()
        _defaultNetwork.value = network
    }

    // ================================================================ UTXOs & freezing

    /**
     * Fills the UTXO list from the last synced cache — no network call. Used in
     * manual-sync mode so the send screen shows known UTXOs instantly; the
     * refresh button (or switching to automatic) brings fresh data.
     */
    fun serveUtxosFromCache(walletId: String) {
        val wallet = repo.byId(walletId) ?: return
        if (_utxoStates.value[walletId]?.utxos?.isNotEmpty() == true) return
        val cached = _stateCache.value[walletId]?.utxos ?: emptyList()
        if (cached.isEmpty()) return
        val frozen = wallet.frozenUtxos.toSet()
        _utxoStates.update {
            it + (walletId to UtxoListState(
                loading = false,
                utxos = cached.map { c ->
                    UtxoUi(
                        txid = c.txid,
                        vout = c.vout,
                        valueSats = c.valueSats,
                        address = c.address,
                        confirmed = c.confirmed,
                        blockHeight = c.blockHeight,
                        blockTime = c.blockTime,
                        frozen = "${c.txid}:${c.vout}" in frozen,
                        chain = c.chain,
                        index = c.index,
                    )
                },
                offline = true,
            ))
        }
    }

    fun loadUtxos(walletId: String) {
        val wallet = repo.byId(walletId) ?: return
        if (_utxoStates.value[walletId]?.loading == true) return
        _utxoStates.update { it + (walletId to UtxoListState(loading = true)) }
        val frozen = wallet.frozenUtxos.toSet()
        viewModelScope.launch {
            try {
                val account = Accounts.fromWallet(wallet)
                val details = sendService(wallet.network).gatherDetailedUtxos(wallet, account, givenOutTargets(walletId))
                _utxoStates.update {
                    it + (walletId to UtxoListState(
                        loading = false,
                        utxos = details.map { d -> toUtxoUi(d, frozen) },
                    ))
                }
                updateStateCache(walletId) { c ->
                    c.copy(utxos = details.map { d ->
                        CachedUtxo(d.txid, d.vout, d.valueSats, d.chain, d.index, d.address, d.confirmed, d.blockHeight, d.blockTime)
                    })
                }
            } catch (e: Exception) {
                val cached = _stateCache.value[walletId]?.utxos ?: emptyList()
                if (cached.isNotEmpty()) {
                    _utxoStates.update {
                        it + (walletId to UtxoListState(
                            loading = false,
                            offline = true,
                            utxos = cached.map { d ->
                                UtxoUi(
                                    d.txid, d.vout, d.valueSats, d.address, d.confirmed,
                                    d.blockHeight, d.blockTime,
                                    frozen = "${d.txid}:${d.vout}" in frozen,
                                    chain = d.chain,
                                    index = d.index,
                                )
                            },
                        ))
                    }
                } else {
                    _utxoStates.update {
                        it + (walletId to UtxoListState(loading = false, error = e.message ?: e.toString()))
                    }
                }
            }
        }
    }

    /**
     * Hides (user-deletes) a transaction from this wallet's history on this
     * device. The transaction itself stays on the blockchain and the balance is
     * unaffected — only the history list is edited.
     */
    fun hideTransaction(walletId: String, txid: String) {
        val w = repo.byId(walletId) ?: return
        if (txid in w.hiddenTxids) return
        repo.update(w.copy(hiddenTxids = (w.hiddenTxids + txid).distinct().sorted()))
        _walletStates.update { state ->
            val s = state[walletId] ?: return@update state
            state + (walletId to s.copy(history = s.history.filter { it.txid != txid }))
        }
    }

    /**
     * Clears this wallet's history list on this device: every currently listed
     * transaction is hidden at once. Balance and UTXOs are untouched and new
     * transactions still appear — and "Restore hidden" brings everything back.
     */
    fun clearHistory(walletId: String) {
        val w = repo.byId(walletId) ?: return
        val current = _walletStates.value[walletId]?.history?.map { it.txid }?.toSet() ?: emptySet()
        if (current.isEmpty()) return
        repo.update(w.copy(hiddenTxids = (w.hiddenTxids + current).distinct().sorted()))
        _walletStates.update { state ->
            val s = state[walletId] ?: return@update state
            state + (walletId to s.copy(history = emptyList()))
        }
    }

    /**
     * The wallet's hidden transactions with details from the offline cache:
     * (txid, cached row?) pairs, newest first. Rows missing from the cache
     * (hidden before the last sync) still appear with their txid only.
     */
    fun hiddenTxRows(walletId: String): List<Pair<String, CachedHistoryRow?>> {
        val w = repo.byId(walletId) ?: return emptyList()
        if (w.hiddenTxids.isEmpty()) return emptyList()
        val cached = _stateCache.value[walletId]?.history?.associateBy { it.txid } ?: emptyMap()
        return w.hiddenTxids
            .sortedByDescending { cached[it]?.timestamp ?: 0L }
            .map { id -> id to cached[id] }
    }

    /** Restores only the chosen hidden transactions; the rest stay hidden. */
    fun restoreTransactions(walletId: String, txids: Collection<String>) {
        val w = repo.byId(walletId) ?: return
        if (txids.isEmpty()) return
        val remaining = w.hiddenTxids.toSet() - txids.toSet()
        if (remaining.size == w.hiddenTxids.size) return
        repo.update(w.copy(hiddenTxids = remaining.sorted()))
        val c = _stateCache.value[walletId]
        if (c != null && c.history.isNotEmpty()) {
            _walletStates.update { state ->
                val s = state[walletId] ?: return@update state
                state + (walletId to s.copy(history = c.history.map { it.toRow() }.filter { it.txid !in remaining }))
            }
        } else {
            refreshWallet(walletId)
        }
    }

    /** Restores every hidden transaction of a wallet to the history list. */
    fun unhideAllTransactions(walletId: String) {
        val w = repo.byId(walletId) ?: return
        if (w.hiddenTxids.isEmpty()) return
        repo.update(w.copy(hiddenTxids = emptyList()))
        // Rebuild from the offline cache (which kept all rows); a live sync will
        // refresh from the explorer anyway.
        val c = _stateCache.value[walletId]
        if (c != null && c.history.isNotEmpty()) {
            _walletStates.update { state ->
                val s = state[walletId] ?: return@update state
                state + (walletId to s.copy(history = c.history.map { h -> h.toRow() }))
            }
        } else {
            refreshWallet(walletId)
        }
    }

    fun toggleFreeze(walletId: String, txid: String, vout: Long) {
        val w = repo.byId(walletId) ?: return
        val id = "$txid:$vout"
        val frozen = w.frozenUtxos.toMutableSet()
        if (id in frozen) frozen.remove(id) else frozen.add(id)
        repo.update(w.copy(frozenUtxos = frozen.sorted()))
        _utxoStates.update { state ->
            val s = state[walletId] ?: return@update state
            state + (walletId to s.copy(
                utxos = s.utxos.map {
                    if (it.txid == txid && it.vout == vout) it.copy(frozen = !it.frozen) else it
                },
            ))
        }
    }

    // ================================================================ send

    /**
     * The wallet's UTXO set exactly as last synced — the same set the send UI
     * shows and coin control selects from — so building from it is a purely
     * local, instant operation. Null when no cached UTXOs exist yet.
     */
    private fun cachedUtxos(walletId: String): UtxoSet? {
        _stateCache.value[walletId]?.utxos?.takeIf { it.isNotEmpty() }?.let { cached ->
            val spendables = cached.map { Spendable(it.txid, it.vout, it.valueSats, it.chain, it.index, it.confirmed) }
            return UtxoSet(
                spendables = spendables,
                confirmedSats = spendables.filter { it.confirmed }.sumOf { it.valueSats },
                totalSats = spendables.sumOf { it.valueSats },
            )
        }
        _utxoStates.value[walletId]?.utxos?.takeIf { it.isNotEmpty() }?.let { cached ->
            val spendables = cached.map { Spendable(it.txid, it.vout, it.valueSats, it.chain, it.index, it.confirmed) }
            return UtxoSet(
                spendables = spendables,
                confirmedSats = spendables.filter { it.confirmed }.sumOf { it.valueSats },
                totalSats = spendables.sumOf { it.valueSats },
            )
        }
        return null
    }

    fun buildTransaction(
        walletId: String,
        outputs: List<OutSpec>,
        changeAddress: String? = null,
        feeRateSatVb: Long,
        feeSats: Long? = null,
        rbf: Boolean,
        locktime: Long,
        selectedUtxoIds: List<String>,
        version: Long = 2,
        relativeLocktimeBlocks: Int = 0,
        relativeLocktime512s: Int = 0,
        spendLeafIndex: Int? = null,
        preimageHex: String? = null,
    ) {
        val wallet = repo.byId(walletId) ?: return
        _sendStates.update {
            it + (walletId to SendState(
                busy = true, error = null,
                spendLeafIndex = spendLeafIndex, preimageHex = preimageHex,
            ))
        }
        viewModelScope.launch {
            try {
                val account = Accounts.fromWallet(wallet)
                // Build from the cached UTXO set — the same set the UI shows and
                // coin control selects from — so building is a local, instant
                // operation (this used to re-scan every address over the network,
                // which took ~10 seconds). A live gather only happens when nothing
                // is cached yet, or a user-picked UTXO is missing from the cache.
                // A background refresh afterwards keeps the cache warm.
                val cachedSet = cachedUtxos(walletId)
                val selectionMissing = cachedSet != null && selectedUtxoIds.isNotEmpty() &&
                    selectedUtxoIds.any { id ->
                        cachedSet.spendables.none { "${it.txid}:${it.vout}" == id }
                    }
                val utxos = if (cachedSet != null && !selectionMissing) {
                    refreshWallet(walletId)
                    cachedSet
                } else {
                    sendServiceFor(wallet).gatherUtxos(wallet, account, givenOutTargets(walletId))
                }
                val usable = if (selectedUtxoIds.isNotEmpty()) {
                    val sel = selectedUtxoIds.toSet()
                    utxos.copy(spendables = utxos.spendables.filter { "${it.txid}:${it.vout}" in sel })
                } else {
                    val frozen = wallet.frozenUtxos.toSet()
                    utxos.copy(spendables = utxos.spendables.filter { "${it.txid}:${it.vout}" !in frozen })
                }
                val spec = BuildSpec(
                    outputs = outputs,
                    changeAddress = changeAddress,
                    feeRateSatVb = feeRateSatVb,
                    feeSats = feeSats,
                    selectedUtxoIds = selectedUtxoIds,
                    rbf = rbf,
                    locktime = locktime,
                    version = version,
                    relativeLocktimeBlocks = relativeLocktimeBlocks,
                    relativeLocktime512s = relativeLocktime512s,
                    frozenUtxoIds = wallet.frozenUtxos.toSet(),
                    signLocally = false, // review first — signing happens on the user's confirmation
                    spendLeafIndex = spendLeafIndex,
                )
                buildAndStore(walletId, wallet, account, usable, spec)
            } catch (e: Exception) {
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(
                        busy = false,
                        phase = SendPhase.INPUT,
                        error = friendly(e),
                    ))
                }
            }
        }
    }

    /** Builds a transaction from an explicit input set (used by RBF bump). Returns the fee. */
    private suspend fun buildAndStore(
        walletId: String,
        wallet: WalletData,
        account: Account,
        usable: UtxoSet,
        spec: BuildSpec,
    ): Long {
        val result = TxBuilder.build(account, wallet, usable, spec)

        val byOutpoint = usable.spendables.associateBy { "${it.txid}:${it.vout}" }
        val baseTx = when (result) {
            is SendBuildResult.ReadyToBroadcast -> result.tx
            is SendBuildResult.RequiresSignatures -> result.psbt.unsignedTx!!
        }
        val inputs = baseTx.inputs.map { i ->
            val txidHex = Hex.encode(Bytes.reversed(i.prevTxid))
            val s = byOutpoint["$txidHex:${i.prevIndex}"]
            ReviewInput(
                txid = txidHex,
                vout = i.prevIndex,
                valueSats = s?.valueSats ?: 0,
                address = s?.let { account.address(it.chain, it.index) } ?: "?",
                confirmed = s?.confirmed ?: true,
            )
        }
        val changeSpk = account.scriptPubKey(1, wallet.lastUsedChange + 1)
        val outputsReview = baseTx.outputs.map { o ->
            val isChange = o.scriptPubKey.contentEquals(changeSpk)
            val decoded = TxDcd.decodeOutput(o.value, o.scriptPubKey, wallet.network)
            ReviewOutput(
                address = decoded.address,
                valueSats = o.value,
                isChange = isChange,
                opReturn = decoded.opReturn,
            )
        }
        val (fee, vsize) = when (result) {
            is SendBuildResult.ReadyToBroadcast -> result.feeSats to result.vsize
            is SendBuildResult.RequiresSignatures -> result.feeSats to result.vsizeEstimate
        }
        val balance = _walletStates.value[walletId]?.balanceSats ?: usable.confirmedSats
        val warnings = TxBuilder.warnings(
            feeSats = fee,
            vsize = vsize,
            amountSats = spec.outputs.filterIsInstance<OutSpec.Payment>().sumOf { it.valueSats },
            walletBalanceSats = balance,
            relativeLocktimeBlocks = spec.relativeLocktimeBlocks,
            relativeLocktime512s = spec.relativeLocktime512s,
            inputCount = inputs.size,
            outputCount = outputsReview.size,
            opReturnPresent = spec.outputs.any { it is OutSpec.OpReturnData },
            locktime = spec.locktime,
            rbf = spec.rbf,
        ).toMutableList()
        if (inputs.any { !it.confirmed }) {
            warnings += "This transaction spends an unconfirmed coin: it only " +
                "confirms together with the transaction that created it. If that " +
                "one is replaced or dropped, this send drops with it."
        }
        val review = ReviewData(
            inputs = inputs,
            outputs = outputsReview,
            amountSats = spec.outputs.filterIsInstance<OutSpec.Payment>().sumOf { it.valueSats },
            feeSats = fee,
            feeRateSatVb = spec.feeRateSatVb,
            effectiveRateSatVb = if (vsize > 0) fee.toDouble() / vsize else spec.feeRateSatVb.toDouble(),
            vsize = vsize,
            rbf = spec.rbf,
            locktime = spec.locktime,
            version = baseTx.version,
            relativeLocktime = relLockSummary(spec.relativeLocktimeBlocks, spec.relativeLocktime512s),
            warnings = warnings,
        )

        when (result) {
            is SendBuildResult.ReadyToBroadcast -> _sendStates.update {
                it + (walletId to SendState(
                    phase = SendPhase.CONFIRM,
                    review = review,
                    txHex = result.hex,
                ))
            }

            is SendBuildResult.RequiresSignatures -> _sendStates.update {
                it + (walletId to SendState(
                    // Unsigned build: review first, sign only after the user confirms.
                    phase = SendPhase.CONFIRM,
                    review = review,
                    psbtBase64 = result.psbtBase64,
                    sigsHave = result.signaturesHave,
                    sigsNeed = result.signaturesRequired,
                ))
            }
        }
        return fee
    }

    /**
     * Signs the reviewed, still-unsigned PSBT of the send flow with this wallet's
     * keys. Called from the review screen — nothing is signed before the user
     * has seen the full transaction. Fully signed -> SIGNED phase (broadcast or
     * export); more signatures needed (multisig) -> PSBT collection phase.
     */
    fun signPendingPsbt(walletId: String, sighashOverrides: Map<Int, Int> = emptyMap()) {
        val wallet = repo.byId(walletId) ?: return
        val state = _sendStates.value[walletId] ?: return
        val psbtText = state.psbtBase64 ?: return
        _sendStates.update { it + (walletId to state.copy(busy = true, error = null)) }
        viewModelScope.launch {
            try {
                synchronized(this@MainViewModel) {
                if (!canSignNow(wallet)) {
                    throw IllegalStateException("Unlock this wallet before signing")
                }
                val mw = materialize(wallet)
                val account = Accounts.fromWallet(mw)
                val psbt = Psbt.parseText(psbtText)
                val scan = maxOf(30, wallet.lastUsedReceive + 5, wallet.lastUsedChange + 5)
                // Script-path (tree leaf) spending: resolve the leaf keys this
                // device holds — from the account xprv and/or the imported
                // private tree — and hand them to the signer.
                val hasLeafScripts = psbt.inputs.any { it.tapLeafScripts.isNotEmpty() }
                val leafKeys = if (hasLeafScripts) {
                    TapLeafKeys.resolve(
                        accountXprv = mw.accountXprv,
                        privateTreeFragment = mw.taprootTreePrivate,
                        watchOnlyTreeFragment = mw.taprootTree.ifBlank { null },
                        network = wallet.network,
                    )
                } else emptyList()
                val added = PsbtSigner.sign(psbt, account, scan, sighashOverrides, leafKeys)
                if (added == 0) {
                    // Diagnose WHY nothing was signed — the sighash type is only
                    // one possibility, and never the reason when this device
                    // simply holds none of the keys.
                    throw IllegalStateException(
                        when {
                            hasLeafScripts ->
                                "None of this tree's leaf keys are on this device. Export the " +
                                    "PSBT for a signer that holds them, or re-import the " +
                                    "descriptor with its private keys."
                            account is com.bitcoinwallet.core.wallet.FixedKeyAccount ->
                                "This device holds no key for the key path of this wallet — " +
                                    "the internal key is not here. Send through one of the " +
                                    "tree's conditions instead (Spending path on the Send " +
                                    "screen), or export the PSBT for the key holder."
                            else ->
                                "No signature was added — the chosen sighash type may not be " +
                                    "supported for these inputs (DEFAULT is taproot-only)."
                        },
                    )
                }
                // Preimage for secret-condition leaves, applied to every leaf hash
                val preimages = state.preimageHex?.trim()?.takeIf { it.isNotEmpty() }?.let { hex ->
                    val pre = Hex.decode(hex)
                    psbt.inputs.flatMap { it.tapLeafScripts.keys }.distinct().associateWith { pre }
                } ?: emptyMap()
                var complete = psbt.isComplete()
                var txHex: String? = null
                var txid: String? = null
                if (!complete && hasLeafScripts) {
                    // script-path completion = every input could be finalized
                    complete = psbt.tryFinalizeAll(preimages)
                }
                if (complete) {
                    psbt.tryFinalizeAll(preimages)
                    txHex = Hex.encode(psbt.extract().serialize())
                    txid = Transaction.fromHex(txHex).txid()
                }
                val progress = psbt.signatureProgress()
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(
                        busy = false,
                        phase = if (complete) SendPhase.SIGNED else SendPhase.PSBT,
                        psbtBase64 = psbt.toBase64(),
                        txHex = txHex,
                        txid = txid,
                        sigsHave = progress.first,
                        sigsNeed = progress.second,
                    ))
                }
                }
            } catch (e: Exception) {
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(
                        busy = false,
                        error = friendly(e),
                    ))
                }
            }
        }
    }

    /**
     * Watch-only flow: skip signing and go straight to exporting the unsigned
     * PSBT. Chosen sighash types are stamped into the PSBT so whichever wallet
     * signs it next uses them.
     */
    fun exportUnsignedPsbt(walletId: String, sighashOverrides: Map<Int, Int> = emptyMap()) {
        val state = _sendStates.value[walletId] ?: return
        var psbtText = state.psbtBase64 ?: return
        if (sighashOverrides.isNotEmpty()) {
            try {
                val psbt = Psbt.parseText(psbtText)
                for ((idx, type) in sighashOverrides) {
                    val input = psbt.inputs.getOrNull(idx) ?: continue
                    require(
                        type == Sighash.SIGHASH_DEFAULT_TAPROOT || Sighash.isValidEcdaHashType(type),
                    ) { "Unsupported sighash type 0x" + type.toString(16) }
                    input.sigHashType = type
                }
                psbtText = psbt.toBase64()
                _sendStates.update { it + (walletId to state.copy(psbtBase64 = psbtText, error = null)) }
            } catch (e: Exception) {
                _sendStates.update { it + (walletId to state.copy(error = friendly(e))) }
                return
            }
        }
        _sendStates.update {
            it + (walletId to (it[walletId] ?: SendState()).copy(phase = SendPhase.PSBT))
        }
    }

    /** Moves a built (already signed) transaction into the SIGNED phase without broadcasting. */
    fun markSignedOnly(walletId: String) {
        val state = _sendStates.value[walletId] ?: return
        val hex = state.txHex ?: return
        val txid = try {
            Transaction.fromHex(hex).txid()
        } catch (e: Exception) {
            ""
        }
        _sendStates.update {
            it + (walletId to state.copy(phase = SendPhase.SIGNED, txid = txid))
        }
    }

    fun broadcastDraft(walletId: String) {
        val wallet = repo.byId(walletId) ?: return
        val state = _sendStates.value[walletId] ?: return
        val hex = state.txHex ?: return
        if (state.broadcasting) return
        _sendStates.update { it + (walletId to state.copy(broadcasting = true, error = null)) }
        viewModelScope.launch {
            try {
                val txid = apiFor(wallet).broadcast(hex)
                recordBroadcast(
                    walletId = walletId,
                    rawHex = hex,
                    txid = txid,
                    label = state.sendLabel ?: "Sent",
                    replacesTxid = state.replacesTxid,
                    feeSats = state.review?.feeSats,
                )
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(
                        broadcasting = false,
                        phase = SendPhase.SUCCESS,
                        txid = txid,
                    ))
                }
                refreshWallet(walletId)
            } catch (e: Exception) {
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(
                        broadcasting = false,
                        error = friendly(e),
                    ))
                }
            }
        }
    }

    fun importSignedPsbt(walletId: String, psbtText: String) {
        val wallet = repo.byId(walletId) ?: return
        val state = _sendStates.value[walletId] ?: return
        _sendStates.update { it + (walletId to state.copy(busy = true, error = null)) }
        viewModelScope.launch {
            try {
                val imported = Psbt.parseText(psbtText.trim())
                val result = sendService(wallet.network).mergeSignedPsbt(
                    Psbt.parseText(state.psbtBase64 ?: throw IllegalArgumentException("No PSBT in progress")),
                    imported,
                )
                when (result) {
                    is SendBuildResult.ReadyToBroadcast -> _sendStates.update {
                        it + (walletId to (it[walletId] ?: SendState()).copy(
                            busy = false,
                            phase = SendPhase.SIGNED,
                            txHex = result.hex,
                            psbtBase64 = null,
                            txid = result.txid,
                            review = (it[walletId] ?: SendState()).review?.copy(
                                feeSats = result.feeSats,
                                vsize = result.vsize,
                            ),
                        ))
                    }

                    is SendBuildResult.RequiresSignatures -> _sendStates.update {
                        it + (walletId to (it[walletId] ?: SendState()).copy(
                            busy = false,
                            phase = SendPhase.PSBT,
                            psbtBase64 = result.psbtBase64,
                            sigsHave = result.signaturesHave,
                            sigsNeed = result.signaturesRequired,
                        ))
                    }
                }
            } catch (e: Exception) {
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(busy = false, error = friendly(e)))
                }
            }
        }
    }

    fun resetSend(walletId: String) {
        _sendStates.update { it - walletId }
    }

    private val _maxSpend = MutableStateFlow<Map<String, Long>>(emptyMap())
    val maxSpend: StateFlow<Map<String, Long>> = _maxSpend.asStateFlow()

    fun computeMax(walletId: String, feeRateSatVb: Long) {
        val wallet = repo.byId(walletId) ?: return
        viewModelScope.launch {
            try {
                val account = Accounts.fromWallet(wallet)
                // Instant from the cached UTXO set; a live gather only when this
                // wallet has never been synced in this app session.
                val utxos = cachedUtxos(walletId)
                    ?: sendServiceFor(wallet).gatherUtxos(wallet, account, givenOutTargets(walletId))
                val frozen = wallet.frozenUtxos.toSet()
                val usable = if (frozen.isEmpty()) utxos else {
                    utxos.copy(spendables = utxos.spendables.filter { "${it.txid}:${it.vout}" !in frozen })
                }
                _maxSpend.update {
                    it + (walletId to sendService(wallet.network).estimateMaxSpend(account, usable, feeRateSatVb))
                }
            } catch (e: Exception) {
                // best effort
            }
        }
    }

    fun clearMax(walletId: String) {
        _maxSpend.update { it - walletId }
    }

    /**
     * Synchronous max-spendable estimate from the cached UTXO list, so the MAX
     * button works instantly instead of only after "Compute max spendable".
     * Returns null when nothing is cached (caller falls back to [computeMax]).
     */
    fun maxSpendableNow(walletId: String, feeRateSatVb: Long): Long? {
        val wallet = repo.byId(walletId) ?: return null
        val cached = _utxoStates.value[walletId]?.utxos ?: emptyList()
        if (cached.isEmpty()) return null
        val frozen = wallet.frozenUtxos.toSet()
        val usable = cached.filter { "${it.txid}:${it.vout}" !in frozen }
        if (usable.isEmpty()) return 0L
        return try {
            val account = Accounts.fromWallet(wallet)
            val spendables = usable.map {
                Spendable(it.txid, it.vout, it.valueSats, it.chain, it.index, it.confirmed)
            }
            sendService(wallet.network).estimateMaxSpend(
                account,
                UtxoSet(
                    spendables = spendables,
                    confirmedSats = spendables.sumOf { it.valueSats },
                    totalSats = spendables.sumOf { it.valueSats },
                ),
                feeRateSatVb,
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Shows an error in the send flow without leaving the input phase. */
    fun setSendError(walletId: String, message: String) {
        _sendStates.update {
            it + (walletId to (it[walletId] ?: SendState()).copy(error = message, busy = false))
        }
    }

    // ================================================================ RBF bump

    /**
     * Builds an RBF replacement for one of our own unconfirmed transactions,
     * re-spending exactly its inputs so the two conflict and miners prefer the
     * higher-fee replacement.
     *
     * [newRateSatVb] must exceed the old transaction's effective fee rate.
     * [cancelTo] selects the replacement's payload: null keeps the original
     * payments (plain bump); "" drops them and sweeps everything back to this
     * wallet; a non-empty address sweeps everything to that address instead.
     */
    fun bumpFee(walletId: String, txid: String, newRateSatVb: Long, cancelTo: String? = null) {
        val wallet = repo.byId(walletId) ?: return
        _sendStates.update { it + (walletId to SendState(busy = true, error = null)) }
        viewModelScope.launch {
            try {
                val account = Accounts.fromWallet(wallet)
                val old = apiFor(wallet).tx(txid)
                val oldFee = old.fee ?: 0L
                val oldVsize = old.vsize ?: old.weight?.let { (it + 3) / 4 } ?: 200L
                val oldRate = if (oldVsize > 0) {
                    // round up so "old + 1" is always accepted as higher
                    (oldFee + oldVsize - 1) / oldVsize
                } else {
                    1L
                }
                if (newRateSatVb <= oldRate) {
                    throw IllegalArgumentException(
                        "The replacement fee rate must be higher than the current $oldRate sat/vB",
                    )
                }

                // Locate our addresses (both chains, with headroom for the cursor).
                val addrMap = HashMap<String, Pair<Int, Int>>()
                val maxR = maxOf(wallet.lastUsedReceive, wallet.receiveCursor, 0) + 3
                val maxC = maxOf(wallet.lastUsedChange, 0) + 3
                for (i in 0..maxR) addrMap[account.address(0, i)] = 0 to i
                for (i in 0..maxC) addrMap[account.address(1, i)] = 1 to i

                // Every input of the old transaction must be spendable here: the
                // replacement re-spends all of them, so a partial set cannot work.
                val spendables = old.vin.map { vin ->
                    val prevout = vin.prevout
                    val addr = prevout?.scriptpubkey_address
                    val loc = if (addr != null) addrMap[addr] else null
                    val ptxid = vin.txid
                    val pvout = vin.vout
                    val pvalue = prevout?.value
                    if (loc == null || ptxid == null || pvout == null || pvalue == null) {
                        throw IllegalArgumentException(
                            "This wallet does not control every input of that transaction — " +
                                "a full RBF replacement needs all of them",
                        )
                    }
                    Spendable(ptxid, pvout, pvalue, loc.first, loc.second, confirmed = true)
                }
                if (old.vin.isEmpty()) {
                    throw IllegalArgumentException("That transaction has no inputs")
                }

                // Payments to keep: everything that leaves the wallet, minus
                // OP_RETURN and our own (change) outputs. Cancel mode keeps none:
                // the entire input value becomes the change output, paid either
                // back to this wallet or to the caller's chosen address.
                val payments = if (cancelTo == null) {
                    old.vout.mapNotNull { v ->
                        val addr = v.scriptpubkey_address
                        val decodedType = v.scriptpubkey?.let { Hex.decode(it) }?.let { TxDcd.classify(it) }
                        if (addr == null || addr in addrMap || decodedType == OutputType.OP_RETURN) {
                            null
                        } else {
                            OutSpec.Payment(addr, v.value)
                        }
                    }
                } else {
                    emptyList()
                }
                // Bump keeps the payments and adds change; cancel is change-only.
                val outputs = if (cancelTo == null) payments + OutSpec.Change else listOf(OutSpec.Change)
                val synth = UtxoSet(
                    spendables = spendables,
                    confirmedSats = spendables.sumOf { it.valueSats },
                    totalSats = spendables.sumOf { it.valueSats },
                )
                val newFee = buildAndStore(
                    walletId, wallet, account, synth,
                    BuildSpec(
                        outputs = outputs,
                        feeRateSatVb = newRateSatVb,
                        selectedUtxoIds = spendables.map { "${it.txid}:${it.vout}" },
                        rbf = true,
                        locktime = old.locktime ?: 0,
                        version = old.version ?: 2L,
                        signLocally = false,
                        // In cancel mode the leftover input value is the "change";
                        // point it at the chosen address (or keep the wallet default).
                        changeAddress = cancelTo?.takeIf { it.isNotBlank() },
                        // A replacement must re-spend the very inputs the pending
                        // transaction already spends, even if they were frozen later.
                        frozenUtxoIds = emptySet(),
                    ),
                )
                // BIP-125 rule 4: a replacement must pay a strictly higher absolute
                // fee than everything it evicts (plus relay overhead).
                if (newFee <= oldFee) {
                    _sendStates.update {
                        it + (walletId to SendState(
                            phase = SendPhase.INPUT,
                            error = "The replacement would pay $newFee sats of fee, but it must " +
                                "pay more than the ${oldFee} sats the pending transaction already pays. " +
                                "Increase the fee rate and try again.",
                        ))
                    }
                    return@launch
                }
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(
                        sendLabel = if (cancelTo == null) "RBF bump" else "RBF cancel",
                        replacesTxid = txid,
                    ))
                }
            } catch (e: Exception) {
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(busy = false, error = friendly(e))
                    )
                }
            }
        }
    }

    /**
     * Child-pays-for-parent: builds a high-fee child that spends the stuck
     * INCOMING transaction's outputs back to this wallet, so parent and child
     * confirm together as a package. (For stuck OUTGOING transactions use
     * [bumpFee] — RBF — instead.)
     */
    fun cpfp(walletId: String, txid: String, targetRateSatVb: Long) {
        val wallet = repo.byId(walletId) ?: return
        _sendStates.update { it + (walletId to SendState(busy = true, error = null)) }
        viewModelScope.launch {
            try {
                val account = Accounts.fromWallet(wallet)
                val old = apiFor(wallet).tx(txid)
                if (old.status?.confirmed == true) {
                    throw IllegalArgumentException("That transaction is already confirmed — nothing to speed up")
                }
                val oldFee = old.fee ?: 0L
                val oldVsize = old.vsize ?: old.weight?.let { (it + 3) / 4 } ?: 200L
                val oldRate = if (oldVsize > 0) (oldFee + oldVsize - 1) / oldVsize else 1L
                if (targetRateSatVb <= oldRate) {
                    throw IllegalArgumentException(
                        "The combined fee rate must be higher than the stuck transaction's current $oldRate sat/vB",
                    )
                }
                if (!wallet.canSign) {
                    throw IllegalArgumentException("This wallet cannot sign — CPFP needs the recipient's key on this device")
                }

                // Locate our addresses (both chains, with headroom for the cursor).
                val addrMap = HashMap<String, Pair<Int, Int>>()
                val maxR = maxOf(wallet.lastUsedReceive, wallet.receiveCursor, 0) + 3
                val maxC = maxOf(wallet.lastUsedChange, 0) + 3
                for (i in 0..maxR) addrMap[account.address(0, i)] = 0 to i
                for (i in 0..maxC) addrMap[account.address(1, i)] = 1 to i

                if (old.vin.any { it.prevout?.scriptpubkey_address in addrMap }) {
                    throw IllegalArgumentException(
                        "This wallet SENT that transaction — use Replace by fee (RBF) instead",
                    )
                }

                // The stuck coins: this transaction's outputs to our addresses.
                val ourOuts = old.vout.mapIndexedNotNull { i, v ->
                    v.scriptpubkey_address?.let { a -> addrMap[a]?.let { loc -> Triple(i.toLong(), v.value, loc) } }
                }
                if (ourOuts.isEmpty()) {
                    throw IllegalArgumentException("This wallet has no outputs in that transaction")
                }
                val spendables = ourOuts.map { (vout, value, loc) ->
                    Spendable(txid, vout, value, loc.first, loc.second, confirmed = true)
                }

                // Child size for the fee math, using this wallet's real input and
                // change output sizes.
                val inputVb = when (account) {
                    is SingleSigAccount -> account.scriptType.inputVb()
                    is MultisigAccount -> TxSizes.multisigInputVb(account.m, account.cosignerKeys.size)
                    else -> TxSizes.p2wpkhInputVb()
                }
                val changeVb = when (account) {
                    is MultisigAccount -> TxSizes.p2wshOutputVb()
                    is SingleSigAccount -> account.scriptType.changeVb()
                    else -> TxSizes.p2wpkhOutputVb()
                }
                val childVsize = TxSizes.TX_OVERHEAD_VB + spendables.size * inputVb + changeVb
                val feeSats = TxBuilder.cpfpChildFee(oldVsize, oldFee, childVsize, targetRateSatVb)

                val synth = UtxoSet(
                    spendables = spendables,
                    confirmedSats = spendables.sumOf { it.valueSats },
                    totalSats = spendables.sumOf { it.valueSats },
                )
                buildAndStore(
                    walletId, wallet, account, synth,
                    BuildSpec(
                        outputs = listOf(OutSpec.Change), // everything comes back to this wallet
                        feeRateSatVb = 1, // unused — feeSats takes precedence
                        feeSats = feeSats,
                        selectedUtxoIds = spendables.map { "${it.txid}:${it.vout}" },
                        rbf = true,
                        locktime = 0,
                        version = 2,
                        signLocally = false,
                        frozenUtxoIds = emptySet(),
                    ),
                )
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(
                        sendLabel = "CPFP speed-up",
                    ))
                }
            } catch (e: Exception) {
                _sendStates.update {
                    it + (walletId to (it[walletId] ?: SendState()).copy(busy = false, error = friendly(e))
                    )
                }
            }
        }
    }

    // ================================================================ PSBT signing (air-gapped)

    /**
     * Adds this wallet's UTXOs as extra inputs and new outputs to an imported
     * (unsigned or partially signed) PSBT — collaborative spends, joining a
     * SIGHASH_ANYONECANPAY flow, or topping up a transaction's fee. The added
     * inputs carry witness/redeem scripts and BIP-32 origins so any signer can
     * complete them. Returns the updated PSBT (base64).
     */
    fun contributeToPsbt(
        psbtText: String,
        walletId: String,
        utxoIds: List<String>,
        newOutputs: List<Pair<String, Long>>,
    ): String {
        val wallet = repo.byId(walletId) ?: throw IllegalArgumentException("Wallet not found")
        val account = Accounts.fromWallet(materialize(wallet))
        val psbt = Psbt.parseText(psbtText)
        val tx = psbt.unsignedTx
            ?: throw IllegalArgumentException("PSBT has no unsigned transaction")

        // Known UTXOs of this wallet (UI list first, sync cache as fallback).
        data class ContribUtxo(val txid: String, val vout: Long, val valueSats: Long, val chain: Int, val index: Int)
        val cached: List<ContribUtxo> = _utxoStates.value[walletId]?.utxos?.map {
            ContribUtxo(it.txid, it.vout, it.valueSats, it.chain, it.index)
        } ?: _stateCache.value[walletId]?.utxos?.map {
            ContribUtxo(it.txid, it.vout, it.valueSats, it.chain, it.index)
        } ?: emptyList()
        val byId = cached.associateBy { "${it.txid}:${it.vout}" }

        var addedInputs = 0
        utxoIds.forEach { id ->
            val u = byId[id]
                ?: throw IllegalArgumentException("UTXO $id is not known for this wallet — refresh the list and try again")
            if (tx.inputs.any { Hex.encode(Bytes.reversed(it.prevTxid)) == u.txid && it.prevIndex == u.vout }) {
                return@forEach // already an input — skip, don't duplicate
            }
            tx.inputs.add(TxInput.fromTxidHex(u.txid, u.vout).also { it.markRbf() })
            val spk = account.scriptPubKey(u.chain, u.index)
            val psbtInput = com.bitcoinwallet.core.psbt.PsbtInput(
                witnessUtxo = Bytes.uint64LE(u.valueSats) + Bytes.varbytes(spk),
            )
            when (account) {
                is MultisigAccount -> {
                    psbtInput.witnessScript = account.witnessScript(u.chain, u.index)
                    for (ck in account.cosignerKeys.filter { it.isPrivate }) {
                        val k = ck.derivePath("${u.chain}/${u.index}")
                        psbtInput.bip32Derivations[Hex.encode(k.pubKey)] =
                            com.bitcoinwallet.core.psbt.Bip32Derivation(
                                ck.fingerprint,
                                listOf(u.chain.toLong(), u.index.toLong()),
                            )
                    }
                }
                is SingleSigAccount -> {
                    val pub = account.pubKeyAt(u.chain, u.index)
                    account.scriptType.redeemScriptFor(pub)?.let { psbtInput.redeemScript = it }
                    val origin = account.origin(u.chain, u.index)
                    if (account.scriptType == ScriptType.P2TR) {
                        val xonly = com.bitcoinwallet.core.crypto.Taproot.xonly(pub)
                        psbtInput.tapInternalKey = xonly
                        psbtInput.tapMerkleRoot = account.taprootMerkleRoot
                        psbtInput.tapBip32Derivations[Hex.encode(xonly)] =
                            com.bitcoinwallet.core.psbt.TapDerivation(origin.masterFingerprint, origin.path)
                    } else {
                        psbtInput.bip32Derivations[Hex.encode(pub)] =
                            com.bitcoinwallet.core.psbt.Bip32Derivation(origin.masterFingerprint, origin.path)
                    }
                }
                else -> Unit
            }
            psbt.inputs.add(psbtInput)
            addedInputs++
        }

        var addedOutputs = 0
        newOutputs.forEach { (address, sats) ->
            if (sats <= 0) throw IllegalArgumentException("Output amount must be positive")
            val parsed = com.bitcoinwallet.core.script.Addresses.parse(address.trim(), wallet.network)
            tx.outputs.add(TxOutput(sats, parsed.scriptPubKey))
            psbt.outputs.add(com.bitcoinwallet.core.psbt.PsbtOutput())
            addedOutputs++
        }

        if (addedInputs == 0 && addedOutputs == 0) {
            throw IllegalArgumentException("Nothing to add — pick at least one UTXO or output")
        }
        return psbt.toBase64()
    }

    fun psbtImported(text: String) {
        var trimmed = text.trim()
        if (trimmed.isEmpty()) {
            _psbtSign.value = PsbtSignUi()
            return
        }
        try {
            // a pasted BBQr frame or single-part UR is decoded first (multi-frame
            // BBQr/UR can't come from a paste — use the scanner for those)
            trimmed = normalizePastedPayload(trimmed)
            val psbt = Psbt.parseText(trimmed)
            val decoded = TxDcd.decodePsbt(psbt, _defaultNetwork.value)
            _psbtSign.value = PsbtSignUi(psbtText = trimmed, decoded = decoded)
        } catch (e: Exception) {
            _psbtSign.value = _psbtSign.value.copy(
                psbtText = trimmed,
                decoded = null,
                error = friendly(e),
            )
        }
    }

    fun psbtSignWith(walletId: String, sighashOverrides: Map<Int, Int> = emptyMap()) {
        val wallet = repo.byId(walletId) ?: return
        val state = _psbtSign.value
        if (state.decoded == null) return
        _psbtSign.value = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                synchronized(this@MainViewModel) {
                if (!canSignNow(wallet)) {
                    throw IllegalStateException("Unlock this wallet before signing")
                }
                val account = Accounts.fromWallet(materialize(wallet))
                val psbt = Psbt.parseText(state.psbtText)
                val scan = maxOf(30, wallet.lastUsedReceive + 5, wallet.lastUsedChange + 5)
                val added = PsbtSigner.sign(psbt, account, scan, sighashOverrides)
                val complete = psbt.isComplete()
                var txHex: String? = null
                if (complete) {
                    psbt.tryFinalizeAll()
                    txHex = Hex.encode(psbt.extract().serialize())
                }
                _psbtSign.value = _psbtSign.value.copy(
                    busy = false,
                    walletId = walletId,
                    newlySigned = added,
                    complete = complete,
                    txHex = txHex,
                    signedPsbtBase64 = psbt.toBase64(),
                    decoded = TxDcd.decodePsbt(psbt, wallet.network),
                )
                }
            } catch (e: Exception) {
                _psbtSign.value = _psbtSign.value.copy(busy = false, error = friendly(e))
            }
        }
    }

    fun psbtBroadcast(walletId: String) {
        val wallet = repo.byId(walletId) ?: return
        val state = _psbtSign.value
        val hex = state.txHex ?: return
        _psbtSign.value = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val txid = apiFor(wallet).broadcast(hex)
                recordBroadcast(walletId, hex, txid, "PSBT broadcast", null, null)
                _psbtSign.value = _psbtSign.value.copy(busy = false, broadcastTxid = txid)
            } catch (e: Exception) {
                _psbtSign.value = _psbtSign.value.copy(busy = false, error = friendly(e))
            }
        }
    }

    /**
     * Accepts pasted BBQr frames (B$…, single-part or multi-part pasted together
     * on separate lines) and single-part URs (UR:…), returning base64/hex text;
     * anything else is returned unchanged.
     */
    private fun normalizePastedPayload(text: String): String {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return text
        val first = lines[0]
        if (lines.size == 1 && !first.uppercase().startsWith("B$") && !first.lowercase().startsWith("ur:")) {
            return text
        }
        try {
            if (lines.size == 1 && first.lowercase().startsWith("ur:")) {
                return com.bitcoinwallet.core.util.Hex.encode(Ur.decodeSingle(first).message)
            }
            if (lines.any { it.uppercase().startsWith("B$") }) {
                val joined = Bbqr.join(lines.filter { it.uppercase().startsWith("B$") })
                return when (joined.fileType) {
                    Bbqr.TYPE_UNICODE -> String(joined.bytes, Charsets.UTF_8)
                    else -> com.bitcoinwallet.core.util.Hex.encode(joined.bytes)
                }
            }
        } catch (e: Exception) {
            // fall through: let the normal parser produce a friendly error
        }
        return text
    }

    fun psbtReset() {
        _psbtSign.value = PsbtSignUi()
    }

    // ================================================================ decoder & inspector

    fun decodeInput(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            _decode.value = DecodeUi()
            return
        }
        try {
            val psbt = runCatching { Psbt.parseText(trimmed) }.getOrNull()
            if (psbt != null && psbt.unsignedTx != null) {
                val decoded = TxDcd.decodePsbt(psbt, _defaultNetwork.value)
                // A fully-signed PSBT can be finalized and extracted for broadcast.
                val raw = if (decoded.complete) {
                    runCatching {
                        for (i in psbt.inputs.indices) psbt.finalizeInput(i)
                        Hex.encode(psbt.extract().serialize())
                    }.getOrNull()
                } else {
                    null
                }
                _decode.value = DecodeUi(psbt = decoded, rawHex = raw, broadcastable = raw != null)
                return
            }
            val tx = Transaction.parse(Hex.decode(trimmed))
            val signed = tx.inputs.isNotEmpty() &&
                tx.inputs.all { it.scriptSig.isNotEmpty() || !it.witness.isNullOrEmpty() }
            _decode.value = DecodeUi(
                tx = TxDcd.decode(tx, _defaultNetwork.value),
                rawHex = trimmed.lowercase(),
                broadcastable = signed,
            )
        } catch (e: Exception) {
            _decode.value = DecodeUi(error = "Could not decode: ${e.message}")
        }
    }

    /** Broadcasts a decoded transaction from the decode tool (explicit user action). */
    fun broadcastDecodedTx() {
        val st = _decode.value
        val hex = st.rawHex ?: return
        if (st.broadcasting || st.broadcastTxid != null) return
        _decode.value = st.copy(broadcasting = true, broadcastError = null)
        viewModelScope.launch {
            try {
                val txid = api(_defaultNetwork.value).broadcast(hex)
                _decode.value = _decode.value.copy(broadcasting = false, broadcastTxid = txid)
            } catch (e: Exception) {
                _decode.value = _decode.value.copy(broadcasting = false, broadcastError = friendly(e))
            }
        }
    }

    fun inspectAddress(address: String, network: NetworkType) {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) {
            _inspect.value = InspectUi()
            return
        }
        val parsed = runCatching { Addresses.parse(trimmed, network) }.getOrNull()
        if (parsed == null) {
            val other = NetworkType.entries.firstOrNull { net ->
                net != network && runCatching { Addresses.parse(trimmed, net) }.isSuccess
            }
            _inspect.value = InspectUi(
                address = trimmed,
                valid = false,
                error = if (other != null) {
                    "Valid ${other.displayName} address, but not valid on ${network.displayName}"
                } else {
                    "Not a valid Bitcoin address"
                },
            )
            return
        }
        val type = when (TxDcd.classify(parsed.scriptPubKey)) {
            OutputType.P2PKH -> "Legacy P2PKH"
            OutputType.P2SH -> "P2SH"
            OutputType.P2WPKH -> "Native SegWit (P2WPKH)"
            OutputType.P2WSH -> "Native SegWit (P2WSH)"
            OutputType.P2TR -> "Taproot (P2TR)"
            OutputType.OP_RETURN -> "OP_RETURN"
            OutputType.UNKNOWN -> "Unknown"
        }
        val encoding = if (trimmed.lowercase().startsWith("bc1") || trimmed.lowercase().startsWith("tb1")) {
            if (parsed.type == com.bitcoinwallet.core.script.AddressType.P2TR) "Bech32m" else "Bech32"
        } else {
            "Base58Check"
        }
        _inspect.value = InspectUi(
            address = trimmed,
            valid = true,
            type = type,
            encoding = encoding,
            network = network.displayName,
            scriptPubKeyHex = Hex.encode(parsed.scriptPubKey),
        )
    }

    // ================================================================ message signing

    /**
     * Finds (chain, index) of [address] in this wallet by deriving addresses
     * locally — no network call. Receive and change chains are scanned up to a
     * generous margin past the last used index; null when the address does not
     * belong to this wallet.
     */
    fun resolveAddressIndex(walletId: String, address: String): Pair<Int, Int>? {
        val wallet = repo.byId(walletId) ?: return null
        val trimmed = address.trim()
        if (trimmed.length < 20) return null
        return try {
            val account = Accounts.fromWallet(wallet)
            val maxReceive = maxOf(100, wallet.lastUsedReceive + 1, wallet.receiveCursor + 1) + 20
            val maxChange = maxOf(100, wallet.lastUsedChange + 1) + 20
            for (i in 0..maxReceive) {
                if (account.address(0, i) == trimmed) return Pair(0, i)
            }
            for (i in 0..maxChange) {
                if (account.address(1, i) == trimmed) return Pair(1, i)
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    fun signMessage(walletId: String, chain: Int, index: Int, message: String) {
        val wallet = repo.byId(walletId) ?: return
        try {
            synchronized(this) {
            if (!canSignNow(wallet)) {
                throw IllegalStateException("Unlock this wallet before signing")
            }
            val account = Accounts.fromWallet(materialize(wallet))
            val priv = when (account) {
                is SingleSigAccount -> account.privateKey(chain, index)
                is MultisigAccount -> account.privateKey(chain, index)
                else -> null
            } ?: throw IllegalArgumentException("This wallet cannot sign (watch-only)")
            val sig = MessageSigner.sign(message, priv)
            _message.value = _message.value.copy(
                signature = sig,
                signingAddress = account.address(chain, index),
                signError = null,
            )
            }
        } catch (e: Exception) {
            _message.value = _message.value.copy(signError = friendly(e))
        }
    }

    fun verifyMessage(address: String, message: String, signature: String) {
        val result = MessageSigner.verify(message, address, signature, _defaultNetwork.value)
        _message.value = _message.value.copy(
            verifyResult = result,
            verifyError = if (result == null) "Malformed signature or address" else null,
        )
    }

    // ================================================================ transaction detail

    fun loadTxDetail(walletId: String, txid: String) {
        val wallet = repo.byId(walletId) ?: return
        val key = "$walletId/$txid"
        _txDetail.update { it + (key to TxDetailUi(loading = true)) }
        viewModelScope.launch {
            val rec = _broadcastRecords.value.firstOrNull { it.txid == txid }
            try {
                val esplora = apiFor(wallet).tx(txid)
                val our = ourAddressesOf(wallet)
                _txDetail.update {
                    it + (key to TxDetailUi(loading = false, esplora = esplora, ourAddresses = our, localRecord = rec))
                }
            } catch (e: Exception) {
                if (rec != null) {
                    // The explorer no longer knows this transaction (typically after
                    // an RBF replacement evicted it): render it from our own record.
                    val our = ourAddressesOf(wallet)
                    _txDetail.update {
                        it + (key to TxDetailUi(
                            loading = false,
                            esplora = synthEsplora(rec, wallet),
                            ourAddresses = our,
                            localRecord = rec,
                            offlineRecord = true,
                        ))
                    }
                } else {
                    _txDetail.update { it + (key to TxDetailUi(loading = false, error = friendly(e))) }
                }
            }
        }
    }

    /** Fetches the raw transaction hex for the QR export (on demand, user-tapped). */
    fun loadTxHex(walletId: String, txid: String) {
        val wallet = repo.byId(walletId) ?: return
        val key = "$walletId/$txid"
        _txDetail.update { it + (key to (it[key] ?: TxDetailUi()).copy(hexLoading = true, hexError = null)) }
        viewModelScope.launch {
            try {
                val hex = apiFor(wallet).txHex(txid)
                _txDetail.update { it + (key to (it[key] ?: TxDetailUi()).copy(hexLoading = false, txHex = hex)) }
            } catch (e: Exception) {
                // The explorer can't serve it (offline wallet, evicted RBF tx, …):
                // our own broadcast record may still hold the raw hex.
                val rec = _broadcastRecords.value.firstOrNull { it.txid == txid }
                if (rec != null) {
                    _txDetail.update { it + (key to (it[key] ?: TxDetailUi()).copy(hexLoading = false, txHex = rec.rawHex)) }
                } else {
                    _txDetail.update { it + (key to (it[key] ?: TxDetailUi()).copy(hexLoading = false, hexError = friendly(e))) }
                }
            }
        }
    }

    private fun ourAddressesOf(wallet: WalletData): HashSet<String> {
        val account = Accounts.fromWallet(wallet)
        val our = HashSet<String>()
        val maxR = maxOf(wallet.lastUsedReceive, wallet.receiveCursor, 0) + 3
        val maxC = maxOf(wallet.lastUsedChange, 0) + 3
        for (i in 0..maxR) our.add(account.address(0, i))
        for (i in 0..maxC) our.add(account.address(1, i))
        return our
    }

    /** Rebuilds an Esplora-shaped transaction from a locally recorded raw tx. */
    private fun synthEsplora(rec: BroadcastRecord, wallet: WalletData): EsploraTx {
        val tx = Transaction.fromHex(rec.rawHex)
        return EsploraTx(
            txid = rec.txid,
            locktime = tx.lockTime,
            fee = rec.feeSats,
            vin = tx.inputs.map {
                com.bitcoinwallet.core.explorer.EsploraVin(
                    txid = Hex.encode(Bytes.reversed(it.prevTxid)),
                    vout = it.prevIndex,
                    sequence = it.sequence,
                )
            },
            vout = tx.outputs.map { o ->
                val decoded = TxDcd.decodeOutput(o.value, o.scriptPubKey, wallet.network)
                com.bitcoinwallet.core.explorer.EsploraVout(
                    scriptpubkey = Hex.encode(o.scriptPubKey),
                    scriptpubkey_address = decoded.address,
                    value = o.value,
                )
            },
        )
    }

    // ================================================================ address book

    fun addAddressBookEntry(label: String, address: String, networkName: String) {
        val entry = AddressBookEntry(
            id = UUID.randomUUID().toString(),
            label = label.trim(),
            address = address.trim(),
            networkName = networkName,
        )
        val next = _addressBook.value + entry
        _addressBook.value = next
        runCatching {
            addressBookFile.writeText(json.encodeToString(ListSerializer(AddressBookEntry.serializer()), next))
        }
    }

    fun deleteAddressBookEntry(id: String) {
        val next = _addressBook.value.filterNot { it.id == id }
        _addressBook.value = next
        runCatching {
            addressBookFile.writeText(json.encodeToString(ListSerializer(AddressBookEntry.serializer()), next))
        }
    }

    // ================================================================ saved transactions

    fun saveTransaction(
        walletId: String,
        name: String,
        outputs: List<SavedOutput>,
        opReturnHex: String?,
        feeRateSatVb: Long,
        rbf: Boolean,
        locktime: Long,
        selectedUtxoIds: List<String>,
        version: Long = 2,
        relLockBlocks: Int = 0,
        relLock512s: Int = 0,
    ) {
        val tx = SavedTransaction(
            id = UUID.randomUUID().toString(),
            walletId = walletId,
            name = name.ifBlank { "Untitled transaction" },
            outputs = outputs,
            opReturnHex = opReturnHex,
            feeRateSatVb = feeRateSatVb,
            rbf = rbf,
            locktime = locktime,
            version = version,
            relLockBlocks = relLockBlocks,
            relLock512s = relLock512s,
            selectedUtxoIds = selectedUtxoIds,
            createdAt = System.currentTimeMillis(),
        )
        val next = _savedTxs.value + tx
        _savedTxs.value = next
        runCatching {
            savedTxFile.writeText(json.encodeToString(ListSerializer(SavedTransaction.serializer()), next))
        }
    }

    fun deleteSavedTransaction(id: String) {
        val next = _savedTxs.value.filterNot { it.id == id }
        _savedTxs.value = next
        runCatching {
            savedTxFile.writeText(json.encodeToString(ListSerializer(SavedTransaction.serializer()), next))
        }
    }

    // ================================================================ keys browser

    data class KeyEntry(
        val chain: Int,
        val index: Int,
        val address: String,
        val pubKeyHex: String,
        val path: String,
        /** Compressed WIF; null when the device cannot spend this key. */
        val wif: String? = null,
        /** Cosigner public keys for multisig wallets (label to hex). */
        val cosignerPubs: List<Pair<String, String>> = emptyList(),
    )

    data class KeysUi(
        val scriptType: ScriptType? = null, // null for multisig (always P2WSH)
        /** Fixed-key taproot wallet: one address, no chains to browse. */
        val fixedKey: Boolean = false,
        val accountXpub: String = "",
        val accountPath: String = "",
        val masterFingerprint: String? = null,
        val isMultisig: Boolean = false,
        val m: Int = 0,
        val n: Int = 0,
        val canSign: Boolean = false,
        val chain: Int = 0,
        val fromIndex: Int = 0,
        val entries: List<KeyEntry> = emptyList(),
        val busy: Boolean = false,
        val error: String? = null,
    )

    private val _keysStates = MutableStateFlow<Map<String, KeysUi>>(emptyMap())
    val keysStates: StateFlow<Map<String, KeysUi>> = _keysStates.asStateFlow()

    fun loadKeys(walletId: String, chain: Int, from: Int, count: Int = 20) {
        val wallet = repo.byId(walletId) ?: return
        _keysStates.update { it + (walletId to (it[walletId] ?: KeysUi()).copy(busy = true, error = null)) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                synchronized(this@MainViewModel) {
                val currentWallet = repo.byId(walletId) ?: return@synchronized
                val account = Accounts.fromWallet(materialize(currentWallet))
                val entries = (from until from + count).map { i ->
                    when (account) {
                        is SingleSigAccount -> KeyEntry(
                            chain = chain,
                            index = i,
                            address = account.address(chain, i),
                            pubKeyHex = Hex.encode(account.pubKeyAt(chain, i)),
                            path = if (account.accountPath.isEmpty()) {
                                "?/$chain/$i"
                            } else {
                                "${account.accountPath}/$chain/$i"
                            },
                            wif = account.wifAt(chain, i),
                        )

                        is MultisigAccount -> {
                            val pubs = account.cosignerKeys.mapIndexed { ci, key ->
                                val label = account.cosignerLabels.getOrNull(ci)?.ifBlank { null } ?: "Cosigner ${ci + 1}"
                                label to Hex.encode(key.derivePath("$chain/$i").pubKey)
                            }
                            val localPub = account.cosignerKeys
                                .firstOrNull { it.isPrivate }
                                ?.derivePath("$chain/$i")?.pubKey
                            KeyEntry(
                                chain = chain,
                                index = i,
                                address = account.address(chain, i),
                                pubKeyHex = Hex.encode(
                                    localPub ?: account.cosignerKeys.first().derivePath("$chain/$i").pubKey,
                                ),
                                path = "…/$chain/$i",
                                wif = account.privateKey(chain, i)?.let { priv ->
                                    Wif.encode(priv, wallet.network)
                                },
                                cosignerPubs = pubs,
                            )
                        }

                        // Fixed-key taproot wallets: one address, one internal
                        // key, and the tree's leaf keys — no BIP32 chains at all.
                        is com.bitcoinwallet.core.wallet.FixedKeyAccount -> KeyEntry(
                            chain = chain,
                            index = 0,
                            address = account.address(0, 0),
                            pubKeyHex = Hex.encode(
                                com.bitcoinwallet.core.crypto.Taproot.xonly(account.internalKey33),
                            ),
                            path = "fixed key (no derivation)",
                            wif = account.internalKeyPriv?.let { Wif.encode(it, wallet.network) },
                            cosignerPubs = buildList {
                                add(
                                    "Output key (key-path spend)" to Hex.encode(
                                        com.bitcoinwallet.core.crypto.Taproot.outputKey(
                                            account.internalKey33, account.taprootMerkleRoot,
                                        ),
                                    ),
                                )
                                runCatching {
                                    TapLeafKeys.leavesOf(account.taprootTreeFragment ?: "").forEachIndexed { li, leaf ->
                                        com.bitcoinwallet.core.psbt.TapscriptSatisfier.keyXonlys(leaf.script)
                                            .forEachIndexed { ki, x ->
                                                add("Leaf ${li + 1} key ${ki + 1}" to x)
                                            }
                                    }
                                }
                            },
                        )

                        else -> throw IllegalArgumentException("Unsupported wallet type")
                    }
                }
                _keysStates.update {
                    it + (walletId to KeysUi(
                        scriptType = if (account is SingleSigAccount) account.scriptType else null,
                        fixedKey = account is com.bitcoinwallet.core.wallet.FixedKeyAccount,
                        accountXpub = if (account is SingleSigAccount) account.accountXpub else "",
                        accountPath = wallet.accountPath,
                        masterFingerprint = if (account is SingleSigAccount) {
                            Hex.encode(account.rootFingerprint)
                        } else {
                            null
                        },
                        isMultisig = account is MultisigAccount,
                        m = if (account is MultisigAccount) account.m else 0,
                        n = if (account is MultisigAccount) account.cosignerKeys.size else 0,
                        canSign = account.canSign || wallet.canSign,
                        chain = chain,
                        fromIndex = from,
                        entries = entries,
                        busy = false,
                    ))
                }
                }
            } catch (e: Exception) {
                _keysStates.update {
                    it + (walletId to (it[walletId] ?: KeysUi()).copy(busy = false, error = friendly(e)))
                }
            }
        }
    }

    fun resetKeys(walletId: String) {
        _keysStates.update { it - walletId }
    }

    // ================================================================ derivation explorer

    data class PathAddress(
        val address: String,
        val index: Int,
        val txCount: Int,
        val receivedSats: Long,
        val balanceSats: Long,
    )

    data class PathScanRow(
        val title: String,
        val path: String,
        val xpub: String,
        val addresses: List<PathAddress> = emptyList(),
        val usedCount: Int = 0,
        val receivedTotal: Long = 0,
        val balanceTotal: Long = 0,
        val error: String? = null,
    )

    data class DerivationUi(
        val busy: Boolean = false,
        val error: String? = null,
        val rows: List<PathScanRow> = emptyList(),
        val network: NetworkType = NetworkType.TESTNET4,
        val scannedOnce: Boolean = false,
    )

    private val _derivation = MutableStateFlow(DerivationUi())
    val derivation: StateFlow<DerivationUi> = _derivation.asStateFlow()
    private var derivationJob: Job? = null

    fun resetDerivation() {
        derivationJob?.cancel()
        derivationJob = null
        _derivation.value = DerivationUi()
    }

    /** Scans the four standard account paths (BIP 44/49/84/86) for activity. */
    fun scanDerivationPaths(mnemonicInput: String, passphrase: String, network: NetworkType, count: Int = 10) {
        val words = Bip39.normalizeAndSplit(mnemonicInput)
        try {
            Bip39.validate(words)
        } catch (e: Exception) {
            _derivation.value = DerivationUi(error = e.message ?: "Invalid recovery phrase")
            return
        }
        derivationJob?.cancel()
        _derivation.value = DerivationUi(busy = true, network = network)
        derivationJob = viewModelScope.launch {
            try {
                val rows = ScriptType.entries.map { type ->
                    scanPath(words, passphrase, network, type, null, count)
                }
                _derivation.value = DerivationUi(busy = false, rows = rows, network = network, scannedOnce = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _derivation.value = DerivationUi(busy = false, error = friendly(e), network = network, scannedOnce = true)
            }
        }
    }

    /** Derives a custom path like m/84'/0'/0'/0/0 and checks its addresses. */
    fun scanCustomPath(mnemonicInput: String, passphrase: String, network: NetworkType, path: String, count: Int = 5) {
        val words = Bip39.normalizeAndSplit(mnemonicInput)
        try {
            Bip39.validate(words)
        } catch (e: Exception) {
            _derivation.value = _derivation.value.copy(error = e.message ?: "Invalid recovery phrase")
            return
        }
        derivationJob?.cancel()
        _derivation.value = _derivation.value.copy(busy = true, error = null)
        derivationJob = viewModelScope.launch {
            try {
                val row = scanPath(words, passphrase, network, null, path.trim(), count)
                _derivation.value = _derivation.value.copy(
                    busy = false,
                    rows = listOf(row) + _derivation.value.rows.filter { it.path != row.path },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _derivation.value = _derivation.value.copy(busy = false, error = friendly(e))
            }
        }
    }

    private suspend fun scanPath(
        words: List<String>,
        passphrase: String,
        network: NetworkType,
        type: ScriptType?,
        customPath: String?,
        count: Int,
    ): PathScanRow = try {
        val account = if (type != null) {
            SingleSigAccount.fromMnemonic(words, passphrase, network, scriptType = type)
        } else {
            val master = ExtendedKey.fromSeed(Bip39.toSeed(words, passphrase))
            SingleSigAccount(
                network = network,
                accountKey = master.derivePath(customPath ?: throw IllegalArgumentException("Empty path")),
                scriptType = ScriptType.P2WPKH,
                accountPathElements = null,
                masterFingerprint = master.fingerprint,
            )
        }
        val title = type?.displayName ?: "Custom path"
        val pathLabel = if (type != null) {
            type.accountPath(network.coinType)
        } else {
            customPath ?: ""
        }
        val addresses = mutableListOf<PathAddress>()
        var used = 0
        for (i in 0 until count) {
            val address = account.address(0, i)
            val info = api(network).addressInfo(address)
            val a = PathAddress(
                address = address,
                index = i,
                txCount = info.txCount,
                receivedSats = info.chain_stats.funded_txo_sum + info.mempool_stats.funded_txo_sum,
                balanceSats = info.balanceSats,
            )
            addresses.add(a)
            if (a.txCount > 0) used++
        }
        PathScanRow(
            title = title,
            path = pathLabel,
            xpub = account.accountXpub,
            addresses = addresses,
            usedCount = used,
            receivedTotal = addresses.sumOf { it.receivedSats },
            balanceTotal = addresses.sumOf { it.balanceSats },
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        PathScanRow(
            title = type?.displayName ?: "Custom path",
            path = if (type != null) type.accountPath(network.coinType) else (customPath ?: ""),
            xpub = "",
            error = e.message ?: e.toString(),
        )
    }

    // ================================================================ raw transaction builder

    data class RawBuildUi(
        val phase: SendPhase = SendPhase.INPUT,
        val busy: Boolean = false,
        val broadcasting: Boolean = false,
        val error: String? = null,
        val review: ReviewData? = null,
        val psbtBase64: String? = null,
        val txHex: String? = null,
        val txid: String? = null,
        val sigsHave: Int = 0,
        val sigsNeed: Int = 0,
    )

    private val _rawBuild = MutableStateFlow(RawBuildUi())
    val rawBuild: StateFlow<RawBuildUi> = _rawBuild.asStateFlow()

    fun resetRawBuild() {
        _rawBuild.value = RawBuildUi()
    }

    /** One manual input spec as entered in the raw builder UI. */
    data class RawInputSpec(
        val txid: String,
        val vout: Long,
        val valueSats: Long,
        val scriptPubKeyHex: String? = null,
        val chain: Int = -1,
        val index: Int = -1,
        val address: String? = null,
        val fromWallet: Boolean = false,
    )

    fun rawBuildTransaction(
        walletId: String,
        inputs: List<RawInputSpec>,
        outputs: List<OutSpec>,
        customChangeAddress: String? = null,
        feeRateSatVb: Long,
        feeSats: Long? = null,
        rbf: Boolean,
        locktime: Long,
        signLocally: Boolean = true,
        /** Explicit consent for a zero-output build (all inputs spent on fee). */
        allowBurn: Boolean = false,
        version: Long = 2,
        relativeLocktimeBlocks: Int = 0,
        relativeLocktime512s: Int = 0,
    ) {
        val wallet = repo.byId(walletId) ?: return
        if (inputs.isEmpty()) {
            _rawBuild.value = RawBuildUi(error = "Add at least one input")
            return
        }
        if (outputs.isEmpty() && !allowBurn) {
            _rawBuild.value = RawBuildUi(
                error = "Add at least one output — or set the change row to \"None (fee)\" for a burn build",
            )
            return
        }
        _rawBuild.value = RawBuildUi(busy = true)
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val account = Accounts.fromWallet(wallet)
                val spec = BuildSpec(
                    outputs = outputs,
                    changeAddress = customChangeAddress,
                    feeRateSatVb = feeRateSatVb,
                    feeSats = feeSats,
                    frozenUtxoIds = wallet.frozenUtxos.toSet(),
                    extraInputs = inputs.map {
                        RawInput(
                            txid = it.txid.trim().lowercase(),
                            vout = it.vout,
                            valueSats = it.valueSats,
                            scriptPubKeyHex = it.scriptPubKeyHex?.trim()?.lowercase(),
                            chain = it.chain,
                            index = it.index,
                            address = it.address,
                        )
                    },
                    rbf = rbf,
                    locktime = locktime,
                    version = version,
                    relativeLocktimeBlocks = relativeLocktimeBlocks,
                    relativeLocktime512s = relativeLocktime512s,
                    signLocally = signLocally,
                )
                val emptyUtxos = UtxoSet(emptyList(), 0, 0)
                val result = TxBuilder.build(account, wallet, emptyUtxos, spec)

                val baseTx = when (result) {
                    is SendBuildResult.ReadyToBroadcast -> result.tx
                    is SendBuildResult.RequiresSignatures -> result.psbt.unsignedTx!!
                }
                val byOutpoint = inputs.associateBy { "${it.txid.trim().lowercase()}:${it.vout}" }
                val inputReview = baseTx.inputs.map { i ->
                    val txidHex = Hex.encode(Bytes.reversed(i.prevTxid))
                    val specIn = byOutpoint["$txidHex:${i.prevIndex}"]
                    ReviewInput(
                        txid = txidHex,
                        vout = i.prevIndex,
                        valueSats = specIn?.valueSats ?: 0,
                        address = specIn?.address ?: if (specIn?.fromWallet == true) "?" else "external input",
                    )
                }
                val changeSpk = if (outputs.any { it is OutSpec.Change }) {
                    customChangeAddress?.let { Addresses.parse(it.trim(), wallet.network).scriptPubKey }
                        ?: (account as? SingleSigAccount)?.scriptPubKey(1, wallet.lastUsedChange + 1)
                } else {
                    null
                }
                val outputReview = baseTx.outputs.map { o ->
                    val decoded = TxDcd.decodeOutput(o.value, o.scriptPubKey, wallet.network)
                    ReviewOutput(
                        address = decoded.address,
                        valueSats = o.value,
                        isChange = changeSpk != null && o.scriptPubKey.contentEquals(changeSpk),
                        opReturn = decoded.opReturn,
                    )
                }
                val (fee, vsize) = when (result) {
                    is SendBuildResult.ReadyToBroadcast -> result.feeSats to result.vsize
                    is SendBuildResult.RequiresSignatures -> result.feeSats to result.vsizeEstimate
                }
                val warnings = TxBuilder.warnings(
                    feeSats = fee,
                    vsize = vsize,
                    amountSats = outputs.filterIsInstance<OutSpec.Payment>().sumOf { it.valueSats },
                    walletBalanceSats = _walletStates.value[walletId]?.balanceSats ?: 0,
                    relativeLocktimeBlocks = relativeLocktimeBlocks,
                    relativeLocktime512s = relativeLocktime512s,
                    inputCount = inputReview.size,
                    outputCount = outputReview.size,
                    opReturnPresent = outputs.any { it is OutSpec.OpReturnData },
                    locktime = locktime,
                    rbf = rbf,
                )
                val review = ReviewData(
                    inputs = inputReview,
                    outputs = outputReview,
                    amountSats = outputs.filterIsInstance<OutSpec.Payment>().sumOf { it.valueSats },
                    feeSats = fee,
                    feeRateSatVb = feeRateSatVb,
                    vsize = vsize,
                    rbf = rbf,
                    locktime = locktime,
                    version = baseTx.version,
                    relativeLocktime = relLockSummary(relativeLocktimeBlocks, relativeLocktime512s),
                    warnings = warnings,
                )
                when (result) {
                    is SendBuildResult.ReadyToBroadcast -> _rawBuild.value = RawBuildUi(
                        phase = SendPhase.SIGNED,
                        review = review,
                        txHex = result.hex,
                        txid = result.txid,
                    )

                    is SendBuildResult.RequiresSignatures -> _rawBuild.value = RawBuildUi(
                        phase = SendPhase.PSBT,
                        review = review,
                        psbtBase64 = result.psbtBase64,
                        sigsHave = result.signaturesHave,
                        sigsNeed = result.signaturesRequired,
                    )
                }
            } catch (e: Exception) {
                _rawBuild.value = RawBuildUi(phase = SendPhase.INPUT, error = friendly(e))
            }
        }
    }

    /** Merges an externally signed PSBT into a pending raw build. */
    fun rawImportSignedPsbt(psbtText: String) {
        val state = _rawBuild.value
        val pending = state.psbtBase64 ?: run {
            _rawBuild.value = state.copy(error = "No raw build in progress")
            return
        }
        _rawBuild.value = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val walletId = _rawBuildWalletId ?: throw IllegalArgumentException("No wallet selected")
                val wallet = repo.byId(walletId) ?: throw IllegalArgumentException("Wallet missing")
                val merged = sendService(wallet.network).mergeSignedPsbt(
                    Psbt.parseText(pending),
                    Psbt.parseText(psbtText.trim()),
                )
                when (merged) {
                    is SendBuildResult.ReadyToBroadcast -> _rawBuild.value = state.copy(
                        busy = false,
                        phase = SendPhase.SIGNED,
                        psbtBase64 = null,
                        txHex = merged.hex,
                        txid = merged.txid,
                    )

                    is SendBuildResult.RequiresSignatures -> _rawBuild.value = state.copy(
                        busy = false,
                        phase = SendPhase.PSBT,
                        psbtBase64 = merged.psbtBase64,
                        sigsHave = merged.signaturesHave,
                        sigsNeed = merged.signaturesRequired,
                    )
                }
            } catch (e: Exception) {
                _rawBuild.value = state.copy(busy = false, error = friendly(e))
            }
        }
    }

    private var _rawBuildWalletId: String? = null

    fun setRawBuildWallet(walletId: String) {
        _rawBuildWalletId = walletId
    }

    /** Broadcasts a completed raw build. */
    fun rawBroadcast() {
        val state = _rawBuild.value
        val hex = state.txHex ?: return
        val walletId = _rawBuildWalletId ?: return
        val wallet = repo.byId(walletId) ?: return
        if (state.broadcasting) return
        _rawBuild.value = state.copy(broadcasting = true, error = null)
        viewModelScope.launch {
            try {
                val txid = apiFor(wallet).broadcast(hex)
                recordBroadcast(walletId, hex, txid, "Raw build", null, _rawBuild.value.review?.feeSats)
                _rawBuild.value = _rawBuild.value.copy(broadcasting = false, phase = SendPhase.SUCCESS, txid = txid)
                refreshWallet(walletId)
            } catch (e: Exception) {
                _rawBuild.value = _rawBuild.value.copy(broadcasting = false, error = friendly(e))
            }
        }
    }

    /** Fetches a prevout's value and scriptPubKey for the manual input dialog. */
    data class PrevoutInfo(val valueSats: Long, val scriptPubKeyHex: String, val address: String?)

    private val _prevout = MutableStateFlow<PrevoutInfo?>(null)
    val prevout: StateFlow<PrevoutInfo?> = _prevout.asStateFlow()

    fun clearPrevout() {
        _prevout.value = null
    }

    fun fetchPrevout(network: NetworkType, txid: String, vout: Long) {
        _prevout.value = null
        viewModelScope.launch {
            try {
                val tx = api(network).tx(txid.trim().lowercase())
                val out = tx.vout.getOrNull(vout.toInt())
                    ?: throw IllegalArgumentException("Output $vout not found in that transaction")
                _prevout.value = PrevoutInfo(
                    valueSats = out.value,
                    scriptPubKeyHex = out.scriptpubkey ?: "",
                    address = out.scriptpubkey_address,
                )
            } catch (e: Exception) {
                _rawBuild.value = _rawBuild.value.copy(error = friendly(e))
            }
        }
    }

    // ================================================================ helpers

    private fun friendly(e: Throwable): String = when (e) {
        is com.bitcoinwallet.core.wallet.SendException,
        is com.bitcoinwallet.core.psbt.PsbtException,
        is com.bitcoinwallet.core.explorer.ExplorerException,
        is com.bitcoinwallet.core.wallet.DescriptorException,
        is IllegalArgumentException,
        -> e.message ?: e.toString()
        else -> e.message ?: e.toString()
    }
}
