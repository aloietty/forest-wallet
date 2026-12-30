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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import com.bitcoinwallet.app.ui.components.QrScanButton
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SighashSelector
import com.bitcoinwallet.app.ui.components.sighashLabel
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.app.util.copyToClipboard
import com.bitcoinwallet.app.util.readPsbtTextFromUri
import com.bitcoinwallet.app.util.shareText
import com.bitcoinwallet.app.util.writeTextToUri
import com.bitcoinwallet.core.util.Units
import com.bitcoinwallet.core.wallet.WalletKind

/**
 * Air-gapped PSBT signer: import (paste / file / QR), review in full detail,
 * sign with local keys, export the signed PSBT (QR / file / copy) or broadcast.
 */
@Composable
fun SignPsbtScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.psbtSign.collectAsState()
    val wallets by vm.wallets.collectAsState()
    val context = LocalContext.current

    var input by rememberSaveable { mutableStateOf("") }
    val sighashChoices = remember { androidx.compose.runtime.mutableStateMapOf<Int, Int>() }
    val utxoStates by vm.utxoStates.collectAsState()

    // "Add inputs & outputs" contribution editor state
    var contributeOpen by remember { mutableStateOf(false) }
    var contribWalletId by rememberSaveable { mutableStateOf<String?>(null) }
    var contribUtxos by rememberSaveable { mutableStateOf(listOf<String>()) }
    var contribOutputs by remember { mutableStateOf(listOf("" to "")) }
    var contribError by remember { mutableStateOf<String?>(null) }
    var contribWalletMenu by remember { mutableStateOf(false) }
    var psbtQrFormat by rememberSaveable { mutableStateOf(QrExportFormat.BITKEY) }
    var txQrFormat by rememberSaveable { mutableStateOf(QrExportFormat.BITKEY) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = readPsbtTextFromUri(context, uri)
            if (text != null) {
                input = text
                vm.psbtImported(text)
            }
        }
    }
    val fileSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri != null) {
            state.signedPsbtBase64?.let { writeTextToUri(context, uri, it) }
        }
    }
    val txFileSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            state.txHex?.let { writeTextToUri(context, uri, it) }
        }
    }

    // Wallets that can sign: encrypted ones need their password first (unlock).
    val signableWallets = wallets.filter {
        it.kind == WalletKind.SINGLE_SIG || (it.kind == WalletKind.MULTISIG && vm.canSignNow(it))
    }
    var askSignPassword by remember { mutableStateOf<String?>(null) } // wallet id pending password
    var showSignedQr by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sign PSBT", fontWeight = FontWeight.SemiBold) },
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
            if (state.decoded == null) {
                // ------------------------- import
                SectionCard {
                    Text("Import PSBT", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Paste base64/hex PSBT text, open a .psbt file, or scan an animated QR — " +
                            "BBQr (Sparrow, Nunchuk, Coldcard) and UR (BlueWallet, Keystone) both work. " +
                            "Everything below works fully offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = {
                            input = it
                            if (it.isBlank()) vm.psbtReset()
                        },
                        label = { Text("PSBT (base64 or hex)") },
                        modifier = Modifier.fillMaxWidth().height(120.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QrScanButton("Scan QR", onResult = { text ->
                            input = text
                            vm.psbtImported(text)
                        })
                        OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }) {
                            Text("Open file")
                        }
                        Button(
                            onClick = { vm.psbtImported(input) },
                            enabled = input.isNotBlank(),
                        ) { Text("Decode") }
                    }
                }
                state.error?.let {
                    Spacer(Modifier.height(12.dp))
                    ErrorBox(it)
                }
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text(
                        "The air-gapped workflow",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "1. Online wallet (or watch-only) creates the transaction and exports a PSBT\n" +
                            "2. Move it here via QR or file (USB, SD card…)\n" +
                            "3. Review every detail below before signing\n" +
                            "4. Sign — private keys never touch the internet\n" +
                            "5. Export the signed PSBT back and broadcast from the online wallet",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                // ------------------------- review
                val decoded = state.decoded!!
                SectionCard {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Review transaction", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (decoded.complete) Tag("fully signed", MaterialTheme.colorScheme.secondary)
                    }
                    Spacer(Modifier.height(8.dp))
                    KeyValueRow("Signatures", "${decoded.signaturesHave} / ${decoded.signaturesRequired}")
                    decoded.feeSats?.let {
                        KeyValueRow("Fee", "${Units.toBtcString(it)} BTC (${Units.toSatsString(it)} sats)")
                    }
                    decoded.feeRateSatVb?.let {
                        KeyValueRow("Fee rate", "%.1f sat/vB".format(it))
                    }
                    KeyValueRow("Locktime", decoded.tx.locktime.toString())
                    KeyValueRow("RBF", if (decoded.tx.rbf) "Enabled" else "Disabled", valueMono = false)
                    KeyValueRow("Size", "${decoded.tx.vsize} vB (est.)")
                }

                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text("Inputs (${decoded.tx.inputs.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    decoded.inputs.forEachIndexed { i, inputInfo ->
                        Spacer(Modifier.height(8.dp))
                        Column {
                            Text(
                                "#${i + 1}  ${Units.toBtcString(inputInfo.base.prevValueSats ?: 0)} BTC",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                inputInfo.base.prevAddress ?: "unknown address",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "${inputInfo.base.txid.take(24)}…:${inputInfo.base.vout}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            inputInfo.multisig?.let { ms ->
                                Tag("multisig ${ms.m}-of-${ms.n}", MaterialTheme.colorScheme.tertiary)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "signed by ${inputInfo.signedBy.size} key(s)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text("Outputs (${decoded.tx.outputs.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    decoded.tx.outputs.forEach { o ->
                        Spacer(Modifier.height(8.dp))
                        Column {
                            val label = when {
                                o.opReturn != null -> "OP_RETURN data"
                                else -> o.address ?: "unparsed script"
                            }
                            Text(
                                "${Units.toBtcString(o.valueSats)} BTC",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                label,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            o.opReturn?.let { op ->
                                Tag("${op.byteSize} bytes", MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(4.dp))
                                CopyableMono(op.utf8 ?: op.hex, label = "OP_RETURN")
                            }
                            Text(
                                o.type.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                state.error?.let {
                    Spacer(Modifier.height(12.dp))
                    ErrorBox(it)
                }

                Spacer(Modifier.height(14.dp))

                // ------------------------- add inputs & outputs (contribute)
                if (!state.complete) {
                    SectionCard {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Add inputs & outputs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = { contributeOpen = !contributeOpen }) {
                                Text(if (contributeOpen) "Hide" else "Open")
                            }
                        }
                        if (contributeOpen) {
                            Text(
                                "Contribute to this transaction before signing: add UTXOs from one of your " +
                                    "wallets as extra inputs, and new outputs. Typical uses: collaborative " +
                                    "spends, paying someone while joining their transaction, or completing a " +
                                    "SIGHASH_ANYONECANPAY flow. The added inputs stay unsigned — sign them below " +
                                    "after applying, with whatever sighash type fits.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            val contribWallet = wallets.firstOrNull { it.id == contribWalletId }
                            Text("Contributing wallet", style = MaterialTheme.typography.labelMedium)
                            Text(
                                contribWallet?.let { "${it.name} (${it.kind.displayName} · ${it.network.displayName})" }
                                    ?: "Choose a wallet…",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp)
                                    .clickable { contribWalletMenu = true },
                            )
                            DropdownMenu(expanded = contribWalletMenu, onDismissRequest = { contribWalletMenu = false }) {
                                wallets.forEach { w ->
                                    DropdownMenuItem(
                                        text = { Text("${w.name} (${w.kind.displayName} · ${w.network.displayName})") },
                                        onClick = {
                                            contribWalletId = w.id
                                            contribUtxos = emptyList()
                                            contribWalletMenu = false
                                        },
                                    )
                                }
                            }
                            if (contribWallet != null) {
                                if (contribWallet.network != vm.defaultNetwork.value) {
                                    Text(
                                        "⚠ This wallet is on ${contribWallet.network.displayName} while the app's default network is ${vm.defaultNetwork.value.displayName} — make sure the PSBT is for the same network as the contributing wallet.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                }
                                LaunchedEffect(contribWalletId) { vm.loadUtxos(contribWalletId!!) }
                                val utxoList = utxoStates[contribWalletId]?.utxos.orEmpty()
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Your UTXOs", style = MaterialTheme.typography.labelMedium)
                                    TextButton(onClick = { vm.loadUtxos(contribWalletId!!) }) { Text("↻") }
                                }
                                if (utxoList.isEmpty()) {
                                    Text(
                                        "No UTXOs loaded yet (or none synced).",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                utxoList.forEach { u ->
                                    val id = "${u.txid}:${u.vout}"
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(
                                            checked = id in contribUtxos,
                                            onCheckedChange = { on ->
                                                contribUtxos = if (on) contribUtxos + id else contribUtxos - id
                                            },
                                        )
                                        Column {
                                            Text(
                                                "${Units.toBtcString(u.valueSats)} BTC" +
                                                    if (u.confirmed) "" else " · unconfirmed",
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                            Text(
                                                u.address.take(24) + "…:" + u.vout,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Text("New outputs", style = MaterialTheme.typography.labelMedium)
                            contribOutputs.forEachIndexed { i, (addr, amt) ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedTextField(
                                        value = addr,
                                        onValueChange = { a ->
                                            contribOutputs = contribOutputs.toMutableList().also { it[i] = a to it[i].second }
                                        },
                                        label = { Text("address") },
                                        modifier = Modifier.weight(1.6f),
                                        singleLine = true,
                                    )
                                    OutlinedTextField(
                                        value = amt,
                                        onValueChange = { a ->
                                            contribOutputs = contribOutputs.toMutableList().also { it[i] = it[i].first to a }
                                        },
                                        label = { Text("BTC") },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true,
                                    )
                                    IconButton(onClick = {
                                        contribOutputs = contribOutputs.filterIndexed { j, _ -> j != i }
                                    }) {
                                        Icon(Icons.Filled.Close, contentDescription = "Remove", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                            TextButton(onClick = { contribOutputs = contribOutputs + ("" to "") }) {
                                Text("+ Add output")
                            }
                            contribError?.let {
                                Spacer(Modifier.height(6.dp))
                                ErrorBox(it)
                            }
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = {
                                    contribError = null
                                    val outs = contribOutputs.mapNotNull { (addr, amt) ->
                                        if (addr.isBlank() && amt.isBlank()) null else addr to amt
                                    }
                                    try {
                                        val parsed = outs.map { (addr, amt) ->
                                            val sats = Units.parseBtcToSats(amt)
                                                ?: throw IllegalArgumentException("Output amount \"$amt\" is not a valid BTC amount")
                                            addr.trim() to sats
                                        }
                                        val newPsbt = vm.contributeToPsbt(
                                            psbtText = input.ifBlank { state.psbtText },
                                            walletId = contribWalletId ?: throw IllegalArgumentException("Choose a contributing wallet first"),
                                            utxoIds = contribUtxos,
                                            newOutputs = parsed,
                                        )
                                        input = newPsbt
                                        sighashChoices.clear()
                                        vm.psbtImported(newPsbt)
                                        contribOutputs = listOf("" to "")
                                        contribUtxos = emptyList()
                                    } catch (e: Exception) {
                                        contribError = e.message ?: e.toString()
                                    }
                                },
                                enabled = contribUtxos.isNotEmpty() ||
                                    contribOutputs.any { it.first.isNotBlank() || it.second.isNotBlank() },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Apply to PSBT") }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }

                // ------------------------- sighash types
                if (!state.complete && decoded.inputs.isNotEmpty()) {
                    SectionCard {
                        Text(
                            "Sighash types",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "How much of the transaction each signature commits to. Leave on Auto to use " +
                                "the PSBT's own type (ALL by default, DEFAULT on taproot).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        decoded.inputs.forEachIndexed { i, inputInfo ->
                            SighashSelector(
                                index = i,
                                declared = inputInfo.sighashType,
                                selected = sighashChoices[i],
                                onSelect = { choice ->
                                    if (choice == null) sighashChoices.remove(i) else sighashChoices[i] = choice
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }

                // ------------------------- collaborative (FROST) signing
                if (!state.complete && state.psbtText != null) {
                    val frostInputs = remember(state.psbtText, decoded.inputs.size) {
                        runCatching {
                            val psbt = com.bitcoinwallet.core.psbt.Psbt.parseText(state.psbtText!!)
                            psbt.inputs.indices.filter { i ->
                                val wu = psbt.inputs[i].witnessUtxo
                                wu != null && wu.size > 34 && wu[9] == 0x51.toByte()
                            }
                        }.getOrDefault(emptyList())
                    }
                    if (frostInputs.isNotEmpty()) {
                        var frostInput by remember { mutableStateOf(frostInputs.first()) }
                        var frostSigners by remember { mutableStateOf("1,2") }
                        var frostRequest by remember { mutableStateOf<String?>(null) }
                        var frostSigText by remember { mutableStateOf("") }
                        var frostError by remember { mutableStateOf<String?>(null) }
                        var frostScriptPath by remember { mutableStateOf(false) }
                        var frostLeafScript by remember { mutableStateOf("") }
                        var frostControlBlock by remember { mutableStateOf("") }
                        SectionCard {
                            Text(
                                "Collaborative signing (FROST)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "For taproot inputs held by a threshold group: build a signing request, " +
                                    "run the session in Taproot Studio on the participants' devices, then paste " +
                                    "the resulting single signature back here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                frostInputs.forEach { i ->
                                    FilterChip(
                                        selected = frostInput == i,
                                        onClick = { frostInput = i },
                                        label = { Text("input #${i + 1}") },
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = frostSigners,
                                onValueChange = { frostSigners = it },
                                label = { Text("Signing participants (e.g. 1,2)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(
                                    selected = !frostScriptPath,
                                    onClick = { frostScriptPath = false },
                                    label = { Text("key path") },
                                )
                                Spacer(Modifier.width(6.dp))
                                FilterChip(
                                    selected = frostScriptPath,
                                    onClick = { frostScriptPath = true },
                                    label = { Text("script path (leaf)") },
                                )
                            }
                            if (frostScriptPath) {
                                OutlinedTextField(
                                    value = frostLeafScript,
                                    onValueChange = { frostLeafScript = it },
                                    label = { Text("Leaf script (hex — from the studio's Tap tree screen)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = frostControlBlock,
                                    onValueChange = { frostControlBlock = it },
                                    label = { Text("Control block (hex — same screen)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                            if (frostRequest == null) {
                                Button(onClick = {
                                    val signers = frostSigners.split(",", " ").mapNotNull { it.trim().toIntOrNull() }.distinct()
                                    if (signers.size < 2) {
                                        frostError = "List at least 2 participants"
                                    } else {
                                        runCatching {
                                            val label = "PSBT input #" + (frostInput + 1) + " — " +
                                                decoded.tx.outputs.size + " output(s)"
                                            if (frostScriptPath) {
                                                vm.frostScriptPathSigningRequest(
                                                    state.psbtText!!, frostInput, frostLeafScript, frostControlBlock, signers, label,
                                                )
                                            } else {
                                                vm.frostSigningRequest(state.psbtText!!, frostInput, signers, label)
                                            }
                                        }.onSuccess {
                                            frostRequest = it; frostError = null
                                        }.onFailure { frostError = it.message }
                                    }
                                }) { Text("Create signing request") }
                            } else {
                                Text(
                                    frostRequest!!,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 4,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = {
                                        context.let { c ->
                                            val clipboard = c.getSystemService(android.content.ClipboardManager::class.java)
                                            clipboard?.setText(frostRequest)
                                        }
                                    }) { Text("Copy request") }
                                    OutlinedButton(onClick = { frostRequest = null }) { Text("Discard") }
                                }
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = frostSigText,
                                    onValueChange = { frostSigText = it },
                                    label = { Text("Paste the FROST signature") },
                                    modifier = Modifier.fillMaxWidth(),
                                    minLines = 2,
                                )
                                Spacer(Modifier.height(6.dp))
                                Button(onClick = {
                                    runCatching {
                                        if (frostScriptPath) {
                                            vm.frostScriptPathApplySignature(
                                                state.psbtText!!, frostInput, frostSigText, frostLeafScript, frostControlBlock,
                                            )
                                        } else {
                                            vm.frostApplySignature(state.psbtText!!, frostInput, frostSigText)
                                        }
                                    }.onSuccess { newPsbt ->
                                        vm.psbtImported(newPsbt)
                                        frostRequest = null
                                        frostSigText = ""
                                        frostError = null
                                    }.onFailure { frostError = it.message }
                                }, enabled = frostSigText.isNotBlank()) { Text("Apply signature") }
                            }
                            frostError?.let {
                                Spacer(Modifier.height(4.dp))
                                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }

                // ------------------------- sign
                if (!state.complete) {
                    SectionCard {
                        Text("Sign with", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        if (signableWallets.isEmpty()) {
                            Text(
                                "No wallet on this device can sign. Create or import a wallet with private keys first.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            signableWallets.forEach { w ->
                                OutlinedButton(
                                    onClick = {
                                        if (vm.walletNeedsPassword(w, com.bitcoinwallet.core.wallet.ProtectedAction.SIGN_TRANSACTION)) {
                                            askSignPassword = w.id
                                        } else {
                                            vm.psbtSignWith(w.id, sighashChoices.toMap())
                                        }
                                    },
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                ) {
                                    Column {
                                        Text(w.name, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "${w.kind.displayName} · ${w.network.displayName}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        if (state.busy) {
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.height(16.dp).padding(0.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.padding(4.dp))
                                Text("Deriving keys and signing…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                } else {
                    SectionCard {
                        Text(
                            "✓ Fully signed",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                        if (state.newlySigned > 0) {
                            Text(
                                "Added ${state.newlySigned} signature(s) on this device.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("Export signed PSBT", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Forest frames scan on this wallet; BBQr and UR scan on other wallets.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        if (showSignedQr) {
                            QrFormatPicker(current = psbtQrFormat, onChange = { psbtQrFormat = it })
                            Spacer(Modifier.height(8.dp))
                            MultiFrameQr(
                                data = state.signedPsbtBase64 ?: "",
                                size = 260.dp,
                                format = psbtQrFormat,
                                bbqrFileType = 'P',
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        OutlinedButton(onClick = { showSignedQr = !showSignedQr }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (showSignedQr) "Hide QR code" else "Show QR code")
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = {
                                copyToClipboard(context, "signed PSBT", state.signedPsbtBase64 ?: "")
                            }) { Text("Copy") }
                            OutlinedButton(onClick = {
                                shareText(context, "Signed PSBT", state.signedPsbtBase64 ?: "")
                            }) { Text("Share") }
                            OutlinedButton(onClick = { fileSaver.launch("signed.psbt") }) {
                                Text("Save file")
                            }
                        }
                        if (state.txHex != null) {
                            Spacer(Modifier.height(16.dp))
                            Text(
                                "Export signed transaction (hex)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(8.dp))
                            if (showSignedQr) {
                                QrFormatPicker(current = txQrFormat, onChange = { txQrFormat = it })
                                Spacer(Modifier.height(8.dp))
                                MultiFrameQr(
                                    data = state.txHex ?: "",
                                    size = 260.dp,
                                    format = txQrFormat,
                                    payloadIsHex = true,
                                    bbqrFileType = 'T',
                                    urType = "bytes",
                                )
                                Spacer(Modifier.height(10.dp))
                            }
                            OutlinedButton(onClick = { showSignedQr = !showSignedQr }, modifier = Modifier.fillMaxWidth()) {
                                Text(if (showSignedQr) "Hide QR code" else "Show QR code")
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = {
                                    copyToClipboard(context, "signed transaction", state.txHex ?: "")
                                }) { Text("Copy hex") }
                                OutlinedButton(onClick = { txFileSaver.launch("signed-transaction.tx") }) {
                                    Text("Save file")
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { vm.psbtBroadcast(state.walletId ?: "") },
                            enabled = state.txHex != null && !state.busy && state.broadcastTxid == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (state.broadcastTxid == null) "Broadcast from here" else "Broadcast ✓")
                        }
                        state.broadcastTxid?.let {
                            Spacer(Modifier.height(8.dp))
                            CopyableMono(it, label = "txid")
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
    askSignPassword?.let { wid ->
        val target = wallets.firstOrNull { it.id == wid } ?: return@let
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Password required",
            supportingText = if (target.encrypted && !vm.isUnlocked(target.id)) {
                "This wallet is encrypted — enter its password to unlock signing for this session."
            } else {
                "Signing transactions is protected by ${target.name}'s password."
            },
            verify = { pw ->
                (vm.authorize(target, com.bitcoinwallet.core.wallet.ProtectedAction.SIGN_TRANSACTION, pw) == null)
                    .also { ok -> if (ok) vm.psbtSignWith(wid, sighashChoices.toMap()) }
            },
            onDismiss = { askSignPassword = null },
        )
    }

                OutlinedButton(onClick = { vm.psbtReset(); input = "" }, modifier = Modifier.fillMaxWidth()) {
                    Text("Start over")
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
