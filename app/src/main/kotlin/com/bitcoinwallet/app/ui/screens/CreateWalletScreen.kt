package com.bitcoinwallet.app.ui.screens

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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.NetworkPicker
import com.bitcoinwallet.core.wallet.ScriptType
import com.bitcoinwallet.app.ui.components.PrimaryBigButton
import com.bitcoinwallet.app.ui.components.SecondaryBigButton
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Bip39

@Composable
fun CreateWalletScreen(vm: MainViewModel, onBack: () -> Unit, onDone: (String) -> Unit) {
    var step by rememberSaveable { mutableStateOf(0) }
    androidx.activity.compose.BackHandler(enabled = step > 0) { step-- }
    var words by rememberSaveable { mutableStateOf(Bip39.generate(128)) }
    var wordCount by rememberSaveable { mutableStateOf(12) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (step == 0) "New wallet" else if (step == 1) "Verify" else "Finish") },
                navigationIcon = {
                    IconButton(onClick = { if (step > 0) step-- else onBack() }) {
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
            when (step) {
                0 -> SeedStep(
                    words = words,
                    wordCount = wordCount,
                    onWordCount = {
                        wordCount = it
                        words = Bip39.generate(it / 3 * 32) // 12→128 … 24→256 bits
                    },
                    onRegenerate = {
                        words = Bip39.generate(wordCount / 3 * 32)
                    },
                    onNext = { step = 1 },
                )

                1 -> VerifyStep(
                    words = words,
                    onError = { error = it },
                    onVerified = {
                        error = null
                        step = 2
                    },
                )

                2 -> DetailsStep(vm = vm, words = words, onError = { error = it }, onCreated = onDone)
            }
            error?.let {
                Spacer(Modifier.height(12.dp))
                ErrorBox(it)
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun SeedStep(
    words: List<String>,
    wordCount: Int,
    onWordCount: (Int) -> Unit,
    onRegenerate: () -> Unit,
    onNext: () -> Unit,
) {
    var checked by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Text(
            "Your recovery phrase",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Write these $wordCount words on paper and keep them offline. They are the only way to recover your wallet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Row {
            listOf(12, 15, 18, 21, 24).forEach { n ->
                SelectableChip("$n", wordCount == n, onClick = { onWordCount(n) })
                Spacer(Modifier.width(6.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        WordGrid(words)
    }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = { checked = it })
        Text("I wrote the phrase down and stored it safely", style = MaterialTheme.typography.bodyMedium)
    }
    Spacer(Modifier.height(16.dp))
    PrimaryBigButton(text = "Continue", onClick = onNext, enabled = checked)
    Spacer(Modifier.height(10.dp))
    SecondaryBigButton(text = "Generate a different phrase", onClick = onRegenerate)
}

@Composable
private fun WordGrid(words: List<String>) {
    // A plain grid that grows with the word count — the screen itself scrolls,
    // so every word is reachable. (This was a lazy grid clipped to a fixed
    // 280dp window with its own scrolling disabled: words after the 15th were
    // rendered outside the window and could not be seen.)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        words.withIndex().chunked(3).forEach { rowItems ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { (i, w) ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${i + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.padding(start = 6.dp))
                            Text(
                                w,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            )
                        }
                    }
                }
                repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun VerifyStep(
    words: List<String>,
    onError: (String) -> Unit,
    onVerified: () -> Unit,
) {
    // Snapshot-aware list: plain MutableList mutations would never trigger recomposition,
    // making the text fields appear "frozen" while typing.
    val answers = remember(words) { mutableStateListOf(*Array(words.size) { "" }) }

    SectionCard {
        Text("Check yourself", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Type every word of your phrase, in order, to confirm your written copy is correct.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            words.indices.chunked(3).forEach { rowIndices ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowIndices.forEach { idx ->
                        OutlinedTextField(
                            value = answers[idx],
                            onValueChange = { answers[idx] = it.trim().lowercase() },
                            label = { Text("#${idx + 1}") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                    }
                    repeat(3 - rowIndices.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    PrimaryBigButton(
        text = "Verify",
        enabled = answers.all { it.isNotBlank() },
        onClick = {
            val allCorrect = words.indices.all { answers[it].trim().lowercase() == words[it].lowercase() }
            if (allCorrect) {
                onVerified()
            } else {
                onError(
                    "Some of the words are incorrect. Check your written phrase against the " +
                        "numbered words on the previous screen and try again.",
                )
            }
        },
    )
}

@Composable
private fun DetailsStep(
    vm: MainViewModel,
    words: List<String>,
    onError: (String) -> Unit,
    onCreated: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var network by rememberSaveable {
        mutableStateOf(vm.defaultNetwork.value)
    }
    var passphrase by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var scriptType by rememberSaveable { mutableStateOf(ScriptType.P2WPKH) }
    var connection by remember { mutableStateOf(com.bitcoinwallet.core.wallet.ConnectionConfig()) }

    SectionCard {
        Text("Name your wallet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Wallet name (optional)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
    }
    Spacer(Modifier.height(12.dp))
    SectionCard {
        Text("Network", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Mainnet uses real money. Testnets are for experimenting.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        NetworkPicker(selected = network, onSelect = { network = it })
    }
    Spacer(Modifier.height(12.dp))
    SectionCard {
        com.bitcoinwallet.app.ui.components.ConnectionSectionTitle()
        com.bitcoinwallet.app.ui.components.ConnectionModePicker(network = network, onChange = { connection = it })
    }
    Spacer(Modifier.height(12.dp))
    SectionCard {
        Text("Address type", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Where this wallet's addresses live. You can have separate wallets for the same seed on every type.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        for (type in ScriptType.entries) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { scriptType = type },
                shape = RoundedCornerShape(12.dp),
                color = if (scriptType == type) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                border = if (scriptType == type) {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                } else {
                    null
                },
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = scriptType == type, onClick = { scriptType = type })
                    Column {
                        Text(type.displayName, fontWeight = FontWeight.SemiBold)
                        Text(
                            type.accountPath(network.coinType) + "  ·  " + type.addressHint(network),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    SectionCard {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Passphrase (advanced)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            OutlinedButton(onClick = { advanced = !advanced }) {
                Text(if (advanced) "Hide" else "Show")
            }
        }
        if (advanced) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                label = { Text("BIP-39 passphrase (25th word)") },
                supportingText = { Text("Optional. Warning: it can never be recovered.") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }
    }
    Spacer(Modifier.height(20.dp))
    PrimaryBigButton(
        text = "Create wallet",
        onClick = {
            try {
                val wallet = vm.createSingleSigWallet(name, network, words, passphrase, scriptType, connection)
                onCreated(wallet.id)
            } catch (e: Exception) {
                onError(e.message ?: e.toString())
            }
        },
    )
}
