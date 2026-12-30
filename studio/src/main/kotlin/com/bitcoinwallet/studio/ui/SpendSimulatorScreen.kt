package com.bitcoinwallet.studio.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.studio.FROST_GROUP_KEY_ID
import com.bitcoinwallet.studio.GroupMode
import com.bitcoinwallet.studio.PolicyAtom
import com.bitcoinwallet.studio.PolicyCompiler
import com.bitcoinwallet.studio.PolicyNode
import com.bitcoinwallet.studio.StudioProject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ==========================================================================
// "Can you spend it?" — a satisfiability simulator over the policy model
// ==========================================================================

/** Outcome of one node under the simulated context. */
private sealed interface Verdict {
    data class Ok(val why: String) : Verdict
    data class Wait(val why: String) : Verdict
    data class No(val why: String) : Verdict
}

/** Everything the evaluator needs to know about the simulated spender. */
private data class SimContext(
    val heldKeys: Set<String>,
    val seedHeld: Boolean,
    val frostParticipants: Int,
    val atTimeSecs: Long,
    val atHeight: Long,
    val blocksSinceReceived: Long,
)

private fun worstOf(children: List<Verdict>): Verdict = when {
    children.any { it is Verdict.No } -> children.filterIsInstance<Verdict.No>().first()
    children.any { it is Verdict.Wait } -> children.filterIsInstance<Verdict.Wait>().first()
    else -> children.filterIsInstance<Verdict.Ok>().firstOrNull() ?: Verdict.No("empty group")
}

private fun bestOf(children: List<Verdict>): Verdict = when {
    children.any { it is Verdict.Ok } -> children.filterIsInstance<Verdict.Ok>().first()
    children.any { it is Verdict.Wait } -> children.filterIsInstance<Verdict.Wait>().first()
    else -> children.filterIsInstance<Verdict.No>().firstOrNull() ?: Verdict.No("empty group")
}

private fun fmtDate(secs: Long): String = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(secs * 1000))

private fun evaluate(p: StudioProject, node: PolicyNode, ctx: SimContext): Verdict = when (node.atom) {
    PolicyAtom.KEY -> {
        val label = p.ring.firstOrNull { it.id == node.keyId }?.label ?: "key"
        when {
            node.keyId == FROST_GROUP_KEY_ID -> {
                val f = p.frost
                if (f == null) Verdict.No("no group in this project")
                else if (ctx.frostParticipants >= f.threshold) {
                    Verdict.Ok("group key: ${ctx.frostParticipants} of ${f.participants.size} participants available (needs ${f.threshold})")
                } else {
                    Verdict.No("group key needs ${f.threshold} of ${f.participants.size} participants — only ${ctx.frostParticipants} available")
                }
            }
            node.keyId in ctx.heldKeys -> Verdict.Ok("you hold $label")
            else -> Verdict.No("you don't hold $label")
        }
    }
    PolicyAtom.KEYS -> {
        val labels = node.keyIds.mapNotNull { id -> p.ring.firstOrNull { it.id == id } }
        val held = labels.count { it.id in ctx.heldKeys }
        val name = { id: String -> p.ring.firstOrNull { it.id == id }?.label ?: "key" }
        when {
            held >= node.k -> Verdict.Ok("${node.k}-of-${labels.size}: you hold $held of them")
            else -> Verdict.No("${node.k}-of-${labels.size} — you hold only $held (${labels.joinToString { it.label }})")
        }
    }
    PolicyAtom.AFTER -> {
        val target = if (node.afterIsDate) node.locktime else node.locktime // height treated via atHeight below
        if (node.afterIsDate) {
            if (ctx.atTimeSecs >= target) Verdict.Ok("unlocked since ${fmtDate(target)}")
            else Verdict.Wait("unlocks at ${fmtDate(target)} — " +
                "${(target - ctx.atTimeSecs) / 86_400} more days")
        } else {
            if (ctx.atHeight >= target) Verdict.Ok("unlocked since block $target")
            else Verdict.Wait("unlocks at block $target — ${target - ctx.atHeight} more blocks (≈${(target - ctx.atHeight) / 144} days)")
        }
    }
    PolicyAtom.OLDER -> {
        val needed = node.delay.toLong()
        val unit = if (node.delaySeconds) "×512s" else "blocks"
        if (ctx.blocksSinceReceived >= needed) {
            Verdict.Ok("coins are old enough (${ctx.blocksSinceReceived} $unit since received, needs $needed)")
        } else {
            Verdict.Wait("needs coins aged $needed $unit — received ${ctx.blocksSinceReceived} $unit ago" +
                (if (node.delaySeconds) "" else " (wait ${needed - ctx.blocksSinceReceived} more blocks ≈${(needed - ctx.blocksSinceReceived) / 144} days)"))
        }
    }
    PolicyAtom.SECRET -> {
        if (node.secretPreimageHex != null) {
            Verdict.Ok("the preimage is stored in this project")
        } else {
            Verdict.No("whoever holds the preimage of ${node.secretHashHex.take(8)}… — it is not in this project")
        }
    }
    null -> when (node.mode) {
        GroupMode.ALL -> worstOf(node.children.map { evaluate(p, it, ctx) })
        GroupMode.ANY -> bestOf(node.children.map { evaluate(p, it, ctx) })
        GroupMode.AT_LEAST -> {
            val vs = node.children.map { evaluate(p, it, ctx) }
            val ok = vs.count { it is Verdict.Ok }
            val okOrWait = vs.count { it !is Verdict.No }
            when {
                ok >= node.threshold -> Verdict.Ok("$ok of the alternatives already hold")
                okOrWait >= node.threshold -> Verdict.Wait("$ok hold now, ${okOrWait - ok} still waiting")
                else -> Verdict.No("only $okOrWait of ${vs.size} could ever hold (needs ${node.threshold})")
            }
        }
    }
}

private fun keyPathVerdict(p: StudioProject, ctx: SimContext): Verdict =
    when (com.bitcoinwallet.studio.PolicyBuilder.effectiveInternalKind(p)) {
        com.bitcoinwallet.studio.InternalKind.SEED_CHAIN ->
            if (ctx.seedHeld) Verdict.Ok("the seed's key-path key (m/86'…/0/0) — held here")
            else Verdict.No("whoever holds the project's seed")
        com.bitcoinwallet.studio.InternalKind.FROST -> {
            val f = p.frost!!
            if (ctx.frostParticipants >= f.threshold) {
                Verdict.Ok("one ${f.threshold}-of-${f.participants.size} aggregate signature")
            } else {
                Verdict.No("needs ${f.threshold} of ${f.participants.size} participants — only ${ctx.frostParticipants} available")
            }
        }
        com.bitcoinwallet.studio.InternalKind.RING -> {
            val id = p.internalKeyId ?: p.ring.firstOrNull()?.id
            val label = p.ring.firstOrNull { it.id == id }?.label ?: "the ring key"
            if (id != null && id in ctx.heldKeys) Verdict.Ok("you hold $label")
            else Verdict.No("whoever holds $label")
        }
        com.bitcoinwallet.studio.InternalKind.NUMS ->
            Verdict.No("unspendable by design — only the script leaves can spend")
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpendSimulatorScreen(p: StudioProject, onBack: () -> Unit) {
    var heldKeys by remember { mutableStateOf(p.ring.map { it.id }.toSet()) }
    var seedHeld by remember { mutableStateOf(p.mnemonic != null) }
    var frostAvailable by remember { mutableStateOf(p.frost?.threshold ?: 0) }
    var useNow by remember { mutableStateOf(true) }
    var pickedMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var showDatePicker by remember { mutableStateOf(false) }
    var blocksAgoText by remember { mutableStateOf("6") }

    val nowSecs = if (useNow) System.currentTimeMillis() / 1000 else pickedMs / 1000
    // approximate height for height-mode locktimes: 10-minute blocks since genesis
    val atHeight = (nowSecs - 1_232_650_320L) / 600L
    val blocksAgo = blocksAgoText.toLongOrNull()?.coerceIn(0, 1_000_000) ?: 0

    val ctx = remember(heldKeys, seedHeld, frostAvailable, nowSecs, blocksAgo) {
        SimContext(
            heldKeys = heldKeys,
            seedHeld = seedHeld,
            frostParticipants = frostAvailable,
            atTimeSecs = nowSecs,
            atHeight = atHeight,
            blocksSinceReceived = blocksAgo,
        )
    }

    BackHandler { onBack() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Can you spend it?", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TextButton(onClick = onBack) { Text("‹ Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard(
                "Who are you in this simulation?",
                "Tick the keys this spender holds. The verdicts below update instantly.",
            ) {
                if (p.mnemonic != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = seedHeld, onCheckedChange = { seedHeld = it })
                        Text("🌱 this device — the project's seed (key-path key + seed keys)")
                    }
                }
                p.ring.forEach { key ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = key.id in heldKeys,
                            onCheckedChange = { on -> heldKeys = if (on) heldKeys + key.id else heldKeys - key.id },
                        )
                        Text((if (key.fromSeed) "🌱 " else "⬇ ") + key.label)
                    }
                }
                p.frost?.let { f ->
                    Text(
                        "👥 FROST group — participants available (threshold ${f.threshold} of ${f.participants.size})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { if (frostAvailable > 0) frostAvailable-- }) { Text("−") }
                        Text("$frostAvailable", fontWeight = FontWeight.Bold)
                        TextButton(onClick = { if (frostAvailable < f.participants.size) frostAvailable++ }) { Text("＋") }
                    }
                }
            }

            SectionCard("When?", "The simulated date — for calendar and height locktimes.") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { useNow = true }) { Text(if (useNow) "✓ Now" else "Now") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { showDatePicker = true }) {
                        Text(if (!useNow) "✓ " + fmtDate(nowSecs) else "Pick a date…")
                    }
                }
                OutlinedTextField(
                    value = blocksAgoText,
                    onValueChange = { blocksAgoText = it.filter { c -> c.isDigit() }.take(7) },
                    label = { Text("Blocks since the coins were received (for delays)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // ---- key path
            SectionCard("Key path (the hidden default)", "A single signature by the internal key — or a FROST aggregate.") {
                val v = keyPathVerdict(p, ctx)
                VerdictRow(v)
            }

            // ---- leaves
            if (p.leaves.isEmpty()) {
                SectionCard("Script leaves", "") {
                    Text(
                        "This policy has no script leaves — only the key path above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                p.leaves.forEachIndexed { i, leaf ->
                    SectionCard(
                        "🍃 Leaf ${i + 1}" + (leaf.label.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""),
                        PolicyCompiler.summary(p, leaf.effectiveRoot()),
                    ) {
                        VerdictRow(evaluate(p, leaf.effectiveRoot(), ctx))
                    }
                }
            }

            Text(
                "Simulation only — nothing is signed or sent. Height locktimes use 10-minute blocks; " +
                    "real confirmation times vary.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showDatePicker) {
        val state = rememberDatePickerState(initialSelectedDateMillis = pickedMs)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { pickedMs = it; useNow = false }
                    showDatePicker = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Cancel") } },
        ) { DatePicker(state = state) }
    }
}

@Composable
private fun VerdictRow(v: Verdict) {
    when (v) {
        is Verdict.Ok -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("✅ ", style = MaterialTheme.typography.titleMedium)
            Text(v.why, style = MaterialTheme.typography.bodyMedium)
        }
        is Verdict.Wait -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⏳ ", style = MaterialTheme.typography.titleMedium)
            Text(v.why, style = MaterialTheme.typography.bodyMedium)
        }
        is Verdict.No -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("❌ ", style = MaterialTheme.typography.titleMedium)
            Text(v.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
