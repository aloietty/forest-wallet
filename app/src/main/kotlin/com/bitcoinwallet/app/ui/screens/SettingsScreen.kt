package com.bitcoinwallet.app.ui.screens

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Checkbox
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.KeyValueRow
import com.bitcoinwallet.app.ui.components.MultiFrameQr
import com.bitcoinwallet.app.ui.components.NetworkPicker
import com.bitcoinwallet.app.ui.components.QrExportFormat
import com.bitcoinwallet.app.ui.components.QrFormatPicker
import com.bitcoinwallet.app.ui.components.QrScanButton
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.theme.AppPalette
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.app.util.readTextFromUri
import com.bitcoinwallet.app.util.writeTextToUri
import com.bitcoinwallet.core.NetworkType
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import java.text.SimpleDateFormat
import java.util.Date

@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val fiat by vm.fiatCurrency.collectAsState()
    val theme by vm.theme.collectAsState()
    val defaultNetwork by vm.defaultNetwork.collectAsState()
    val appLock by vm.appLock.collectAsState()
    val autoSync by vm.autoSyncOnOpen.collectAsState()
    val backup by vm.backup.collectAsState()
    val wallets by vm.wallets.collectAsState()
    val context = LocalContext.current

    var showBackupPw by remember { mutableStateOf(false) }
    var showRestore by remember { mutableStateOf(false) }
    var pickWallets by remember { mutableStateOf(false) }
    var backupSel by remember { mutableStateOf(setOf<String>()) }
    val backupSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> if (uri != null) backup.exportedText?.let { writeTextToUri(context, uri, it) } }
    val backupPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readTextFromUri(context, uri)?.let { vm.stageBackup(it) }
    }

    var setupLock by remember { mutableStateOf<String?>(null) }
    var disableLock by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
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
                Text("Theme", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "The palette for dark and light mode. Applies immediately.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                AppPalette.entries.chunked(3).forEach { row ->
                    Row {
                        for (palette in row) {
                            SelectableChip(palette.short, selected = theme == palette, onClick = { vm.setTheme(palette) })
                            Spacer(Modifier.padding(3.dp))
                        }
                    }
                }
                Text(
                    theme.label + " \u2014 " + theme.blurb,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("Default network", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Preselected when creating new wallets.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                NetworkPicker(selected = defaultNetwork, onSelect = { vm.setDefaultNetwork(it) })
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("Fiat currency", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Used for secondary balance amounts (price from mempool.space).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Row {
                    for (code in listOf("USD", "EUR", "GBP", "JPY")) {
                        SelectableChip(code, selected = fiat == code, onClick = { vm.setFiatCurrency(code) })
                        Spacer(Modifier.padding(3.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("Wallet syncing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (autoSync) {
                        "Balance and transactions are checked automatically whenever you open a wallet or the send screen. The refresh button still works any time."
                    } else {
                        "Wallets open instantly showing the last synced state. Use the refresh button on a wallet (or \"↻ Refresh\" on the send screen) to check the server."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Row {
                    SelectableChip("Automatic on open", selected = autoSync, onClick = { vm.setAutoSyncOnOpen(true) })
                    Spacer(Modifier.padding(3.dp))
                    SelectableChip("Manual only", selected = !autoSync, onClick = { vm.setAutoSyncOnOpen(false) })
                }
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("Backup & restore", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "One encrypted file (or QR code) with the wallets YOU choose — one, some, or all — " +
                        "each with its secrets, plus the address book and settings, protected by its own " +
                        "password. Wallets that are encrypted at rest stay encrypted inside the backup too, " +
                        "so their own passwords still apply.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            backupSel = wallets.map { it.id }.toSet()
                            pickWallets = true
                        },
                        enabled = !backup.busy && wallets.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) { Text(if (backup.busy) "Encrypting…" else "Back up now") }
                    OutlinedButton(onClick = { showRestore = true }, modifier = Modifier.weight(1f)) {
                        Text("Restore a backup")
                    }
                }
                backup.error?.let {
                    Spacer(Modifier.height(8.dp))
                    ErrorBox(it)
                }
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("App lock", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (appLock.enabled) {
                        "The whole app asks for the ${if (appLock.type == "pin") "PIN" else "password"} when opened."
                    } else {
                        "Lock the entire app with a PIN or password. Wallets stay encrypted on top of this."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                if (appLock.enabled) {
                    KeyValueRow("Lock type", if (appLock.type == "pin") "PIN" else "Password", valueMono = false)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Switch(checked = appLock.lockOnBackground, onCheckedChange = { vm.setLockOnBackground(it) })
                        Spacer(Modifier.padding(4.dp))
                        Text("Lock when app goes to background")
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { setupLock = appLock.type }, modifier = Modifier.weight(1f)) {
                            Text("Change")
                        }
                        OutlinedButton(onClick = { disableLock = true }, modifier = Modifier.weight(1f)) {
                            Text("Turn off", color = MaterialTheme.colorScheme.error)
                        }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { setupLock = "pin" }, modifier = Modifier.weight(1f)) {
                            Text("Set PIN")
                        }
                        OutlinedButton(onClick = { setupLock = "password" }, modifier = Modifier.weight(1f)) {
                            Text("Set password")
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("About", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                KeyValueRow("App", "Bitcoin Wallet 1.16.0", valueMono = false)
                KeyValueRow("Signing", "ECDSA · BIP-143 P2WPKH/P2WSH", valueMono = false)
                KeyValueRow("PSBT", "BIP-174", valueMono = false)
                KeyValueRow("Explorer", "mempool.space (Esplora API)", valueMono = false)
                KeyValueRow("Privacy", "keys never leave the device", valueMono = false)
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    setupLock?.let { preselected ->
        AppLockSetupDialog(
            initialType = preselected,
            isChange = appLock.enabled,
            onSet = { type, secret ->
                val err = vm.setAppLock(type, secret)
                if (err == null) setupLock = null
                err
            },
            onDismiss = { setupLock = null },
        )
    }
    if (disableLock) {
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Turn off app lock",
            supportingText = "Enter the current ${if (appLock.type == "pin") "PIN" else "password"}.",
            digitsOnly = appLock.type == "pin",
            verify = { secret -> vm.disableAppLock(secret).also { if (it) disableLock = false } },
            onDismiss = { disableLock = false },
        )
    }

    if (pickWallets) {
        WalletPickBackupDialog(
            wallets = wallets,
            selection = backupSel,
            onToggle = { id -> backupSel = if (id in backupSel) backupSel - id else backupSel + id },
            onAll = { backupSel = wallets.map { it.id }.toSet() },
            onNone = { backupSel = emptySet() },
            onContinue = {
                pickWallets = false
                showBackupPw = true
            },
            onDismiss = { pickWallets = false },
        )
    }

    if (showBackupPw) {
        BackupPasswordDialog(
            onDismiss = { showBackupPw = false },
            onConfirm = { pw ->
                showBackupPw = false
                vm.exportBackup(pw, backupSel)
            },
        )
    }

    backup.exportedText?.let { text ->
        BackupReadyDialog(
            backupText = text,
            walletCount = if (backupSel.isNotEmpty()) backupSel.size else wallets.size,
            onSaveFile = {
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm").format(Date())
                backupSaver.launch("bitcoinwallet-backup-$stamp.bkb")
            },
            onCopy = { com.bitcoinwallet.app.util.copyToClipboard(context, "backup", text) },
            onDismiss = { vm.resetBackupUi() },
        )
    }

    if (showRestore) {
        RestoreBackupDialog(
            state = backup,
            onStageText = { vm.stageBackup(it) },
            onPickFile = { backupPicker.launch(arrayOf("*/*")) },
            onRestore = { pw, replaceAll -> vm.restoreBackup(pw, replaceAll) },
            onDismiss = {
                showRestore = false
                vm.resetBackupUi()
            },
        )
    }
}

@Composable
private fun AppLockSetupDialog(
    initialType: String,
    isChange: Boolean,
    onSet: (type: String, secret: String) -> String?,
    onDismiss: () -> Unit,
) {
    var type by remember { mutableStateOf(initialType) }
    var secret by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isChange) "Change app lock" else "App lock") },
        text = {
            Column {
                Text(
                    "The lock is asked when the app opens (and after backgrounding, if enabled).",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.bitcoinwallet.app.ui.components.SelectableChip("PIN", type == "pin", onClick = { type = "pin" })
                    com.bitcoinwallet.app.ui.components.SelectableChip("Password", type == "password", onClick = { type = "password" })
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = secret,
                    onValueChange = { secret = if (type == "pin") it.filter { c -> c.isDigit() } else it; error = null },
                    label = { Text(if (type == "pin") "New PIN (6+ digits)" else "New password (8+ chars)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (type == "pin") KeyboardType.NumberPassword else KeyboardType.Password,
                    ),
                    isError = error != null,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = if (type == "pin") it.filter { c -> c.isDigit() } else it; error = null },
                    label = { Text("Repeat") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (type == "pin") KeyboardType.NumberPassword else KeyboardType.Password,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                error = when {
                    (type == "pin" && secret.length < 6) -> "PIN must be at least 6 digits"
                    (type == "password" && secret.length < 8) -> "Password must be at least 8 characters"
                    secret != confirm -> "The entries do not match"
                    else -> onSet(type, secret)
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------- backup dialogs

@Composable
private fun BackupPasswordDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var pw by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set a backup password") },
        text = {
            Column {
                Text(
                    "This one password encrypts the entire backup — every recovery phrase and " +
                        "private key on this device. It cannot be recovered if forgotten.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = pw,
                    onValueChange = { pw = it; err = null },
                    label = { Text("Backup password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it; err = null },
                    label = { Text("Repeat password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                err?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                err = when {
                    pw.length < 4 -> "At least 4 characters"
                    pw != confirm -> "The entries do not match"
                    else -> null
                }
                if (err == null) onConfirm(pw)
            }) { Text("Create backup") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun BackupReadyDialog(
    backupText: String,
    walletCount: Int,
    onSaveFile: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showQr by remember { mutableStateOf(false) }
    var qrFormat by remember { mutableStateOf(QrExportFormat.BITKEY) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Backup ready") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "The encrypted backup holds $walletCount wallet(s) with their secrets, the " +
                        "address book and settings. Store it somewhere safe: with the password it " +
                        "restores everything on any device running this app; without it, it is unreadable.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                if (showQr) {
                    QrFormatPicker(current = qrFormat, onChange = { qrFormat = it })
                    Spacer(Modifier.height(8.dp))
                    MultiFrameQr(
                        data = backupText,
                        size = 240.dp,
                        format = qrFormat,
                        payloadIsHex = false,
                        bbqrFileType = 'U',
                        urType = "bytes",
                    )
                    Spacer(Modifier.height(8.dp))
                }
                TextButton(onClick = { showQr = !showQr }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (showQr) "Hide QR code" else "Show QR code")
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onCopy, modifier = Modifier.fillMaxWidth()) {
                    Text("Copy backup text")
                }
            }
        },
        confirmButton = { TextButton(onClick = onSaveFile) { Text("Save file") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun RestoreBackupDialog(
    state: MainViewModel.BackupUi,
    onStageText: (String) -> Unit,
    onPickFile: () -> Unit,
    onRestore: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var pw by remember { mutableStateOf("") }
    var replaceAll by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore a backup") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (state.stagedText == null) {
                    Text(
                        "Load the encrypted backup: pick the file, scan its QR code, or paste its text.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onPickFile, modifier = Modifier.weight(1f)) {
                            Text("Pick file")
                        }
                        QrScanButton("Scan QR", onResult = onStageText, modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = pasted,
                        onValueChange = { pasted = it },
                        label = { Text("or paste the backup text") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        onClick = { if (pasted.isNotBlank()) onStageText(pasted) },
                        enabled = pasted.isNotBlank(),
                    ) { Text("Use pasted text") }
                } else {
                    Text(
                        "Backup loaded. Enter its password to restore.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = pw,
                        onValueChange = { pw = it },
                        label = { Text("Backup password") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("How should it be applied?", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(6.dp))
                    Row {
                        SelectableChip("Merge", selected = !replaceAll, onClick = { replaceAll = false })
                        Spacer(Modifier.padding(3.dp))
                        SelectableChip("Replace everything", selected = replaceAll, onClick = { replaceAll = true })
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (replaceAll) {
                            "Replace deletes every wallet, the address book and settings currently on this device first. This cannot be undone."
                        } else {
                            "Merge keeps everything on this device and adds the wallets from the backup (already-present wallets are skipped)."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.lastSummary?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
                }
                state.error?.let {
                    Spacer(Modifier.height(8.dp))
                    ErrorBox(it)
                }
                if (state.busy) {
                    Spacer(Modifier.height(8.dp))
                    Text("Decrypting and restoring…", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (state.stagedText != null && state.lastSummary == null) {
                TextButton(
                    onClick = { onRestore(pw, replaceAll) },
                    enabled = pw.isNotBlank() && !state.busy,
                ) { Text("Restore") }
            } else {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun WalletPickBackupDialog(
    wallets: List<WalletData>,
    selection: Set<String>,
    onToggle: (String) -> Unit,
    onAll: () -> Unit,
    onNone: () -> Unit,
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose wallets to back up") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Back up one, some, or all wallets. Each selected wallet is included with its " +
                        "secrets; per-wallet records follow the selection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    TextButton(onClick = onAll) { Text("All") }
                    TextButton(onClick = onNone) { Text("None") }
                }
                wallets.forEach { w ->
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = w.id in selection, onCheckedChange = { onToggle(w.id) })
                        Spacer(Modifier.padding(2.dp))
                        Column {
                            Text(w.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${w.kind.displayName} · ${w.network.displayName}" +
                                    if (w.kind == WalletKind.WATCH_ONLY) " · watch-only" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onContinue, enabled = selection.isNotEmpty()) {
                Text("Continue (${selection.size})")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
