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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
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
import com.bitcoinwallet.app.ui.components.KeyValueRow
import com.bitcoinwallet.app.ui.components.NetworkTag
import com.bitcoinwallet.app.ui.components.QrCode
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SecureWindowEffect
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.app.util.copyToClipboard
import com.bitcoinwallet.app.util.shareText
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.Descriptors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.bitcoinwallet.core.wallet.MultisigAccount
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.wallet.WalletKind

@Composable
fun ExportScreen(vm: MainViewModel, walletId: String, onBack: () -> Unit) {
    val wallets by vm.wallets.collectAsState()
    val wallet = wallets.firstOrNull { it.id == walletId } ?: return
    val unlockedWallets by vm.unlockedWallets.collectAsState()
    val walletUnlocked = !wallet.encrypted || unlockedWallets.contains(wallet.id)

    var revealSecret by rememberSaveable { mutableStateOf(false) }
    var askUnlockSeed by remember { mutableStateOf(false) }
    var askSeedPassword by remember { mutableStateOf(false) }
    var revealPrivate by rememberSaveable { mutableStateOf(false) }
    var askPrivUnlock by remember { mutableStateOf(false) }
    var askPrivPassword by remember { mutableStateOf(false) }
    var confirmReveal by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    SecureWindowEffect(enabled = revealSecret || revealPrivate)

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                revealSecret = false
                revealPrivate = false
                confirmReveal = false
                askUnlockSeed = false
                askSeedPassword = false
                askPrivUnlock = false
                askPrivPassword = false
                com.bitcoinwallet.app.util.clearSensitiveClipboard(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            com.bitcoinwallet.app.util.clearSensitiveClipboard(context)
        }
    }

    LaunchedEffect(wallet.id, walletUnlocked) {
        if (!walletUnlocked) {
            revealSecret = false
            revealPrivate = false
            confirmReveal = false
            askUnlockSeed = false
            askSeedPassword = false
            askPrivUnlock = false
            askPrivPassword = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Wallet details", fontWeight = FontWeight.SemiBold) },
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
                Row {
                    NetworkTag(wallet.network)
                }
                Spacer(Modifier.height(10.dp))
                KeyValueRow("Name", wallet.name, valueMono = false)
                KeyValueRow("Type", wallet.kind.displayName, valueMono = false)
                if (wallet.kind == WalletKind.MULTISIG) {
                    KeyValueRow("Policy", "${wallet.m}-of-${wallet.cosigners.size}", valueMono = false)
                }
                if (wallet.kind != WalletKind.MULTISIG) {
                    KeyValueRow("Script type", wallet.scriptType.displayName, valueMono = false)
                }
                wallet.accountPath.takeIf { it.isNotEmpty() }?.let { KeyValueRow("Path", it) }
                KeyValueRow("Created", java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.getDefault()).format(java.util.Date(wallet.createdAt)), valueMono = false)
            }

            Spacer(Modifier.height(12.dp))

            if (wallet.kind != WalletKind.MULTISIG) {
                SectionCard {
                    Text("Descriptor", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Import this descriptor in Sparrow, Specter or another wallet to watch this wallet there.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    val descriptor by androidx.compose.runtime.produceState(
                        initialValue = "deriving…",
                        key1 = wallet.id,
                    ) {
                        value = withContext(Dispatchers.Default) {
                            try {
                                val acct = Accounts.fromWallet(wallet)
                                if (acct is SingleSigAccount) Descriptors.forSingleSig(acct) else ""
                            } catch (e: Exception) {
                                ""
                            }
                        }
                    }
                    CopyableMono(descriptor, label = "descriptor")
                }
                Spacer(Modifier.height(12.dp))
            }

            if (wallet.kind == WalletKind.MULTISIG) {
                SectionCard {
                    Text("Descriptor", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Import this descriptor on any cosigner's wallet software to recreate the wallet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    val account = Accounts.fromWallet(wallet)
                    CopyableMono((account as MultisigAccount).descriptor(), label = "descriptor")
                }
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text("Cosigners", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    wallet.cosigners.forEachIndexed { i, c ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Column(Modifier.weight(1f)) {
                                Row {
                                    Text(
                                        c.label.ifBlank { "Cosigner ${i + 1}" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Spacer(Modifier.padding(start = 6.dp))
                                    if (c.xprv != null) Tag("signs here", MaterialTheme.colorScheme.secondary)
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    c.xpub,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("Account xpub", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Watch-only view of this wallet. Safe to share.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                CopyableMono(wallet.accountXpub, label = "xpub")
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.layout.Row {
                    QrCode(content = wallet.accountXpub, size = 180.dp)
                }
            }

            val liveMnemonic = vm.mnemonicFor(wallet)
            if (wallet.kind == WalletKind.SINGLE_SIG && (liveMnemonic != null || (wallet.encrypted && !vm.isUnlocked(wallet.id)))) {
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text("Recovery phrase", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Anyone with these words can steal your funds. Never share them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(10.dp))
                    if (revealSecret && liveMnemonic != null) {
                        CopyableMono(liveMnemonic, label = "mnemonic", sensitive = true)
                    } else if (wallet.encrypted && !vm.isUnlocked(wallet.id)) {
                        OutlinedButton(onClick = { askUnlockSeed = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("🔒 Unlock to reveal recovery phrase")
                        }
                    } else {
                        OutlinedButton(onClick = { confirmReveal = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("Reveal recovery phrase")
                        }
                    }
                }
            }

            if (wallet.kind != WalletKind.WATCH_ONLY) {
                Spacer(Modifier.height(12.dp))
                SectionCard {
                    Text(
                        "Private keys & private descriptor",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Anyone with these keys can spend this wallet's funds. Never share them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(10.dp))

                    val encryptedLocked = wallet.encrypted && !vm.isUnlocked(wallet.id)
                    val canReveal = vm.canSignNow(wallet)
                    when {
                        encryptedLocked -> {
                            OutlinedButton(onClick = { askPrivUnlock = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("🔒 Unlock to reveal private keys")
                            }
                        }
                        !canReveal -> {
                            Text(
                                "No private keys of this wallet are stored on this device. " +
                                    "This multisig only holds cosigner public keys here — import a cosigner's private key (or create the wallet on the signing device) to sign with it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        else -> {
                            if (revealPrivate) {
                                val priv by androidx.compose.runtime.produceState<PrivateMaterial?>(
                                    initialValue = null,
                                    key1 = wallet.id,
                                    key2 = walletUnlocked,
                                ) {
                                    value = if (!walletUnlocked) null else withContext(Dispatchers.Default) {
                                        val material = PrivateMaterial(
                                            master = vm.masterXprvFor(wallet),
                                            account = vm.accountXprvFor(wallet),
                                            cosigners = vm.localCosignerKeys(wallet),
                                            descriptor = vm.privateDescriptorFor(wallet),
                                        )
                                        if (wallet.encrypted && !vm.isUnlocked(wallet.id)) null else material
                                    }
                                }
                                val m = priv
                                if (m == null) {
                                    Text("deriving…", style = MaterialTheme.typography.bodySmall)
                                } else {
                                    if (m.master != null) {
                                        Text("Master private key (path m)", style = MaterialTheme.typography.labelMedium)
                                        Spacer(Modifier.height(2.dp))
                                        CopyableMono(m.master, label = "master xprv", sensitive = true)
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            "Controls EVERY wallet derived from this seed, on any script type.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                    } else if (wallet.kind != WalletKind.MULTISIG) {
                                        Text(
                                            "The master private key is not on this device — this wallet was imported from an account-level key. The account key below is the deepest key available.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                    }
                                    if (m.account != null && wallet.kind != WalletKind.MULTISIG) {
                                        Text(
                                            "Account private key${if (wallet.accountPath.isNotEmpty()) " (${wallet.accountPath})" else ""}",
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        CopyableMono(m.account, label = "account xprv", sensitive = true)
                                        Spacer(Modifier.height(10.dp))
                                    }
                                    m.cosigners.forEach { (label, xprv) ->
                                        Text("Cosigner private key — $label", style = MaterialTheme.typography.labelMedium)
                                        Spacer(Modifier.height(2.dp))
                                        CopyableMono(xprv, label = "cosigner xprv", sensitive = true)
                                        Spacer(Modifier.height(10.dp))
                                    }
                                    if (m.descriptor != null) {
                                        Text("Descriptor with private keys", style = MaterialTheme.typography.labelMedium)
                                        Spacer(Modifier.height(2.dp))
                                        CopyableMono(m.descriptor, label = "private descriptor", sensitive = true)
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            "Restores this wallet WITH spending power in Sparrow, Specter and compatible wallets.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        if (vm.walletNeedsPassword(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.SHOW_PRIVATE_KEYS)) {
                                            askPrivPassword = true
                                        } else {
                                            revealPrivate = true
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Reveal private keys & descriptor")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }

    if (askUnlockSeed) {
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Unlock wallet",
            supportingText = "The recovery phrase is stored encrypted. Enter the wallet password.",
            verify = { pw -> vm.unlockWallet(wallet.id, pw) == null },
            onDismiss = { askUnlockSeed = false },
        )
    }
    if (askSeedPassword) {
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Password required",
            supportingText = "Showing the recovery seed is protected by this wallet's password.",
            verify = { pw ->
                (vm.authorize(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.SHOW_SEED, pw) == null)
                    .also { ok -> if (ok) revealSecret = true }
            },
            onDismiss = { askSeedPassword = false },
        )
    }
    if (askPrivUnlock) {
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Unlock wallet",
            supportingText = "The private keys are stored encrypted. Enter the wallet password.",
            verify = { pw ->
                (vm.unlockWallet(wallet.id, pw) == null).also { ok ->
                    if (ok) {
                        if (vm.walletNeedsPassword(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.SHOW_PRIVATE_KEYS)) {
                            askPrivPassword = true
                        } else {
                            revealPrivate = true
                        }
                    }
                }
            },
            onDismiss = { askPrivUnlock = false },
        )
    }
    if (askPrivPassword) {
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Password required",
            supportingText = "Showing private keys is protected by this wallet's password.",
            verify = { pw ->
                (vm.authorize(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.SHOW_PRIVATE_KEYS, pw) == null)
                    .also { ok -> if (ok) revealPrivate = true }
            },
            onDismiss = { askPrivPassword = false },
        )
    }
    if (confirmReveal) {
        AlertDialog(
            onDismissRequest = { confirmReveal = false },
            title = { Text("Reveal secret?") },
            text = { Text("Make sure nobody can see your screen and no screen recording is active.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReveal = false
                    if (vm.walletNeedsPassword(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.SHOW_SEED)) {
                        askSeedPassword = true
                    } else {
                        revealSecret = true
                    }
                }) { Text("I understand, show it") }
            },
            dismissButton = { TextButton(onClick = { confirmReveal = false }) { Text("Cancel") } },
        )
    }
}

private data class PrivateMaterial(
    val master: String?,
    val account: String?,
    val cosigners: List<Pair<String, String>>,
    val descriptor: String?,
)
