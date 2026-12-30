package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.wallet.ConnectionConfig
import com.bitcoinwallet.core.wallet.ConnectionMode

/**
 * Per-wallet blockchain connection: public server, private Electrum server,
 * or fully offline — like Sparrow's online/offline modes, but per wallet.
 */
@Composable
fun ConnectionScreen(vm: MainViewModel, walletId: String, onBack: () -> Unit) {
    val wallets by vm.wallets.collectAsState()
    val wallet = wallets.firstOrNull { it.id == walletId } ?: run { onBack(); return }
    val test by vm.connTest.collectAsState()

    val stored = wallet.connection
    var mode by rememberSaveable { mutableStateOf(stored.mode.name) }
    // public server choice: "", "mempool", "blockstream", or a custom URL
    val initialChoice = when {
        stored.mode != ConnectionMode.PUBLIC_SERVER || stored.esploraUrl.isBlank() -> "mempool"
        stored.esploraUrl.contains("blockstream") -> "blockstream"
        else -> "custom"
    }
    var publicChoice by rememberSaveable { mutableStateOf(initialChoice) }
    var customUrl by rememberSaveable { mutableStateOf(if (publicChoice == "custom") stored.esploraUrl else "") }
    var host by rememberSaveable { mutableStateOf(stored.electrumHost) }
    var port by rememberSaveable { mutableStateOf(if (stored.electrumPort == 0) "50001" else stored.electrumPort.toString()) }
    var tls by rememberSaveable { mutableStateOf(stored.electrumTls) }

    val blockstreamBase = if (wallet.network == NetworkType.MAINNET) {
        "https://blockstream.info"
    } else if (wallet.network == NetworkType.TESTNET4) {
        "https://blockstream.info/testnet4"
    } else {
        "https://blockstream.info/testnet"
    }

    fun buildConfig(): ConnectionConfig = when (mode) {
        ConnectionMode.PUBLIC_SERVER.name -> ConnectionConfig(
            mode = ConnectionMode.PUBLIC_SERVER,
            esploraUrl = when (publicChoice) {
                "mempool" -> ""
                "blockstream" -> blockstreamBase
                else -> customUrl.trim()
            },
        )
        ConnectionMode.ELECTRUM.name -> ConnectionConfig(
            mode = ConnectionMode.ELECTRUM,
            electrumHost = host.trim(),
            electrumPort = port.toIntOrNull() ?: 50001,
            electrumTls = tls,
        )
        else -> ConnectionConfig(mode = ConnectionMode.OFFLINE)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Server connection", fontWeight = FontWeight.SemiBold) },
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
            SectionCard {
                Text("How this wallet syncs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Each wallet can use its own server, so different wallets never share " +
                        "their addresses with the same observer.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ConnectionMode.PUBLIC_SERVER.name to "Public server",
                        ConnectionMode.ELECTRUM.name to "Electrum server",
                        ConnectionMode.OFFLINE.name to "Offline",
                    ).chunked(2).forEach { rowModes ->
                        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                            rowModes.forEach { (name, label) ->
                                SelectableChip(label, mode == name, onClick = { mode = name })
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            when (mode) {
                ConnectionMode.PUBLIC_SERVER.name -> {
                    SectionCard {
                        Text("Public Esplora server", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Convenient, but the server operator can see and link this wallet's addresses. " +
                                "For privacy use an Electrum server you control.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                            listOf(
                                "mempool" to "mempool.space (default)",
                                "blockstream" to "blockstream.info",
                                "custom" to "Custom server",
                            ).chunked(2).forEach { rowChoices ->
                                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                                    rowChoices.forEach { (id, label) ->
                                        SelectableChip(label, publicChoice == id, onClick = { publicChoice = id })
                                    }
                                }
                            }
                        }
                        if (publicChoice == "custom") {
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = customUrl,
                                onValueChange = { customUrl = it },
                                label = { Text("Esplora base URL (https://…)") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                        }
                    }
                }
                ConnectionMode.ELECTRUM.name -> {
                    SectionCard {
                        Text("Electrum server", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Your own electrs / ElectrumX / Fulcrum node, or a private Electrum server you trust. " +
                                "Balances, history, fees and broadcasting all use this connection.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = host,
                            onValueChange = { host = it },
                            label = { Text("Host (e.g. 192.168.1.10 or electrum.example.com)") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = port,
                            onValueChange = { port = it.filter { c -> c.isDigit() } },
                            label = { Text("Port (50001 plain / 50002 TLS)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = tls, onCheckedChange = { tls = it })
                            Spacer(Modifier.padding(4.dp))
                            Text("TLS (SSL), usually port 50002")
                        }
                        if (host.isBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Tip: electrum.blockstream.info:50001 (mainnet, plain) or :60001 (testnet) " +
                                    "are public Electrum servers you can try.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                ConnectionMode.OFFLINE.name -> {
                    SectionCard {
                        Text("Offline mode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "This wallet will never contact a server. Balance and history show the last " +
                                "synced state; receiving addresses, building, signing and PSBT export all work. " +
                                "Broadcasting is blocked — export the signed transaction and send it from an " +
                                "online device. Safest mode for a signing-only wallet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            test.message?.let {
                Text(
                    it,
                    color = if (test.ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
            }

            Row {
                OutlinedButton(
                    onClick = { vm.testConnection(wallet.network, buildConfig()) },
                    enabled = !test.busy && (mode != ConnectionMode.ELECTRUM.name || host.isNotBlank()),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (test.busy) "Testing…" else "Test connection")
                }
                Spacer(Modifier.padding(4.dp))
                Button(
                    onClick = {
                        vm.updateConnection(walletId, buildConfig())
                        onBack()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save", fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
