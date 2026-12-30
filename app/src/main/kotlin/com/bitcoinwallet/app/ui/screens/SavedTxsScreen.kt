package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.SavedTransaction
import com.bitcoinwallet.app.ui.components.EmptyState
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.core.util.Units
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saved (draft) transactions: open, edit in the send flow, delete. */
@Composable
fun SavedTxsScreen(vm: MainViewModel, walletId: String, onBack: () -> Unit, onOpen: (SavedTransaction) -> Unit) {
    val saved by vm.savedTxs.collectAsState()
    val mine = saved.filter { it.walletId == walletId }
    val fmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Saved transactions", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (mine.isEmpty()) {
                EmptyState(
                    title = "No saved transactions",
                    body = "While building a send you can save it as a draft\nto review, edit or sign later.",
                )
            } else {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp,
                    ),
                ) {
                    items(mine, key = { it.id }) { tx ->
                        SectionCard(modifier = Modifier.padding(vertical = 5.dp).clickable { onOpen(tx) }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(tx.name, fontWeight = FontWeight.SemiBold)
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "${tx.outputs.size} output(s) · ${Units.toBtcString(tx.outputs.sumOf { it.amountSats })} BTC" +
                                            (tx.opReturnHex?.let { " · OP_RETURN" } ?: ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    tx.outputs.forEach { o ->
                                        Text(
                                            "${Units.toBtcString(o.amountSats)} → ${o.address.take(18)}…",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Row {
                                        Tag("${tx.feeRateSatVb} sat/vB", MaterialTheme.colorScheme.onSurfaceVariant)
                                        Spacer(Modifier.padding(3.dp))
                                        if (tx.rbf) Tag("RBF", MaterialTheme.colorScheme.secondary)
                                        if (tx.locktime > 0) {
                                            Spacer(Modifier.padding(3.dp))
                                            Tag("locktime ${tx.locktime}", MaterialTheme.colorScheme.tertiary)
                                        }
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        fmt.format(Date(tx.createdAt)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { vm.deleteSavedTransaction(tx.id) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { onOpen(tx) }, modifier = Modifier.fillMaxWidth()) {
                                Text("Open in send flow")
                            }
                        }
                    }
                }
            }
        }
    }
}
