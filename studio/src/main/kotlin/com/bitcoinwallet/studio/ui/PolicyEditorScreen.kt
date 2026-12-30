package com.bitcoinwallet.studio.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.studio.FROST_GROUP_KEY_ID
import com.bitcoinwallet.studio.GroupMode
import com.bitcoinwallet.studio.LeafConfig
import com.bitcoinwallet.studio.PolicyAtom
import com.bitcoinwallet.studio.PolicyBuilder
import com.bitcoinwallet.studio.PolicyCompiler
import com.bitcoinwallet.studio.PolicyNode
import com.bitcoinwallet.studio.StudioProject
import com.bitcoinwallet.core.util.Hex
import java.security.SecureRandom
import java.util.UUID

/**
 * Full-screen spending-condition editor. A condition is a tree: atoms (a key,
 * k-of-n keys, an unlock time, a delay, a secret) combined by groups
 * (ALL / ANY / at least k), nested as deep as needed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PolicyEditorScreen(
    p: StudioProject,
    initial: LeafConfig,
    onSave: (LeafConfig) -> Unit,
    onBack: () -> Unit,
) {
    val root = remember { initial.effectiveRoot() }
    var revision by remember { mutableStateOf(0) }
    var label by remember { mutableStateOf(initial.label) }
    var atomEditor by remember { mutableStateOf<PolicyNode?>(null) }
    var addChooser by remember { mutableStateOf<PolicyNode?>(null) }
    var datePickerFor by remember { mutableStateOf<PolicyNode?>(null) }
    var timePickerFor by remember { mutableStateOf<PolicyNode?>(null) }

    fun refresh() { revision++ }
    val problem = PolicyCompiler.problem(p, root)
    val canonical = PolicyCompiler.isCanonical(p, root)

    BackHandler { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Spending condition", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text("‹ Cancel") }
                },
                actions = {
                    TextButton(
                        onClick = {
                            onSave(
                                initial.copy(label = label.trim(), root = root, secretPreimageHex = null),
                            )
                        },
                        enabled = problem == null,
                    ) { Text("Save", fontWeight = FontWeight.Bold) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ------------------------------------------------ preview
            SectionCard("Preview") {
                if (root.children.isEmpty() && root.atom == null) {
                    Text(
                        "Empty condition — add one below or start from a preset.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        PolicyCompiler.summary(p, root),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (canonical) {
                            "Standard form — the descriptor is directly compatible with Bitcoin Core, Sparrow and friends."
                        } else {
                            "Custom combination — compiled to tapscript and exported as raw(…) inside the descriptor. " +
                                "Fully spendable in this wallet's upcoming script-path update; other wallets can watch it."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (problem == null) {
                        Spacer(Modifier.height(4.dp))
                        val scriptHex = remember(revision) {
                            runCatching {
                                Hex.encode(PolicyCompiler.compile(p, root, privateVersion = false))
                            }.getOrNull()
                        }
                        scriptHex?.let {
                            Text(
                                it.take(64) + if (it.length > 64) "…" else "",
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                problem?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }

            // ------------------------------------------------ presets (only when empty)
            if (root.children.isEmpty()) {
                SectionCard("Start from a preset") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            root.children.add(PolicyNode(id = nid(), atom = PolicyAtom.KEYS, keyIds = firstKeys(p, 3), k = 2))
                            refresh()
                        }, enabled = p.ring.isNotEmpty()) { Text("k-of-n") }
                        OutlinedButton(onClick = {
                            root.children.add(
                                PolicyNode(id = nid(), atom = PolicyAtom.KEYS, keyIds = firstKeys(p, 3), k = 2),
                            )
                            root.children.add(
                                PolicyNode(id = nid(), atom = PolicyAtom.AFTER, locktime = 1_830_297_600L),
                            )
                            refresh()
                        }, enabled = p.ring.size >= 3) { Text("k-of-n + date") }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            root.children.add(
                                PolicyNode(id = nid(), atom = PolicyAtom.KEY, keyId = p.ring.first().id),
                            )
                            refresh()
                        }, enabled = p.ring.isNotEmpty()) { Text("Single key") }
                        OutlinedButton(onClick = {
                            root.mode = GroupMode.ANY
                            root.children.add(
                                PolicyNode(id = nid(), atom = PolicyAtom.KEYS, keyIds = firstKeys(p, 3), k = 2),
                            )
                            root.children.add(
                                PolicyNode(
                                    id = nid(), mode = GroupMode.ALL,
                                    children = mutableListOf(
                                        PolicyNode(id = nid(), atom = PolicyAtom.KEY, keyId = p.ring.first().id),
                                        PolicyNode(id = nid(), atom = PolicyAtom.OLDER, delay = 26_352),
                                    ),
                                ),
                            )
                            refresh()
                        }, enabled = p.ring.isNotEmpty()) { Text("Vault") }
                    }
                }
            }

            // ------------------------------------------------ the tree
            key(revision) {
                GroupView(
                    p = p,
                    node = root,
                    isRoot = true,
                    onEdit = { atomEditor = it },
                    onRemove = { id ->
                        removeFrom(root, id)
                        refresh()
                    },
                    onMove = { id, delta ->
                        moveIn(root, id, delta)
                        refresh()
                    },
                    onAdd = { addChooser = it },
                    onChanged = { refresh() },
                )
            }

            SectionCard("Label (optional)") {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("e.g. Recovery path") },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    // ---------------------------------------------------------------- dialogs

    atomEditor?.let { node ->
        AtomEditorDialog(
            p = p,
            node = node,
            revision = revision,
            onChanged = { refresh() },
            onDismiss = { atomEditor = null },
            onPickDate = { datePickerFor = node },
            onPickTime = { timePickerFor = node },
        )
    }

    addChooser?.let { group ->
        AddConditionChooser(
            hasKeys = p.ring.isNotEmpty(),
            onPick = { maker ->
                group.children.add(maker())
                refresh()
                addChooser = null
            },
            onDismiss = { addChooser = null },
        )
    }

    datePickerFor?.let { node ->
        val state = rememberDatePickerState(
            initialSelectedDateMillis = if (node.locktime >= 500_000_000L) node.locktime * 1000 else null,
        )
        DatePickerDialog(
            onDismissRequest = { datePickerFor = null },
            confirmButton = {
                TextButton(onClick = {
                    // keep any previously chosen time-of-day, then refine it
                    val keepSecs = if (node.locktime >= 500_000_000L) node.locktime % 86_400L else 0L
                    state.selectedDateMillis?.let { node.locktime = it / 1000 + keepSecs }
                    refresh()
                    datePickerFor = null
                    timePickerFor = node
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { datePickerFor = null }) { Text("Cancel") } },
        ) { DatePicker(state = state) }
    }

    timePickerFor?.let { node ->
        val tstate = rememberTimePickerState(
            initialHour = ((node.locktime % 86_400L) / 3_600L).toInt(),
            initialMinute = ((node.locktime % 3_600L) / 60L).toInt(),
            is24Hour = true,
        )
        AlertDialog(
            onDismissRequest = { timePickerFor = null },
            title = { Text("Unlock time (UTC)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TimePicker(state = tstate)
                    Text(
                        "Bitcoin compares this against block timestamps in UTC. " +
                            "The coins unlock at ${PolicyBuilder.dateText(node.locktime).substringBefore(" ")} " +
                            "plus this time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val dayStart = (node.locktime / 86_400L) * 86_400L
                    node.locktime = dayStart + tstate.hour * 3_600L + tstate.minute * 60L
                    refresh()
                    timePickerFor = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { timePickerFor = null }) { Text("Cancel") } },
        )
    }
}

// ==========================================================================
// tree rendering
// ==========================================================================

@Composable
private fun GroupView(
    p: StudioProject,
    node: PolicyNode,
    isRoot: Boolean,
    onEdit: (PolicyNode) -> Unit,
    onRemove: (String) -> Unit,
    onMove: (String, Int) -> Unit,
    onAdd: (PolicyNode) -> Unit,
    onChanged: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isRoot) MaterialTheme.colorScheme.surface
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // group header: mode selector
            if (!isRoot) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Group", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { onRemove(node.id) }, modifier = Modifier.width(28.dp)) {
                        Text("✕", color = MaterialTheme.colorScheme.error)
                    }
                }
            } else {
                Text(
                    "Satisfied when…",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = node.mode == GroupMode.ALL,
                    onClick = { node.mode = GroupMode.ALL; onChanged() },
                    label = { Text("ALL of") },
                )
                FilterChip(
                    selected = node.mode == GroupMode.ANY,
                    onClick = { node.mode = GroupMode.ANY; onChanged() },
                    label = { Text("ANY of") },
                )
                FilterChip(
                    selected = node.mode == GroupMode.AT_LEAST,
                    onClick = { node.mode = GroupMode.AT_LEAST; onChanged() },
                    label = { Text("k of") },
                )
            }
            if (node.mode == GroupMode.AT_LEAST) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = node.threshold.toString(),
                        onValueChange = { v ->
                            v.filter { it.isDigit() }.take(3).toIntOrNull()?.let { parsed ->
                                node.threshold = parsed.coerceIn(1, node.children.size.coerceAtLeast(1))
                            }
                            onChanged()
                        },
                        label = { Text("k of ${node.children.size}") },
                        singleLine = true,
                        modifier = Modifier.width(140.dp),
                    )
                    TextButton(onClick = { if (node.threshold > 1) { node.threshold--; onChanged() } }) { Text("−") }
                    TextButton(onClick = { if (node.threshold < node.children.size) { node.threshold++; onChanged() } }) { Text("＋") }
                }
            }

            node.children.forEach { child ->
                if (child.atom != null) {
                    AtomRow(
                        p = p,
                        node = child,
                        canMoveUp = child !== node.children.first(),
                        canMoveDown = child !== node.children.last(),
                        onEdit = onEdit,
                        onRemove = onRemove,
                        onMove = onMove,
                    )
                } else {
                    GroupView(p, child, isRoot = false, onEdit, onRemove, onMove, onAdd, onChanged)
                }
            }

            TextButton(onClick = { onAdd(node) }) { Text("＋ add condition") }
        }
    }
}

@Composable
private fun AtomRow(
    p: StudioProject,
    node: PolicyNode,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onEdit: (PolicyNode) -> Unit,
    onRemove: (String) -> Unit,
    onMove: (String, Int) -> Unit,
) {
    val (icon, text) = atomDisplay(p, node)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(icon, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        if (canMoveUp) TextButton(onClick = { onMove(node.id, -1) }) { Text("↑") }
        if (canMoveDown) TextButton(onClick = { onMove(node.id, +1) }) { Text("↓") }
        TextButton(onClick = { onEdit(node) }) { Text("edit") }
        TextButton(onClick = { onRemove(node.id) }) { Text("✕", color = MaterialTheme.colorScheme.error) }
    }
}

private fun atomDisplay(p: StudioProject, node: PolicyNode): Pair<String, String> = when (node.atom) {
    PolicyAtom.KEY -> "🔑" to (p.ring.firstOrNull { it.id == node.keyId }?.label ?: "key (missing)")
    PolicyAtom.KEYS -> {
        val labels = node.keyIds.mapNotNull { id -> p.ring.firstOrNull { it.id == id }?.label }
        "🗝" to "${node.k}-of-${node.keyIds.size}" + if (labels.isEmpty()) "" else " (${labels.joinToString(", ")})"
    }
    PolicyAtom.AFTER -> "📅" to (if (node.afterIsDate) "after ${PolicyBuilder.dateText(node.locktime)}"
    else "after block ${node.locktime}")
    PolicyAtom.OLDER -> "⏳" to (if (node.delaySeconds) "after ${node.delay} × 512s" else "after ${node.delay} blocks")
    PolicyAtom.SECRET -> "🤐" to (
        (if (node.secretHashAlgo == "sha256") "secret" else "secret(${node.secretHashAlgo})") +
            " ${node.secretHashHex.take(8)}…"
        )
    null -> "•" to ""
}

// ==========================================================================
// atom editors
// ==========================================================================

@Composable
private fun AtomEditorDialog(
    p: StudioProject,
    node: PolicyNode,
    revision: Int,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
    onPickDate: () -> Unit,
    onPickTime: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(atomDisplay(p, node).second.ifEmpty { "Condition" }) },
        text = {
            key(revision) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (node.atom) {
                    PolicyAtom.KEY -> {
                        if (p.frost != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                RadioButton(
                                    selected = node.keyId == FROST_GROUP_KEY_ID,
                                    onClick = { node.keyId = FROST_GROUP_KEY_ID; onChanged() },
                                )
                                Text("👥 ${p.frost!!.groupName} — group key (${p.frost!!.threshold}-of-${p.frost!!.participants.size})")
                            }
                        }
                        p.ring.forEach { key ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                RadioButton(
                                    selected = node.keyId == key.id,
                                    onClick = { node.keyId = key.id; onChanged() },
                                )
                                Text(key.label)
                            }
                        }
                        if (p.ring.isEmpty()) Text("No keys in the ring — add keys first.", color = MaterialTheme.colorScheme.error)
                    }
                    PolicyAtom.KEYS -> {
                        p.ring.forEach { key ->
                            val checked = key.id in node.keyIds
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { on ->
                                        if (on) {
                                            // never twice: a key either participates or not
                                            if (key.id !in node.keyIds) node.keyIds.add(key.id)
                                        } else {
                                            node.keyIds.remove(key.id)
                                        }
                                        if (node.k > node.keyIds.size) node.k = node.keyIds.size.coerceAtLeast(1)
                                        onChanged()
                                    },
                                )
                                Text(key.label)
                            }
                        }
                        if (node.keyIds.size >= 2) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedTextField(
                                    value = node.k.toString(),
                                    onValueChange = { v ->
                                        v.filter { it.isDigit() }.take(3).toIntOrNull()?.let { parsed ->
                                            node.k = parsed.coerceIn(1, node.keyIds.size)
                                        }
                                        onChanged()
                                    },
                                    label = { Text("Required (k) of ${node.keyIds.size}") },
                                    singleLine = true,
                                    modifier = Modifier.width(210.dp),
                                )
                                TextButton(onClick = { if (node.k > 1) { node.k--; onChanged() } }) { Text("−") }
                                TextButton(onClick = { if (node.k < node.keyIds.size) { node.k++; onChanged() } }) { Text("＋") }
                            }
                        }
                    }
                    PolicyAtom.AFTER -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = node.afterIsDate,
                                onClick = { node.afterIsDate = true; onChanged() },
                                label = { Text("Date") },
                            )
                            FilterChip(
                                selected = !node.afterIsDate,
                                onClick = { node.afterIsDate = false; onChanged() },
                                label = { Text("Block height") },
                            )
                        }
                        if (node.afterIsDate) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = onPickDate) {
                                    Text(
                                        if (node.locktime >= 500_000_000L) "📅 " + PolicyBuilder.dateOnlyText(node.locktime)
                                        else "📅 pick a date",
                                    )
                                }
                                if (node.locktime >= 500_000_000L) {
                                    OutlinedButton(onClick = onPickTime) {
                                        Text("🕒 " + PolicyBuilder.timeText(node.locktime))
                                    }
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = if (node.locktime > 0) node.locktime.toString() else "",
                                onValueChange = { node.locktime = it.toLongOrNull() ?: 0; onChanged() },
                                label = { Text("Block height") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    PolicyAtom.OLDER -> {
                        OutlinedTextField(
                            value = if (node.delay > 0) node.delay.toString() else "",
                            onValueChange = { node.delay = it.toIntOrNull() ?: 0; onChanged() },
                            label = { Text("Delay") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = !node.delaySeconds,
                                onClick = { node.delaySeconds = false; onChanged() },
                                label = { Text("blocks") },
                            )
                            FilterChip(
                                selected = node.delaySeconds,
                                onClick = { node.delaySeconds = true; onChanged() },
                                label = { Text("× 512 seconds") },
                            )
                        }
                    }
                    PolicyAtom.SECRET -> {
                        Text("Hash algorithm", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                "sha256" to "SHA-256",
                                "ripemd160" to "RIPEMD-160",
                                "hash160" to "HASH160",
                                "hash256" to "HASH-256",
                            ).forEach { (algo, label) ->
                                FilterChip(
                                    selected = node.secretHashAlgo == algo,
                                    onClick = {
                                        node.secretHashAlgo = algo
                                        // a hash of the wrong length for the new algo is cleared
                                        if (node.secretHashHex.length != if (algo in setOf("hash160", "ripemd160")) 40 else 64) {
                                            node.secretHashHex = ""
                                        }
                                        onChanged()
                                    },
                                    label = { Text(label) },
                                )
                            }
                        }
                        OutlinedTextField(
                            value = node.secretHashHex,
                            onValueChange = { node.secretHashHex = it.trim().lowercase(); onChanged() },
                            label = {
                                Text(
                                    "${node.secretHashAlgo.uppercase()} hash " +
                                        "(${if (node.secretHashAlgo in setOf("hash160", "ripemd160")) 40 else 64} hex chars)",
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(onClick = {
                            val preimage = ByteArray(32).also { SecureRandom().nextBytes(it) }
                            val hash = when (node.secretHashAlgo) {
                                "ripemd160" -> com.bitcoinwallet.core.crypto.Hashes.ripemd160(preimage)
                                "hash160" -> com.bitcoinwallet.core.crypto.Hashes.hash160(preimage)
                                "hash256" -> com.bitcoinwallet.core.crypto.Hashes.sha256d(preimage)
                                else -> com.bitcoinwallet.core.crypto.Hashes.sha256(preimage)
                            }
                            node.secretHashHex = Hex.encode(hash)
                            node.secretPreimageHex = Hex.encode(preimage)
                            onChanged()
                        }) { Text("🎲 generate secret") }
                        node.secretPreimageHex?.let {
                            Text(
                                "Preimage: $it\nShare it with the secret holder — it is stored in this policy.",
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    null -> {}
                }
            }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun AddConditionChooser(
    hasKeys: Boolean,
    onPick: (() -> PolicyNode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add condition") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState())
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(
                    onClick = { onPick { PolicyNode(id = nid(), atom = PolicyAtom.KEY) } },
                    enabled = hasKeys, modifier = Modifier.fillMaxWidth(),
                ) { Text("🔑 A single key") }
                TextButton(
                    onClick = { onPick { PolicyNode(id = nid(), atom = PolicyAtom.KEYS, k = 1) } },
                    enabled = hasKeys, modifier = Modifier.fillMaxWidth(),
                ) { Text("🗝 k-of-n keys") }
                TextButton(
                    onClick = { onPick { PolicyNode(id = nid(), atom = PolicyAtom.AFTER, locktime = 1_830_297_600L) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("📅 Unlock at date / height") }
                TextButton(
                    onClick = { onPick { PolicyNode(id = nid(), atom = PolicyAtom.OLDER, delay = 144) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("⏳ Delay (blocks / 512s)") }
                TextButton(
                    onClick = { onPick { PolicyNode(id = nid(), atom = PolicyAtom.SECRET, secretHashAlgo = "sha256") } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("🤐 SHA-256 secret") }
                TextButton(
                    onClick = { onPick { PolicyNode(id = nid(), atom = PolicyAtom.SECRET, secretHashAlgo = "ripemd160") } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("🤐 RIPEMD-160 secret") }
                TextButton(
                    onClick = { onPick { PolicyNode(id = nid(), atom = PolicyAtom.SECRET, secretHashAlgo = "hash160") } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("🤐 HASH160 secret") }
                TextButton(
                    onClick = { onPick { PolicyNode(id = nid(), atom = PolicyAtom.SECRET, secretHashAlgo = "hash256") } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("🤐 HASH-256 secret") }
                TextButton(
                    onClick = { onPick { PolicyNode(id = nid(), mode = GroupMode.ALL) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("❑ Group of conditions") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ==========================================================================
// tree helpers
// ==========================================================================

private fun nid(): String = UUID.randomUUID().toString()

private fun firstKeys(p: StudioProject, n: Int): MutableList<String> =
    p.ring.take(n).map { it.id }.toMutableList()

private fun removeFrom(root: PolicyNode, id: String): Boolean {
    if (root.children.removeAll { it.id == id }) return true
    return root.children.any { removeFrom(it, id) }
}

private fun moveIn(root: PolicyNode, id: String, delta: Int): Boolean {
    for (child in root.children) {
        if (child.id == id) {
            val idx = root.children.indexOf(child)
            val newIdx = idx + delta
            if (newIdx in root.children.indices) {
                root.children.removeAt(idx)
                root.children.add(newIdx, child)
                return true
            }
            return false
        }
        if (moveIn(child, id, delta)) return true
    }
    return false
}
