package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.WalletKind

/** Sign / verify messages with Bitcoin keys (Electrum-compatible). */
@Composable
fun MessageSignScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.message.collectAsState()
    val wallets by vm.wallets.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    val signable = wallets.filter { it.kind != WalletKind.WATCH_ONLY }
    var selectedWallet by rememberSaveable { mutableStateOf(signable.firstOrNull()?.id ?: "") }
    var addressIndex by rememberSaveable { mutableIntStateOf(0) }
    var addressMode by rememberSaveable { mutableStateOf(false) } // false = by index, true = by address
    var addressInput by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var vAddress by rememberSaveable { mutableStateOf("") }
    var vMessage by rememberSaveable { mutableStateOf("") }
    var vSignature by rememberSaveable { mutableStateOf("") }

    val wallet = wallets.firstOrNull { it.id == selectedWallet } ?: signable.firstOrNull()
    // In address mode: (chain, index) resolved from the typed address (local derivation only).
    val resolved = if (addressMode) wallet?.let { vm.resolveAddressIndex(it.id, addressInput) } else null
    val signingAddress = if (addressMode) {
        val w = wallet
        val r = resolved
        if (w != null && r != null) {
            runCatching { Accounts.fromWallet(w).address(r.first, r.second) }.getOrNull()
        } else {
            null
        }
    } else {
        wallet?.let { w -> runCatching { Accounts.fromWallet(w).address(0, addressIndex) }.getOrNull() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Message signing", fontWeight = FontWeight.SemiBold) },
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
                Text(
                    "Message signing is completely separate from Bitcoin transactions: it proves " +
                        "ownership of an address but can never move coins.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row {
                SelectableChip("Sign", tab == 0, onClick = { tab = 0 })
                Spacer(Modifier.padding(3.dp))
                SelectableChip("Verify", tab == 1, onClick = { tab = 1 })
            }
            Spacer(Modifier.height(12.dp))

            if (tab == 0) {
                SectionCard {
                    Text("Sign a message", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (signable.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "You need a wallet with private keys to sign messages.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = message,
                            onValueChange = { message = it },
                            label = { Text("Message") },
                            modifier = Modifier.fillMaxWidth().height(110.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("Sign with", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(6.dp))
                        signable.forEach { w ->
                            OutlinedButton(
                                onClick = { selectedWallet = w.id },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            ) {
                                Column {
                                    Text(
                                        w.name,
                                        fontWeight = if (w.id == wallet?.id) FontWeight.Bold else FontWeight.Normal,
                                    )
                                    Text(
                                        "${w.kind.displayName} · ${w.network.displayName}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("Address", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(6.dp))
                        Row {
                            SelectableChip("By index", !addressMode, onClick = { addressMode = false })
                            Spacer(Modifier.padding(3.dp))
                            SelectableChip("By address", addressMode, onClick = { addressMode = true })
                        }
                        Spacer(Modifier.height(8.dp))
                        if (!addressMode) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = addressIndex.toString(),
                                    onValueChange = { t ->
                                        addressIndex = t.filter { it.isDigit() }.take(6).toIntOrNull() ?: 0
                                    },
                                    label = { Text("index (0 = first receive address)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                )
                                OutlinedButton(onClick = { if (addressIndex > 0) addressIndex-- }) { Text("−") }
                                OutlinedButton(onClick = { addressIndex++ }) { Text("+") }
                            }
                        } else {
                            OutlinedTextField(
                                value = addressInput,
                                onValueChange = { addressInput = it },
                                label = { Text("paste one of this wallet's addresses") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        if (signingAddress != null) {
                            CopyableMono(signingAddress, label = "signing address")
                            Spacer(Modifier.height(4.dp))
                            Tag(
                                if (addressMode) {
                                    "matched · ${if (resolved?.first == 1) "change" else "receive"} chain · index ${resolved?.second}"
                                } else {
                                    "receive chain · index $addressIndex"
                                },
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (addressMode && addressInput.isNotBlank()) {
                            Text(
                                "Address not found in ${wallet?.name ?: "this wallet"} — it must be one of this wallet's own addresses.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = {
                                val w = wallet
                                val r = resolved
                                if (w != null) {
                                    if (addressMode) {
                                        if (r != null) vm.signMessage(w.id, r.first, r.second, message)
                                    } else {
                                        vm.signMessage(w.id, 0, addressIndex, message)
                                    }
                                }
                            },
                            enabled = message.isNotBlank() && wallet != null &&
                                (!addressMode || resolved != null),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Sign message") }
                    }
                    state.signError?.let { Spacer(Modifier.height(10.dp)); ErrorBox(it) }
                    state.signature?.let {
                        Spacer(Modifier.height(12.dp))
                        Text("Signature (base64)", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        CopyableMono(it, label = "signature")
                        Spacer(Modifier.height(6.dp))
                        Tag("signed by ${state.signingAddress}", MaterialTheme.colorScheme.secondary)
                    }
                }
            } else {
                SectionCard {
                    Text("Verify a signature", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = vAddress,
                        onValueChange = { vAddress = it },
                        label = { Text("Bitcoin address") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = vMessage,
                        onValueChange = { vMessage = it },
                        label = { Text("Message") },
                        modifier = Modifier.fillMaxWidth().height(100.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = vSignature,
                        onValueChange = { vSignature = it },
                        label = { Text("Signature (base64)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { vm.verifyMessage(vAddress, vMessage, vSignature) },
                        enabled = vAddress.isNotBlank() && vMessage.isNotBlank() && vSignature.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Verify") }
                    state.verifyError?.let { Spacer(Modifier.height(10.dp)); ErrorBox(it) }
                    state.verifyResult?.let { ok ->
                        Spacer(Modifier.height(12.dp))
                        if (ok) {
                            Tag("✓ valid — the address owner signed this exact message", MaterialTheme.colorScheme.secondary)
                        } else {
                            Tag("✗ invalid — wrong key or message was changed", MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
