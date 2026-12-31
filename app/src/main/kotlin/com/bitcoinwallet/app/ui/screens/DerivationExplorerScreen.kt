package com.bitcoinwallet.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.LoadingRow
import com.bitcoinwallet.app.ui.components.NetworkPicker
import com.bitcoinwallet.app.ui.components.PrimaryBigButton
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SecureWindowEffect
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.util.Units

/**
 * BIP-39 derivation path explorer: checks the four standard account paths
 * (legacy / nested / native segwit / taproot) of a recovery phrase for funds
 * and derives addresses for arbitrary custom paths.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DerivationExplorerScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.derivation.collectAsState()
    val wallets by vm.wallets.collectAsState()

    var seed by androidx.compose.runtime.remember { mutableStateOf("") }
    var passphrase by androidx.compose.runtime.remember { mutableStateOf("") }
    var network by rememberSaveable { mutableStateOf(NetworkType.TESTNET4) }
    var customPath by rememberSaveable { mutableStateOf("") }
    var showSeedPicker by rememberSaveable { mutableStateOf(false) }
    var expandedRow by rememberSaveable { mutableStateOf(-1) }
    val lifecycleOwner = LocalLifecycleOwner.current
    SecureWindowEffect(enabled = seed.isNotEmpty() || passphrase.isNotEmpty())

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                seed = ""
                passphrase = ""
                showSeedPicker = false
                expandedRow = -1
                vm.resetDerivation()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            seed = ""
            passphrase = ""
            vm.resetDerivation()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Derivation explorer") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard {
                Text("Recovery phrase", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = seed,
                    onValueChange = { seed = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("12, 15, 18, 21 or 24 words") },
                    minLines = 2,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("BIP-39 passphrase (optional)") },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showSeedPicker = true }) { Text("Use a saved phrase") }
                }
                Spacer(Modifier.height(8.dp))
                Text("Network", style = MaterialTheme.typography.labelLarge)
                NetworkPicker(selected = network, onSelect = { network = it })
                Spacer(Modifier.height(12.dp))
                PrimaryBigButton(
                    text = if (state.busy) "Scanning…" else "Scan standard paths",
                    enabled = !state.busy && seed.isNotBlank(),
                    onClick = { vm.scanDerivationPaths(seed, passphrase, network) },
                )
            }

            state.error?.let { ErrorBox(it) }
            if (state.busy) LoadingRow("Checking addresses on $network…")

            // ---------------- custom path
            SectionCard {
                Text("Custom path", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Derive addresses for any path, e.g. m/84'/0'/0' or m/0'/0/0 (old Electrum).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = customPath,
                    onValueChange = { customPath = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("m/…") },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    enabled = !state.busy && seed.isNotBlank() && customPath.isNotBlank(),
                    onClick = { vm.scanCustomPath(seed, passphrase, network, customPath) },
                ) { Text("Derive 5 addresses") }
            }

            // ---------------- scan results
            for ((i, row) in state.rows.withIndex()) {
                SectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(row.title, fontWeight = FontWeight.Bold)
                        if (row.error == null) {
                            if (row.usedCount > 0) {
                                Tag(
                                    "${row.usedCount} used",
                                    MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Tag("unused", MaterialTheme.colorScheme.outline)
                            }
                        }
                    }
                    Text(
                        row.path,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (row.error != null) {
                        Spacer(Modifier.height(6.dp))
                        ErrorBox(row.error)
                    } else {
                        if (row.receivedTotal > 0) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Received ${Units.toBtcString(row.receivedTotal)} BTC total" +
                                    if (row.balanceTotal > 0) " · balance ${Units.toBtcString(row.balanceTotal)} BTC" else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        TextButton(onClick = { expandedRow = if (expandedRow == i) -1 else i }) {
                            Text(
                                if (expandedRow == i) "Hide addresses" else
                                    "Show ${row.addresses.size} addresses",
                            )
                        }
                        AnimatedVisibility(visible = expandedRow == i) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (a in row.addresses) {
                                    Column {
                                        Text(
                                            "index ${a.index}" +
                                                if (a.txCount > 0) "  ·  ${a.txCount} txs" else "",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        CopyableMono(text = a.address, label = "address")
                                    }
                                }
                                if (row.xpub.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text("Account xpub", style = MaterialTheme.typography.labelMedium)
                                    CopyableMono(text = row.xpub, label = "xpub")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showSeedPicker) {
        val withSeed = wallets.filter { it.mnemonic != null }
        AlertDialog(
            onDismissRequest = { showSeedPicker = false },
            title = { Text("Use a saved phrase") },
            text = {
                if (withSeed.isEmpty()) {
                    Text("No wallets on this device keep their recovery phrase.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (w in withSeed) {
                            TextButton(onClick = {
                                seed = w.mnemonic ?: ""
                                network = w.network
                                showSeedPicker = false
                            }) { Text("${w.name} (${w.network.displayName})") }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSeedPicker = false }) { Text("Close") }
            },
        )
    }
}
