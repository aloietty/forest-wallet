package com.bitcoinwallet.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.LoadingRow
import com.bitcoinwallet.app.ui.components.MultiFrameQr
import com.bitcoinwallet.app.ui.components.QrExportFormat
import com.bitcoinwallet.app.ui.components.QrFormatPicker
import com.bitcoinwallet.app.ui.components.QrScanButton
import com.bitcoinwallet.app.util.Locktime
import com.bitcoinwallet.app.util.readPsbtTextFromUri
import com.bitcoinwallet.app.util.writeTextToUri
import com.bitcoinwallet.app.ui.components.PrimaryBigButton
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.Units
import com.bitcoinwallet.core.wallet.OutSpec

/**
 * Raw transaction builder: manually specified inputs (wallet UTXOs and/or external
 * outpoints), any number of outputs, full fee/locktime/RBF control, offline PSBT
 * signing and optional broadcasting.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RawBuilderScreen(vm: MainViewModel, onBack: () -> Unit) {
    val wallets by vm.wallets.collectAsState()
    val raw by vm.rawBuild.collectAsState()
    val utxoStates by vm.utxoStates.collectAsState()
    val prevout by vm.prevout.collectAsState()

    var selectedWalletId by rememberSaveable {
        mutableStateOf(wallets.firstOrNull()?.id ?: "")
    }
    val wallet = wallets.firstOrNull { it.id == selectedWalletId }

    val inputs = remember { mutableStateListOf<MainViewModel.RawInputSpec>() }
    val entries = remember { mutableStateListOf<OutUi>(OutUi.Pay("", ""), OutUi.Change(0, "")) }
    var feeRate by rememberSaveable { mutableStateOf("5") }
    var feeAbsolute by rememberSaveable { mutableStateOf(false) } // false = sat/vB, true = total sats
    var rbf by rememberSaveable { mutableStateOf(true) }
    var locktime by rememberSaveable { mutableStateOf("") }
    var locktimeMode by rememberSaveable { mutableStateOf(0) } // 0 none / 1 height / 2 date-time
    var locktimeDate by rememberSaveable { mutableStateOf("") }
    var locktimeTime by rememberSaveable { mutableStateOf("") }
    var txVersion by rememberSaveable { mutableStateOf(2) } // 1 or 2
    var relLockMode by rememberSaveable { mutableStateOf(0) } // 0 = off, 1 = blocks, 2 = 512s units
    var relLockValue by rememberSaveable { mutableStateOf("144") }
    var signNow by rememberSaveable { mutableStateOf(true) }
    var showUtxoPicker by remember { mutableStateOf(false) }
    var showManualInput by remember { mutableStateOf(false) }
    var showPsbtImport by remember { mutableStateOf(false) }
    var psbtText by rememberSaveable { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    val rawPsbtFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            readPsbtTextFromUri(context, uri)?.let {
                vm.rawImportSignedPsbt(it)
                showPsbtImport = false
            }
        }
    }
    var rawQrFormat by rememberSaveable { mutableStateOf(QrExportFormat.BITKEY) }

    LaunchedEffect(selectedWalletId) {
        if (selectedWalletId.isNotBlank()) {
            vm.setRawBuildWallet(selectedWalletId)
            vm.loadUtxos(selectedWalletId)
        }
    }
    LaunchedEffect(wallets) {
        if (selectedWalletId.isBlank() && wallets.isNotEmpty()) {
            selectedWalletId = wallets.first().id
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Raw builder") },
                navigationIcon = {
                    IconButton(onClick = {
                        if (raw.phase == MainViewModel.SendPhase.INPUT) {
                            vm.resetRawBuild()
                            onBack()
                        } else {
                            vm.resetRawBuild()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val rawError = raw.error
            if (rawError != null) ErrorBox(rawError)
            if (raw.busy) LoadingRow("Building…")

            when (raw.phase) {
                MainViewModel.SendPhase.INPUT -> RawInputPhase(
                    vm = vm,
                    wallets = wallets,
                    selectedWalletId = selectedWalletId,
                    onSelectWallet = { selectedWalletId = it },
                    inputs = inputs,
                    entries = entries,
                    feeRate = feeRate,
                    onFeeRate = { feeRate = it },
                    feeAbsolute = feeAbsolute,
                    onFeeAbsolute = { feeAbsolute = it },
                    rbf = rbf,
                    onRbf = { rbf = it },
                    locktime = locktime,
                    onLocktime = { locktime = it },
                    locktimeMode = locktimeMode,
                    onLocktimeMode = { locktimeMode = it },
                    locktimeDate = locktimeDate,
                    onLocktimeDate = { locktimeDate = it },
                    locktimeTime = locktimeTime,
                    onLocktimeTime = { locktimeTime = it },
                    txVersion = txVersion,
                    onTxVersion = { txVersion = it },
                    relLockMode = relLockMode,
                    onRelLockMode = { relLockMode = it; if (it != 0) txVersion = 2 },
                    relLockValue = relLockValue,
                    onRelLockValue = { relLockValue = it },
                    signNow = signNow,
                    onSignNow = { signNow = it },
                    onAddUtxo = { showUtxoPicker = true },
                    onAddManual = { showManualInput = true },
                    onBuild = {
                        val outs = entries.mapNotNull { e -> when (e) {
                            is OutUi.Pay -> {
                                val addr = e.address.trim()
                                val sats = e.amountBtc.trim().toLongOrNull()
                                if (addr.isEmpty() || sats == null || sats <= 0) null
                                else OutSpec.Payment(addr, sats)
                            }
                            is OutUi.Data -> opReturnPayloadOf(e.mode, e.text)?.let { OutSpec.OpReturnData(it) }
                            is OutUi.Change -> if (e.mode != 2) OutSpec.Change else null
                        } }
                        val change = entries.filterIsInstance<OutUi.Change>().firstOrNull()
                        val rate = feeRate.trim().toLongOrNull() ?: 5
                        vm.rawBuildTransaction(
                            walletId = selectedWalletId,
                            inputs = inputs.toList(),
                            outputs = outs,
                            customChangeAddress = change?.takeIf { it.mode == 1 }
                                ?.address?.trim()?.ifBlank { null },
                            feeRateSatVb = if (feeAbsolute) 1 else rate,
                            feeSats = if (feeAbsolute) feeRate.trim().toLongOrNull() else null,
                            rbf = rbf,
                            locktime = when (locktimeMode) {
                                1 -> locktime.trim().toLongOrNull() ?: 0
                                2 -> Locktime.parseDateTime(locktimeDate, locktimeTime) ?: 0
                                else -> 0
                            },
                            signLocally = signNow,
                            allowBurn = outs.isEmpty(),
                            version = (if (relLockMode != 0) 2 else txVersion).toLong(),
                            relativeLocktimeBlocks = if (relLockMode == 1) (relLockValue.toIntOrNull() ?: 0) else 0,
                            relativeLocktime512s = if (relLockMode == 2) (relLockValue.toIntOrNull() ?: 0) else 0,
                        )
                    },
                )

                MainViewModel.SendPhase.PSBT -> RawPsbtPhase(
                    raw = raw,
                    qrFormat = rawQrFormat,
                    onQrFormatChange = { rawQrFormat = it },
                    onImport = { showPsbtImport = true },
                    onReset = { vm.resetRawBuild() },
                )

                MainViewModel.SendPhase.SIGNED -> RawSignedPhase(
                    raw = raw,
                    broadcasting = raw.broadcasting,
                    onBroadcast = { vm.rawBroadcast() },
                    onReset = { vm.resetRawBuild() },
                )

                MainViewModel.SendPhase.SUCCESS -> {
                    SectionCard {
                        Text("Broadcast ✓", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Text("Transaction sent to the network.")
                        Spacer(Modifier.height(6.dp))
                        raw.txid?.let { CopyableMono(text = it, label = "txid") }
                        Spacer(Modifier.height(12.dp))
                        PrimaryBigButton(text = "Done", onClick = { vm.resetRawBuild(); onBack() })
                    }
                }

                else -> {}
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    // ---------------- wallet UTXO picker dialog
    if (showUtxoPicker && wallet != null) {
        val utxoState = utxoStates[wallet.id]
        AlertDialog(
            onDismissRequest = { showUtxoPicker = false },
            title = { Text("Add wallet input") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (utxoState?.loading == true) {
                        LoadingRow("Loading UTXOs…")
                    }
                    val list = utxoState?.utxos.orEmpty()
                    if (list.isEmpty() && utxoState?.loading != true) {
                        Text("No UTXOs loaded. Pull the wallet first.")
                    }
                    for (u in list) {
                        val already = inputs.any { it.txid == u.txid && it.vout == u.vout }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = already,
                                enabled = !u.frozen,
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        inputs.add(
                                            MainViewModel.RawInputSpec(
                                                txid = u.txid,
                                                vout = u.vout,
                                                valueSats = u.valueSats,
                                                scriptPubKeyHex = null,
                                                chain = u.chain,
                                                index = u.index,
                                                address = u.address,
                                                fromWallet = true,
                                            ),
                                        )
                                    } else {
                                        inputs.removeAll { it.txid == u.txid && it.vout == u.vout }
                                    }
                                },
                            )
                            Column(Modifier.padding(start = 4.dp)) {
                                Text(
                                    "${Units.toSatsString(u.valueSats)} sats" +
                                        if (u.frozen) " (frozen)" else if (u.confirmed) "" else " (unconfirmed)",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    "${u.txid.take(16)}…:${u.vout}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showUtxoPicker = false }) { Text("Done") }
            },
        )
    }

    // ---------------- manual input dialog
    if (showManualInput) {
        var mTxid by remember { mutableStateOf("") }
        var mVout by remember { mutableStateOf("") }
        var mAmount by remember { mutableStateOf("") }
        var mSpk by remember { mutableStateOf("") }
        var fetching by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showManualInput = false },
            title = { Text("Add external input") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = mTxid,
                        onValueChange = { mTxid = it.trim().take(64) },
                        label = { Text("Prev txid (hex)") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = mVout,
                        onValueChange = { mVout = it.filter { c -> c.isDigit() }.take(8) },
                        label = { Text("vout") },
                        singleLine = true,
                    )
                    OutlinedButton(
                        enabled = mTxid.length == 64 && mVout.isNotEmpty() && wallet != null,
                        onClick = {
                            fetching = true
                            vm.fetchPrevout(wallet!!.network, mTxid, mVout.toLong())
                        },
                    ) { Text(if (fetching) "Fetching…" else "Fetch amount & script online") }
                    prevout?.let { p ->
                        LaunchedEffect(p) {
                            if (mAmount.isBlank()) mAmount = p.valueSats.toString()
                            if (mSpk.isBlank()) mSpk = p.scriptPubKeyHex
                            fetching = false
                        }
                        p.address?.let {
                            Text(
                                "Prevout address: $it",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    OutlinedTextField(
                        value = mAmount,
                        onValueChange = { mAmount = it.filter { c -> c.isDigit() }.take(16) },
                        label = { Text("Amount (sats)") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = mSpk,
                        onValueChange = { mSpk = it.trim().take(200) },
                        label = { Text("scriptPubKey hex (optional for display)") },
                        singleLine = true,
                    )
                    Text(
                        "External inputs are included in the PSBT unsigned; sign them elsewhere and merge.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = mTxid.length == 64 && mVout.isNotEmpty() &&
                        (mAmount.toLongOrNull() ?: 0) > 0,
                    onClick = {
                        inputs.add(
                            MainViewModel.RawInputSpec(
                                txid = mTxid,
                                vout = mVout.toLong(),
                                valueSats = mAmount.toLong(),
                                scriptPubKeyHex = mSpk.trim().ifBlank { null },
                                address = prevout?.address,
                                fromWallet = false,
                            ),
                        )
                        vm.clearPrevout()
                        showManualInput = false
                    },
                ) { Text("Add") }
            },
            dismissButton = {
                TextButton(onClick = { showManualInput = false; vm.clearPrevout() }) { Text("Cancel") }
            },
        )
    }

    // ---------------- PSBT import dialog
    if (showPsbtImport) {
        AlertDialog(
            onDismissRequest = { showPsbtImport = false },
            title = { Text("Import signed PSBT") },
            text = {
                Column {
                    OutlinedTextField(
                        value = psbtText,
                        onValueChange = { psbtText = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("base64 or hex PSBT") },
                        minLines = 3,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QrScanButton("Scan QR", onResult = { scanned ->
                            vm.rawImportSignedPsbt(scanned)
                            psbtText = ""
                            showPsbtImport = false
                        })
                        OutlinedButton(onClick = { rawPsbtFilePicker.launch(arrayOf("*/*")) }) {
                            Text("Open file")
                        }
                    }
                    Text(
                        "Scanning understands BBQr, UR and Forest frames.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = psbtText.isNotBlank(),
                    onClick = {
                        vm.rawImportSignedPsbt(psbtText)
                        psbtText = ""
                        showPsbtImport = false
                    },
                ) { Text("Merge") }
            },
            dismissButton = {
                TextButton(onClick = { showPsbtImport = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun RawInputPhase(
    vm: MainViewModel,
    wallets: List<com.bitcoinwallet.core.wallet.WalletData>,
    selectedWalletId: String,
    onSelectWallet: (String) -> Unit,
    inputs: androidx.compose.runtime.snapshots.SnapshotStateList<MainViewModel.RawInputSpec>,
    entries: androidx.compose.runtime.snapshots.SnapshotStateList<OutUi>,
    feeRate: String,
    onFeeRate: (String) -> Unit,
    feeAbsolute: Boolean,
    onFeeAbsolute: (Boolean) -> Unit,
    rbf: Boolean,
    onRbf: (Boolean) -> Unit,
    locktime: String,
    onLocktime: (String) -> Unit,
    locktimeMode: Int,
    onLocktimeMode: (Int) -> Unit,
    locktimeDate: String,
    onLocktimeDate: (String) -> Unit,
    locktimeTime: String,
    onLocktimeTime: (String) -> Unit,
    txVersion: Int,
    onTxVersion: (Int) -> Unit,
    relLockMode: Int,
    onRelLockMode: (Int) -> Unit,
    relLockValue: String,
    onRelLockValue: (String) -> Unit,
    signNow: Boolean,
    onSignNow: (Boolean) -> Unit,
    onAddUtxo: () -> Unit,
    onAddManual: () -> Unit,
    onBuild: () -> Unit,
) {
    val wallet = wallets.firstOrNull { it.id == selectedWalletId }
    SectionCard {
        Text("Signer wallet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        if (wallets.isEmpty()) {
            Text("Create or import a wallet first — it holds the keys that can sign.")
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (w in wallets) {
                    SelectableChip(
                        text = w.name,
                        selected = w.id == selectedWalletId,
                        onClick = { onSelectWallet(w.id) },
                    )
                }
            }
            wallet?.let {
                Text(
                    "Own inputs from this wallet are signed automatically; external inputs produce an " +
                        "unsigned PSBT you can sign elsewhere and merge back.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    SectionCard {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Inputs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "${inputs.sumOf { it.valueSats }} sats",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(8.dp))
        for ((i, input) in inputs.withIndex()) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${input.txid.take(20)}…:${input.vout}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        "${Units.toSatsString(input.valueSats)} sats · " +
                            (input.address ?: "external"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = { if (i > 0) inputs.add(i - 1, inputs.removeAt(i)) },
                    enabled = i > 0,
                ) { Text("↑") }
                TextButton(
                    onClick = { if (i < inputs.lastIndex) inputs.add(i + 1, inputs.removeAt(i)) },
                    enabled = i < inputs.lastIndex,
                ) { Text("↓") }
                TextButton(onClick = { inputs.removeAt(i) }) {
                    Text("Remove")
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onAddUtxo, enabled = wallet != null) { Text("＋ Wallet UTXO") }
            OutlinedButton(onClick = onAddManual) { Text("＋ External") }
        }
    }

    SectionCard {
        Text("Outputs (any order)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Payments, OP_RETURNs and the change row can be interleaved freely — the order here is the order on chain.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val payRows = entries.filterIsInstance<OutUi.Pay>()
        val dataRows = entries.filterIsInstance<OutUi.Data>()
        if (payRows.isEmpty() && dataRows.isEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                if (entries.filterIsInstance<OutUi.Change>().firstOrNull()?.mode == 2) {
                    "No payment or data rows and change is None (fee) — this is a burn build: all inputs go to the fee."
                } else {
                    "No payment or data rows — everything left after the fee goes to the change output."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        entries.forEachIndexed { i, e ->
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when (e) {
                        is OutUi.Pay -> "Output ${i + 1} · payment"
                        is OutUi.Data -> "Output ${i + 1} · OP_RETURN"
                        is OutUi.Change -> "Output ${i + 1} · change"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Row {
                    TextButton(
                        onClick = { if (i > 0) entries.add(i - 1, entries.removeAt(i)) },
                        enabled = i > 0,
                    ) { Text("↑") }
                    TextButton(
                        onClick = { if (i < entries.lastIndex) entries.add(i + 1, entries.removeAt(i)) },
                        enabled = i < entries.lastIndex,
                    ) { Text("↓") }
                    if (e !is OutUi.Change) {
                        TextButton(onClick = { entries.removeAt(i) }) { Text("✕") }
                    }
                }
            }
            when (e) {
                is OutUi.Pay -> {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = e.address,
                            onValueChange = { entries[i] = e.copy(address = it) },
                            modifier = Modifier.weight(1.4f),
                            label = { Text("Address ${i + 1}") },
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = e.amountBtc,
                            onValueChange = { entries[i] = e.copy(amountBtc = it.filter { c -> c.isDigit() }) },
                            modifier = Modifier.weight(1f),
                            label = { Text("sats") },
                            singleLine = true,
                        )
                    }
                }

                is OutUi.Data -> {
                    Spacer(Modifier.height(6.dp))
                    Row {
                        SelectableChip("UTF-8", e.mode == 0, onClick = { entries[i] = e.copy(mode = 0) })
                        Spacer(Modifier.width(4.dp))
                        SelectableChip("ASCII", e.mode == 1, onClick = { entries[i] = e.copy(mode = 1) })
                        Spacer(Modifier.width(4.dp))
                        SelectableChip("HEX", e.mode == 2, onClick = { entries[i] = e.copy(mode = 2) })
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = e.text,
                        onValueChange = { entries[i] = e.copy(text = it) },
                        label = { Text(if (e.mode == 2) "hex bytes" else "text to embed") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    val payload = opReturnPayloadOf(e.mode, e.text)
                    if (payload != null) {
                        Text(
                            "HEX: " + Hex.encode(payload).take(72),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "Size: ${payload.size} bytes (standardness limit ≈ 80)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (e.text.isNotBlank() && e.mode == 2) {
                        Text(
                            "Invalid hex — enter pairs of hex characters (e.g. 48656c6c6f)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                is OutUi.Change -> {
                    Spacer(Modifier.height(6.dp))
                    Row {
                        SelectableChip("Wallet", e.mode == 0, onClick = { entries[i] = e.copy(mode = 0) })
                        Spacer(Modifier.width(4.dp))
                        SelectableChip("Custom", e.mode == 1, onClick = { entries[i] = e.copy(mode = 1) })
                        Spacer(Modifier.width(4.dp))
                        SelectableChip("None (fee)", e.mode == 2, onClick = { entries[i] = e.copy(mode = 2) })
                    }
                    when (e.mode) {
                        1 -> {
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = e.address,
                                onValueChange = { entries[i] = e.copy(address = it) },
                                label = { Text("Custom change address") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        2 -> {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "No change output — the leftover input value becomes fee.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        else -> {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Leftover returns to the next change address of this wallet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { entries.add(OutUi.Pay("", "")) },
                modifier = Modifier.weight(1f),
            ) { Text("＋ Payment") }
            OutlinedButton(
                onClick = { entries.add(OutUi.Data(0, "")) },
                modifier = Modifier.weight(1f),
            ) { Text("＋ OP_RETURN") }
        }
    }

    SectionCard {
        Text("Options", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row {
            SelectableChip("sat/vB", !feeAbsolute, onClick = { onFeeAbsolute(false) })
            Spacer(Modifier.width(6.dp))
            SelectableChip("total sats", feeAbsolute, onClick = { onFeeAbsolute(true) })
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = feeRate,
            onValueChange = { onFeeRate(it.filter { c -> c.isDigit() }.take(9)) },
            label = { Text(if (feeAbsolute) "Total fee (sats)" else "Fee rate (sat/vB)") },
            supportingText = {
                Text(
                    if (feeAbsolute) "The exact fee for the whole transaction, any size"
                    else "Fee per virtual byte",
                )
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Text("Locktime", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(6.dp))
        Row {
            SelectableChip("None", locktimeMode == 0, onClick = { onLocktimeMode(0) })
            Spacer(Modifier.padding(3.dp))
            SelectableChip("Block height", locktimeMode == 1, onClick = { onLocktimeMode(1) })
            Spacer(Modifier.padding(3.dp))
            SelectableChip("Date & time", locktimeMode == 2, onClick = { onLocktimeMode(2) })
        }
        if (locktimeMode == 1) {
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = locktime,
                onValueChange = { onLocktime(it.filter { c -> c.isDigit() }) },
                label = { Text("block height (e.g. 900000)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (locktimeMode == 2) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = locktimeDate,
                    onValueChange = { onLocktimeDate(it.filter { c -> c.isDigit() || c == '/' || c == '-' || c == '.' }) },
                    label = { Text("date, e.g. 2026/10/03") },
                    modifier = Modifier.weight(1.4f),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = locktimeTime,
                    onValueChange = { onLocktimeTime(it.filter { c -> c.isDigit() || c == ':' }) },
                    label = { Text("time (opt.)") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
            }
            val parsedTs = Locktime.parseDateTime(locktimeDate, locktimeTime)
            if (parsedTs != null) {
                Text(
                    "Unlockable from ${Locktime.format(parsedTs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "Enter a valid date (YYYY/MM/DD) — it is converted to a Unix timestamp locktime.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Transaction version", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.padding(4.dp))
            SelectableChip(
                "1",
                txVersion == 1 && relLockMode == 0,
                onClick = { if (relLockMode == 0) onTxVersion(1) },
            )
            Spacer(Modifier.padding(3.dp))
            SelectableChip("2 (default)", txVersion == 2 || relLockMode != 0, onClick = { onTxVersion(2) })
        }
        Spacer(Modifier.height(8.dp))
        Text("Relative timelock (BIP-68)", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(6.dp))
        Row {
            SelectableChip("Off", relLockMode == 0, onClick = { onRelLockMode(0) })
            Spacer(Modifier.padding(3.dp))
            SelectableChip("Blocks", relLockMode == 1, onClick = { onRelLockMode(1) })
            Spacer(Modifier.padding(3.dp))
            SelectableChip("512s units", relLockMode == 2, onClick = { onRelLockMode(2) })
        }
        if (relLockMode != 0) {
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = relLockValue,
                onValueChange = { onRelLockValue(it.filter { c -> c.isDigit() }.take(5)) },
                label = { Text(if (relLockMode == 1) "blocks (1-65535)" else "units (1-65535)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Text(
                "Sequence numbers also signal RBF; version 2 is enforced.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Signal RBF")
            Switch(checked = rbf, onCheckedChange = onRbf)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Sign now")
            Switch(checked = signNow, onCheckedChange = onSignNow)
        }
        if (!signNow) {
            Text(
                "Builds an unsigned PSBT even for wallet inputs — sign it later and merge the " +
                    "signed PSBT back here before broadcasting.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    val payRows = entries.filterIsInstance<OutUi.Pay>()
    val dataRows = entries.filterIsInstance<OutUi.Data>()
    val changeRow = entries.filterIsInstance<OutUi.Change>().firstOrNull()
    val dataInvalid = dataRows.any { it.text.isNotBlank() && opReturnPayloadOf(it.mode, it.text) == null }
    val payOk = payRows.all { it.address.isBlank() || (it.amountBtc.toLongOrNull() ?: 0L) > 0 }
    val hasPay = payRows.any { it.address.isNotBlank() && it.amountBtc.toLongOrNull() != null }
    val hasData = dataRows.any { it.text.isNotBlank() }
    // Burn build: no payment/data rows and change explicitly disabled.
    val burn = payRows.isEmpty() && dataRows.isEmpty() && changeRow?.mode == 2
    val outputsOk = hasPay || hasData || (changeRow?.mode != 2) || burn
    val inputsValid = inputs.isNotEmpty() && !dataInvalid && payOk && outputsOk
    PrimaryBigButton(
        text = if (burn) "Build burn transaction" else "Build transaction",
        enabled = inputsValid && feeRate.toLongOrNull() != null && wallet != null,
        onClick = onBuild,
    )
}


@Composable
private fun RawPsbtPhase(
    raw: MainViewModel.RawBuildUi,
    qrFormat: QrExportFormat,
    onQrFormatChange: (QrExportFormat) -> Unit,
    onImport: () -> Unit,
    onReset: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val psbtFileSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> if (uri != null) raw.psbtBase64?.let { writeTextToUri(context, uri, it) } }

    SectionCard {
        Text("Waiting for signatures", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "${raw.sigsHave}/${raw.sigsNeed} signatures collected. Sign this PSBT whenever you are " +
                "ready (offline, another device, or the wallet later) and merge the result back " +
                "here — external inputs must be signed with their own wallet.",
        )
        Spacer(Modifier.height(10.dp))
        Text("Unsigned PSBT", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(4.dp))
        raw.psbtBase64?.let {
            CopyableMono(text = it, label = "PSBT", maxLines = 4)
            Spacer(Modifier.height(8.dp))
            QrFormatPicker(current = qrFormat, onChange = onQrFormatChange)
            Spacer(Modifier.height(8.dp))
            MultiFrameQr(data = it, size = 260.dp, format = qrFormat, bbqrFileType = 'P')
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { psbtFileSaver.launch("transaction.psbt") }) {
                Text("Save .psbt file")
            }
        }
        Spacer(Modifier.height(10.dp))
        PrimaryBigButton(text = "Import signed PSBT", onClick = onImport)
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) { Text("Start over") }
    }
}

@Composable
private fun RawSignedPhase(
    raw: MainViewModel.RawBuildUi,
    broadcasting: Boolean,
    onBroadcast: () -> Unit,
    onReset: () -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Signed ✓", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Tag("not broadcast", MaterialTheme.colorScheme.tertiary)
        }
        Spacer(Modifier.height(4.dp))
        Text("The transaction is fully signed. Keep the raw hex or broadcast it when ready.")
        Spacer(Modifier.height(8.dp))
        raw.txid?.let {
            Text("txid", style = MaterialTheme.typography.labelLarge)
            CopyableMono(text = it, label = "txid")
            Spacer(Modifier.height(8.dp))
        }
        Text("Raw transaction", style = MaterialTheme.typography.labelLarge)
        raw.txHex?.let { CopyableMono(text = it, label = "raw transaction", maxLines = 5) }
        Spacer(Modifier.height(12.dp))
        PrimaryBigButton(
            text = if (broadcasting) "Broadcasting…" else "Broadcast now",
            enabled = !broadcasting,
            onClick = onBroadcast,
        )
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) { Text("Start over") }
    }
}
