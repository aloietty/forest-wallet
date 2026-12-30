package com.bitcoinwallet.studio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.bitcoinwallet.studio.LeafConfig
import com.bitcoinwallet.studio.PolicyBuilder
import com.bitcoinwallet.studio.ProjectStore
import com.bitcoinwallet.studio.StudioBackup
import com.bitcoinwallet.studio.StudioSecurity
import com.bitcoinwallet.studio.RingKey
import com.bitcoinwallet.studio.StudioProject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private enum class SeedChoice(val label: String) {
    GEN("New seed"),
    IMPORT("Import recovery phrase"),
    NONE("No seed — keys imported later"),
}

/** BIP-39 word counts: 12/15/18/21/24 words = 128/160/192/224/256 bits of entropy. */
private val SEED_WORD_COUNTS = listOf(12, 15, 18, 21, 24)

@Composable
fun ProjectListScreen(
    store: ProjectStore,
    filesDir: File,
    onOpen: (String) -> Unit,
    onSecurityChanged: () -> Unit,
) {
    var projects by remember { mutableStateOf(store.list()) }
    val context = LocalContext.current
    val palette by StudioThemeStore.selected.collectAsState()
    var showNew by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<StudioProject?>(null) }
    var lockInfo by remember { mutableStateOf(StudioSecurity.initialLockState(filesDir)) }
    var showSecurity by remember { mutableStateOf(false) }
    var showBackupPw by remember { mutableStateOf(false) }
    var pendingBackup by remember { mutableStateOf<String?>(null) }
    var pendingRestore by remember { mutableStateOf<String?>(null) }
    var showRestorePw by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }

    fun securityChanged() {
        lockInfo = StudioSecurity.initialLockState(filesDir)
        onSecurityChanged()
    }

    val backupFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val payload = pendingBackup
        pendingBackup = null
        if (uri == null || payload == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(payload.toByteArray()) }
        }.onSuccess { notice = "Backup saved." }
            .onFailure { notice = "Could not write the backup: ${it.message}" }
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                ?: error("Could not open the file")
        }.onSuccess { text ->
            if (StudioBackup.looksLike(text)) {
                pendingRestore = text
                showRestorePw = true
            } else {
                notice = "That file is not a Taproot Studio backup."
            }
        }.onFailure { notice = "Could not read the file: ${it.message}" }
    }

    fun refresh() { projects = store.list() }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F5132)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Taproot Studio", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "Offline by design — no permissions, not even internet. " +
                            "Design a taproot policy, then hand its descriptor to your wallet.",
                        color = Color(0xFFCDE8D5),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(
                    onClick = { showSettings = true },
                    modifier = Modifier.padding(end = 10.dp),
                ) { Text("\u2699", color = Color.White, style = MaterialTheme.typography.titleLarge) }
            }
        }

        if (!showSettings) {
        if (projects.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No policies yet", fontWeight = FontWeight.Bold)
                    Text(
                        "A policy is a taproot spending plan: a key path plus optional " +
                            "script leaves (k-of-n, timelocks, hashlocks).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                items(projects, key = { it.id }) { p ->
                    Card(Modifier.fillMaxWidth().clickable { onOpen(p.id) }) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(p.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.width(8.dp))
                                FilterChip(
                                    selected = true,
                                    onClick = {},
                                    label = {
                                        Text(
                                            PolicyBuilder.network(p).displayName,
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    },
                                )
                            }
                            val leafCount = p.leaves.size
                            Text(
                                "$leafCount spending ${if (leafCount == 1) "condition" else "conditions"} · " +
                                    (if (PolicyBuilder.hasSeed(p)) "seed" else "imported keys") +
                                    " · created " + Instant.ofEpochMilli(p.createdAt).atZone(ZoneId.systemDefault()).toLocalDate(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        Button(onClick = { showNew = true }, modifier = Modifier.fillMaxWidth()) {
            Text("New policy")
        }
        }

        if (showSettings) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { showSettings = false }) { Text("\u2190 Back") }
            }
            Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Palette", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    palette.label + " \u2014 " + palette.blurb,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    for (option in StudioPalette.entries) {
                        val selected = option == palette
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(option.swatch)
                                .clickable { applyStudioPalette(context, option) }
                                .then(
                                    if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                    else Modifier.border(2.dp, MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                                ),
                        )
                    }
                }
            }
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Security & backup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (lockInfo.enabled)
                            "App lock on — " + (if (lockInfo.type == "pin") "PIN" else "password")
                        else "No app lock yet",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { showSecurity = true }) { Text("Configure") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showBackupPw = true }, modifier = Modifier.weight(1f)) {
                        Text("⬆ Back up")
                    }
                    OutlinedButton(
                        onClick = { restoreLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.weight(1f),
                    ) { Text("⬇ Restore") }
                }
                Text(
                    "Backups are password-encrypted files holding every project — including recovery phrases.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                notice?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        }
    }

    if (showNew) {
        NewProjectDialog(
            onDismiss = { showNew = false },
            onCreate = { project ->
                store.save(project)
                // start with one seed key derived if a seed exists
                refresh()
                showNew = false
                onOpen(project.id)
            },
        )
    }

    deleteTarget?.let { target ->
        DeleteProjectDialog(
            name = target.name,
            onDismiss = { deleteTarget = null },
            onConfirm = {
                store.delete(target.id)
                deleteTarget = null
                refresh()
            },
        )
    }

    if (showSecurity) {
        SecurityDialog(
            filesDir = filesDir,
            enabled = lockInfo.enabled,
            initialType = if (lockInfo.type == "pin") "pin" else "password",
            lockOnBackground = lockInfo.lockOnBackground,
            onChanged = { err ->
                if (err == null) securityChanged() else notice = err
            },
            onDismiss = { showSecurity = false },
        )
    }

    if (showBackupPw) {
        BackupPasswordDialog(
            onDismiss = { showBackupPw = false },
            onEncode = { password ->
                try {
                    pendingBackup = StudioBackup.encode(store.list(), password)
                    showBackupPw = false
                    val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(java.time.LocalDateTime.now())
                    backupFileLauncher.launch("taproot-studio-backup-$stamp.txt")
                } catch (e: Exception) {
                    notice = e.message ?: "Backup failed"
                }
            },
        )
    }

    if (showRestorePw) {
        RestorePasswordDialog(
            onDismiss = { showRestorePw = false; pendingRestore = null },
            onRestore = { password ->
                val text = pendingRestore ?: return@RestorePasswordDialog null
                try {
                    val restored = StudioBackup.decode(text, password)
                    val existing = store.list().map { it.id }.toSet()
                    var fresh = 0
                    var updated = 0
                    restored.forEach { project ->
                        if (project.id in existing) updated++ else fresh++
                        store.save(project)
                    }
                    refresh()
                    showRestorePw = false
                    pendingRestore = null
                    notice = "Restored ${restored.size} project${if (restored.size == 1) "" else "s"} — $fresh new, $updated updated."
                    null
                } catch (e: Exception) {
                    e.message ?: "Restore failed"
                }
            },
        )
    }
}

/** Starter policies. Each is a real, editable policy — a head start, not a wizard. */
private enum class PolicyTemplate(val label: String, val blurb: String) {
    BLANK("Blank", "key path only — build everything yourself"),
    COLD_2OF3("Cold storage", "2-of-3 keys, no key path: losing one key is survivable"),
    INHERITANCE("Inheritance", "2-of-3 anytime, plus one key alone after 6 months"),
    VAULT("Vault", "hot seed key path, cold key after a 1-week delay"),
    REVEAL("Payment secret", "key + secret hash now, single key after 1 day"),
}

@Composable
private fun NewProjectDialog(onDismiss: () -> Unit, onCreate: (StudioProject) -> Unit) {
    var name by remember { mutableStateOf("") }
    var network by remember { mutableStateOf("TESTNET4") }
    var template by remember { mutableStateOf(PolicyTemplate.BLANK) }
    var seedChoice by remember { mutableStateOf(SeedChoice.GEN) }
    var wordCount by remember { mutableStateOf(12) }
    var phrase by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New policy") },
        text = {
            // The dialog's content grew past AlertDialog's clip limit — the
            // last options ("No seed — keys imported later") were squeezed
            // off-screen. Scroll instead of clipping.
            Column(
                Modifier
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Network", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("MAINNET", "TESTNET3", "TESTNET4").forEach { n ->
                        FilterChip(
                            selected = network == n,
                            onClick = { network = n },
                            label = { Text(n.lowercase(), style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
                if (seedChoice != SeedChoice.NONE) {
                    Text("Start from a template", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    PolicyTemplate.entries.forEach { t ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(
                                selected = template == t,
                                onClick = { template = t },
                                label = { Text(t.label, style = MaterialTheme.typography.labelSmall) },
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                t.blurb,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Text("Keys", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                SeedChoice.entries.forEach { choice ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        FilterChip(
                            selected = seedChoice == choice,
                            onClick = { seedChoice = choice },
                            label = { Text(choice.label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
                if (seedChoice == SeedChoice.GEN) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SEED_WORD_COUNTS.forEach { n ->
                            FilterChip(
                                selected = wordCount == n,
                                onClick = { wordCount = n },
                                label = { Text("$n", style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                    Text(
                        "$wordCount words — ${wordCount * 32 / 3} bits of entropy. More words, more brute-force resistance.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (seedChoice == SeedChoice.IMPORT) {
                    OutlinedTextField(
                        value = phrase,
                        onValueChange = { phrase = it },
                        label = { Text("Recovery phrase (12, 15, 18, 21 or 24 words)") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                    )
                }
                if (seedChoice != SeedChoice.NONE) {
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text("Passphrase (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (error != null) {
                    Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val words = when (seedChoice) {
                    SeedChoice.GEN -> com.bitcoinwallet.core.crypto.Bip39.generate(wordCount * 32 / 3)
                    else -> null
                }
                val imported = if (seedChoice == SeedChoice.IMPORT) {
                    com.bitcoinwallet.core.crypto.Bip39.normalizeAndSplit(phrase)
                } else null
                if (imported != null) {
                    try {
                        com.bitcoinwallet.core.crypto.Bip39.validate(imported)
                    } catch (e: Exception) {
                        error = "Invalid phrase: ${e.message}"
                        return@TextButton
                    }
                }
                val id = UUID.randomUUID().toString()
                val project = StudioProject(
                    id = id,
                    name = name.trim().ifEmpty { "Untitled policy" },
                    networkName = network,
                    mnemonic = when {
                        words != null -> words.joinToString(" ")
                        imported != null -> imported.joinToString(" ")
                        else -> null
                    },
                    passphrase = passphrase,
                    numsKeyHex = PolicyBuilder.generateNumsHex(id),
                    createdAt = System.currentTimeMillis(),
                    internalKind = if (seedChoice == SeedChoice.NONE) {
                        com.bitcoinwallet.studio.InternalKind.NUMS
                    } else {
                        com.bitcoinwallet.studio.InternalKind.SEED_CHAIN
                    },
                )
                if (PolicyBuilder.hasSeed(project)) {
                    project.ring.add(RingKey(UUID.randomUUID().toString(), "Seed key 1", fromSeed = true, childIndex = 0))
                    project.nextSeedKeyIndex = 1
                }
                if (seedChoice != SeedChoice.NONE && template != PolicyTemplate.BLANK) {
                    applyTemplate(project, template)
                }
                onCreate(project)
            }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Fills a fresh seeded project with a template's keys, internal kind and leaves. */
private fun applyTemplate(project: StudioProject, template: PolicyTemplate) {
    // templates use three seed keys
    while (project.ring.size < 3) {
        val idx = project.nextSeedKeyIndex
        project.nextSeedKeyIndex = idx + 1
        project.ring.add(RingKey(UUID.randomUUID().toString(), "Seed key ${idx + 1}", fromSeed = true, childIndex = idx))
    }
    val k0 = project.ring[0].id
    val k1 = project.ring[1].id
    val k2 = project.ring[2].id
    val now = System.currentTimeMillis() / 1000
    val sixMonths = now + 183L * 86_400
    fun leaf(block: LeafConfig.() -> Unit): LeafConfig =
        LeafConfig(id = UUID.randomUUID().toString()).apply(block)

    when (template) {
        PolicyTemplate.BLANK -> Unit
        PolicyTemplate.COLD_2OF3 -> {
            project.internalKind = com.bitcoinwallet.studio.InternalKind.NUMS
            project.leaves.add(leaf {
                label = "Cold storage"
                kind = com.bitcoinwallet.studio.LeafKind.MULTI_A
                keyIds.addAll(listOf(k0, k1, k2))
                k = 2
            })
        }
        PolicyTemplate.INHERITANCE -> {
            project.internalKind = com.bitcoinwallet.studio.InternalKind.NUMS
            project.leaves.add(leaf {
                label = "Anytime — two of the holders"
                kind = com.bitcoinwallet.studio.LeafKind.MULTI_A
                keyIds.addAll(listOf(k0, k1, k2))
                k = 2
            })
            project.leaves.add(leaf {
                label = "After 6 months — one holder"
                kind = com.bitcoinwallet.studio.LeafKind.KEY_AFTER
                keyIds.add(k0)
                k = 1
                locktime = sixMonths
                afterIsDate = true
            })
        }
        PolicyTemplate.VAULT -> {
            project.internalKind = com.bitcoinwallet.studio.InternalKind.SEED_CHAIN
            project.leaves.add(leaf {
                label = "Recovery — cold key after 1 week"
                kind = com.bitcoinwallet.studio.LeafKind.KEY_OLDER
                keyIds.add(k1)
                k = 1
                delay = 1008
                delaySeconds = false
            })
        }
        PolicyTemplate.REVEAL -> {
            project.internalKind = com.bitcoinwallet.studio.InternalKind.NUMS
            val preimage = java.security.SecureRandom().let { r ->
                ByteArray(32).also { r.nextBytes(it) }
            }
            val hash = com.bitcoinwallet.core.crypto.Hashes.sha256(preimage)
            project.leaves.add(leaf {
                label = "Payment — key + secret"
                kind = com.bitcoinwallet.studio.LeafKind.KEY_SECRET
                keyIds.add(k0)
                k = 1
                secretHashHex = com.bitcoinwallet.core.util.Hex.encode(hash)
                secretHashAlgo = "sha256"
                secretPreimageHex = com.bitcoinwallet.core.util.Hex.encode(preimage)
            })
            project.leaves.add(leaf {
                label = "Refund — key after 1 day"
                kind = com.bitcoinwallet.studio.LeafKind.KEY_AFTER
                keyIds.add(k1)
                k = 1
                locktime = now + 86_400
                afterIsDate = true
            })
        }
    }
}

/** Delete confirm with a countdown, mirroring the wallet's destructive-action style. */
@Composable
fun DeleteProjectDialog(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    var countdown by remember { mutableStateOf(3) }
    LaunchedEffect(Unit) {
        while (countdown > 0) {
            kotlinx.coroutines.delay(1000)
            countdown -= 1
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete \"$name\"?") },
        text = {
            Text(
                "The policy, its keys and any generated secrets will be removed from this app. " +
                    "If you haven't handed the descriptor to your wallet yet, this policy will be gone for good.",
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = countdown == 0) {
                Text(if (countdown > 0) "Delete (${countdown})" else "Delete", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}


@Composable
private fun SecurityDialog(
    filesDir: File,
    enabled: Boolean,
    initialType: String,
    lockOnBackground: Boolean,
    onChanged: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var type by remember { mutableStateOf(if (enabled) initialType else "pin") }
    var current by remember { mutableStateOf("") }
    var secret1 by remember { mutableStateOf("") }
    var secret2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var bgLock by remember { mutableStateOf(lockOnBackground) }

    fun save() {
        if (secret1 != secret2) { error = "The new entries do not match"; return }
        if (enabled && !StudioSecurity.verify(filesDir, current)) { error = "Wrong current PIN/password"; return }
        val err = StudioSecurity.setLock(filesDir, type, secret1)
        if (err != null) error = err else { current = ""; secret1 = ""; secret2 = ""; error = null; onChanged(null) }
    }

    fun remove() {
        if (!StudioSecurity.removeLock(filesDir, current)) { error = "Wrong current PIN/password"; return }
        onChanged(null)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (enabled) "App lock" else "Set an app lock") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "The lock guards every project — including seed phrases and FROST shares — behind a PIN or password.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (enabled) {
                    OutlinedTextField(
                        value = current,
                        onValueChange = { current = it },
                        label = { Text("Current PIN/password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = type == "pin", onClick = { type = "pin" }, label = { Text("PIN") })
                    FilterChip(selected = type == "password", onClick = { type = "password" }, label = { Text("Password") })
                }
                OutlinedTextField(
                    value = secret1,
                    onValueChange = { secret1 = it },
                    label = { Text(if (enabled) "New PIN/password" else "PIN/password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = secret2,
                    onValueChange = { secret2 = it },
                    label = { Text("Repeat") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (enabled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Lock when app goes to background", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Switch(checked = bgLock, onCheckedChange = {
                            bgLock = it
                            StudioSecurity.setLockOnBackground(filesDir, it)
                            onChanged(null)
                        })
                    }
                    Text(
                        "Removing the lock also clears this setting.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = { save() }) { Text(if (enabled) "Save" else "Set lock") } },
        dismissButton = {
            Row {
                if (enabled) TextButton(onClick = { remove() }) { Text("Remove") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}

@Composable
private fun BackupPasswordDialog(onDismiss: () -> Unit, onEncode: (String) -> Unit) {
    var pw1 by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Back up projects") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "The backup file holds EVERY project with its recovery phrases, keys and FROST shares, " +
                        "encrypted with the password you choose here. Without the password it is unreadable.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = pw1,
                    onValueChange = { pw1 = it },
                    label = { Text("Backup password (min 4)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pw2,
                    onValueChange = { pw2 = it },
                    label = { Text("Repeat") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when {
                    pw1.length < 4 -> error = "At least 4 characters"
                    pw1 != pw2 -> error = "The entries do not match"
                    else -> onEncode(pw1)
                }
            }) { Text("Encrypt & save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RestorePasswordDialog(onDismiss: () -> Unit, onRestore: (String) -> String?) {
    var pw by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore backup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Projects from the backup are merged in: projects with the same id are replaced, others are added.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = pw,
                    onValueChange = { pw = it },
                    label = { Text("Backup password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = { error = onRestore(pw) }) { Text("Restore") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
