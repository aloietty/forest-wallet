package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.EmptyState
import com.bitcoinwallet.app.ui.components.KindTag
import com.bitcoinwallet.app.ui.components.NetworkTag
import com.bitcoinwallet.core.util.Units
import com.bitcoinwallet.core.wallet.WalletData

@Composable
fun WalletListScreen(
    vm: MainViewModel,
    onOpen: (String) -> Unit,
    onCreate: () -> Unit,
    onImport: () -> Unit,
    onMultisig: () -> Unit,
    onSettings: () -> Unit,
    onTools: () -> Unit,
) {
    val wallets by vm.wallets.collectAsState()
    val states by vm.walletStates.collectAsState()
    val price by vm.btcPrice.collectAsState()
    val fiat by vm.fiatCurrency.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Wallets", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onTools) {
                        Icon(Icons.Filled.Build, contentDescription = "Tools")
                    }
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (wallets.isEmpty()) {
                EmptyState(
                    title = "No wallets yet",
                    body = "Create a new wallet, import an existing one,\nor set up a multisig wallet.",
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(wallets, key = { it.id }) { wallet ->
                        WalletRow(
                            wallet = wallet,
                            state = states[wallet.id],
                            price = price,
                            fiat = fiat,
                            onClick = { onOpen(wallet.id) },
                        )
                    }
                    item {
                        AddWalletCard(onCreate = onCreate, onImport = onImport, onMultisig = onMultisig)
                    }
                }
            }
        }
    }
}

@Composable
private fun WalletRow(
    wallet: WalletData,
    state: MainViewModel.WalletUiState?,
    price: Double?,
    fiat: String,
    onClick: () -> Unit,
) {
    com.bitcoinwallet.app.ui.components.SectionCard(modifier = Modifier.clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Box(
                Modifier
                    .size(40.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("₿", fontSize = 20.sp, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    wallet.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NetworkTag(wallet.network)
                    if (wallet.kind == com.bitcoinwallet.core.wallet.WalletKind.MULTISIG) {
                        KindTag(wallet.kind, wallet.m, wallet.cosigners.size)
                    } else {
                        KindTag(wallet.kind)
                    }
                    if (wallet.encrypted) {
                        com.bitcoinwallet.app.ui.components.Tag(
                            "🔒",
                            MaterialTheme.colorScheme.outline,
                        )
                    }
                    when (wallet.connection.mode) {
                        com.bitcoinwallet.core.wallet.ConnectionMode.OFFLINE ->
                            com.bitcoinwallet.app.ui.components.Tag("✈ offline", MaterialTheme.colorScheme.outline)
                        com.bitcoinwallet.core.wallet.ConnectionMode.ELECTRUM ->
                            com.bitcoinwallet.app.ui.components.Tag("electrum", MaterialTheme.colorScheme.outline)
                        else -> {}
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                if (state?.syncing == true) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text(
                        state?.balanceSats?.let { Units.toBtcString(it) + " BTC" } ?: "—",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    state?.balanceSats?.let { sats ->
                        // Testnet coins have no fiat value — only mainnet shows prices.
                        price?.takeIf { wallet.network == com.bitcoinwallet.core.NetworkType.MAINNET }?.let { p ->
                            Text(
                                Units.fiatString(sats, p, fiat),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddWalletCard(
    onCreate: () -> Unit,
    onImport: () -> Unit,
    onMultisig: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    com.bitcoinwallet.app.ui.components.SectionCard(modifier = Modifier.clickable { expanded = true }) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "Add wallet",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("New wallet (new seed)") }, onClick = { expanded = false; onCreate() })
            DropdownMenuItem(text = { Text("Import wallet") }, onClick = { expanded = false; onImport() })
            DropdownMenuItem(text = { Text("Multisig wallet") }, onClick = { expanded = false; onMultisig() })
        }
    }
}
