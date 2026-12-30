package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.EmptyState
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.LoadingRow
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.core.util.Units
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Blue accent used to make frozen UTXOs unmistakable. */
private val FrozenBlue = Color(0xFF1E88E5)
private val FrozenBlueLight = Color(0xFF64B5F6)

/** Coin control: pick and freeze UTXOs. */
@Composable
fun UtxoScreen(vm: MainViewModel, walletId: String, onBack: () -> Unit, onUseSelected: (List<String>) -> Unit) {
    val wallets by vm.wallets.collectAsState()
    val wallet = wallets.firstOrNull { it.id == walletId }
    val state by vm.utxoStates.collectAsState()
    val utxoState = state[walletId]

    androidx.compose.runtime.LaunchedEffect(walletId) { vm.loadUtxos(walletId) }

    var selected by rememberSaveable { mutableStateOf(setOf<String>()) }

    val fmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("UTXOs & coin control", fontWeight = FontWeight.SemiBold) },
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
            when {
                utxoState?.loading == true -> LoadingRow("Fetching UTXOs…")
                utxoState?.error != null -> Column(Modifier.padding(16.dp)) {
                    ErrorBox(utxoState.error!!)
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { vm.loadUtxos(walletId) }) { Text("Retry") }
                }

                utxoState == null || utxoState.utxos.isEmpty() -> EmptyState(
                    title = "No UTXOs",
                    body = "This wallet has no unspent outputs yet.\nReceive some funds and refresh.",
                )

                else -> {
                    val selectedTotal = utxoState.utxos
                        .filter { "${it.txid}:${it.vout}" in selected }
                        .sumOf { it.valueSats }
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        if (utxoState.offline) {
                            Text(
                                "Offline — showing cached UTXOs from the last sync",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                        Text(
                            "${utxoState.utxos.size} UTXOs · ${utxoState.utxos.count { it.frozen }} frozen",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (selected.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Tag(
                                "selected: ${Units.toBtcString(selectedTotal)} BTC (${selected.size})",
                                MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = { onUseSelected(selected.toList()) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Spend selected UTXOs") }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    LazyColumn(
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            start = 16.dp, end = 16.dp, bottom = 32.dp,
                        ),
                    ) {
                        items(utxoState.utxos, key = { "${it.txid}:${it.vout}" }) { u ->
                            val id = "${u.txid}:${u.vout}"
                            val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                            val frozenAccent = if (isDark) FrozenBlueLight else FrozenBlue
                            Surface(
                                modifier = Modifier
                                    .padding(vertical = 5.dp)
                                    .fillMaxWidth()
                                    .clickable(
                                        enabled = !u.frozen,
                                        onClickLabel = if (u.frozen) "unfreeze to select" else "select",
                                    ) {
                                        selected = if (id in selected) selected - id else selected + id
                                    },
                                shape = RoundedCornerShape(16.dp),
                                color = if (u.frozen) {
                                    frozenAccent.copy(alpha = if (isDark) 0.24f else 0.12f)
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                                tonalElevation = 1.dp,
                                border = if (u.frozen) {
                                    BorderStroke(1.dp, frozenAccent.copy(alpha = 0.65f))
                                } else {
                                    null
                                },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(16.dp),
                                ) {
                                    Checkbox(
                                        checked = id in selected,
                                        onCheckedChange = {
                                            selected = if (id in selected) selected - id else selected + id
                                        },
                                        enabled = !u.frozen,
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "${Units.toBtcString(u.valueSats)} BTC",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (u.frozen) frozenAccent else MaterialTheme.colorScheme.onSurface,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            u.address,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            color = if (u.frozen) frozenAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                        if (u.frozen) {
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                "locked — cannot be spent until unfrozen",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = frozenAccent,
                                            )
                                        }
                                        Spacer(Modifier.height(3.dp))
                                        Row {
                                            if (u.frozen) {
                                                Tag("❄ FROZEN", frozenAccent)
                                                Spacer(Modifier.padding(3.dp))
                                            }
                                            Tag(
                                                if (u.confirmed) "confirmed" else "pending",
                                                if (u.confirmed) MaterialTheme.colorScheme.secondary
                                                else MaterialTheme.colorScheme.tertiary,
                                            )
                                            u.blockHeight?.let {
                                                Spacer(Modifier.padding(3.dp))
                                                Tag("block $it", MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            u.blockTime?.let {
                                                Spacer(Modifier.padding(3.dp))
                                                Tag(fmt.format(Date(it * 1000)), MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            "${u.txid.take(24)}…:${u.vout}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(onClick = { vm.toggleFreeze(walletId, u.txid, u.vout) }) {
                                        Text(
                                            if (u.frozen) "🔥" else "❄",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (u.frozen) {
                                                frozenAccent
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
