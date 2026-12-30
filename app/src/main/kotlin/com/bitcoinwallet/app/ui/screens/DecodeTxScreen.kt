package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.KeyValueRow
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.app.util.Locktime
import com.bitcoinwallet.core.util.Units

/** Transaction / PSBT decoder. */
@Composable
fun DecodeTxScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.decode.collectAsState()
    val network by vm.defaultNetwork.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    var confirmBroadcast by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Decode transaction", fontWeight = FontWeight.SemiBold) },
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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            SectionCard {
                Text("Raw transaction or PSBT", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("hex transaction or base64 PSBT") },
                    modifier = Modifier.fillMaxWidth().height(130.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                Spacer(Modifier.height(10.dp))
                Button(onClick = { vm.decodeInput(input) }, enabled = input.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text("Decode")
                }
            }
            Spacer(Modifier.height(12.dp))
            state.error?.let { ErrorBox(it); Spacer(Modifier.height(12.dp)) }

            state.tx?.let { tx ->
                SectionCard {
                    Text("Transaction", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    CopyableMono(tx.txid, label = "txid")
                    Spacer(Modifier.height(8.dp))
                    KeyValueRow("Version", tx.version.toString())
                    KeyValueRow("Locktime", Locktime.format(tx.locktime), valueMono = false)
                    KeyValueRow("Size", "${tx.size} bytes")
                    KeyValueRow("Virtual size", "${tx.vsize} vB")
                    KeyValueRow("Weight", "${tx.weight} WU")
                    KeyValueRow("SegWit", if (tx.segwit) "Yes" else "No", valueMono = false)
                    KeyValueRow("RBF", if (tx.rbf) "Enabled" else "Disabled", valueMono = false)
                }
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text("Inputs (${tx.inputs.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    tx.inputs.forEachIndexed { i, inputInfo ->
                        Spacer(Modifier.height(8.dp))
                        Column {
                            Text("#${i + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            CopyableMono("${inputInfo.txid}:${inputInfo.vout}", label = "outpoint")
                            Spacer(Modifier.height(4.dp))
                            KeyValueRow("Sequence", "0x${java.lang.Long.toHexString(inputInfo.sequence)}")
                            if (inputInfo.witnessHex.isNotEmpty()) {
                                KeyValueRow("Witness items", inputInfo.witnessHex.size.toString())
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text("Outputs (${tx.outputs.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    tx.outputs.forEach { o ->
                        Spacer(Modifier.height(8.dp))
                        Column {
                            Text(
                                "${Units.toBtcString(o.valueSats)} BTC",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            o.address?.let {
                                CopyableMono(it, label = "address")
                            }
                            Tag(o.type.name, MaterialTheme.colorScheme.onSurfaceVariant)
                            o.opReturn?.let { op ->
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "OP_RETURN (${op.byteSize} bytes):",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                CopyableMono(op.utf8 ?: op.hex, label = "OP_RETURN")
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "spk: ${o.scriptPubKeyHex.take(64)}${if (o.scriptPubKeyHex.length > 64) "…" else ""}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            state.psbt?.let { psbt ->
                SectionCard {
                    Column {
                        Text("PSBT", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        when {
                            psbt.complete -> Tag("fully signed", MaterialTheme.colorScheme.secondary)
                            psbt.signaturesHave > 0 -> Tag("partially signed", MaterialTheme.colorScheme.tertiary)
                            else -> Tag("unsigned", MaterialTheme.colorScheme.outline)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    KeyValueRow("Signatures", "${psbt.signaturesHave} / ${psbt.signaturesRequired}")
                    psbt.feeSats?.let { KeyValueRow("Fee", "${Units.toBtcString(it)} BTC") }
                    psbt.feeRateSatVb?.let { KeyValueRow("Fee rate", "%.1f sat/vB".format(it)) }
                    KeyValueRow("Inputs", psbt.tx.inputs.size.toString())
                    KeyValueRow("Outputs", psbt.tx.outputs.size.toString())
                    KeyValueRow("Locktime", Locktime.format(psbt.tx.locktime), valueMono = false)
                    KeyValueRow("RBF", if (psbt.tx.rbf) "Enabled" else "Disabled", valueMono = false)
                }
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text(
                        when {
                            psbt.complete -> "Signed transaction details"
                            psbt.signaturesHave > 0 -> "Partially signed transaction details"
                            else -> "Unsigned transaction details"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    psbt.inputs.forEachIndexed { i, inputInfo ->
                        Spacer(Modifier.height(8.dp))
                        Column {
                            Text(
                                "#${i + 1}  ${Units.toBtcString(inputInfo.base.prevValueSats ?: 0)} BTC",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val prev = inputInfo.base.prevAddress
                            if (prev != null) {
                                CopyableMono(prev, label = "input address")
                            } else {
                                Text(
                                    "unknown",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            inputInfo.multisig?.let { Tag("multisig ${it.m}-of-${it.n}", MaterialTheme.colorScheme.tertiary) }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    psbt.tx.outputs.forEach { o ->
                        Spacer(Modifier.height(6.dp))
                        Column {
                            Text(
                                "${Units.toBtcString(o.valueSats)} BTC",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            o.address?.let { CopyableMono(it, label = "output address") }
                        }
                    }
                }
            }

            // ---- broadcast a fully-signed transaction straight from the decoder
            if (state.broadcastable && state.rawHex != null) {
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text("Broadcast", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    val txid = state.broadcastTxid
                    if (txid != null) {
                        Text(
                            "✓ Broadcast — the transaction is on its way to the network.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                        Spacer(Modifier.height(8.dp))
                        CopyableMono(txid, label = "txid")
                    } else {
                        Text(
                            "Send this signed transaction to the ${network.displayName} network. " +
                                "This cannot be undone.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { confirmBroadcast = true },
                            enabled = !state.broadcasting,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (state.broadcasting) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("Broadcasting…")
                            } else {
                                Text("Broadcast transaction")
                            }
                        }
                    }
                    state.broadcastError?.let {
                        Spacer(Modifier.height(8.dp))
                        ErrorBox(it)
                    }
                }
            } else if (state.psbt != null && !state.broadcastable) {
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text(
                        "This PSBT is not fully signed yet — collect the remaining signature(s) before broadcasting.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (confirmBroadcast) {
        AlertDialog(
            onDismissRequest = { confirmBroadcast = false },
            title = { Text("Broadcast this transaction?") },
            text = {
                Text(
                    "The signed transaction will be sent to the network and cannot be recalled. " +
                        "Double-check the amount and destination on the review above.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmBroadcast = false
                    vm.broadcastDecodedTx()
                }) { Text("Broadcast") }
            },
            dismissButton = {
                TextButton(onClick = { confirmBroadcast = false }) { Text("Cancel") }
            },
        )
    }
}
