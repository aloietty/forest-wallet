package com.bitcoinwallet.studio.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.bitcoinwallet.studio.PolicyNode
import com.bitcoinwallet.studio.PolicyAtom
import com.bitcoinwallet.studio.GroupMode
import com.bitcoinwallet.studio.FROST_GROUP_KEY_ID
import com.bitcoinwallet.studio.BuiltPolicy
import com.bitcoinwallet.studio.InternalKind
import com.bitcoinwallet.studio.LeafConfig
import com.bitcoinwallet.studio.LeafKind
import com.bitcoinwallet.studio.PolicyBuilder
import com.bitcoinwallet.studio.PolicyCompiler
import com.bitcoinwallet.studio.ProjectStore
import com.bitcoinwallet.studio.Qr
import com.bitcoinwallet.studio.RingKey
import com.bitcoinwallet.studio.StudioProject
import java.security.SecureRandom
import java.util.UUID

@Composable
fun ProjectScreen(store: ProjectStore, projectId: String, onBack: () -> Unit) {
    var project by remember(projectId) { mutableStateOf(store.load(projectId)) }
    val p = project
    if (p == null) {
        androidx.compose.runtime.LaunchedEffect(Unit) { onBack() }
        return
    }

    fun mutate(block: (StudioProject) -> Unit) {
        val copy = p.copy(
            ring = p.ring.map { it.copy() }.toMutableList(),
            leaves = p.leaves.map { it.copy(keyIds = it.keyIds.toMutableList()) }.toMutableList(),
        )
        block(copy)
        store.save(copy)
        project = copy
    }

    var variantPrivate by remember { mutableStateOf(false) }
    var editorLeaf by remember { mutableStateOf<LeafConfig?>(null) }
    var editorNew by remember { mutableStateOf(false) }
    var showImportKey by remember { mutableStateOf(false) }
    var keyDetailsFor by remember { mutableStateOf<RingKey?>(null) }
    var renameKeyFor by remember { mutableStateOf<RingKey?>(null) }
    var showRenamePolicy by remember { mutableStateOf(false) }
    var showInternalPicker by remember { mutableStateOf(false) }
    var showFrostWizard by remember { mutableStateOf(false) }
    var showFrostSign by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    var showTapTree by remember { mutableStateOf(false) }
    var showSimulator by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var revealPhrase by remember { mutableStateOf(false) }

    val built = remember(project, variantPrivate) {
        runCatching { PolicyBuilder.build(p, variantPrivate) }.getOrNull()
    }

    // The tap tree inspector is a full screen of its own.
    if (showTapTree && built != null) {
        TapTreeScreen(p = p, onBack = { showTapTree = false })
        return
    }

    if (showSimulator) {
        SpendSimulatorScreen(p = p, onBack = { showSimulator = false })
        return
    }

    BackHandler { onBack() }

    // The condition editor is a full screen of its own.
    editorLeaf?.let { editing ->
        val index = p.leaves.indexOfFirst { it.id == editing.id }
        if (index >= 0) {
            PolicyEditorScreen(
                p = p,
                initial = editing,
                onSave = { cfg ->
                    mutate { it.leaves[index] = cfg }
                    editorLeaf = null
                },
                onBack = { editorLeaf = null },
            )
            return
        }
    }
    if (editorNew) {
        PolicyEditorScreen(
            p = p,
            initial = LeafConfig(id = UUID.randomUUID().toString()),
            onSave = { cfg ->
                mutate { it.leaves.add(cfg) }
                editorNew = false
            },
            onBack = { editorNew = false },
        )
        return
    }

    if (showFrostWizard) {
        FrostWizardScreen(
            p = p,
            existing = p.frost,
            inProgress = p.frostInProgress,
            onPersist = { snap -> mutate { it.frostInProgress = snap } },
            onSaved = { cfg ->
                mutate {
                    it.frost = cfg
                    it.frostInProgress = null
                    it.internalKind = InternalKind.FROST
                }
                showFrostWizard = false
            },
            onBack = { showFrostWizard = false },
        )
        return
    }

    if (showFrostSign) {
        FrostSigningScreen(
            p = p,
            onDone = { showFrostSign = false },
            onBack = { showFrostSign = false },
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ------------------------------------------------ header
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) { Text("‹ Policies") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(
                onClick = { showRenamePolicy = true },
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) { Text("✎", style = MaterialTheme.typography.titleSmall) }
            Text(
                "  ·  " + PolicyBuilder.network(p).displayName,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // ------------------------------------------------ address preview
        if (built != null) {
            SectionCard(
                "Resulting taproot output",
                "What the main wallet will show after importing this policy.",
            ) {
                CopyRow("Address (index 0)", built.address)
                CopyRow("Output key", built.outputKeyHex)
                CopyRow("Merkle root", built.merkleRootHex ?: "— none: no script leaves —")
            }
        } else {
            SectionCard("Policy problem", null) {
                Text(
                    "The current configuration cannot be built. Check the leaves and key ring below.",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        // ------------------------------------------------ internal key
        SectionCard("Key path (internal key)", null) {
            val kind = PolicyBuilder.effectiveInternalKind(p)
            val desc = when (kind) {
                InternalKind.SEED_CHAIN ->
                    "Project seed — a fresh key per address. Anyone with the recovery phrase can spend ALONE, bypassing every leaf."
                InternalKind.NUMS ->
                    "Unspendable (NUMS) — the key path is disabled; only the leaves below can spend."
                InternalKind.RING -> "Fixed ring key — spendable by that key alone."
                InternalKind.FROST -> {
                    val f = p.frost
                    if (f != null) {
                        "Collaborative ${f.threshold}-of-${f.participants.size} FROST key — no single device can spend; " +
                            "any ${f.threshold} participants sign together. On-chain it looks like one normal key."
                    } else {
                        "No FROST group yet."
                    }
                }
            }
            Text(desc, style = MaterialTheme.typography.bodySmall)
            val internalToken = runCatching { PolicyBuilder.internalToken(p, false) }.getOrNull()
            if (internalToken != null) {
                Text(
                    "Current internal key:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    internalToken,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { showInternalPicker = true }) { Text("Change") }
                if (p.frost == null) {
                    TextButton(onClick = { showFrostWizard = true }) { Text("＋ Collaborative key…") }
                }
            }
        }

        // ------------------------------------------------ collaborative signing
        if (p.frost != null) {
            SectionCard(
                "Collaborative signing",
                "Sign a wallet transaction with ${p.frost!!.threshold}-of-${p.frost!!.participants.size} participants.",
            ) {
                Button(onClick = { showFrostSign = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Start signing session")
                }
            }
        }

        // ------------------------------------------------ key ring
        SectionCard(
            "Key ring",
            "Keys available for the policy. Seed keys live at m/86'/coin'/0'/1/* of this project's seed. Tap a key to view and copy it.",
        ) {
            if (p.ring.isEmpty()) {
                Text(
                    "No keys yet — import one or (with a seed) derive one.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            p.ring.forEach { key ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .clickable { keyDetailsFor = key },
                ) {
                    Text(
                        (if (key.fromSeed) "🌱 " else "⬇ ") + key.label,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        runCatching {
                            val xonly = PolicyBuilder.keyExpr(p, key, false).xonlyKey
                            val path = if (key.fromSeed) "/1/${key.childIndex}" else ""
                            (com.bitcoinwallet.core.util.Hex.encode(xonly).take(8) + "…" + path).ifEmpty {
                                com.bitcoinwallet.core.util.Hex.encode(xonly).take(8) + "…"
                            }
                        }.getOrDefault(""),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val used = p.leaves.any { l -> key.id in l.keyIds }
                    TextButton(
                        onClick = { renameKeyFor = key },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                    ) { Text("rename", style = MaterialTheme.typography.labelSmall) }
                    TextButton(
                        onClick = {
                            if (!used) mutate {
                                it.ring.removeAll { k -> k.id == key.id }
                                if (it.internalKeyId == key.id) it.internalKeyId = it.ring.firstOrNull()?.id
                            }
                        },
                        enabled = !used,
                    ) { Text(if (used) "in use" else "remove", style = MaterialTheme.typography.labelSmall) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (PolicyBuilder.hasSeed(p)) {
                    OutlinedButton(onClick = {
                        mutate {
                            val idx = it.nextSeedKeyIndex
                            it.nextSeedKeyIndex = idx + 1
                            it.ring.add(RingKey(UUID.randomUUID().toString(), "Seed key ${idx + 1}", true, idx))
                        }
                    }) { Text("＋ seed key") }
                }
                OutlinedButton(onClick = { showImportKey = true }) { Text("＋ import key") }
            }
        }

        // ------------------------------------------------ leaves
        SectionCard(
            "Spending conditions — the tree at a glance",
            "Every spending path of this policy, drawn as a tree. The full technical inspection is under “Tap tree”.",
        ) {
            var treeMode by rememberSaveable { mutableStateOf(true) } // true = visual
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = treeMode,
                    onClick = { treeMode = true },
                    label = { Text("🌳 Visual") },
                )
                FilterChip(
                    selected = !treeMode,
                    onClick = { treeMode = false },
                    label = { Text("🔤 Text") },
                )
            }
            Spacer(Modifier.height(8.dp))
            if (treeMode) {
                ConditionsVisual(p)
            } else if (p.leaves.isEmpty()) {
                Text(
                    "Key path only — a single signature (or FROST aggregate) spends this policy.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                p.leaves.forEachIndexed { li, leaf ->
                    Text(
                        "🍃 Leaf ${li + 1}" + (leaf.label.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        PolicyCompiler.summary(p, leaf.effectiveRoot()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    ConditionTreeLines(p, leaf.effectiveRoot())
                    if (li != p.leaves.lastIndex) Spacer(Modifier.height(10.dp))
                }
            }
        }

        SectionCard(
            "Spending conditions (script leaves)",
            "The taproot tree offers every leaf as an alternative way to spend. Order shapes the tree.",
        ) {
            if (p.leaves.isEmpty()) {
                Text(
                    "No leaves — the policy is key-path only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            p.leaves.forEachIndexed { i, leaf ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${i + 1}. " + PolicyBuilder.leafSummary(p, leaf),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (leaf.label.isNotBlank()) {
                            Text(
                                leaf.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    TextButton(onClick = { if (i > 0) mutate { c -> c.leaves.add(i - 1, c.leaves.removeAt(i)) } }) { Text("↑") }
                    TextButton(onClick = {
                        if (i < p.leaves.size - 1) mutate { c -> c.leaves.add(i + 1, c.leaves.removeAt(i)) }
                    }) { Text("↓") }
                    TextButton(onClick = { editorLeaf = leaf }) { Text("edit") }
                    TextButton(onClick = { mutate { c -> c.leaves.removeAt(i) } }) { Text("✕") }
                }
            }
            Button(onClick = { editorNew = true }, modifier = Modifier.fillMaxWidth()) {
                Text("＋ Add condition")
            }
        }

        // ------------------------------------------------ tree preview
        if (built != null && built.treeLines.isNotEmpty()) {
            SectionCard("Tree structure", null) {
                built.treeLines.forEach {
                    Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // ------------------------------------------------ export
        if (built != null) {
            SectionCard("Descriptor hand-off", "Import this in the main wallet (or any tr()-aware wallet).") {
                OutlinedButton(onClick = { showTapTree = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("🌳 Inspect tap tree (leaves, hashes, control blocks)")
                }
                OutlinedButton(onClick = { showSimulator = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("🧪 Can you spend it? — simulate keys, dates and delays")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = !variantPrivate,
                        onClick = { variantPrivate = false },
                        label = { Text("Watch-only") },
                    )
                    FilterChip(
                        selected = variantPrivate,
                        onClick = { variantPrivate = true },
                        label = { Text("With private keys") },
                    )
                }
                if (variantPrivate) {
                    Text(
                        if (PolicyBuilder.hasSeed(p) || p.ring.any { !it.fromSeed }) {
                            "Contains private keys — control at a glance. Keep it offline and private."
                        } else {
                            "No private keys in this project — same as watch-only."
                        },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    built.descriptor,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth(),
                )
                val clipboard = LocalClipboardManager.current
                val context = LocalContext.current
                var copied by remember(built?.descriptor) { mutableStateOf(false) }
                val saveLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("text/plain"),
                ) { uri ->
                    uri?.let { u ->
                        context.contentResolver.openOutputStream(u)?.use { os ->
                            os.write(built.descriptor.toByteArray())
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString(built.descriptor))
                        copied = true
                    }) { Text(if (copied) "copied ✓" else "Copy") }
                    OutlinedButton(onClick = {
                        saveLauncher.launch(
                            p.name.replace(Regex("[^A-Za-z0-9-_ ]"), "").replace(' ', '-').lowercase() +
                                if (variantPrivate) "-descriptor-private.txt" else "-descriptor.txt",
                        )
                    }) { Text("Save file") }
                    OutlinedButton(onClick = { showQr = true }) { Text("QR") }
                }
            }
        }

        // ------------------------------------------------ secrets
        val secretAtoms = p.leaves.flatMap { PolicyCompiler.collectSecrets(it.effectiveRoot()) }
        if (secretAtoms.isNotEmpty()) {
            SectionCard("Secrets", "The hash is committed in the script; the preimage unlocks it.") {
                secretAtoms.forEach { atom ->
                    CopyRow("Hash (${atom.secretHashAlgo})", atom.secretHashHex)
                    atom.secretPreimageHex?.let { pre ->
                        CopyRow("Preimage (${atom.secretHashAlgo}) — give to the secret holder", pre)
                    }
                }
            }
        }

        // ------------------------------------------------ recovery phrase
        if (PolicyBuilder.hasSeed(p)) {
            SectionCard("Recovery phrase", "Controls every seed key in this policy. Handle with care.") {
                if (revealPhrase) {
                    Text(
                        p.mnemonic!!,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = { revealPhrase = false }) { Text("Hide") }
                } else {
                    TextButton(onClick = { revealPhrase = true }) { Text("Reveal phrase") }
                }
            }
        }

        // ------------------------------------------------ danger zone
        SectionCard("Danger zone", null) {
            TextButton(onClick = { showDelete = true }) {
                Text("Delete policy", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    // ------------------------------------------------------------------ dialogs

    if (showRenamePolicy) {
        var policyName by remember(p.id) { mutableStateOf(p.name) }
        AlertDialog(
            onDismissRequest = { showRenamePolicy = false },
            title = { Text("Rename policy") },
            text = {
                OutlinedTextField(
                    value = policyName,
                    onValueChange = { policyName = it },
                    singleLine = true,
                    label = { Text("Policy name") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = policyName.trim()
                    if (trimmed.isNotEmpty()) mutate { it.name = trimmed }
                    showRenamePolicy = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showRenamePolicy = false }) { Text("Cancel") } },
        )
    }

    renameKeyFor?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.label) }
        AlertDialog(
            onDismissRequest = { renameKeyFor = null },
            title = { Text("Rename key") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Label") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) mutate { proj ->
                        proj.ring.firstOrNull { it.id == target.id }?.label = trimmed
                    }
                    renameKeyFor = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameKeyFor = null }) { Text("Cancel") } },
        )
    }

    keyDetailsFor?.let { key ->
        KeyDetailsDialog(p, key) { keyDetailsFor = null }
    }

    if (showImportKey) {
        ImportKeyDialog(
            onDismiss = { showImportKey = false },
            onSave = { label, token ->
                mutate {
                    it.ring.add(RingKey(UUID.randomUUID().toString(), label, fromSeed = false, tokenBase = token))
                }
                showImportKey = false
            },
        )
    }

    if (showInternalPicker) {
        InternalKeyDialog(
            project = p,
            onDismiss = { showInternalPicker = false },
            onSave = { kind, keyId ->
                mutate {
                    it.internalKind = kind
                    it.internalKeyId = keyId
                }
                showInternalPicker = false
            },
        )
    }

    if (showQr && built != null) {
        QrDialog(text = built.descriptor, onDismiss = { showQr = false })
    }

    if (showDelete) {
        DeleteProjectDialog(
            name = p.name,
            onDismiss = { showDelete = false },
            onConfirm = {
                store.delete(p.id)
                showDelete = false
                onBack()
            },
        )
    }
}

// ==========================================================================
// Import key / internal key / QR dialogs
// ==========================================================================

/**
 * Tap-a-key details: derivation path, x-only pubkey and the full descriptor
 * tokens (public xpub / private xprv), each copyable. Never edits — only shows.
 */
@Composable
private fun KeyDetailsDialog(project: StudioProject, key: RingKey, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copiedLabel by remember { mutableStateOf<String?>(null) }
    val xonly = runCatching {
        com.bitcoinwallet.core.util.Hex.encode(PolicyBuilder.keyExpr(project, key, false).xonlyKey)
    }.getOrDefault("")
    val pubToken = runCatching { PolicyBuilder.tokenFor(project, key, false) }.getOrDefault("")
    val privToken = runCatching { PolicyBuilder.tokenFor(project, key, true) }.getOrDefault("")

    fun copy(label: String, value: String) {
        clipboard.setText(AnnotatedString(value))
        copiedLabel = label
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text((if (key.fromSeed) "🌱 " else "⬇ ") + key.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (key.fromSeed) {
                    Text(
                        "Seed ring key — m/86'/" + PolicyBuilder.network(project).coinType + "'/0'/1/" + key.childIndex,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                val fields = buildList {
                    if (xonly.isNotBlank()) add("X-only pubkey" to xonly)
                    if (pubToken.isNotBlank()) add("Public token (xpub)" to pubToken)
                    if (privToken.isNotBlank() && privToken != pubToken) add("PRIVATE token (xprv)" to privToken)
                }
                fields.forEach { (label, value) ->
                    Column {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (label.startsWith("PRIVATE")) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            value,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { copy(label, value) }) {
                            Text(if (copiedLabel == label) "copied ✓" else "copy")
                        }
                    }
                }
                if (privToken.isNotBlank() && privToken != pubToken) {
                    Text(
                        "The private token can spend coins secured by this key. Only paste it into tools you trust.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun ImportKeyDialog(onDismiss: () -> Unit, onSave: (label: String, token: String) -> Unit) {
    var label by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label (e.g. Dad's key)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("xprv / xpub / tpub / hex key") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Accepted: extended keys (optionally with [fingerprint/path] origin and /derivation), or a 33-byte hex public key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val t = token.trim()
                try {
                    PolicyBuilder.resolveXonly(t)
                    onSave(label.trim().ifEmpty { "Imported key" }, t)
                } catch (e: Exception) {
                    error = "Not a valid key: ${e.message}"
                }
            }) { Text("Import") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun InternalKeyDialog(
    project: StudioProject,
    onDismiss: () -> Unit,
    onSave: (InternalKind, String?) -> Unit,
) {
    val current = PolicyBuilder.effectiveInternalKind(project)
    var pick by remember { mutableStateOf(current) }
    var ringPick by remember { mutableStateOf(project.internalKeyId ?: project.ring.firstOrNull()?.id) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Key path (internal key)") },
        text = {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (PolicyBuilder.hasSeed(project)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().selectable(selected = pick == InternalKind.SEED_CHAIN) {
                            pick = InternalKind.SEED_CHAIN
                        },
                    ) {
                        RadioButton(selected = pick == InternalKind.SEED_CHAIN, onClick = { pick = InternalKind.SEED_CHAIN })
                        Text("Project seed (fresh key per address)")
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().selectable(selected = pick == InternalKind.NUMS) {
                        pick = InternalKind.NUMS
                    },
                ) {
                    RadioButton(selected = pick == InternalKind.NUMS, onClick = { pick = InternalKind.NUMS })
                    Text("Unspendable (NUMS) — leaves only")
                }
                if (project.frost != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().selectable(selected = pick == InternalKind.FROST) {
                            pick = InternalKind.FROST
                        },
                    ) {
                        RadioButton(selected = pick == InternalKind.FROST, onClick = { pick = InternalKind.FROST })
                        Text("Collaborative FROST key (${project.frost!!.threshold}-of-${project.frost!!.participants.size})")
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().selectable(
                        selected = pick == InternalKind.RING,
                        enabled = project.ring.isNotEmpty(),
                    ) { pick = InternalKind.RING },
                ) {
                    RadioButton(
                        selected = pick == InternalKind.RING,
                        onClick = { pick = InternalKind.RING },
                        enabled = project.ring.isNotEmpty(),
                    )
                    Text("A ring key (fixed)")
                }
                if (pick == InternalKind.RING && project.ring.isNotEmpty()) {
                    project.ring.forEach { key ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().selectable(selected = ringPick == key.id) {
                                ringPick = key.id
                            }.padding(start = 32.dp),
                        ) {
                            RadioButton(selected = ringPick == key.id, onClick = { ringPick = key.id })
                            Text(key.label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Text(
                    if (pick == InternalKind.SEED_CHAIN) {
                        "⚠ Anyone with the recovery phrase can spend immediately, bypassing every leaf. Fine for everyday use; avoid for vaults."
                    } else if (pick == InternalKind.NUMS) {
                        "The key path can never be spent — funds move only through the leaves below. Best for pure vault policies."
                    } else if (pick == InternalKind.FROST) {
                        "No single device can spend: any ${project.frost?.threshold} participants sign together, producing one ordinary signature."
                    } else {
                        "That single key can spend alone at any time."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(pick, ringPick) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun QrDialog(text: String, onDismiss: () -> Unit) {
    val qr = remember(text) { Qr.bitmap(text) }
    Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Card {
            Column(
                Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Descriptor QR", fontWeight = FontWeight.Bold)
                if (qr != null) {
                    androidx.compose.foundation.Image(
                        bitmap = qr,
                        contentDescription = "descriptor QR",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                    )
                } else {
                    Text(
                        "Too long for a single QR (${text.length} chars) — use Save file or Copy instead.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    "Scan with the receiving wallet's import function.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    }
}


// ==========================================================================
// visual (graphical) conditions tree
// ==========================================================================

/** A node of the drawn tree: what it says and how it is colored. */
private data class VNode(
    val kind: Kind,
    val text: String,
    val children: List<VNode> = emptyList(),
) {
    enum class Kind { ROOT, KEYPATH, LEAF, GROUP, ATOM }
}

/** The whole policy as one drawable tree: root -> key path + leaves -> conditions. */
private fun visualTreeOf(p: StudioProject): VNode {
    fun atomIcon(node: PolicyNode): String = when {
        node.atom == PolicyAtom.KEY && node.keyId == FROST_GROUP_KEY_ID -> "👥"
        node.atom == PolicyAtom.KEY -> "🔑"
        node.atom == PolicyAtom.KEYS -> "🗝"
        node.atom == PolicyAtom.AFTER -> "📅"
        node.atom == PolicyAtom.OLDER -> "⏳"
        node.atom == PolicyAtom.SECRET -> "🤐"
        else -> "•"
    }
    fun conv(node: PolicyNode): VNode = when (node.atom) {
        null -> VNode(
            VNode.Kind.GROUP,
            when (node.mode) {
                GroupMode.ALL -> "ALL of"
                GroupMode.ANY -> "ANY of"
                GroupMode.AT_LEAST -> "${node.threshold} of"
            },
            node.children.map { conv(it) },
        )
        else -> VNode(VNode.Kind.ATOM, atomIcon(node) + " " + PolicyCompiler.summary(p, node))
    }
    val keyPath = when (PolicyBuilder.effectiveInternalKind(p)) {
        com.bitcoinwallet.studio.InternalKind.SEED_CHAIN ->
            VNode(VNode.Kind.KEYPATH, "🌱 Key path\nseed key — one signature")
        com.bitcoinwallet.studio.InternalKind.FROST -> {
            val f = p.frost!!
            VNode(VNode.Kind.KEYPATH, "👥 Key path\ngroup signature (${f.threshold}-of-${f.participants.size})")
        }
        com.bitcoinwallet.studio.InternalKind.RING -> {
            val id = p.internalKeyId ?: p.ring.firstOrNull()?.id
            val label = p.ring.firstOrNull { it.id == id }?.label ?: "ring key"
            VNode(VNode.Kind.KEYPATH, "🔑 Key path\n$label — one signature")
        }
        com.bitcoinwallet.studio.InternalKind.NUMS ->
            VNode(VNode.Kind.KEYPATH, "⛔ Key path\nunspendable by design")
    }
    val leaves = p.leaves.mapIndexed { i, leaf ->
        VNode(
            VNode.Kind.LEAF,
            "🍃 Leaf ${i + 1}" + (leaf.label.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: ""),
            listOf(conv(leaf.effectiveRoot())),
        )
    }
    return VNode(VNode.Kind.ROOT, "🌳 ${p.name}\noutput key — the address everyone sees", listOf(keyPath) + leaves)
}

@Composable
private fun vNodeColors(kind: VNode.Kind): androidx.compose.ui.graphics.Color =
    when (kind) {
        VNode.Kind.ROOT -> MaterialTheme.colorScheme.primary
        VNode.Kind.KEYPATH -> MaterialTheme.colorScheme.primaryContainer
        VNode.Kind.LEAF -> MaterialTheme.colorScheme.tertiaryContainer
        VNode.Kind.GROUP -> MaterialTheme.colorScheme.secondaryContainer
        VNode.Kind.ATOM -> MaterialTheme.colorScheme.surfaceVariant
    }

@Composable
private fun vNodeContentColors(kind: VNode.Kind): androidx.compose.ui.graphics.Color =
    when (kind) {
        VNode.Kind.ROOT -> MaterialTheme.colorScheme.onPrimary
        VNode.Kind.KEYPATH -> MaterialTheme.colorScheme.onPrimaryContainer
        VNode.Kind.LEAF -> MaterialTheme.colorScheme.onTertiaryContainer
        VNode.Kind.GROUP -> MaterialTheme.colorScheme.onSecondaryContainer
        VNode.Kind.ATOM -> MaterialTheme.colorScheme.onSurface
    }

/** One box of the tree. */
@Composable
private fun VNodeBox(node: VNode, modifier: Modifier = Modifier) {
    androidx.compose.material3.Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        color = vNodeColors(node.kind),
        contentColor = vNodeContentColors(node.kind),
        modifier = modifier,
    ) {
        Text(
            node.text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** The whole drawn tree: root box, fan of branches, elbow trees under each. */
@Composable
private fun ConditionsVisual(p: StudioProject) {
    val root = remember(p) { visualTreeOf(p) }
    val stroke = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        VNodeBox(root)
        val branches = root.children
        if (branches.isNotEmpty()) {
            // fan: stem down from the root, one rail, a drop into every branch
            Canvas(Modifier.fillMaxWidth().height(18.dp)) {
                val w = size.width
                val n = branches.size
                val midY = size.height * 0.5f
                val cx = { i: Int -> if (n == 1) w / 2 else w * (i + 0.5f) / n }
                drawLine(stroke, Offset(w / 2, 0f), Offset(w / 2, midY), 2.dp.toPx(), StrokeCap.Round)
                if (n > 1) {
                    drawLine(stroke, Offset(cx(0), midY), Offset(cx(n - 1), midY), 2.dp.toPx(), StrokeCap.Round)
                }
                for (i in 0 until n) {
                    drawLine(stroke, Offset(cx(i), midY), Offset(cx(i), size.height), 2.dp.toPx(), StrokeCap.Round)
                }
            }
            Row(Modifier.fillMaxWidth()) {
                branches.forEach { branch ->
                    Column(
                        Modifier.weight(1f).padding(horizontal = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        VNodeBox(branch)
                        Spacer(Modifier.height(4.dp))
                        branch.children.forEachIndexed { i, child ->
                            ElbowTreeView(child, ancestors = emptyList(), isLast = i == branch.children.lastIndex)
                        }
                    }
                }
            }
        }
    }
}

/** Vertical guide line (drawn when a younger sibling continues below). */
@Composable
private fun GuideV(active: Boolean) {
    val stroke = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.width(14.dp).fillMaxHeight()) {
        if (active) {
            drawLine(stroke, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

/** The elbow connector in front of a node: └─ or ├─ */
@Composable
private fun ElbowPiece(isLast: Boolean) {
    val stroke = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.width(16.dp).height(26.dp)) {
        val x = 7.dp.toPx()
        val midY = size.height * 0.55f
        drawLine(stroke, Offset(x, 0f), Offset(x, midY), 2.dp.toPx(), StrokeCap.Round)
        drawLine(stroke, Offset(x, midY), Offset(size.width, midY), 2.dp.toPx(), StrokeCap.Round)
        if (!isLast) {
            drawLine(stroke, Offset(x, midY), Offset(x, size.height), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

/** A node and its subtree in elbow style: box, then children indented under guides. */
@Composable
private fun ElbowTreeView(node: VNode, ancestors: List<Boolean>, isLast: Boolean) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ancestors.forEach { cont -> GuideV(cont) }
            ElbowPiece(isLast = isLast)
            VNodeBox(node)
        }
        if (node.children.isNotEmpty()) {
            Row(Modifier.height(IntrinsicSize.Min)) {
                ancestors.forEach { cont -> GuideV(cont) }
                GuideV(!isLast)
                Spacer(Modifier.width(2.dp))
                Column {
                    node.children.forEachIndexed { i, c ->
                        ElbowTreeView(c, ancestors + (!isLast), i == node.children.lastIndex)
                    }
                }
            }
        }
    }
}

// ==========================================================================
// conditions tree renderer
// ==========================================================================

/**
 * Draws a condition tree with box-drawing characters: every node on its own
 * monospace line, children indented under their parent. Atoms use the same
 * labels the editor shows.
 */
@Composable
private fun ConditionTreeLines(p: StudioProject, root: PolicyNode) {
    val lines = ArrayList<String>()
    fun emit(node: PolicyNode, prefix: String, isLast: Boolean, labeled: Boolean) {
        val branch = if (!labeled) "" else if (isLast) "└─ " else "├─ "
        val own = if (labeled) {
            when {
                node.atom == PolicyAtom.KEY && node.keyId == FROST_GROUP_KEY_ID -> "👥 group key (one threshold signature)"
                node.atom != null -> PolicyCompiler.summary(p, node)
                else -> when (node.mode) {
                    GroupMode.ALL -> "ALL of"
                    GroupMode.ANY -> "ANY of"
                    GroupMode.AT_LEAST -> "${node.threshold} of"
                }
            }
        } else null
        if (own != null) lines.add(prefix + branch + own)
        val childPrefix = prefix + (if (labeled) (if (isLast) "   " else "│  ") else "")
        node.children.forEachIndexed { i, c ->
            emit(c, childPrefix, i == node.children.lastIndex, true)
        }
    }
    // root line first
    val rootLabel = when {
        root.atom != null -> PolicyCompiler.summary(p, root)
        else -> when (root.mode) {
            GroupMode.ALL -> "ALL of"
            GroupMode.ANY -> "ANY of"
            GroupMode.AT_LEAST -> "${root.threshold} of"
        }
    }
    lines.add(rootLabel)
    root.children.forEachIndexed { i, c -> emit(c, "", i == root.children.lastIndex, true) }
    Column {
        lines.forEach { l ->
            Text(
                l,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
