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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.KeyValueRow
import com.bitcoinwallet.app.ui.components.NetworkPicker
import com.bitcoinwallet.app.ui.components.QrCode
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.core.NetworkType

@Composable
fun AddressInspectorScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.inspect.collectAsState()
    var address by rememberSaveable { mutableStateOf("") }
    var network by rememberSaveable { mutableStateOf(NetworkType.MAINNET) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Address inspector", fontWeight = FontWeight.SemiBold) },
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
                Text("Address", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("bc1q… / 1… / 3…") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(12.dp))
                NetworkPicker(selected = network, onSelect = { network = it })
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { vm.inspectAddress(address, network) },
                    enabled = address.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Inspect") }
            }
            Spacer(Modifier.height(12.dp))
            state.error?.let { ErrorBox(it); Spacer(Modifier.height(12.dp)) }
            if (state.valid == true) {
                SectionCard {
                    Tag("valid ${state.network}", MaterialTheme.colorScheme.secondary)
                    Spacer(Modifier.height(10.dp))
                    KeyValueRow("Type", state.type ?: "?", valueMono = false)
                    KeyValueRow("Encoding", state.encoding ?: "?", valueMono = false)
                    KeyValueRow("Network", state.network ?: "?", valueMono = false)
                    Spacer(Modifier.height(6.dp))
                    Text("ScriptPubKey", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(4.dp))
                    CopyableMono(state.scriptPubKeyHex ?: "", label = "scriptPubKey")
                    Spacer(Modifier.height(14.dp))
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        QrCode(content = state.address, size = 200.dp)
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
