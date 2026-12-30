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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.NetworkPicker
import com.bitcoinwallet.app.ui.components.PrimaryBigButton
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SelectableChip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Switch
import kotlinx.coroutines.launch
import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.wallet.ScriptType

@Composable
fun ImportWalletScreen(vm: MainViewModel, onBack: () -> Unit, onDone: (String) -> Unit) {
    var mode by rememberSaveable { mutableStateOf(0) } // 0 = seed phrase, 1 = extended key, 2 = descriptor
    var scriptType by rememberSaveable { mutableStateOf(ScriptType.P2WPKH) }
    var autoType by rememberSaveable { mutableStateOf(true) }
    var input by rememberSaveable { mutableStateOf("") }
    var passphrase by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var network by rememberSaveable { mutableStateOf(vm.defaultNetwork.value) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var detecting by rememberSaveable { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var connection by remember { mutableStateOf(com.bitcoinwallet.core.wallet.ConnectionConfig()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Import wallet") },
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
                Text("What do you have?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                Row {
                    SelectableChip("Seed phrase", mode == 0, onClick = { mode = 0 })
                    Spacer(Modifier.padding(4.dp))
                    SelectableChip("Extended key", mode == 1, onClick = { mode = 1 })
                    Spacer(Modifier.padding(4.dp))
                    SelectableChip("Descriptor", mode == 2, onClick = { mode = 2 })
                }
            }
            Spacer(Modifier.height(12.dp))

            SectionCard {
                if (mode == 2) {
                    Text("Output descriptor", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Import a wpkh(…) single-key descriptor or a wsh(sortedmulti(…)) multisig descriptor. Watch-only — private keys stay off this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text("wpkh([fingerprint/84h/0h/0h]xpub…/0/*)") },
                        modifier = Modifier.fillMaxWidth().height(110.dp),
                    )
                } else if (mode == 0) {
                    Text("Recovery phrase", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "12, 15, 18, 21 or 24 BIP-39 words, in any formatting.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text("abandon ability able …") },
                        modifier = Modifier.fillMaxWidth().height(140.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text("Passphrase (optional)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                } else {
                    Text("Account extended key", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "An account-level xprv/zprv (spending), a master xprv (m/… — the account is derived from it), or an xpub/zpub (watch-only).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text("xprv… / zpub…") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Wallet name (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("Network", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                NetworkPicker(selected = network, onSelect = { network = it })
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                com.bitcoinwallet.app.ui.components.ConnectionSectionTitle()
                com.bitcoinwallet.app.ui.components.ConnectionModePicker(network = network, onChange = { connection = it })
            }
            if (mode != 2) {
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text("Address type", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (mode == 0) {
                            "Which derivation path to import. Try another type later if funds are missing — the same seed works for all four."
                        } else {
                            "The key prefix usually tells (zpub → native, ypub → nested, xpub → ambiguous). " +
                                "For plain xprv/xpub keys the wallet also checks the blockchain — the first " +
                                "addresses of every address type are looked up and the type that actually holds your funds is picked. " +
                                "Override manually if you know better."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    if (mode == 1) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (autoType) "Auto-detect from key prefix" else "Manual selection",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(checked = !autoType, onCheckedChange = { autoType = !it })
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    val typeSelected: (ScriptType) -> Unit = { scriptType = it }
                    if (mode == 0 || !autoType) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (t in ScriptType.entries) {
                                SelectableChip(
                                    text = t.displayName.substringBefore(" ("),
                                    selected = scriptType == t,
                                    onClick = { typeSelected(t) },
                                )
                            }
                        }
                        Text(
                            scriptType.accountPath(network.coinType) + "  ·  " + scriptType.addressHint(network),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            error?.let {
                ErrorBox(it)
                Spacer(Modifier.height(12.dp))
            }

            PrimaryBigButton(
                text = when {
                    detecting -> "Checking which type holds funds…"
                    mode == 0 -> "Import from phrase"
                    mode == 2 -> "Import descriptor"
                    else -> "Import key"
                },
                enabled = input.isNotBlank() && !detecting,
                onClick = {
                    error = null
                    if (mode == 1 && autoType) {
                        // Extended key + auto: ask the blockchain which address type
                        // actually holds funds before importing.
                        detecting = true
                        scope.launch {
                            try {
                                // Offline choice: detection is skipped inside (no network
                                // call at all) and the key-prefix hint is used.
                                val detection = vm.detectXkeyScriptType(network, input, connection)
                                val wallet = vm.importFromXkey(name, network, input, detection.type, connection)
                                onDone(wallet.id)
                            } catch (e: Exception) {
                                error = e.message ?: e.toString()
                                detecting = false
                            }
                        }
                    } else {
                        try {
                            val wallet = when (mode) {
                                0 -> vm.importFromMnemonic(name, network, input, passphrase, scriptType, connection)
                                2 -> vm.importFromDescriptor(name, network, input, connection)
                                else -> vm.importFromXkey(name, network, input, scriptType, connection)
                            }
                            onDone(wallet.id)
                        } catch (e: Exception) {
                            error = e.message ?: e.toString()
                        }
                    }
                },
            )
            Spacer(Modifier.height(32.dp))
        }
    }
}
