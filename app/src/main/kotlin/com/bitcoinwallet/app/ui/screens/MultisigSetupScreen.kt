package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.CosignerSpec
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.NetworkPicker
import com.bitcoinwallet.app.ui.components.PrimaryBigButton
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.core.NetworkType
import com.bitcoinwallet.core.crypto.Bip39
import com.bitcoinwallet.core.wallet.WalletKind

private enum class Source { DEVICE, EXISTING, EXTERNAL }

private data class Entry(
    val source: Source = Source.EXTERNAL,
    val label: String = "",
    val xpubInput: String = "",
    val existingWalletId: String? = null,
    /** This entry's own generated seed — every "New key here" cosigner gets an independent one. */
    val deviceWords: String = "",
)

private val EntriesSaver = listSaver<List<Entry>, Any>(
    save = { list -> list.flatMap { listOf(it.source.name, it.label, it.xpubInput, it.existingWalletId ?: "", it.deviceWords) } },
    restore = { flat ->
        flat.chunked(5).map {
            Entry(
                source = Source.valueOf(it[0] as String),
                label = it[1] as String,
                xpubInput = it[2] as String,
                existingWalletId = (it[3] as String).ifBlank { null },
                deviceWords = if (it.size > 4) it[4] as String else "",
            )
        }
    },
)

@Composable
fun MultisigSetupScreen(vm: MainViewModel, onBack: () -> Unit, onDone: (String) -> Unit) {
    val wallets by vm.wallets.collectAsState()

    var entries by rememberSaveable(stateSaver = EntriesSaver) {
        mutableStateOf(
            listOf(
                Entry(Source.DEVICE, deviceWords = Bip39.generate(128).joinToString(" ")),
                Entry(Source.EXTERNAL),
                Entry(Source.EXTERNAL),
            ),
        )
    }
    var name by rememberSaveable { mutableStateOf("") }
    var network by rememberSaveable { mutableStateOf(vm.defaultNetwork.value) }
    var connection by remember { mutableStateOf(com.bitcoinwallet.core.wallet.ConnectionConfig()) }
    var m by rememberSaveable { mutableStateOf(2) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    val existingCandidates = wallets.filter {
        it.network == network && (it.kind == WalletKind.SINGLE_SIG) && (it.mnemonic != null || it.accountXprv != null)
    }

    fun update(i: Int, transform: (Entry) -> Entry) {
        entries = entries.toMutableList().also { it[i] = transform(it[i]) }
    }

    // Resolve each entry to a cosigner spec (null while still incomplete).
    fun resolve(entry: Entry): CosignerSpec? = when (entry.source) {
        Source.DEVICE -> {
            // Each "New key here" entry carries its OWN independent seed — two
            // device-generated cosigners are two different keys, never the same one.
            val words = entry.deviceWords.split(" ").filter { it.isNotBlank() }
                .takeIf { it.size >= 12 } ?: return null
            val key = vm.multisigLocalAccountKey(words, "", network)
            CosignerSpec(
                label = entry.label.ifBlank { "This device" },
                xpub = key.serializeXpub(network.xpubVersion),
                xprv = key.serializeXprv(network.xprvVersion),
            )
        }

        Source.EXISTING -> {
            val w = wallets.firstOrNull { it.id == entry.existingWalletId } ?: return null
            val xprv = when {
                w.accountXprv != null -> w.accountXprv
                w.mnemonic != null -> {
                    val mnemonic = w.mnemonic ?: return null
                    val account = com.bitcoinwallet.core.wallet.SingleSigAccount.fromMnemonic(
                        com.bitcoinwallet.core.crypto.Bip39.normalizeAndSplit(mnemonic),
                        w.passphrase ?: "",
                        network,
                    )
                    account.accountKey.serializeXprv(network.xprvVersion)
                }
                else -> null
            }
            CosignerSpec(label = entry.label.ifBlank { w.name }, xpub = w.accountXpub, xprv = xprv)
        }

        Source.EXTERNAL -> {
            val xpub = entry.xpubInput.trim()
            if (xpub.isEmpty()) null else CosignerSpec(label = entry.label.ifBlank { "Cosigner" }, xpub = xpub)
        }
    }

    val specs = entries.map { resolve(it) }
    val allResolved = specs.all { it != null } && entries.size >= 1

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("New multisig") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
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
                Text("m-of-n", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "A transaction needs m signatures out of ${entries.size} cosigners.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                // Equal-width chips that always fit the card: at most 8 columns,
                // and a partial last row is padded with invisible spacers so its
                // chips match the full rows' width. (Fixed-width chips used to
                // overflow with 16 signers — the row-enders got squeezed until
                // their number disappeared.)
                val columns = if (entries.size <= 8) entries.size else 8
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..entries.size).chunked(columns).forEach { rowValues ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            rowValues.forEach { value ->
                                SelectableChip(
                                    "$value",
                                    selected = m == value,
                                    onClick = { m = value },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(columns - rowValues.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("Network", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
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
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Wallet name (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }

            Spacer(Modifier.height(12.dp))
            entries.forEachIndexed { i, entry ->
                CosignerCard(
                    index = i,
                    entry = entry,
                    canRemove = entries.size > 1,
                    network = network,
                    localXpub = specs[i]?.xpub ?: "",
                    candidates = existingCandidates,
                    wallets = wallets,
                    onRemove = { entries = entries.filterIndexed { j, _ -> j != i }.also { if (m > it.size) m = it.size } },
                    onChange = { e ->
                        // A freshly switched "New key here" entry gets its own new seed.
                        val seeded = if (e.source == Source.DEVICE && e.deviceWords.isBlank()) {
                            e.copy(deviceWords = Bip39.generate(128).joinToString(" "))
                        } else {
                            e
                        }
                        update(i) { seeded }
                    },
                )
                Spacer(Modifier.height(10.dp))
            }
            if (entries.size < 16) {
                Row {
                    IconButton(onClick = { entries = entries + Entry(Source.EXTERNAL) }) {
                        Icon(Icons.Filled.Add, contentDescription = "Add cosigner", tint = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        "Add cosigner (${entries.size}/16)",
                        modifier = Modifier.padding(top = 14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (allResolved) {
                val preview = remember(network, m, entries) {
                    runCatching {
                        val account = com.bitcoinwallet.core.wallet.MultisigAccount(
                            network = network,
                            m = m,
                            cosignerKeys = specs.filterNotNull().map { com.bitcoinwallet.core.crypto.ExtendedKey.parse(it.xpub).key },
                        )
                        account.address(0, 0) to account.descriptor()
                    }
                }
                Spacer(Modifier.height(6.dp))
                SectionCard {
                    Text("Preview", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    preview.onSuccess { (address, descriptor) ->
                        Text("First address", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        CopyableMono(address, label = "address")
                        Spacer(Modifier.height(8.dp))
                        Text("Descriptor", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        CopyableMono(descriptor, label = "descriptor")
                    }
                    preview.onFailure { e ->
                        Text(
                            "One of the cosigner keys is not a valid account key: ${e.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            error?.let {
                Spacer(Modifier.height(12.dp))
                ErrorBox(it)
            }
            Spacer(Modifier.height(16.dp))
            PrimaryBigButton(
                text = "Create $m-of-${entries.size} wallet",
                enabled = allResolved,
                onClick = {
                    error = null
                    try {
                        val wallet = vm.createMultisigWallet(name, network, m, specs.filterNotNull(), connection)
                        onDone(wallet.id)
                    } catch (e: Exception) {
                        error = e.message ?: e.toString()
                    }
                },
            )
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun CosignerCard(
    index: Int,
    entry: Entry,
    canRemove: Boolean,
    network: NetworkType,
    localXpub: String,
    candidates: List<com.bitcoinwallet.core.wallet.WalletData>,
    wallets: List<com.bitcoinwallet.core.wallet.WalletData>,
    onRemove: () -> Unit,
    onChange: (Entry) -> Unit,
) {
    SectionCard {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Cosigner ${index + 1}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (canRemove) {
                IconButton(onClick = onRemove) {
                    Icon(Icons.Filled.Close, contentDescription = "Remove", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SelectableChip("New key here", entry.source == Source.DEVICE, onClick = { onChange(entry.copy(source = Source.DEVICE)) })
            SelectableChip("On device", entry.source == Source.EXISTING, onClick = { onChange(entry.copy(source = Source.EXISTING)) })
            SelectableChip("External", entry.source == Source.EXTERNAL, onClick = { onChange(entry.copy(source = Source.EXTERNAL)) })
        }
        Spacer(Modifier.height(12.dp))
        when (entry.source) {
            Source.DEVICE -> {
                var showSeed by remember { mutableStateOf(false) }
                Text(
                    "A fresh, independent seed was generated for this cosigner on this device " +
                        "(BIP-48 path m/48'/${network.coinType}'/0'/2'). It is saved in the wallet when you create it — " +
                        "back it up below, especially if this wallet has several keys on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text("Share this xpub with cosigners:", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                CopyableMono(localXpub, label = "xpub")
                Spacer(Modifier.height(6.dp))
                androidx.compose.material3.TextButton(onClick = { showSeed = !showSeed }) {
                    Text(if (showSeed) "Hide recovery phrase" else "Show recovery phrase")
                }
                if (showSeed) {
                    CopyableMono(entry.deviceWords, label = "recovery phrase", sensitive = true)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Anyone with this phrase can sign for this cosigner. Store it separately from the other cosigners' secrets.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            Source.EXISTING -> {
                if (candidates.isEmpty()) {
                    Text(
                        "No suitable single-key wallet on this network yet. Create or import one first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    var open by androidx.compose.runtime.remember { mutableStateOf(false) }
                    val selectedWallet = wallets.firstOrNull { it.id == entry.existingWalletId }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            selectedWallet?.name ?: "Choose a wallet…",
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier
                                .weight(1f)
                                .padding(top = 12.dp)
                                .clickable { open = true },
                        )
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        candidates.forEach { c ->
                            DropdownMenuItem(
                                text = { Text("${c.name} (${c.kind.displayName})") },
                                onClick = {
                                    onChange(entry.copy(existingWalletId = c.id, label = c.name))
                                    open = false
                                },
                            )
                        }
                    }
                }
            }

            Source.EXTERNAL -> {
                OutlinedTextField(
                    value = entry.xpubInput,
                    onValueChange = { onChange(entry.copy(xpubInput = it)) },
                    label = { Text("Cosigner account xpub") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = entry.label,
                    onValueChange = { onChange(entry.copy(label = it)) },
                    label = { Text("Label (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }
        }
    }
}
