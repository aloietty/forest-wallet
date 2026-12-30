package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.NetworkTag
import com.bitcoinwallet.app.ui.components.QrCode
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.core.util.Units
import com.bitcoinwallet.core.wallet.Accounts

@Composable
fun ReceiveScreen(vm: MainViewModel, walletId: String, onBack: () -> Unit) {
    val wallets by vm.wallets.collectAsState()
    val wallet = wallets.firstOrNull { it.id == walletId } ?: return

    val account = Accounts.fromWallet(wallet)
    // Fixed-key taproot wallets (studio descriptors, single-key imports) have
    // exactly ONE address by design — no cursor, no index sequence.
    val fixed = account is com.bitcoinwallet.core.wallet.FixedKeyAccount
    val index = if (fixed) 0 else kotlin.math.max(wallet.lastUsedReceive, wallet.receiveCursor - 1) + 1
    val address = account.address(0, index)

    var showTrackDialog by remember { mutableStateOf(false) }
    var trackMode by remember { mutableStateOf(0) } // 0 = by number, 1 = by address
    var trackChain by remember { mutableStateOf(0) } // 0 = receive, 1 = change
    var numberText by remember { mutableStateOf("") }
    var pasteAddress by remember { mutableStateOf("") }
    val givenOut by vm.givenOut.collectAsState()
    val trackCheck by vm.trackCheck.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Receive", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(24.dp))
            QrCode(content = address, size = 260.dp)
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                NetworkTag(wallet.network)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (fixed) "single address" else "address #${index + 1}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                address,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Spacer(Modifier.height(16.dp))
            CopyableMono(address, label = "address")
            Spacer(Modifier.height(12.dp))
            if (!fixed) {
                OutlinedButton(
                    onClick = { vm.advanceReceiveCursor(walletId) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Show a new address")
                }
            }
            Spacer(Modifier.height(14.dp))
            SectionCard {
                Text(
                    if (fixed) {
                        "This wallet has a single address by design — the taproot address of its fixed " +
                            "internal key (the studio's policy key). It never changes and never rolls " +
                            "to a new one: every payment to this wallet lands on this same address, and " +
                            "privacy comes from the taproot tree staying hidden, not from fresh addresses."
                    } else {
                        "This address is generated fresh from your wallet and has not been used before. " +
                            "Funds sent to it appear after the next refresh."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(14.dp))
            OutlinedButton(
                onClick = {
                    vm.clearTrackCheck()
                    showTrackDialog = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("＋ Track a given-out address")
            }
            val mine = givenOut.filter { it.walletId == walletId }
            if (mine.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                SectionCard(Modifier.fillMaxWidth()) {
                    Text("Given-out addresses", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Watched on every sync — funds sent to them show up in balance, history and UTXOs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    mine.forEach { e ->
                        Spacer(Modifier.height(10.dp))
                        Column(Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "#${e.index + 1} · ${if (e.chain == 0) "receive" else "change"}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                TextButton(onClick = { vm.removeGivenOut(e) }) { Text("Stop tracking") }
                            }
                            Text(
                                e.address,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                if (e.txCount > 0) {
                                    "${e.txCount} txs · ${Units.toBtcString(e.balanceSats)} BTC" +
                                        (if (e.hasMempool) " (incl. mempool)" else "")
                                } else {
                                    "No activity yet — checked on every sync"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (e.txCount > 0) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }

        if (showTrackDialog) {
            val n = numberText.toLongOrNull()
            val check = trackCheck
            AlertDialog(
                onDismissRequest = { showTrackDialog = false; vm.clearTrackCheck() },
                title = { Text("Track a given-out address") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            "Tell the wallet you handed out one of its addresses — e.g. a far-out one " +
                                "like #514 that the usual scan does not reach. It verifies the address is " +
                                "yours and checks the chain and mempool for it on every sync.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row {
                            SelectableChip("By number", trackMode == 0, onClick = { trackMode = 0 })
                            Spacer(Modifier.width(8.dp))
                            SelectableChip("By address", trackMode == 1, onClick = { trackMode = 1 })
                        }
                        if (trackMode == 0) {
                            Spacer(Modifier.height(10.dp))
                            Row {
                                SelectableChip("Receive", trackChain == 0, onClick = { trackChain = 0 })
                                Spacer(Modifier.width(8.dp))
                                SelectableChip("Change", trackChain == 1, onClick = { trackChain = 1 })
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = numberText,
                                onValueChange = { numberText = it.filter { c -> c.isDigit() }.take(5) },
                                label = { Text("Address number as shown (e.g. 514)") },
                                singleLine = true,
                            )
                            if (n != null && n in 1..10_000L) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "That is:",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    account.address(trackChain, (n - 1).toInt()),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                )
                                Text(
                                    "Make sure this matches the address you gave out.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = pasteAddress,
                                onValueChange = { pasteAddress = it },
                                label = { Text("Address you gave out") },
                                singleLine = true,
                            )
                        }
                        if (check.busy) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "Checking the chain and mempool…",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        } else if (check.error != null) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                check.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else if (check.entry != null) {
                            val e = check.entry
                            Spacer(Modifier.height(10.dp))
                            Text(
                                if (e.txCount > 0) {
                                    "✓ Address #${e.index + 1} (${if (e.chain == 0) "receive" else "change"}) is yours: " +
                                        "${e.txCount} txs, ${Units.toBtcString(e.balanceSats)} BTC" +
                                        (if (e.hasMempool) " (incl. mempool)" else "") +
                                        ". Syncing the wallet now so it appears in balance and history."
                                } else {
                                    "✓ Address #${e.index + 1} (${if (e.chain == 0) "receive" else "change"}) is yours. " +
                                        "No activity yet — it will be checked on every sync, and funds sent " +
                                        "to it will show up in balance, history and UTXOs."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !check.busy && (
                            if (trackMode == 0) (n != null && n in 1..10_000L) else pasteAddress.isNotBlank()
                            ),
                        onClick = {
                            if (trackMode == 0) {
                                vm.trackGivenAddress(walletId, null, n, trackChain)
                            } else {
                                vm.trackGivenAddress(walletId, pasteAddress.trim(), null, 0)
                            }
                        },
                    ) { Text("Check & track") }
                },
                dismissButton = {
                    TextButton(onClick = { showTrackDialog = false; vm.clearTrackCheck() }) { Text("Close") }
                },
            )
        }
    }
}
