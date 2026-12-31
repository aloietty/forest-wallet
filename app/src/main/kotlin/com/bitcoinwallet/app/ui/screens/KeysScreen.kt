package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.LoadingRow
import com.bitcoinwallet.app.ui.components.QrCode
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SecureWindowEffect
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.core.wallet.WalletData
import com.bitcoinwallet.core.wallet.WalletKind

/**
 * Browser for every public key of a wallet (receive + change chains), with optional
 * private key (WIF) reveal for keys this device can spend.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeysScreen(vm: MainViewModel, walletId: String, onBack: () -> Unit) {
    val wallets by vm.wallets.collectAsState()
    val wallet = wallets.firstOrNull { it.id == walletId }
    val keysStates by vm.keysStates.collectAsState()
    val state = keysStates[walletId]
    val unlockedWallets by vm.unlockedWallets.collectAsState()
    val walletUnlocked = wallet?.encrypted != true || unlockedWallets.contains(walletId)

    var chain by rememberSaveable { mutableStateOf(0) }
    var fromIndex by rememberSaveable { mutableStateOf(0) }
    var jumpText by rememberSaveable { mutableStateOf("") }
    var revealEntry by remember { mutableStateOf<MainViewModel.KeyEntry?>(null) }
    var revealed by remember { mutableStateOf<MainViewModel.KeyEntry?>(null) }
    var askKeysPassword by remember { mutableStateOf(false) }
    var showXpubQr by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    SecureWindowEffect(enabled = revealed != null)

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                revealEntry = null
                revealed = null
                askKeysPassword = false
                com.bitcoinwallet.app.util.clearSensitiveClipboard(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            com.bitcoinwallet.app.util.clearSensitiveClipboard(context)
        }
    }

    LaunchedEffect(walletId) {
        revealEntry = null
        revealed = null
        askKeysPassword = false
    }

    LaunchedEffect(walletId, walletUnlocked) {
        if (!walletUnlocked) {
            revealEntry = null
            revealed = null
            askKeysPassword = false
        }
    }

    LaunchedEffect(walletId, chain, fromIndex) {
        vm.loadKeys(walletId, chain, fromIndex)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Keys") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { padding ->
        if (wallet == null) {
            Column(Modifier.padding(padding).padding(16.dp)) { Text("Wallet not found") }
            return@Scaffold
        }
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ---------------- account overview
            SectionCard {
                Text("Account", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state?.isMultisig == true) {
                        Tag("multisig ${state.m}-of-${state.n}", MaterialTheme.colorScheme.tertiary)
                    } else {
                        state?.scriptType?.let {
                            Tag(it.displayName, MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (state?.canSign == true) {
                        Tag("can sign", MaterialTheme.colorScheme.secondary)
                    } else {
                        Tag("watch-only", MaterialTheme.colorScheme.outline)
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (!state?.accountPath.isNullOrBlank()) {
                    Text(
                        "Derivation: ${state?.accountPath}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state?.masterFingerprint?.let { fp ->
                    Text(
                        "Master fingerprint: $fp",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!state?.accountXpub.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Account xpub", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(4.dp))
                    CopyableMono(text = state!!.accountXpub, label = "account xpub")
                    if (showXpubQr) {
                        Spacer(Modifier.height(8.dp))
                        QrCode(content = state.accountXpub, size = 180.dp)
                    }
                    TextButton(onClick = { showXpubQr = !showXpubQr }) {
                        Text(if (showXpubQr) "Hide QR" else "Show QR")
                    }
                }
            }

            state?.error?.let { ErrorBox(it) }
            if (state?.busy == true) LoadingRow("Deriving keys…")

            // ---------------- chain + range selection
            if (state?.fixedKey == true) {
                SectionCard {
                    Text(
                        "This wallet has a single address by design — the taproot address of its " +
                            "fixed internal key. There are no chains or indexes to browse; every " +
                            "payment to this wallet uses the same address.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
            SectionCard {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectableChip("Receive (0)", chain == 0, onClick = { chain = 0; fromIndex = 0 })
                    SelectableChip("Change (1)", chain == 1, onClick = { chain = 1; fromIndex = 0 })
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = jumpText,
                        onValueChange = { jumpText = it.filter { c -> c.isDigit() }.take(6) },
                        label = { Text("Jump to index") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                    OutlinedButton(onClick = {
                        jumpText.toIntOrNull()?.let { fromIndex = it.coerceAtLeast(0) }
                    }) { Text("Go") }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { fromIndex = (fromIndex - 20).coerceAtLeast(0) },
                        enabled = fromIndex > 0,
                    ) { Text("← Previous 20") }
                    OutlinedButton(onClick = { fromIndex += 20 }) { Text("Next 20 →") }
                }
            }
            }

            // ---------------- key entries
            val entries = state?.entries.orEmpty()
            for (entry in entries) {
                SectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            if (state?.fixedKey == true) "Address" else "#${entry.index}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        if (state?.fixedKey != true) {
                            Text(
                                entry.path,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Address", style = MaterialTheme.typography.labelMedium)
                    CopyableMono(text = entry.address, label = "address")
                    Spacer(Modifier.height(6.dp))
                    Text("Public key", style = MaterialTheme.typography.labelMedium)
                    CopyableMono(text = entry.pubKeyHex, label = "public key")
                    for ((label, pub) in entry.cosignerPubs) {
                        Spacer(Modifier.height(6.dp))
                        Text("$label public key", style = MaterialTheme.typography.labelMedium)
                        CopyableMono(text = pub, label = "$label public key")
                    }
                    if (entry.wif != null) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { revealEntry = entry }) {
                            Text("🔑  Reveal private key")
                        }
                    }
                }
            }

            if (state != null && !state.busy && !state.canSign &&
                entries.isNotEmpty() && entries.none { it.wif != null }
            ) {
                Text(
                    "This wallet is watch-only — private keys are not on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    // ---------------- private key reveal dialog
    if (askKeysPassword && wallet != null) {
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Password required",
            supportingText = "Showing private keys is protected by this wallet's password.",
            verify = { pw ->
                vm.authorize(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.SHOW_PRIVATE_KEYS, pw) == null
            },
            onDismiss = { askKeysPassword = false },
        )
    }
    revealEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { revealEntry = null },
            title = { Text("Private key #${entry.index}?") },
            text = {
                Text(
                    "Anyone with this key can steal the funds at ${entry.address.take(18)}…. " +
                        "Do not photograph it or send it over chat.",
                )
            },
            confirmButton = {
                TextButton(onClick = { revealEntry = null }) { Text("Cancel") }
            },
            dismissButton = {
                TextButton(onClick = {
                    revealEntry = null
                    if (wallet != null && vm.walletNeedsPassword(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.SHOW_PRIVATE_KEYS)) {
                        askKeysPassword = true
                    } else {
                        revealed = entry
                    }
                }) { Text("I understand") }
            },
        )
    }
    revealed?.let { entry ->
        AlertDialog(
            onDismissRequest = { revealed = null },
            title = { Text("Private key #${entry.index}") },
            text = {
                Column {
                    Text("WIF (compressed)", style = MaterialTheme.typography.labelMedium)
                    CopyableMono(text = entry.wif ?: "", label = "WIF", sensitive = true)
                    Spacer(Modifier.height(8.dp))
                    Text("Address", style = MaterialTheme.typography.labelMedium)
                    CopyableMono(text = entry.address, label = "address")
                }
            },
            confirmButton = {
                TextButton(onClick = { revealed = null }) { Text("Close") }
            },
        )
    }
}
