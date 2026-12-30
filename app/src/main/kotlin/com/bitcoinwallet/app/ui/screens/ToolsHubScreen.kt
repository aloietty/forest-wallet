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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.ToolsTile

@Composable
fun ToolsHubScreen(vm: MainViewModel, onBack: () -> Unit, onOpen: (String) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Tools", fontWeight = FontWeight.SemiBold) },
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
            Text(
                "Power tools for careful Bitcoiners",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolsTile("Sign PSBT\n(offline)", "Import, review and sign a partially signed transaction", Modifier.weight(1f)) { onOpen("signpsbt") }
                ToolsTile("Decode\ntransaction", "Inspect a raw transaction or PSBT", Modifier.weight(1f)) { onOpen("decode") }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolsTile("Address\ninspector", "Validate and dissect any Bitcoin address", Modifier.weight(1f)) { onOpen("inspect") }
                ToolsTile("Message\nsigning", "Sign / verify messages with your keys", Modifier.weight(1f)) { onOpen("message") }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolsTile("Fee\nsimulator", "Estimate size and fee before building", Modifier.weight(1f)) { onOpen("simulator") }
                ToolsTile("Address\nbook", "Saved labels for frequent destinations", Modifier.weight(1f)) { onOpen("addressbook") }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolsTile("Derivation\nexplorer", "Check all derivation paths of a seed for funds", Modifier.weight(1f)) { onOpen("derive") }
                ToolsTile("Raw\nbuilder", "Craft a transaction from manual inputs", Modifier.weight(1f)) { onOpen("rawbuild") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
