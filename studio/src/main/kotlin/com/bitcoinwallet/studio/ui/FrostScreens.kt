package com.bitcoinwallet.studio.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.core.crypto.Frost
import com.bitcoinwallet.core.crypto.FrostCodec
import com.bitcoinwallet.studio.FrostFlow
import com.bitcoinwallet.studio.FrostGroupConfig
import com.bitcoinwallet.studio.PolicyBuilder
import com.bitcoinwallet.studio.FrostInProgress
import com.bitcoinwallet.studio.StudioProject
import java.security.SecureRandom

// ==========================================================================
// DKG wizard
// ==========================================================================

/**
 * Full-screen collaborative key setup: invite → my package → collect packages
 * → done. The resulting FROST group becomes the project's internal key.
 */
@Composable
fun FrostWizardScreen(
    p: StudioProject,
    existing: FrostGroupConfig?,
    inProgress: FrostInProgress?,
    onPersist: (FrostInProgress?) -> Unit,
    onSaved: (FrostGroupConfig) -> Unit,
    onBack: () -> Unit,
) {
    var step by remember { mutableStateOf(if (existing == null) 0 else 4) }
    var groupName by remember { mutableStateOf(existing?.groupName ?: "") }
    var n by remember { mutableStateOf(3) }
    var t by remember { mutableStateOf(2) }
    var myId by remember { mutableStateOf(1) }
    var passphrase by remember { mutableStateOf("") }
    var inviteText by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf<FrostCodec.Invite?>(null) }
    var joined by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<Frost.DkgState?>(null) }
    var myPackage by remember { mutableStateOf("") }
    var pasted by remember { mutableStateOf("") }
    var imported by remember { mutableStateOf(listOf<FrostFlow.ImportedPackage>()) }
    var importedTexts by remember { mutableStateOf(listOf<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var resumePass by remember { mutableStateOf("") }

    /** Saves the ceremony so it survives the app being closed or killed. */
    fun persist() {
        val s = state ?: return
        if (inviteText.isBlank() || myPackage.isBlank()) return
        val (enc, salt) = FrostFlow.snapshotState(s, passphrase)
        onPersist(
            FrostInProgress(
                step = step, myId = myId, inviteText = inviteText, myPackage = myPackage,
                packageTexts = importedTexts, encState = enc, encStateSalt = salt,
                createdAt = System.currentTimeMillis(),
            ),
        )
    }

    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf<String?>(null) }

    fun copy(text: String, tag: String) {
        clipboard.setText(AnnotatedString(text))
        copied = tag
    }

    BackHandler { persist(); onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Collaborative key (FROST)", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TextButton(onClick = { persist(); onBack() }) { Text("‹ Back") } },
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
            if (step == 4 && existing != null) {
                SectionCard("Group '${existing.groupName}'", "This project spends through the collaborative key.") {
                    Text("Threshold: ${existing.threshold}-of-${existing.participants.size}", style = MaterialTheme.typography.bodyMedium)
                    Text("We are participant ${existing.participantId}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Group key: " + existing.groupPubX.take(16) + "…",
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        (if (existing.encShare.startsWith("plain:"))
                            "This group was created WITHOUT a passphrase, so the share is stored unencrypted. "
                        else
                            "The share is stored encrypted; the passphrase is needed for every signing. ") +
                            "Losing the passphrase (or enough participants) loses the funds.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(24.dp))
            }

            if (step == 0) {
                SectionCard("1 · Group setup", "All participants must agree on these exact values.") {
                    OutlinedTextField(
                        value = groupName, onValueChange = { groupName = it },
                        label = { Text("Group name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Participants (n)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        listOf(2, 3, 4, 5, 6, 7).forEach { c ->
                            FilterChip(selected = n == c, onClick = { n = c; if (t > c) t = c },
                                label = { Text("$c") })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = if (n > 7) n.toString() else "",
                            onValueChange = { v ->
                                v.filter { it.isDigit() }.take(3).toIntOrNull()?.let { parsed ->
                                    if (parsed >= 8) n = parsed.coerceAtMost(100)
                                }
                            },
                            label = { Text("or enter 8–100") },
                            singleLine = true,
                            modifier = Modifier.width(150.dp),
                        )
                        TextButton(onClick = { if (n > 8) { n--; if (t > n) t = n } }) { Text("−") }
                        Text("$n", fontWeight = FontWeight.Bold)
                        TextButton(onClick = { if (n < 100) { n++; } }) { Text("＋") }
                    }
                    Text(
                        "The on-chain output is one key and one signature regardless of n; " +
                            "large groups just make the key-generation chat longer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("Threshold (t of n can sign)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = t.toString(),
                            onValueChange = { v ->
                                v.filter { it.isDigit() }.take(3).toIntOrNull()?.let { t = it.coerceIn(2, n) }
                            },
                            label = { Text("t (2..$n)") },
                            singleLine = true,
                            modifier = Modifier.width(150.dp),
                        )
                        TextButton(onClick = { if (t > 2) t-- }) { Text("−") }
                        Text("$t", fontWeight = FontWeight.Bold)
                        TextButton(onClick = { if (t < n) t++ }) { Text("＋") }
                    }
                    OutlinedTextField(
                        value = passphrase, onValueChange = { passphrase = it },
                        label = { Text("Group passphrase") },
                        supportingText = { Text("Optional, shared out-of-band. A blank passphrase stores and transmits shares UNENCRYPTED — only skip it for test groups") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                try {
                                    val (inv, text) = FrostFlow.createInvite(groupName, n, t)
                                    invite = inv; inviteText = text; myId = 1; step = 1
                                    error = null
                                } catch (e: FrostFlow.FlowException) { error = e.message }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Create invite", maxLines = 1)
                        }
                        Text(
                            "Creating the invite makes you participant 1.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = { step = 2; joined = false; myId = 2 },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("I have an invite", maxLines = 1)
                        }
                    }
                }
            }

            if (step == 0 && existing == null && inProgress != null) {
                val fmt = java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault())
                SectionCard(
                    "Unfinished keygen found",
                    "Saved ${fmt.format(java.util.Date(inProgress.createdAt))} — participant ${inProgress.myId} of a FROST group.",
                ) {
                    if (!inProgress.encState.startsWith("plain:")) {
                        OutlinedTextField(
                            value = resumePass, onValueChange = { resumePass = it },
                            label = { Text("Group passphrase") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            try {
                                invite = FrostFlow.parseInvite(inProgress.inviteText)
                                state = FrostFlow.restoreState(inProgress.encState, inProgress.encStateSalt, resumePass)
                                myId = inProgress.myId
                                inviteText = inProgress.inviteText
                                myPackage = inProgress.myPackage
                                passphrase = resumePass
                                imported = inProgress.packageTexts.map { FrostFlow.importPackage(it, invite!!, myId, resumePass) }
                                importedTexts = inProgress.packageTexts
                                error = null
                                step = 3
                            } catch (e: Exception) { error = e.message }
                        }, modifier = Modifier.weight(1f)) { Text("Resume keygen") }
                        OutlinedButton(onClick = { onPersist(null) }, modifier = Modifier.weight(1f)) {
                            Text("Discard")
                        }
                    }
                    Text(
                        "The saved state includes this participant's secret polynomial, stored encrypted " +
                            "with the group passphrase (or unencrypted for passphrase-less test groups) — " +
                            "the same protection finished shares get.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (step == 1) {
                SectionCard("2 · Share the invite", "Every other participant pastes this to join.") {
                    Text(inviteText, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { copy(inviteText, "invite") }) {
                        Text(if (copied == "invite") "copied ✓" else "Copy invite")
                    }
                    Text(
                        "Participants pick unique numbers 2..$n — coordinate who is who before continuing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = {
                        try {
                            state = FrostFlow.startKeygen(invite!!, myId, passphrase)
                            myPackage = FrostFlow.myPackage(state!!, invite!!, passphrase)
                            step = 3
                            persist()
                        } catch (e: FrostFlow.FlowException) { error = e.message }
                    }) { Text("Continue as participant $myId") }
                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            if (step == 2) {
                SectionCard("2 · Join a group", "Paste the invite you received.") {
                    OutlinedTextField(
                        value = pasted, onValueChange = { pasted = it },
                        label = { Text("Invite") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                    )
                    OutlinedTextField(
                        value = myId.toString(), onValueChange = { myId = it.toIntOrNull() ?: 0 },
                        label = { Text("Your participant number (from the organizer)") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = passphrase, onValueChange = { passphrase = it },
                        label = { Text("Group passphrase") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        supportingText = { Text("Leave blank if the organizer's group uses none") },
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Button(onClick = {
                        try {
                            invite = FrostFlow.parseInvite(pasted)
                            state = FrostFlow.startKeygen(invite!!, myId, passphrase)
                            myPackage = FrostFlow.myPackage(state!!, invite!!, passphrase)
                            step = 3
                            error = null
                            persist()
                        } catch (e: FrostFlow.FlowException) { error = e.message }
                    }) { Text("Join") }
                }
            }

            if (step == 3) {
                SectionCard("3 · Broadcast your package", "Everyone pastes this into their app (any channel).") {
                    Text(
                        myPackage,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 6,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    OutlinedButton(onClick = { copy(myPackage, "pkg") }) {
                        Text(if (copied == "pkg") "copied ✓" else "Copy my package")
                    }
                }
                SectionCard(
                    "4 · Collect the other ${invite!!.participants - 1} packages",
                    "Paste each participant's package. Shares stay encrypted; wrong passphrases are rejected.",
                ) {
                    imported.forEach { pkg ->
                        Text("✓ participant ${pkg.public.participantId}", style = MaterialTheme.typography.bodyMedium)
                    }
                    OutlinedTextField(
                        value = pasted, onValueChange = { pasted = it },
                        label = { Text("Their package") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                    )
                    OutlinedButton(onClick = {
                        try {
                            val pkg = FrostFlow.importPackage(pasted, invite!!, myId, passphrase)
                            if (imported.any { it.public.participantId == pkg.public.participantId }) {
                                error = "Already have participant ${pkg.public.participantId}'s package"
                            } else {
                                imported = imported + pkg
                                importedTexts = importedTexts + pasted
                                pasted = ""
                                error = null
                                persist()
                            }
                        } catch (e: FrostFlow.FlowException) { error = e.message }
                    }) { Text("Add package (${imported.size}/${invite!!.participants - 1})") }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Button(
                        onClick = {
                            try {
                                val share = FrostFlow.finishKeygen(state!!, invite!!, imported)
                                onPersist(null)
                                onSaved(
                                    FrostFlow.storeConfig(
                                        share, invite!!, passphrase,
                                        FrostFlow.sharePubsFor(state!!, imported, share),
                                        System.currentTimeMillis(),
                                    ),
                                )
                            } catch (e: Exception) { error = e.message }
                        },
                        enabled = imported.size == invite!!.participants - 1,
                    ) { Text("Finish keygen") }
                    Text(
                        "Progress is saved on this device as you go — if the app closes mid-ceremony, " +
                            "reopen this wizard and resume where you left off.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}


// ==========================================================================
// Signing session
// ==========================================================================

/**
 * Full-screen threshold signing session over a signing request produced by the
 * wallet (see FrostCodec.signRequestFromPsbt). Works as signer and/or
 * coordinator: paste the request, exchange nonces, exchange partials,
 * verify + aggregate.
 */
@Composable
fun FrostSigningScreen(
    p: StudioProject,
    onDone: (String) -> Unit, // final signature text
    onBack: () -> Unit,
) {
    val config = p.frost ?: run { onBack(); return@FrostSigningScreen }

    var phase by remember { mutableStateOf(0) } // 0 request, 1 nonces, 2 partials, 3 result
    var requestText by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<FrostCodec.SignRequest?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var myNonce by remember { mutableStateOf<Frost.Nonce?>(null) }
    var myNonceText by remember { mutableStateOf("") }
    var pasted by remember { mutableStateOf("") }
    var nonces by remember { mutableStateOf(listOf<FrostCodec.NonceMsg>()) }
    var myPartialText by remember { mutableStateOf<String?>(null) }
    var partials by remember { mutableStateOf(listOf<FrostCodec.PartialMsg>()) }
    var resultSig by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf<String?>(null) }
    fun copy(text: String, tag: String) {
        clipboard.setText(AnnotatedString(text))
        copied = tag
    }

    val iAmSigner = request?.signers?.contains(config.participantId) == true

    BackHandler { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Threshold signing", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TextButton(onClick = onBack) { Text("‹ Back") } },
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
            SectionCard("Group '${config.groupName}'", "${config.threshold}-of-${config.participants.size} · we are participant ${config.participantId}") {
                Text(
                    "Group key " + config.groupPubX.take(16) + "…",
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                )
            }

            if (phase == 0) {
                SectionCard("1 · Signing request", "Produced by the wallet that built the transaction.") {
                    OutlinedTextField(
                        value = requestText, onValueChange = { requestText = it },
                        label = { Text("Request") }, modifier = Modifier.fillMaxWidth(), minLines = 3,
                    )
                    OutlinedTextField(
                        value = passphrase, onValueChange = { passphrase = it },
                        label = { Text("Group passphrase") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Button(onClick = {
                        try {
                            val r = FrostFlow.parseRequest(requestText)
                            if (!r.internalKey.equals(config.groupPubX, ignoreCase = true)) {
                                throw FrostFlow.FlowException("This request is for a different group key")
                            }
                            request = r
                            phase = 1
                            error = null
                        } catch (e: FrostFlow.FlowException) { error = e.message }
                    }) { Text("Accept request") }
                }
            }

            if (phase == 1 && request != null) {
                SectionCard("2 · What we're signing") {
                    Text(request!!.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Signers: ${request!!.signers.joinToString(", ")}" +
                            (if (iAmSigner) "" else " (we are NOT in the signing set — coordinator only)"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Taproot key-path spend of " + request!!.tweakedKey.take(16) + "…",
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (iAmSigner) {
                    SectionCard("3 · Our nonce (round 1)", "Fresh random numbers for this one signature.") {
                        if (myNonce == null) {
                            Button(onClick = {
                                val n = com.bitcoinwallet.core.crypto.Frost.newNonce(SecureRandom())
                                myNonce = n
                                myNonceText = FrostCodec.encodeNonce(config.participantId, n)
                            }) { Text("Generate nonce") }
                            Text(
                                "Nonces are never reused — generating twice for the same signature leaks the key.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                myNonceText, fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            OutlinedButton(onClick = { copy(myNonceText, "nonce") }) {
                                Text(if (copied == "nonce") "copied ✓" else "Copy our nonce")
                            }
                        }
                    }
                }
                SectionCard("4 · Collect every signer's nonce (${nonces.size}/${request!!.signers.size})") {
                    nonces.forEach { Text("✓ participant ${it.participant}", style = MaterialTheme.typography.bodyMedium) }
                    OutlinedTextField(
                        value = pasted, onValueChange = { pasted = it },
                        label = { Text("Nonce") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                    )
                    OutlinedButton(onClick = {
                        try {
                            val n = FrostFlow.parseNonce(pasted)
                            if (n.participant !in request!!.signers) {
                                error = "Participant ${n.participant} is not in the signing set"
                            } else if (nonces.any { it.participant == n.participant }) {
                                error = "Already have participant ${n.participant}'s nonce"
                            } else {
                                nonces = nonces + n
                                pasted = ""
                                error = null
                            }
                        } catch (e: FrostFlow.FlowException) { error = e.message }
                    }) { Text("Add nonce") }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Button(
                        onClick = { phase = 2; error = null },
                        enabled = nonces.size == request!!.signers.size &&
                            (!iAmSigner || myNonce != null),
                    ) { Text("Continue to partials") }
                }
            }

            if (phase == 2 && request != null) {
                if (iAmSigner) {
                    SectionCard("5 · Our partial signature (round 2)") {
                        if (myPartialText == null) {
                            OutlinedTextField(
                                value = passphrase, onValueChange = { passphrase = it },
                                label = { Text("Group passphrase") }, singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(onClick = {
                                try {
                                    val share = FrostFlow.loadShare(config, passphrase)
                                    val session = FrostCodec.sessionFromRequest(request!!, nonces)
                                    val z = com.bitcoinwallet.core.crypto.Frost.partialSign(share, myNonce!!, session)
                                    myPartialText = FrostCodec.encodePartial(config.participantId, z)
                                    // include ours in the collection automatically
                                    if (partials.none { it.participant == config.participantId }) {
                                        partials = partials + FrostCodec.PartialMsg(config.participantId, z.toString(16))
                                    }
                                    error = null
                                } catch (e: Exception) { error = e.message }
                            }) { Text("Sign with our share") }
                        } else {
                            Text(
                                myPartialText!!, fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            OutlinedButton(onClick = { copy(myPartialText!!, "partial") }) {
                                Text(if (copied == "partial") "copied ✓" else "Copy our partial")
                            }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                SectionCard("6 · Collect all partials (${partials.size}/${request!!.signers.size})", "Every partial is verified against its signer's public share before it counts.") {
                    partials.forEach { Text("✓ participant ${it.participant}", style = MaterialTheme.typography.bodyMedium) }
                    OutlinedTextField(
                        value = pasted, onValueChange = { pasted = it },
                        label = { Text("Partial signature") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                    )
                    OutlinedButton(onClick = {
                        try {
                            val msg = FrostFlow.parsePartial(pasted)
                            if (msg.participant !in request!!.signers) {
                                error = "Participant ${msg.participant} is not in the signing set"
                            } else if (partials.any { it.participant == msg.participant }) {
                                error = "Already have participant ${msg.participant}'s partial"
                            } else {
                                partials = partials + msg
                                pasted = ""
                                error = null
                            }
                        } catch (e: FrostFlow.FlowException) { error = e.message }
                    }) { Text("Add partial") }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Button(
                        onClick = {
                            try {
                                val sharePubs = config.sharePubs.mapKeys { it.key.toInt() }
                                    .mapValues { com.bitcoinwallet.core.util.Hex.decode(it.value) }
                                val sig = FrostFlow.verifyAndAggregate(request!!, nonces, partials, sharePubs)
                                if (!FrostFlow.signatureValid(request!!, sig)) {
                                    throw FrostFlow.FlowException("Aggregate signature failed verification — a partial is wrong")
                                }
                                resultSig = FrostCodec.encodeSignature(sig, request!!.label)
                                phase = 3
                                error = null
                            } catch (e: Exception) { error = e.message }
                        },
                        enabled = partials.size == request!!.signers.size,
                    ) { Text("Verify & aggregate") }
                }
            }

            if (phase == 3 && resultSig != null) {
                SectionCard("✓ One valid signature", "A normal taproot key-path signature — nothing on-chain reveals the collaboration.") {
                    Text(
                        resultSig!!, fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 5, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    OutlinedButton(onClick = { copy(resultSig!!, "sig") }) {
                        Text(if (copied == "sig") "copied ✓" else "Copy signature")
                    }
                    Button(onClick = { onDone(resultSig!!) }) { Text("Send back to the wallet") }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
