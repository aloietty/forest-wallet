package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.KeyValueRow
import com.bitcoinwallet.app.ui.components.MultiFrameQr
import com.bitcoinwallet.app.ui.components.QrExportFormat
import com.bitcoinwallet.app.ui.components.QrFormatPicker
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.app.util.Locktime
import com.bitcoinwallet.app.util.copyToClipboard
import com.bitcoinwallet.app.util.openInBrowser
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.Units
import com.bitcoinwallet.core.script.TxDcd
import com.bitcoinwallet.core.script.OutputType
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.MultisigAccount
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.wallet.TxBuilder
import com.bitcoinwallet.core.wallet.TxSizes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Full explorer-style transaction detail, including who sent it. */
@Composable
fun TxDetailScreen(
    vm: MainViewModel,
    walletId: String,
    txid: String,
    onBack: () -> Unit,
    onBumpFee: (String) -> Unit,
) {
    val wallets by vm.wallets.collectAsState()
    val wallet = wallets.firstOrNull { it.id == walletId }
    val details by vm.txDetail.collectAsState()
    val key = "$walletId/$txid"
    val detail = details[key]

    LaunchedEffect(walletId, txid) { vm.loadTxDetail(walletId, txid) }

    val fmt = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault())
    val fmt2 = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault())
    val context = androidx.compose.ui.platform.LocalContext.current

    var showBumpDialog by remember { mutableStateOf(false) }
    var confirmHide by remember { mutableStateOf(false) }
    var bumpRate by remember { mutableStateOf("") }
    var cancelMode by remember { mutableStateOf(false) }
    var cancelToCustom by remember { mutableStateOf(false) }
    var cancelAddress by remember { mutableStateOf("") }
    var origSignaledRbf by remember { mutableStateOf(true) }
    var showTxQr by remember { mutableStateOf(false) }
    var txQrFormat by rememberSaveable { mutableStateOf(QrExportFormat.BITKEY) }
    var showCpfpDialog by remember { mutableStateOf(false) }
    var cpfpRate by remember { mutableStateOf("") }
    val feePresets by vm.fees.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Transaction", fontWeight = FontWeight.SemiBold) },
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
            if (detail?.loading == true) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 30.dp),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            detail?.error?.let { ErrorBox(it) }

            val tx = detail?.esplora
            if (tx != null && wallet != null) {
                // ---- local broadcast record (replaced / evicted transactions)
                detail?.localRecord?.let { rec ->
                    SectionCard {
                        if (detail?.offlineRecord == true) {
                            Text(
                                "Offline record",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "This transaction is no longer in the mempool or the explorer — " +
                                    "usually because a replacement (RBF) evicted it. The details below " +
                                    "come from this device's broadcast log.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (rec.replacedByTxid != null) {
                            Text(
                                "Replaced by RBF",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "A replacement (RBF) spending the same inputs was broadcast; only one " +
                                    "of the two can confirm. This one lost the race.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (rec.replacesTxid != null) {
                            Spacer(Modifier.height(6.dp))
                            Text("Replaces pending transaction", style = MaterialTheme.typography.labelMedium)
                            CopyableMono(rec.replacesTxid, label = "replaced txid")
                        }
                        if (rec.replacedByTxid != null) {
                            Spacer(Modifier.height(6.dp))
                            Text("Replaced by", style = MaterialTheme.typography.labelMedium)
                            CopyableMono(rec.replacedByTxid, label = "replacement txid")
                        }
                        if (rec.label.isNotBlank()) {
                            KeyValueRow("Record", rec.label, valueMono = false)
                        }
                        KeyValueRow("Broadcast from here", fmt2.format(Date(rec.timestamp)), valueMono = false)
                    }
                    Spacer(Modifier.height(12.dp))
                }
                // ---- status header
                SectionCard {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                    ) {
                        Text("Transaction", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (detail?.offlineRecord == true) {
                            Tag("evicted", MaterialTheme.colorScheme.error)
                        } else if (detail?.localRecord?.replacedByTxid != null) {
                            Tag("replaced by RBF", MaterialTheme.colorScheme.error)
                        } else if (tx.status?.confirmed == true) {
                            Tag("confirmed", MaterialTheme.colorScheme.secondary)
                        } else {
                            Tag("unconfirmed", MaterialTheme.colorScheme.tertiary)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    CopyableMono(tx.txid, label = "txid")
                    Spacer(Modifier.height(8.dp))
                    tx.status?.block_height?.let { KeyValueRow("Block", it.toString()) }
                    tx.status?.block_time?.let { KeyValueRow("Time", fmt.format(Date(it * 1000))) }
                    tx.fee?.let { KeyValueRow("Fee", "${Units.toBtcString(it)} BTC") }
                    tx.vsize?.let { v -> tx.fee?.let { f -> KeyValueRow("Fee rate", "${f / v} sat/vB") } }
                    tx.size?.let { KeyValueRow("Size", "$it bytes") }
                    tx.weight?.let { KeyValueRow("Weight", "$it WU") }
                    tx.locktime?.let { KeyValueRow("Locktime", Locktime.format(it), valueMono = false) }
                    val rbf = tx.vin.any { (it.sequence ?: 0xffffffffL) < 0xfffffffeL }
                    KeyValueRow("RBF", if (rbf) "Enabled" else "Disabled", valueMono = false)
                }

                Spacer(Modifier.height(12.dp))

                // ---- inputs (who sent it)
                SectionCard {
                    Text("Inputs (${tx.vin.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("tap an address to copy", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    tx.vin.forEachIndexed { i, vin ->
                        Spacer(Modifier.height(8.dp))
                        Column {
                            Text(
                                "#${i + 1}  ${Units.toBtcString(vin.prevout?.value ?: 0)} BTC",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val from = vin.prevout?.scriptpubkey_address
                            if (from != null) {
                                Text(
                                    "$from  \u2388",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .clickable { copyToClipboard(context, "input address", from) }
                                        .padding(vertical = 2.dp),
                                )
                            } else {
                                Text(
                                    if (vin.is_coinbase) "coinbase" else "unknown",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (from != null && from in detail.ourAddresses) {
                                Tag("ours", MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.height(4.dp))
                            }
                            vin.txid?.let {
                                val outpoint = "$it:${vin.vout ?: 0}"
                                Text(
                                    "$outpoint  \u2388",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .clickable { copyToClipboard(context, "outpoint", outpoint) }
                                        .padding(vertical = 2.dp),
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // ---- outputs
                SectionCard {
                    Text("Outputs (${tx.vout.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("tap an address to copy", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    tx.vout.forEach { v ->
                        Spacer(Modifier.height(8.dp))
                        Column {
                            Text(
                                "${Units.toBtcString(v.value)} BTC",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val addr = v.scriptpubkey_address
                            if (addr != null) {
                                Text(
                                    "$addr  \u2388",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .clickable { copyToClipboard(context, "output address", addr) }
                                        .padding(vertical = 2.dp),
                                )
                                if (addr in detail.ourAddresses) {
                                    Tag("ours", MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.height(4.dp))
                                }
                            } else {
                                val type = v.scriptpubkey?.let { Hex.decode(it) }?.let { TxDcd.classify(it) }
                                if (type == OutputType.OP_RETURN) {
                                    val data = v.scriptpubkey?.let { Hex.decode(it) }?.let { TxDcd.opReturnOf(it) }
                                    Tag("OP_RETURN", MaterialTheme.colorScheme.onSurfaceVariant)
                                    data?.let { d ->
                                        Spacer(Modifier.height(4.dp))
                                        CopyableMono(d.utf8 ?: d.hex, label = "OP_RETURN")
                                    }
                                } else {
                                    Text(
                                        "unparsed script (${v.scriptpubkey_type ?: "?"})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row {
                    Button(onClick = {
                        copyToClipboard(context, "txid", tx.txid)
                    }, modifier = Modifier.weight(1f)) { Text("Copy txid") }
                    Spacer(Modifier.padding(4.dp))
                    OutlinedButton(
                        onClick = { openInBrowser(context, wallet.network.explorerTxUrl(tx.txid)) },
                        modifier = Modifier.weight(1f),
                    ) { Text("View on explorer") }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        vm.loadTxHex(walletId, txid)
                        showTxQr = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Show QR code") }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Export this transaction as a scannable QR (BBQr or UR) for any other wallet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Replace-by-fee for our own unconfirmed transactions.
                val rbf = tx.vin.any { (it.sequence ?: 0xffffffffL) < 0xfffffffeL }
                val ours = tx.vin.any { it.prevout?.scriptpubkey_address in detail.ourAddresses }
                if (tx.status?.confirmed == false && ours && wallet.canSign) {
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            val oldFee = tx.fee ?: 0L
                            val oldVsize = tx.vsize ?: tx.weight?.let { (it + 3) / 4 } ?: 200L
                            val oldRate = if (oldVsize > 0) (oldFee + oldVsize - 1) / oldVsize else 1L
                            bumpRate = (oldRate + 2L).toString()
                            cancelMode = false
                            cancelToCustom = false
                            cancelAddress = ""
                            origSignaledRbf = rbf
                            showBumpDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Replace by fee (RBF)")
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Spends the same inputs with a higher fee, so miners prefer it over the " +
                            "pending transaction. The original becomes invalid.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Child-pays-for-parent for stuck INCOMING transactions
                // (we received the coins, so RBF is not ours to use).
                val ourOutputs = tx.vout.filter { it.scriptpubkey_address in detail.ourAddresses }
                if (tx.status?.confirmed == false && !ours && ourOutputs.isNotEmpty() && wallet.canSign) {
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            val oldFee = tx.fee ?: 0L
                            val oldVsize = tx.vsize ?: tx.weight?.let { (it + 3) / 4 } ?: 200L
                            val oldRate = if (oldVsize > 0) (oldFee + oldVsize - 1) / oldVsize else 1L
                            cpfpRate = (maxOf(oldRate, feePresets[wallet.network]?.halfHour ?: 0L) + 2L).toString()
                            showCpfpDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Speed up (CPFP)")
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "This payment is stuck because its fee is too low. Spend its " +
                            "${ourOutputs.size} output(s) back to yourself with a fee high enough to pay " +
                            "for BOTH transactions — miners confirm them together as a package.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = { confirmHide = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Remove from history", color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (confirmHide) {
        AlertDialog(
            onDismissRequest = { confirmHide = false },
            title = { Text("Remove from history?") },
            text = {
                Text(
                    "The transaction disappears from this wallet's history on this device. " +
                        "It remains on the blockchain and the balance is unaffected. " +
                        "You can bring it back later with \"Restore hidden\" on the wallet page.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmHide = false
                    vm.hideTransaction(walletId, txid)
                    onBack()
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmHide = false }) { Text("Cancel") } },
        )
    }

    if (showCpfpDialog && detail?.esplora != null) {
        val tx0 = detail!!.esplora!!
        val ourAddresses = detail?.ourAddresses ?: emptySet()
        val oldFee = tx0.fee ?: 0L
        val oldVsize = tx0.vsize ?: tx0.weight?.let { (it + 3) / 4 } ?: 200L
        val oldRate = if (oldVsize > 0) (oldFee + oldVsize - 1) / oldVsize else 1L
        val ourOuts = tx0.vout.filter { it.scriptpubkey_address in ourAddresses }
        val wallet0 = wallet
        val acc = if (wallet0 != null) runCatching { Accounts.fromWallet(wallet0) }.getOrNull() else null
        val inputVb = when (acc) {
            is SingleSigAccount -> acc.scriptType.inputVb()
            is MultisigAccount -> TxSizes.multisigInputVb(acc.m, acc.cosignerKeys.size)
            else -> TxSizes.p2wpkhInputVb()
        }
        val changeVb = when (acc) {
            is MultisigAccount -> TxSizes.p2wshOutputVb()
            is SingleSigAccount -> acc.scriptType.changeVb()
            else -> TxSizes.p2wpkhOutputVb()
        }
        val childVsize = TxSizes.TX_OVERHEAD_VB + ourOuts.size * inputVb + changeVb
        val enteredRate = cpfpRate.toLongOrNull()
        val estFee = enteredRate?.let { r ->
            runCatching { TxBuilder.cpfpChildFee(oldVsize, oldFee, childVsize, r) }.getOrNull()
        }
        val rateOk = enteredRate != null && enteredRate > oldRate
        AlertDialog(
            onDismissRequest = { showCpfpDialog = false },
            title = { Text("Speed up this transaction") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "The stuck payment pays an effective $oldRate sat/vB. A new transaction " +
                            "spending its ${ourOuts.size} output(s) back to this wallet confirms " +
                            "together with it — the fee below is paid per byte for BOTH transactions.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = cpfpRate,
                        onValueChange = { cpfpRate = it.filter { c -> c.isDigit() } },
                        label = { Text("combined fee rate (sat/vB)") },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                        ),
                        isError = !rateOk,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (enteredRate != null && estFee != null) {
                        Text(
                            "New transaction fee ≈ $estFee sats (its size ≈ $childVsize vB; it also " +
                                "covers the stuck transaction's $oldVsize vB).",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (enteredRate != null && enteredRate <= oldRate) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "The combined rate must be higher than the stuck transaction's current " +
                                "$oldRate sat/vB, otherwise miners have no reason to prefer the package.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Your coins come back to this wallet minus the fee. If the stuck transaction " +
                            "confirms on its own first, this one becomes invalid and nothing is lost.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCpfpDialog = false
                        vm.cpfp(walletId, txid, enteredRate ?: oldRate + 2)
                        onBumpFee(walletId)
                    },
                    enabled = rateOk,
                ) { Text("Build speed-up") }
            },
            dismissButton = { TextButton(onClick = { showCpfpDialog = false }) { Text("Cancel") } },
        )
    }

    if (showTxQr) {
        AlertDialog(
            onDismissRequest = { showTxQr = false },
            title = { Text("Transaction QR") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    when {
                        detail?.hexLoading == true -> {
                            Text("Fetching the raw transaction…", style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(10.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                            ) { CircularProgressIndicator() }
                        }
                        detail?.hexError != null -> ErrorBox(detail!!.hexError!!)
                        detail?.txHex != null -> {
                            QrFormatPicker(current = txQrFormat, onChange = { txQrFormat = it })
                            Spacer(Modifier.height(10.dp))
                            MultiFrameQr(
                                data = detail!!.txHex!!,
                                size = 260.dp,
                                format = txQrFormat,
                                payloadIsHex = true,
                                bbqrFileType = 'T',
                                urType = "bytes",
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "Scannable by any wallet that accepts BBQr or UR transaction codes.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        else -> Text("Loading raw transaction…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTxQr = false }) { Text("Close") } },
        )
    }

    if (showBumpDialog && detail?.esplora != null) {
        val tx0 = detail!!.esplora!!
        val oldFee = tx0.fee ?: 0L
        val oldVsize = tx0.vsize ?: tx0.weight?.let { (it + 3) / 4 } ?: 200L
        val oldRate = if (oldVsize > 0) (oldFee + oldVsize - 1) / oldVsize else 1L
        val enteredRate = bumpRate.toLongOrNull()
        val customDestValid = cancelAddress.isBlank() || (wallet?.let { w ->
            runCatching { com.bitcoinwallet.core.script.Addresses.parse(cancelAddress.trim(), w.network) }.isSuccess
        } ?: false)
        val destReady = !cancelMode || !cancelToCustom || (cancelAddress.isNotBlank() && customDestValid)
        AlertDialog(
            onDismissRequest = { showBumpDialog = false },
            title = { Text("Replace by fee") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "The pending transaction pays an effective $oldRate sat/vB. The replacement " +
                            "must pay more so nodes and miners prefer it.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!origSignaledRbf) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "⚠ The original transaction did not signal RBF — many nodes will " +
                                "refuse the replacement and broadcast may fail.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = bumpRate,
                        onValueChange = { bumpRate = it.filter { c -> c.isDigit() }.take(5) },
                        label = { Text("New fee rate (sat/vB)") },
                        singleLine = true,
                        supportingText = {
                            Text(
                                "Original: $oldRate sat/vB (${oldFee} sats total fee). " +
                                    "Any rate is accepted — but the replacement must end up paying " +
                                    "a higher total fee, or nodes reject it.",
                            )
                        },
                    )
                    if (enteredRate != null && enteredRate < oldRate) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "⚠ ${enteredRate} sat/vB is below the original's $oldRate — the replacement will be rejected.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        RadioButton(selected = !cancelMode, onClick = { cancelMode = false })
                        Column {
                            Text("Bump fee", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Same payment, higher fee",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        RadioButton(selected = cancelMode, onClick = { cancelMode = true })
                        Column {
                            Text("Cancel payment", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                            Text(
                                "Drop the payment and redirect the funds (minus fee)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (cancelMode) {
                        Spacer(Modifier.height(8.dp))
                        Text("Destination", style = MaterialTheme.typography.labelLarge)
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = !cancelToCustom, onClick = { cancelToCustom = false })
                            Column {
                                Text("My wallet")
                                Text(
                                    "Next change address of this wallet",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = cancelToCustom, onClick = { cancelToCustom = true })
                            Column {
                                Text("Another address")
                                Text(
                                    "Sweep everything to any address you control",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (cancelToCustom) {
                            OutlinedTextField(
                                value = cancelAddress,
                                onValueChange = { cancelAddress = it },
                                label = { Text("Destination address") },
                                singleLine = true,
                                isError = cancelAddress.isNotBlank() && !customDestValid,
                                supportingText = {
                                    if (cancelAddress.isNotBlank() && !customDestValid) {
                                        Text("Not a valid address for this network")
                                    } else {
                                        Text("Double-check it — funds sent to a wrong address are gone")
                                    }
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = enteredRate != null && enteredRate >= 1 && destReady,
                    onClick = {
                        showBumpDialog = false
                        val cancelTo = when {
                            !cancelMode -> null
                            cancelToCustom -> cancelAddress.trim()
                            else -> ""
                        }
                        vm.bumpFee(walletId, txid, enteredRate ?: oldRate + 2, cancelTo)
                        onBumpFee(walletId)
                    },
                ) { Text("Build replacement") }
            },
            dismissButton = {
                TextButton(onClick = { showBumpDialog = false }) { Text("Cancel") }
            },
        )
    }
}
