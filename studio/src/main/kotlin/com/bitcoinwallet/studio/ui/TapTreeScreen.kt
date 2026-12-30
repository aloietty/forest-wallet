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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.core.taproot.TapBranch
import com.bitcoinwallet.core.taproot.TapLeaf
import com.bitcoinwallet.core.taproot.Taptree
import com.bitcoinwallet.core.taproot.Taptrees
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.studio.PolicyBuilder
import com.bitcoinwallet.studio.StudioProject
import com.bitcoinwallet.studio.TapTreeInspector

/**
 * Full-screen tap tree inspector: everything an explorer can show once it
 * knows the tree — root artifacts (internal key, tweak, merkle root, output
 * key, address), the tree shape, and per-leaf script ASM, leaf hash, merkle
 * path and control block. Copyable, plus a JSON export of the whole tree.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TapTreeScreen(p: StudioProject, onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copiedLabel by remember { mutableStateOf<String?>(null) }
    var showJson by remember { mutableStateOf(false) }

    // Inspection uses the public (watch-only) version: the tree itself is public.
    val info = runCatching { TapTreeInspector.inspect(p, false) }.getOrNull()

    fun copy(label: String, value: String) {
        clipboard.setText(AnnotatedString(value))
        copiedLabel = label
    }

    BackHandler { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Tap tree", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TextButton(onClick = onBack) { Text("‹ Back") } },
            )
        },
    ) { padding ->
        if (info == null) {
            Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
                Text("The policy cannot be built right now — fix the conditions first.")
            }
            return@Scaffold
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ------------------------------------------------ root artifacts
            SectionCard("Output") {
                KV("Address", info.address, "address", ::copy, copiedLabel)
                KV("Output key (Q)", info.outputKeyHex, "output key", ::copy, copiedLabel)
                KV("Internal key (P)", info.internalKeyHex, "internal key", ::copy, copiedLabel)
                KV("Tweak (t)", info.tweakHex, "tweak", ::copy, copiedLabel)
                if (info.merkleRootHex != null) {
                    KV("Merkle root", info.merkleRootHex, "merkle root", ::copy, copiedLabel)
                } else {
                    Text(
                        "No script tree — this output is key-path only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                KV("Descriptor", info.descriptor, "descriptor", ::copy, copiedLabel)
            }

            if (info.leaves.isEmpty()) {
                Text(
                    "Without leaves there is nothing to reveal: the output key commits to no scripts, " +
                        "and spending is a single Schnorr signature (or a FROST aggregate).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                // ------------------------------------------------ tree shape
                SectionCard("Tree structure", "Branch hashes are TapBranch commitments; only the spent leaf is ever revealed on-chain.") {
                    val tree = PolicyBuilder.taptree(p, false)
                    val ordered = tree?.let { Taptrees.leaves(it) } ?: emptyList()
                    if (tree != null) NodeView(tree, info, ordered, 0)
                }

                // ------------------------------------------------ leaves
                info.leaves.forEach { leaf ->
                    SectionCard(
                        "🍃 ${leaf.label} — leaf ${leaf.index + 1}",
                        leaf.summary,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Meta("depth", "${leaf.depth}")
                            Meta("version", "0x" + leaf.leafVersion.toString(16))
                            Meta("script", "${leaf.scriptSize} B")
                            Meta("sigops", "${leaf.sigOps}")
                            Meta("reveal", "≈${leaf.revealVb} vB")
                        }
                        Text("Script (ASM)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Text(
                            leaf.scriptAsm,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        KV("Script (hex)", leaf.scriptHex, "script ${leaf.index + 1}", ::copy, copiedLabel)
                        KV("Leaf hash", leaf.leafHashHex, "leaf hash ${leaf.index + 1}", ::copy, copiedLabel)
                        if (leaf.merklePathHex.isNotEmpty()) {
                            Text("Merkle path (siblings, leaf → root)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            leaf.merklePathHex.forEachIndexed { i, h ->
                                Text(
                                    "  ${i + 1}. $h",
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        KV(
                            "Control block (${leaf.controlBlockSize} B)",
                            leaf.controlBlockHex,
                            "control block ${leaf.index + 1}",
                            ::copy, copiedLabel,
                        )
                        Text(
                            "Spending via this leaf reveals the script and this control block in the witness — " +
                                "every other leaf stays hidden.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // ------------------------------------------------ export
            SectionCard("Export", "Everything on this screen in one portable JSON document.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        copy("tree JSON", TapTreeInspector.toJson(info))
                    }) { Text(if (copiedLabel == "tree JSON") "copied ✓" else "Copy tree JSON") }
                    OutlinedButton(onClick = { showJson = true }) { Text("View JSON") }
                }
                Text(
                    "Anyone holding the descriptor or this JSON can see every spending condition. " +
                        "The address alone reveals nothing — that is taproot's privacy design.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showJson && info != null) {
        AlertDialog(
            onDismissRequest = { showJson = false },
            title = { Text("Tap tree JSON") },
            text = {
                Column {
                    Text(
                        TapTreeInspector.toJson(info, pretty = true),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { copy("tree JSON", TapTreeInspector.toJson(info)) }) {
                    Text(if (copiedLabel == "tree JSON") "copied ✓" else "Copy")
                }
            },
            dismissButton = { TextButton(onClick = { showJson = false }) { Text("Close") } },
        )
    }
}

/** One recursive tree row: branches show their hash, leaves their label. */
@Composable
private fun NodeView(node: Taptree, info: TapTreeInspector.TreeInfo, ordered: List<TapLeaf>, depth: Int) {
    val pad = Modifier.padding(start = (depth * 16).dp)
    when (node) {
        is TapBranch -> {
            Row(Modifier.fillMaxWidth().then(pad), verticalAlignment = Alignment.CenterVertically) {
                Text("├─ ", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                Text(
                    "branch " + Hex.encode(Taptrees.rootHash(node)).take(16) + "…",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            NodeView(node.left, info, ordered, depth + 1)
            NodeView(node.right, info, ordered, depth + 1)
        }
        is TapLeaf -> {
            val index = ordered.indexOfFirst { it === node }
            val label = info.leaves.getOrNull(index)?.label ?: "leaf"
            Row(Modifier.fillMaxWidth().then(pad), verticalAlignment = Alignment.CenterVertically) {
                Text("└─ ", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                Text(
                    "🍃 $label",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    Hex.encode(Taptrees.leafHash(node)).take(12) + "…",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Label / value / copy row. */
@Composable
private fun KV(label: String, value: String, copyTag: String, copy: (String, String) -> Unit, copiedLabel: String?) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        Text(
            value,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { copy(copyTag, value) }) {
            Text(if (copiedLabel == copyTag) "copied ✓" else "copy")
        }
    }
}

@Composable
private fun Meta(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}