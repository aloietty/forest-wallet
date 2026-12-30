package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.PasswordDialog
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.core.wallet.ProtectedAction
import com.bitcoinwallet.core.wallet.WalletData

/**
 * Per-wallet security: a wallet password, per-action password protection
 * (checkboxes) and optional encryption of the wallet file itself.
 */
@Composable
fun WalletSecurityScreen(vm: MainViewModel, walletId: String, onBack: () -> Unit) {
    val wallets by vm.wallets.collectAsState()
    val unlocked by vm.unlockedWallets.collectAsState()
    val wallet = wallets.firstOrNull { it.id == walletId } ?: run { onBack(); return }

    var newPassword by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }
    var currentPassword by rememberSaveable { mutableStateOf("") }
    var encrypt by rememberSaveable { mutableStateOf(wallet.encrypted) }
    var actions by rememberSaveable { mutableStateOf(wallet.protectedActions.toSet()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var info by rememberSaveable { mutableStateOf<String?>(null) }
    var askUnlock by remember { mutableStateOf(false) }
    var askRemove by remember { mutableStateOf(false) }

    val locked = wallet.encrypted && !unlocked.contains(wallet.id)

    fun save(remove: Boolean = false) {
        if (!remove && newPassword != confirmPassword) {
            error = "The passwords do not match"
            return
        }
        val err = vm.setWalletPassword(
            id = walletId,
            currentPassword = currentPassword.ifBlank { null },
            newPassword = if (remove) null else newPassword,
            encrypt = encrypt,
            actions = actions.mapNotNull { name -> ProtectedAction.entries.firstOrNull { it.name == name } },
        )
        if (err != null) {
            error = err
        } else {
            error = null
            info = if (remove) "Password removed" else "Saved"
            newPassword = ""; confirmPassword = ""; currentPassword = ""
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Wallet security", fontWeight = FontWeight.SemiBold) },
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
            if (locked) {
                SectionCard {
                    Text(
                        "🔒 This wallet file is encrypted",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Enter the wallet password to unlock it for this session. " +
                            "While locked it works as a watch-only wallet (addresses and balances, no signing).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { askUnlock = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Unlock wallet")
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            SectionCard {
                Text("Wallet password", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (wallet.passwordHash == null) {
                        "No password set. With a password you choose which actions require it, " +
                            "and you can encrypt the wallet file so a stolen file is useless without the password."
                    } else {
                        (if (wallet.encrypted) "The wallet file is encrypted. " else "") +
                            "Enter the current password to change or remove it."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                if (wallet.passwordHash != null) {
                    OutlinedTextField(
                        value = currentPassword,
                        onValueChange = { currentPassword = it },
                        label = { Text("Current password") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = newPassword,
                    onValueChange = { newPassword = it },
                    label = { Text(if (wallet.passwordHash == null) "New password" else "New password (leave blank to keep)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text("Confirm new password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }
            Spacer(Modifier.height(12.dp))

            SectionCard {
                Text(
                    "Require the password for",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Checked actions ask for the wallet password before they run.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                ProtectedAction.entries.forEach { action ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = actions.contains(action.name),
                            onCheckedChange = { checked ->
                                actions = if (checked) actions + action.name else actions - action.name
                            },
                        )
                        Text(action.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            SectionCard {
                Text(
                    "Encrypt this wallet by password",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "The seed and private keys are stored AES-256-GCM encrypted. Even if someone " +
                        "steals the wallet file from this phone, they cannot decrypt it without the password. " +
                        "An encrypted wallet asks for the password once per session to sign or reveal secrets.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "⚠ If you forget the password, the encrypted seed cannot be recovered.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = encrypt, onCheckedChange = { encrypt = it })
                    Spacer(Modifier.height(0.dp))
                    Spacer(Modifier.fillMaxWidth(0.02f))
                    Text(if (encrypt) "Encrypted storage ON" else "Encrypted storage OFF")
                }
            }
            Spacer(Modifier.height(12.dp))

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
            }
            info?.let {
                Text(it, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
            }

            Button(
                onClick = { save() },
                enabled = !locked && (newPassword.isNotBlank() || actions != wallet.protectedActions.toSet() || encrypt != wallet.encrypted),
                modifier = Modifier.fillMaxWidth().height(50.dp),
            ) {
                Text(if (wallet.passwordHash == null) "Set password" else "Save changes", fontWeight = FontWeight.SemiBold)
            }
            if (wallet.passwordHash != null) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { askRemove = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Remove password", color = MaterialTheme.colorScheme.error)
                }
            }
            if (unlocked.contains(wallet.id)) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { vm.lockWallet(walletId) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Lock now (forget password for this session)")
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (askUnlock) {
        PasswordDialog(
            title = "Unlock wallet",
            supportingText = "Enter this wallet's password to decrypt its secrets for this session.",
            verify = { pw -> vm.unlockWallet(walletId, pw) == null },
            onDismiss = { askUnlock = false },
        )
    }
    if (askRemove) {
        PasswordDialog(
            title = "Remove wallet password?",
            supportingText = "The current password is required. The wallet file will be stored unencrypted again.",
            verify = { pw ->
                if (!vm.verifyWalletPassword(walletId, pw)) {
                    false
                } else {
                    currentPassword = pw
                    save(remove = true)
                    true
                }
            },
            onDismiss = { askRemove = false },
        )
    }
}
