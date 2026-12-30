package com.bitcoinwallet.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.wallet.ConnectionConfig
import com.bitcoinwallet.core.wallet.ConnectionMode

/**
 * Compact per-wallet connection picker for wallet creation / import: choose the
 * server mode BEFORE the wallet exists, so a wallet meant to stay offline never
 * sends a single address to a public server.
 */
@Composable
fun ConnectionModePicker(
    network: NetworkType,
    onChange: (ConnectionConfig) -> Unit,
) {
    var mode by rememberSaveable { mutableStateOf(ConnectionMode.PUBLIC_SERVER.name) }
    var publicChoice by rememberSaveable { mutableStateOf("mempool") }
    var customUrl by rememberSaveable { mutableStateOf("") }
    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("50001") }
    var tls by rememberSaveable { mutableStateOf(false) }

    val blockstreamBase = when (network) {
        NetworkType.MAINNET -> "https://blockstream.info"
        NetworkType.TESTNET4 -> "https://blockstream.info/testnet4"
        else -> "https://blockstream.info/testnet"
    }

    fun build(): ConnectionConfig = when (mode) {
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

    // Propagate the default immediately so the caller always holds a config.
    LaunchedEffect(Unit) { onChange(build()) }

    Column {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                ConnectionMode.PUBLIC_SERVER.name to "Public server",
                ConnectionMode.ELECTRUM.name to "Electrum server",
                ConnectionMode.OFFLINE.name to "Offline",
            ).chunked(2).forEach { rowModes ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowModes.forEach { (name, label) ->
                        SelectableChip(label, mode == name, onClick = {
                            mode = name
                            onChange(build())
                        })
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        when (mode) {
            ConnectionMode.PUBLIC_SERVER.name -> {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "mempool" to "mempool.space (default)",
                        "blockstream" to "blockstream.info",
                        "custom" to "Custom server",
                    ).chunked(2).forEach { rowChoices ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            rowChoices.forEach { (id, label) ->
                                SelectableChip(label, publicChoice == id, onClick = {
                                    publicChoice = id
                                    onChange(build())
                                })
                            }
                        }
                    }
                }
                if (publicChoice == "custom") {
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = customUrl,
                        onValueChange = {
                            customUrl = it
                            onChange(build())
                        },
                        label = { Text("Esplora base URL (https://…)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "The server operator can see and link this wallet's addresses from the very first sync.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ConnectionMode.ELECTRUM.name -> {
                OutlinedTextField(
                    value = host,
                    onValueChange = {
                        host = it
                        onChange(build())
                    },
                    label = { Text("Host (your electrs / ElectrumX / Fulcrum)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = port,
                    onValueChange = {
                        port = it.filter { c -> c.isDigit() }
                        onChange(build())
                    },
                    label = { Text("Port (50001 plain / 50002 TLS)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = tls,
                        onCheckedChange = {
                            tls = it
                            onChange(build())
                        },
                    )
                    Spacer(Modifier.padding(4.dp))
                    Text("TLS (SSL), usually port 50002")
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Only your own server learns this wallet's addresses.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ConnectionMode.OFFLINE.name -> {
                Text(
                    "This wallet never contacts any server. Balance and history stay blank until you " +
                        "connect it (⋮ → Server connection). Receiving addresses, building, signing and " +
                        "PSBT export all work offline. Safest for a signing-only wallet.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Section header used with the picker on creation screens. */
@Composable
fun ConnectionSectionTitle() {
    Text("Server connection", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(4.dp))
    Text(
        "Choose before the wallet exists — a public server learns this wallet's addresses on the first sync.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(10.dp))
}
