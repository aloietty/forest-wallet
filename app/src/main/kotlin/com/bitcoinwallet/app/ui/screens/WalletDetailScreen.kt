package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.AmountBtc
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.KindTag
import com.bitcoinwallet.app.ui.components.NetworkTag
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.core.util.Units
import com.bitcoinwallet.core.wallet.HistoryRow
import java.text.SimpleDateFormat
import androidx.compose.ui.text.font.FontFamily
import java.util.Date
import java.util.Locale

@Composable
fun WalletDetailScreen(
    vm: MainViewModel,
    walletId: String,
    onSend: () -> Unit,
    onReceive: () -> Unit,
    onExport: () -> Unit,
    onUtxos: () -> Unit,
    onStats: () -> Unit,
    onSaved: () -> Unit,
    onKeys: () -> Unit,
    onSecurity: () -> Unit,
    onConnection: () -> Unit,
    onTx: (String) -> Unit,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
) {
    val wallets by vm.wallets.collectAsState()
    val broadcasts by vm.broadcastRecords.collectAsState()
    val states by vm.walletStates.collectAsState()
    val price by vm.btcPrice.collectAsState()
    val fiat by vm.fiatCurrency.collectAsState()

    val wallet = wallets.firstOrNull { it.id == walletId }
    val state = states[walletId]

    val autoSync by vm.autoSyncOnOpen.collectAsState()

    LaunchedEffect(walletId) { if (autoSync) vm.refreshWallet(walletId) }

    var menuOpen by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleteWait by remember { mutableStateOf(5) }
    val unlocked by vm.unlockedWallets.collectAsState()
    var askDeletePassword by remember { mutableStateOf(false) }
    var askUnlock by remember { mutableStateOf(false) }

    // The delete confirmation cannot be pressed for 5 seconds after it opens.
    LaunchedEffect(confirmDelete) {
        if (confirmDelete) {
            deleteWait = 5
            repeat(5) {
                delay(1000)
                deleteWait -= 1
            }
        }
    }
    var confirmRestoreHidden by remember { mutableStateOf(false) }
    var confirmClearHistory by remember { mutableStateOf(false) }

    if (wallet == null) {
        // Deleted or unknown: bounce back.
        LaunchedEffect(walletId) { onDeleted() }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(wallet.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { vm.refreshWallet(walletId) }, enabled = state?.syncing != true) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Menu")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("UTXOs & coin control") }, onClick = { menuOpen = false; onUtxos() })
                        DropdownMenuItem(text = { Text("Statistics & health") }, onClick = { menuOpen = false; onStats() })
                        DropdownMenuItem(text = { Text("Saved transactions") }, onClick = { menuOpen = false; onSaved() })
                        DropdownMenuItem(text = { Text("Keys & addresses") }, onClick = { menuOpen = false; onKeys() })
                        DropdownMenuItem(text = { Text("Security & password") }, onClick = { menuOpen = false; onSecurity() })
                        DropdownMenuItem(text = { Text("Server connection") }, onClick = { menuOpen = false; onConnection() })
                        if (wallet.encrypted && unlocked.contains(wallet.id)) {
                            DropdownMenuItem(
                                text = { Text("Lock wallet (session)") },
                                onClick = { menuOpen = false; vm.lockWallet(walletId) },
                            )
                        }
                        DropdownMenuItem(text = { Text("Rename wallet") }, onClick = { menuOpen = false; showRename = true })
                        DropdownMenuItem(text = { Text("Wallet details & export") }, onClick = { menuOpen = false; onExport() })
                        DropdownMenuItem(
                            text = { Text("Delete wallet", color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuOpen = false
                                if (vm.walletNeedsPassword(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.DELETE_WALLET)) {
                                    askDeletePassword = true
                                } else {
                                    confirmDelete = true
                                }
                            },
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NetworkTag(wallet.network)
                    if (wallet.kind == com.bitcoinwallet.core.wallet.WalletKind.MULTISIG) {
                        KindTag(wallet.kind, wallet.m, wallet.cosigners.size)
                    } else {
                        KindTag(wallet.kind)
                        Tag(wallet.scriptType.displayName, MaterialTheme.colorScheme.tertiary)
                    }
                    if (wallet.encrypted) {
                        Tag(
                            if (unlocked.contains(wallet.id)) "🔒 encrypted · unlocked" else "🔒 locked",
                            MaterialTheme.colorScheme.outline,
                        )
                    } else if (wallet.passwordHash != null) {
                        Tag("🔑 password", MaterialTheme.colorScheme.outline)
                    }
                    when (wallet.connection.mode) {
                        com.bitcoinwallet.core.wallet.ConnectionMode.OFFLINE ->
                            Tag("✈ offline", MaterialTheme.colorScheme.outline)
                        com.bitcoinwallet.core.wallet.ConnectionMode.ELECTRUM ->
                            Tag("electrum", MaterialTheme.colorScheme.outline)
                        else -> {}
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (state?.syncing == true && state.balanceSats == null) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(18.dp))
                } else {
                    AmountBtc(
                        sats = state?.balanceSats ?: 0,
                        // Testnet coins have no fiat value — only mainnet shows prices.
                        secondary = price
                            ?.takeIf { wallet.network == com.bitcoinwallet.core.NetworkType.MAINNET }
                            ?.let { Units.fiatString(state?.balanceSats ?: 0, it, fiat) }
                            ?: (state?.history?.size?.let { "$it transactions" }),
                    )
                }
                state?.error?.let {
                    Spacer(Modifier.height(10.dp))
                    ErrorBox(it)
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onReceive,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    ) {
                        Text("Receive")
                    }
                    OutlinedButton(
                        onClick = onSend,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Send")
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state?.offline == true) {
                    item {
                        SectionCard {
                            Text(
                                "Offline — showing cached balance and history from the last sync",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                    }
                }
                if (wallet.taprootTree.isNotEmpty()) {
                    item {
                        val summaries = remember(wallet.id, wallet.taprootTree) {
                            runCatching {
                                val node = com.bitcoinwallet.core.taproot.TrDescriptors
                                    .parseTreeFragment(wallet.taprootTree)
                                fun leavesOf(n: com.bitcoinwallet.core.taproot.TrNode): List<com.bitcoinwallet.core.taproot.TrNode.Leaf> =
                                    when (n) {
                                        is com.bitcoinwallet.core.taproot.TrNode.Leaf -> listOf(n)
                                        is com.bitcoinwallet.core.taproot.TrNode.Branch -> leavesOf(n.left) + leavesOf(n.right)
                                    }
                                leavesOf(node).mapNotNull { leaf ->
                                    com.bitcoinwallet.core.taproot.Tapscript.describeAny(leaf.policy.script())
                                }
                            }.getOrDefault(emptyList())
                        }
                        SectionCard {
                            Text(
                                "Taproot policy",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(4.dp))
                            summaries.forEachIndexed { i, s ->
                                Text(
                                    "• " + s,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                if (wallet.canSign) {
                                    "Spendable through the key path or any condition above — " +
                                        "choose the spending path on the Send screen. Timelocked " +
                                        "conditions need their timer matured; secret conditions " +
                                        "ask for their preimage when you spend."
                                } else {
                                    "Watch-only: this device holds no key for the key path. You can " +
                                        "still build a spend through a condition on the Send screen and " +
                                        "export the PSBT for another signer — or import the descriptor " +
                                        "with its private keys to sign here."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                val history = state?.history.orEmpty()
                if (history.isEmpty()) {
                    item {
                        SectionCard {
                            Text(
                                if (state?.lastSyncMs != null) "No transactions yet" else "Loading history…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    }
                } else {
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "History",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row {
                                if (history.isNotEmpty()) {
                                    TextButton(
                                        onClick = { confirmClearHistory = true },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                                    ) {
                                        Text("Clear", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                if (wallet.hiddenTxids.isNotEmpty()) {
                                    TextButton(
                                        onClick = { confirmRestoreHidden = true },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                                    ) {
                                        Text(
                                            "Restore hidden (${wallet.hiddenTxids.size})",
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    val replacedTxids = broadcasts
                        .mapNotNull { r -> r.replacedByTxid?.let { r.txid } }
                        .toSet()
                    items(history, key = { it.txid + it.amountSats }) { row ->
                        HistoryRowCard(row, replaced = row.txid in replacedTxids) { onTx(row.txid) }
                    }
                }
            }
        }
    }

    if (askDeletePassword) {
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Password required",
            supportingText = "Deleting this wallet is protected by its password.",
            verify = { pw ->
                vm.authorize(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.DELETE_WALLET, pw) == null
            },
            onDismiss = { askDeletePassword = false },
        )
    }
    if (askUnlock) {
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Unlock wallet",
            supportingText = "This wallet file is encrypted. Enter its password to sign or reveal secrets this session.",
            verify = { pw -> vm.unlockWallet(walletId, pw) == null },
            onDismiss = { askUnlock = false },
        )
    }

    if (showRename) {
        var name by remember(wallet.id) { mutableStateOf(wallet.name) }
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Rename wallet") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Wallet name") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.renameWallet(walletId, name)
                    showRename = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text("Cancel") } },
        )
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("Clear history?") },
            text = {
                Text(
                    "All ${state?.history.orEmpty().size} listed transaction(s) disappear from this wallet's history on this device. " +
                        "Balance and coins are not affected, and new transactions still show up. " +
                        "You can bring everything back with \u201cRestore hidden\u201d.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearHistory = false
                    vm.clearHistory(walletId)
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClearHistory = false }) { Text("Cancel") } },
        )
    }

    if (confirmRestoreHidden) {
        // Hidden transactions with their cached details; newest first.
        val hiddenRows = remember(wallet.id, wallet.hiddenTxids) { vm.hiddenTxRows(walletId) }
        var selectedHidden by remember(wallet.hiddenTxids) {
            mutableStateOf(hiddenRows.map { it.first }.toSet())
        }
        val fmt = remember { SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault()) }
        AlertDialog(
            onDismissRequest = { confirmRestoreHidden = false },
            title = { Text("Restore hidden transactions") },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "Pick the transactions to bring back to the history list. Unchecked ones stay hidden.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    hiddenRows.forEach { (txid, row) ->
                        val incoming = (row?.amountSats ?: 0L) > 0
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(
                                    value = txid in selectedHidden,
                                    onValueChange = { on ->
                                        selectedHidden = if (on) selectedHidden + txid else selectedHidden - txid
                                    },
                                )
                                .padding(vertical = 6.dp),
                        ) {
                            Checkbox(checked = txid in selectedHidden, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (row == null) "Unknown transaction"
                                    else (if (incoming) "Received " else "Sent ") +
                                        Units.toBtcString(kotlin.math.abs(row.amountSats)) + " BTC",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    row?.timestamp?.let { fmt.format(Date(it * 1000)) }
                                        ?: if (row?.confirmed == true) "confirmed" else "unknown date",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    txid.take(18) + "…",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        confirmRestoreHidden = false
                        vm.unhideAllTransactions(walletId)
                    }) { Text("All") }
                    TextButton(
                        onClick = {
                            confirmRestoreHidden = false
                            vm.restoreTransactions(walletId, selectedHidden)
                        },
                        enabled = selectedHidden.isNotEmpty() && selectedHidden.size < hiddenRows.size,
                    ) { Text("Selected (${selectedHidden.size})") }
                }
            },
            dismissButton = { TextButton(onClick = { confirmRestoreHidden = false }) { Text("Cancel") } },
        )
    }

    if (confirmDelete && !askDeletePassword) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete wallet?") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "⚠  Your funds",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        when (wallet.kind) {
                            com.bitcoinwallet.core.wallet.WalletKind.MULTISIG ->
                                "This is a multisig wallet. To ever move these funds again you need " +
                                    "the recovery phrase of every required cosigner. If you don't have " +
                                    "all of them, the funds will be unreachable — permanently."
                            com.bitcoinwallet.core.wallet.WalletKind.WATCH_ONLY ->
                                "This wallet has no private keys on this device. Re-import the xpub " +
                                    "to watch the same addresses and balance again."
                            else ->
                                "Without the recovery phrase (and passphrase, if you used one), the " +
                                    "funds in this wallet will be unreachable — permanently."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "⚠  This device",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        "History, transaction labels, frozen UTXOs, hidden transactions, given-out " +
                            "addresses and sync state of this wallet are removed from this device.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "⚠  The blockchain",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        "Deleting here does not delete the wallet from the blockchain or any other " +
                            "device — the transactions stay public and the funds stay where they are.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "⚠  No undo",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        "There is no undo button. To use this wallet again you must re-import it " +
                            "from the recovery phrase or xpub.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        vm.deleteWallet(walletId)
                        onDeleted()
                    },
                    enabled = deleteWait <= 0,
                ) {
                    Text(
                        if (deleteWait > 0) "Delete (${deleteWait}s)" else "Delete",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }
}

@Composable
private fun HistoryRowCard(row: HistoryRow, replaced: Boolean = false, onClick: () -> Unit = {}) {
    val incoming = row.amountSats > 0
    val fmt = remember { SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault()) }
    SectionCard(modifier = Modifier.clickable { onClick() }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (incoming) "Received" else "Sent",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(8.dp))
                    when {
                        replaced -> Tag("replaced by RBF", MaterialTheme.colorScheme.error)
                        !row.confirmed -> Tag("unconfirmed", MaterialTheme.colorScheme.tertiary)
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    row.timestamp?.let { fmt.format(Date(it * 1000)) } ?: "pending",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    if (row.amountSats == 0L) "—"
                    else (if (incoming) "+" else "−") + Units.toBtcString(kotlin.math.abs(row.amountSats)) + " BTC",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (incoming) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                )
                row.feeSats?.let {
                    Text(
                        "fee " + Units.toBtcString(it) + " BTC",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
