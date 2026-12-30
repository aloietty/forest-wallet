package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.KeyValueRow
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.core.util.Units

/** Transaction history analyzer + wallet health dashboard. */
@Composable
fun WalletStatsScreen(vm: MainViewModel, walletId: String, onBack: () -> Unit) {
    val wallets by vm.wallets.collectAsState()
    val wallet = wallets.firstOrNull { it.id == walletId } ?: return
    val states by vm.walletStates.collectAsState()
    val utxoStates by vm.utxoStates.collectAsState()
    val state = states[walletId]

    LaunchedEffect(walletId) { vm.loadUtxos(walletId) }

    val history = state?.history.orEmpty()
    val received = history.filter { it.amountSats > 0 }.sumOf { it.amountSats }
    val sent = -history.filter { it.amountSats < 0 }.sumOf { it.amountSats }
    val fees = history.mapNotNull { it.feeSats }.sum()
    val pending = history.count { !it.confirmed }
    val largest = history.maxByOrNull { kotlin.math.abs(it.amountSats) }
    val smallest = history.filter { it.amountSats > 0 }.minByOrNull { it.amountSats }
    val utxos = utxoStates[walletId]?.utxos.orEmpty()
    val frozenCount = utxos.count { it.frozen }
    val smallUtxos = utxos.count { it.valueSats < 10_000 }
    val addressesUsed = (wallet.lastUsedReceive + 1).coerceAtLeast(0) + (wallet.lastUsedChange + 1).coerceAtLeast(0)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Statistics & health", fontWeight = FontWeight.SemiBold) },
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
                .padding(horizontal = 16.dp),
        ) {
            // ---------------- history analysis
            SectionCard {
                Text("History analysis", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                KeyValueRow("Total received", "${Units.toBtcString(received)} BTC")
                KeyValueRow("Total sent", "${Units.toBtcString(sent)} BTC")
                KeyValueRow("Total fees", "${Units.toBtcString(fees)} BTC (${Units.toSatsString(fees)} sats)")
                KeyValueRow("Transactions", history.size.toString())
                largest?.let {
                    KeyValueRow("Largest tx", "${Units.toBtcString(kotlin.math.abs(it.amountSats))} BTC")
                }
                smallest?.let { KeyValueRow("Smallest receive", "${Units.toBtcString(it.amountSats)} BTC") }
                val avgFee = if (history.isNotEmpty()) fees / history.size else 0
                KeyValueRow("Average fee / tx", "$avgFee sats")
            }

            Spacer(Modifier.height(12.dp))

            // ---------------- health dashboard
            SectionCard {
                Text("Wallet health", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                KeyValueRow("Balance", "${Units.toBtcString(state?.balanceSats ?: 0)} BTC")
                KeyValueRow("UTXOs", utxos.size.toString())
                KeyValueRow("Frozen UTXOs", frozenCount.toString())
                KeyValueRow("Addresses used", addressesUsed.toString())
                KeyValueRow("Pending transactions", pending.toString())
                KeyValueRow("Watch-only", if (wallet.canSign) "No" else "Yes", valueMono = false)
                KeyValueRow(
                    "Backup",
                    if (wallet.mnemonic != null || wallet.accountXprv != null || wallet.cosigners.any { it.xprv != null }) {
                        "spending key on this device"
                    } else {
                        "watch-only"
                    },
                    valueMono = false,
                )
            }

            Spacer(Modifier.height(12.dp))

            // ---------------- warnings
            val warnings = buildList {
                if (utxos.size > 50) add("High number of UTXOs (${utxos.size}) — consider consolidating when fees are low.")
                if (smallUtxos > 10) add("Many small UTXOs ($smallUtxos under 10k sats) — they may cost more to spend than they are worth.")
                if (frozenCount > 0) add("$frozenCount UTXO(s) frozen — excluded from automatic coin selection.")
                if (pending > 3) add("$pending pending transactions — check for stuck spends.")
                if (wallet.canSign && wallet.kind == com.bitcoinwallet.core.wallet.WalletKind.SINGLE_SIG && wallet.mnemonic != null) {
                    add("This device holds the spending key — for large amounts consider a watch-only wallet + offline signer.")
                }
                if (history.size > 0 && state?.balanceSats == 0L) add("Balance is zero — make sure you have a recent backup before deleting this wallet.")
            }
            SectionCard {
                Text("Notes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                if (warnings.isEmpty()) {
                    Text(
                        "Nothing to worry about — the wallet looks healthy.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    warnings.forEach { w ->
                        Tag("• $w", MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
            utxoStates[walletId]?.error?.let {
                Spacer(Modifier.height(12.dp))
                ErrorBox(it)
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
