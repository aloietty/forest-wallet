package com.bitcoinwallet.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.MainViewModel
import com.bitcoinwallet.app.ReviewData
import com.bitcoinwallet.app.ui.components.CopyableMono
import com.bitcoinwallet.app.ui.components.ErrorBox
import com.bitcoinwallet.app.ui.components.KeyValueRow
import com.bitcoinwallet.app.ui.components.MultiFrameQr
import com.bitcoinwallet.app.ui.components.QrExportFormat
import com.bitcoinwallet.app.ui.components.QrFormatPicker
import com.bitcoinwallet.app.ui.components.PrimaryBigButton
import com.bitcoinwallet.app.ui.components.QrScanButton
import com.bitcoinwallet.app.ui.components.SighashSelector
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.app.ui.components.Tag
import com.bitcoinwallet.app.util.Locktime
import com.bitcoinwallet.app.util.readPsbtTextFromUri
import com.bitcoinwallet.app.util.readTextFromUri
import com.bitcoinwallet.app.util.writeTextToUri
import com.bitcoinwallet.core.script.Addresses
import com.bitcoinwallet.core.script.TxDcd
import com.bitcoinwallet.core.util.Hex
import com.bitcoinwallet.core.util.Units
import com.bitcoinwallet.core.wallet.Accounts
import com.bitcoinwallet.core.wallet.ModeBRow
import com.bitcoinwallet.core.wallet.MultisigAccount
import com.bitcoinwallet.core.wallet.OutSpec
import com.bitcoinwallet.core.wallet.SingleSigAccount
import com.bitcoinwallet.core.wallet.TxBuilder
import com.bitcoinwallet.core.wallet.TxSizes

/** One row of the ordered output list: payment, OP_RETURN data, or the change marker. */
sealed class OutUi {
    data class Pay(
        val address: String,
        val amountBtc: String,
        /** Specific UTXOs ("txid:vout") assigned to this output: their full value goes here. */
        val utxoIds: List<String> = emptyList(),
    ) : OutUi()
    data class Data(val mode: Int, val text: String) : OutUi() // 0 UTF-8, 1 ASCII, 2 HEX
    data class Change(
        val mode: Int, // 0 wallet, 1 custom address, 2 none (fee)
        val address: String,
        /** UTXOs assigned as the fee source: the fee comes out of these, the rest returns as change. */
        val feeUtxoIds: List<String> = emptyList(),
    ) : OutUi()
}

fun opReturnPayloadOf(mode: Int, text: String): ByteArray? {
    val t = text.trim()
    if (t.isEmpty()) return null
    return runCatching {
        when (mode) {
            0 -> t.toByteArray(Charsets.UTF_8)
            1 -> t.toByteArray(Charsets.US_ASCII)
            else -> Hex.decode(t.replace(Regex("\\s"), ""))
        }
    }.getOrNull()
}

private val OutEntriesSaver = listSaver<List<OutUi>, Any>(
    save = { list -> list.flatMap { e -> when (e) {
        is OutUi.Pay -> listOf("p", e.address, e.amountBtc, e.utxoIds.joinToString(","))
        is OutUi.Data -> listOf("d", e.mode, e.text, "")
        is OutUi.Change -> listOf("c", e.mode, e.address, e.feeUtxoIds.joinToString(","))
    } } },
    restore = { flat ->
        val out = mutableListOf<OutUi>()
        fun ids(s: Any): List<String> = (s as String).split(",").filter { it.isNotBlank() }
        var i = 0
        while (i + 3 < flat.size) {
            when (flat[i]) {
                "p" -> out += OutUi.Pay(flat[i + 1] as String, flat[i + 2] as String, ids(flat[i + 3]))
                "d" -> out += OutUi.Data(flat[i + 1] as Int, flat[i + 2] as String)
                "c" -> out += OutUi.Change(flat[i + 1] as Int, flat[i + 2] as String, ids(flat[i + 3]))
            }
            i += 4
        }
        out
    },
)

/** Send flow v2: multi-output, OP_RETURN, coin control, fees, RBF, locktime, drafts. */
/**
 * The fee rate this transaction will actually pay (fee / vsize) — the number
 * explorers like mempool.space display. When it deviates from the requested
 * rate (dust change folded into the fee, estimate rounding), both are shown.
 */
private fun effectiveRateLabel(review: ReviewData): String {
    val effective = "%.2f".format(review.effectiveRateSatVb)
    val asked = review.feeRateSatVb
    return if (kotlin.math.abs(review.effectiveRateSatVb - asked) > 0.01) {
        "$effective sat/vB effective (asked $asked)"
    } else {
        "$asked sat/vB"
    }
}

@Composable
fun SendScreen(vm: MainViewModel, walletId: String, onDone: () -> Unit, onOpenUtxos: () -> Unit, onOpenSaved: () -> Unit) {
    val wallets by vm.wallets.collectAsState()
    val sendStates by vm.sendStates.collectAsState()
    val fees by vm.fees.collectAsState()
    val utxoStates by vm.utxoStates.collectAsState()
    val selection by vm.pendingUtxoSelection.collectAsState()
    val draft by vm.pendingDraft.collectAsState()
    val addressBook by vm.addressBook.collectAsState()
    val maxSpend by vm.maxSpend.collectAsState()

    val wallet = wallets.firstOrNull { it.id == walletId } ?: return
    val send = sendStates[walletId] ?: MainViewModel.SendState()
    val autoSync by vm.autoSyncOnOpen.collectAsState()
    val utxoSyncing = utxoStates[walletId]?.loading == true

    LaunchedEffect(walletId) {
        vm.loadFees(wallet.network)
        // Automatic mode refreshes the UTXO set when the send page opens (results
        // land live while the user fills the form); manual mode serves the last
        // synced set instantly — the refresh button fetches fresh data on demand.
        if (autoSync) vm.loadUtxos(walletId) else vm.serveUtxosFromCache(walletId)
    }

    // ------------------------- editable form state
    var utxoMode by rememberSaveable { mutableStateOf(false) }
    val sighashChoices = remember { mutableStateMapOf<Int, Int>() }
    var outEntries by rememberSaveable(stateSaver = OutEntriesSaver) {
        mutableStateOf(listOf<OutUi>(OutUi.Pay("", ""), OutUi.Change(0, "")))
    }
    var customFee by rememberSaveable { mutableStateOf("") }
    var customFeeSats by rememberSaveable { mutableStateOf("") }
    var feeChoice by rememberSaveable { mutableStateOf(-2) } // -2 unset, -1 mempool ½h, 0..4 quick rates, 5 custom
    var rbf by rememberSaveable { mutableStateOf(true) }
    var locktimeMode by rememberSaveable { mutableStateOf(0) } // none / height / date-and-time
    var locktimeValue by rememberSaveable { mutableStateOf("") }
    var locktimeDate by rememberSaveable { mutableStateOf("") } // "YYYY/MM/DD" in timestamp mode
    var locktimeTime by rememberSaveable { mutableStateOf("") } // optional "HH:mm"
    var txVersion by rememberSaveable { mutableStateOf(2) } // 1 or 2
    var relLockMode by rememberSaveable { mutableStateOf(0) } // 0 = off, 1 = blocks, 2 = 512-second units
    var relLockValue by rememberSaveable { mutableStateOf("144") }
    var selectedUtxoIds by rememberSaveable { mutableStateOf(listOf<String>()) }
    var saveDialog by rememberSaveable { mutableStateOf(false) }
    var saveName by rememberSaveable { mutableStateOf("") }
    var showPsbtImport by rememberSaveable { mutableStateOf(false) }
    var psbtInput by rememberSaveable { mutableStateOf("") }
    var pickerFor by rememberSaveable { mutableStateOf(-1) }
    /** UTXO picker target: -2 closed, -1 = fee row, >= 0 = output row index. */
    var utxoPickerFor by rememberSaveable { mutableStateOf(-2) }
    // Spending path for taproot tree wallets: -1 = key path, >= 0 = leaf index.
    var spendLeaf by rememberSaveable { mutableStateOf(-1) }
    var preimageText by rememberSaveable { mutableStateOf("") }
    val tapLeaves = remember(wallet.id, wallet.taprootTree) { vm.tapLeaves(walletId) }
    val keyPathSignable = remember(wallet.id) { vm.keyPathSignable(walletId) }

    // Consume coin-control selection coming from the UTXO screen.
    LaunchedEffect(selection[walletId]) {
        selection[walletId]?.let {
            selectedUtxoIds = it
            vm.clearPendingUtxoSelection(walletId)
        }
    }
    // Consume a saved draft.
    LaunchedEffect(draft) {
        val d = draft ?: return@LaunchedEffect
        if (d.walletId == walletId) {
            outEntries = buildList {
                d.outputs.forEach { add(OutUi.Pay(it.address, Units.toBtcString(it.amountSats))) }
                if (!d.opReturnHex.isNullOrBlank()) add(OutUi.Data(2, d.opReturnHex))
                add(OutUi.Change(0, ""))
            }
            feeChoice = 5
            customFee = d.feeRateSatVb.toString()
            rbf = d.rbf
            locktimeMode = when {
                d.locktime >= 500_000_000 -> 2
                d.locktime > 0 -> 1
                else -> 0
            }
            if (locktimeMode == 2) {
                val fields = Locktime.epochToFields(d.locktime)
                locktimeDate = fields?.first ?: ""
                locktimeTime = fields?.second ?: ""
                locktimeValue = ""
            } else {
                locktimeValue = if (d.locktime > 0) d.locktime.toString() else ""
            }
            txVersion = if (d.version == 1L) 1 else 2
            relLockMode = when {
                d.relLockBlocks > 0 -> 1
                d.relLock512s > 0 -> 2
                else -> 0
            }
            if (d.relLockBlocks > 0) relLockValue = d.relLockBlocks.toString()
            if (d.relLock512s > 0) relLockValue = d.relLock512s.toString()
            selectedUtxoIds = d.selectedUtxoIds
            vm.clearPendingDraft()
        }
    }

    val feePresets = fees[wallet.network]
    val quickRates = listOf(1L, 2L, 5L, 10L, 20L)
    val chosenRate: Long? = when (feeChoice) {
        -2, -1 -> feePresets?.halfHour?.takeIf { it > 0 }
        in 0..4 -> quickRates.getOrNull(feeChoice)
        5 -> customFee.toLongOrNull()?.coerceIn(0, 1000)
        6 -> null // absolute-fee mode
        else -> null
    }

    // Keep the max-spendable estimate fresh for the chosen fee rate.
    LaunchedEffect(walletId, chosenRate) { vm.computeMax(walletId, chosenRate ?: 1) }

    // ------------------------- derived output state
    LaunchedEffect(send.phase) {
        if (send.phase == MainViewModel.SendPhase.INPUT) sighashChoices.clear()
    }

    val payRows = outEntries.filterIsInstance<OutUi.Pay>()
    val dataRows = outEntries.filterIsInstance<OutUi.Data>()
    val changeRow = outEntries.filterIsInstance<OutUi.Change>().firstOrNull()

    fun updateEntry(i: Int, e: OutUi) {
        outEntries = outEntries.toMutableList().also { it[i] = e }
    }

    fun moveEntry(i: Int, delta: Int) {
        val j = i + delta
        if (j in outEntries.indices) {
            outEntries = outEntries.toMutableList().also { l -> l.add(j, l.removeAt(i)) }
        }
    }

    /** Switch between the simple send (wallet picks inputs) and per-output UTXO mode. */
    fun setUtxoMode(on: Boolean) {
        if (on == utxoMode) return
        utxoMode = on
        outEntries = outEntries.map { e -> when (e) {
            is OutUi.Pay -> e.copy(utxoIds = emptyList(), amountBtc = "")
            is OutUi.Change -> e.copy(feeUtxoIds = emptyList())
            is OutUi.Data -> e
        } }
        if (on) selectedUtxoIds = emptyList()
    }

    fun payRowOk(r: OutUi.Pay): Boolean {
        val a = r.address.isNotBlank()
        val m = r.amountBtc.isNotBlank()
        if (a != m) return false
        if (!a) return true
        return runCatching { Addresses.parse(r.address.trim(), wallet.network) }.isSuccess &&
            (Units.parseBtcToSats(r.amountBtc) ?: 0L) > 0
    }

    // ------------------------- fee preview
    val utxoList = utxoStates[walletId]?.utxos.orEmpty()
    val frozen = wallet.frozenUtxos.toSet()
    // Input size for THIS wallet's script type (legacy 149 vB, nested 91,
    // native segwit 69, taproot 58, multisig m-of-n) so the preview is honest.
    val previewInputVb = runCatching {
        when (val acc = Accounts.fromWallet(wallet)) {
            is SingleSigAccount -> acc.scriptType.inputVb()
            is MultisigAccount -> TxSizes.multisigInputVb(acc.m, acc.cosignerKeys.size)
            else -> TxSizes.p2wpkhInputVb()
        }
    }.getOrDefault(TxSizes.p2wpkhInputVb())
    // Per-output size from the ACTUAL address type (a legacy recipient costs
    // 34 vB, taproot 43 vB, …) instead of a flat P2WPKH assumption.
    val walletChangeVb = when (val acc = runCatching { Accounts.fromWallet(wallet) }.getOrNull()) {
        is MultisigAccount -> TxSizes.p2wshOutputVb()
        is SingleSigAccount -> when (acc.scriptType) {
            com.bitcoinwallet.core.wallet.ScriptType.P2PKH -> TxSizes.legacyOutputVb()
            com.bitcoinwallet.core.wallet.ScriptType.P2SH_P2WPKH -> TxSizes.p2shOutputVb()
            com.bitcoinwallet.core.wallet.ScriptType.P2TR -> TxSizes.p2trOutputVb()
            else -> TxSizes.p2wpkhOutputVb()
        }
        else -> TxSizes.p2wpkhOutputVb()
    }
    fun addressOutVb(addr: String): Long =
        runCatching { TxSizes.outputVb(Addresses.parse(addr.trim(), wallet.network).scriptPubKey.size) }
            .getOrDefault(TxSizes.p2wpkhOutputVb())
    val outVbTotal = outEntries.sumOf { e ->
        when (e) {
            is OutUi.Pay -> addressOutVb(e.address)
            is OutUi.Change -> when (e.mode) {
                0 -> walletChangeVb
                1 -> if (e.address.isBlank()) walletChangeVb else addressOutVb(e.address)
                else -> 0L
            }
            is OutUi.Data -> 0L // real size added below from the payload
        }
    } + dataRows.sumOf { d ->
        opReturnPayloadOf(d.mode, d.text)
            ?.let { TxSizes.outputVb(2 + it.size + (if (it.size > 75) 2 else 1)) } ?: 0L
    }
    // How many inputs the build would actually spend: the explicit coin-control
    // or per-output assignment when present — otherwise a greedy largest-first
    // accumulation covering the entered amounts plus the fee, mirroring the
    // builder's automatic coin selection. (This used to assume EVERY confirmed
    // UTXO gets spent, showing a wildly oversized size by default.)
    val assignedIds = outEntries.flatMap { e -> when (e) {
        is OutUi.Pay -> e.utxoIds
        is OutUi.Change -> e.feeUtxoIds
        is OutUi.Data -> emptyList()
    } }.distinct()
    val nIn = when {
        selectedUtxoIds.isNotEmpty() -> selectedUtxoIds.size
        assignedIds.isNotEmpty() -> assignedIds.size
        else -> {
            val rate = chosenRate ?: 1L
            val outSumSats = payRows.sumOf { Units.parseBtcToSats(it.amountBtc) ?: 0L }
            val candidates = utxoList
                .filter { it.confirmed && "${it.txid}:${it.vout}" !in frozen }
                .sortedByDescending { it.valueSats }
            var acc = 0L
            var count = 0
            for (u in candidates) {
                count++
                acc += u.valueSats
                val fee = (TxSizes.TX_OVERHEAD_VB + count * previewInputVb + outVbTotal) * rate
                if (acc >= outSumSats + fee) break
            }
            count.coerceAtLeast(1)
        }
    }
    val previewVsize = TxSizes.TX_OVERHEAD_VB + nIn * previewInputVb + outVbTotal

    fun parsedRecipients(): List<Pair<OutUi.Pay, Long>> = payRows.mapNotNull { r ->
        val sats = Units.parseBtcToSats(r.amountBtc)
        if (r.address.isBlank() || sats == null || sats <= 0) null else r to sats
    }

    // Burn send: no payment and no data rows, change disabled — every selected
    // input goes to the fee. Requires an explicit coin-control selection so a
    // whole wallet can never be burned by accident.
    val hasRealPay = payRows.any { it.address.isNotBlank() }
    val hasData = dataRows.any { it.text.isNotBlank() }
    val burnSend = !hasRealPay && !hasData && changeRow?.mode == 2
    val chosenFeeSats: Long? = if (feeChoice == 6) customFeeSats.toLongOrNull() else null

    // Absolute locktime for the build: a block height, or a date/time the user
    // picked converted to a Unix timestamp (≥ 500,000,000 per consensus).
    val locktimeEpoch: Long = when (locktimeMode) {
        1 -> locktimeValue.toLongOrNull() ?: 0L
        2 -> Locktime.parseDateTime(locktimeDate, locktimeTime) ?: 0L
        else -> 0L
    }
    // A chosen date must parse — otherwise building is blocked with a visible hint.
    val locktimeOk = locktimeMode != 2 || Locktime.parseDateTime(locktimeDate, locktimeTime) != null

    // Per-output UTXO mode: at least one row (or the fee row) has UTXOs assigned.
    // Every payment row must be UTXO-backed. The fee is paid either from dedicated
    // fee UTXOs (remainder -> change) or, with change = none, from the leftover.
    val feeBacked = changeRow?.feeUtxoIds?.isNotEmpty() == true
    val modeB = utxoMode && (payRows.any { it.utxoIds.isNotEmpty() } || feeBacked)
    val modeBOk = modeB &&
        payRows.all {
            it.utxoIds.isNotEmpty() && it.address.isNotBlank() &&
                (it.amountBtc.isBlank() || (it.amountBtc.toLongOrNull() ?: 0L) > 0)
        } &&
        (feeBacked || (changeRow?.mode ?: 0) == 2) &&
        (!feeBacked || (changeRow?.mode ?: 0) != 2)

    val canBuild = (chosenRate != null || chosenFeeSats != null) &&
        locktimeOk &&
        dataRows.all { it.text.isBlank() || opReturnPayloadOf(it.mode, it.text) != null } &&
        (
            modeBOk ||
                (!modeB &&
                    payRows.all { payRowOk(it) } &&
                    (
                        hasRealPay ||
                            hasData ||
                            (changeRow?.mode ?: 0) != 2 ||
                            (burnSend && selectedUtxoIds.isNotEmpty())
                        )
                )
            ) &&
        !send.busy

    fun doBuild() {
        val changeAddress = (changeRow as? OutUi.Change)
            ?.takeIf { it.mode == 1 && it.address.isNotBlank() }?.address?.trim()
        val locktime = locktimeEpoch
        if (modeBOk) {
            // Per-output UTXO mode: inputs are exactly the assigned UTXOs (a UTXO
            // may be split across rows — then give rows explicit amounts). Each
            // output gets its UTXOs' full value unless it names an amount; blank
            // ("all") rows get everything left AFTER the fee, so one UTXO can fund
            // both an output and the fee. The fee comes out of the fee-row UTXOs
            // (rest -> change) or, with change = none, from whatever remains.
            val byId = utxoList.associateBy { "${it.txid}:${it.vout}" }
            val inputIds = outEntries.flatMap { e -> when (e) {
                is OutUi.Pay -> e.utxoIds
                is OutUi.Change -> e.feeUtxoIds
                is OutUi.Data -> emptyList()
            } }.distinct()
            val payAmounts = runCatching {
                TxBuilder.resolveModeB(
                    account = Accounts.fromWallet(wallet),
                    network = wallet.network,
                    utxoValueById = byId.mapValues { it.value.valueSats },
                    rows = payRows.map {
                        ModeBRow(it.address.trim(), it.amountBtc.trim().toLongOrNull(), it.utxoIds)
                    },
                    opReturnScripts = dataRows.mapNotNull { opReturnPayloadOf(it.mode, it.text) },
                    feeUtxoIds = changeRow?.feeUtxoIds.orEmpty(),
                    changeNone = (changeRow?.mode ?: 0) == 2,
                    feeRateSatVb = chosenRate ?: 1,
                    feeSats = chosenFeeSats,
                )
            }.getOrElse { err ->
                vm.setSendError(walletId, err.message ?: "Could not resolve the amounts")
                return
            }.iterator()

            val outputs = outEntries.mapNotNull { e -> when (e) {
                is OutUi.Pay -> OutSpec.Payment(e.address.trim(), payAmounts.next())
                is OutUi.Data -> opReturnPayloadOf(e.mode, e.text)?.let { OutSpec.OpReturnData(it) }
                is OutUi.Change -> if (e.mode != 2) OutSpec.Change else null
            } }
            vm.buildTransaction(
                walletId = walletId,
                outputs = outputs,
                changeAddress = changeAddress,
                feeRateSatVb = chosenRate ?: 1,
                feeSats = chosenFeeSats,
                rbf = rbf,
                locktime = locktime,
                selectedUtxoIds = inputIds,
                version = (if (relLockMode != 0) 2 else txVersion).toLong(),
                relativeLocktimeBlocks = if (relLockMode == 1) (relLockValue.toIntOrNull() ?: 0) else 0,
                relativeLocktime512s = if (relLockMode == 2) (relLockValue.toIntOrNull() ?: 0) else 0,
                spendLeafIndex = spendLeaf.takeIf { it >= 0 },
                preimageHex = preimageText.takeIf { it.isNotBlank() },
            )
            return
        }
        val outputs = outEntries.mapNotNull { e -> when (e) {
            is OutUi.Pay -> {
                val sats = Units.parseBtcToSats(e.amountBtc)
                if (e.address.isBlank() || sats == null || sats <= 0) null
                else OutSpec.Payment(e.address.trim(), sats)
            }
            is OutUi.Data -> opReturnPayloadOf(e.mode, e.text)?.let { OutSpec.OpReturnData(it) }
            is OutUi.Change -> if (e.mode != 2) OutSpec.Change else null
        } }
        vm.buildTransaction(
            walletId = walletId,
            outputs = outputs,
            changeAddress = changeAddress,
            feeRateSatVb = chosenRate ?: 1,
            feeSats = chosenFeeSats,
            rbf = rbf,
            locktime = locktime,
            selectedUtxoIds = selectedUtxoIds,
            version = (if (relLockMode != 0) 2 else txVersion).toLong(),
            relativeLocktimeBlocks = if (relLockMode == 1) (relLockValue.toIntOrNull() ?: 0) else 0,
            relativeLocktime512s = if (relLockMode == 2) (relLockValue.toIntOrNull() ?: 0) else 0,
            spendLeafIndex = spendLeaf.takeIf { it >= 0 },
            preimageHex = preimageText.takeIf { it.isNotBlank() },
        )
    }

    fun leave() {
        vm.resetSend(walletId)
        onDone()
    }

    BackHandler(enabled = send.phase != MainViewModel.SendPhase.INPUT) {
        if (send.phase == MainViewModel.SendPhase.SUCCESS) leave() else vm.resetSend(walletId)
    }

    val context = LocalContext.current
    val signedHexHolder = remember { mutableStateOf<String?>(null) }
    val psbtFileSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> if (uri != null) send.psbtBase64?.let { writeTextToUri(context, uri, it) } }
    val psbtFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            readPsbtTextFromUri(context, uri)?.let {
                psbtInput = it
                vm.importSignedPsbt(walletId, it)
            }
        }
    }
    var psbtQrFormat by rememberSaveable { mutableStateOf(QrExportFormat.BITKEY) }
    var showPsbtQr by remember { mutableStateOf(false) }
    var showTxQr by remember { mutableStateOf(false) }
    var txQrFormat by rememberSaveable { mutableStateOf(QrExportFormat.BITKEY) }
    // The signed transaction stays hidden after signing until the user reveals it.
    var showSignedTx by remember(send.phase) { mutableStateOf(false) }
    var askSignPassword by remember { mutableStateOf(false) }
    val txFileSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> if (uri != null) signedHexHolder.value?.let { writeTextToUri(context, uri, it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Send", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = {
                        when (send.phase) {
                            MainViewModel.SendPhase.INPUT, MainViewModel.SendPhase.SUCCESS -> leave()
                            MainViewModel.SendPhase.SIGNED -> vm.resetSend(walletId)
                            else -> vm.resetSend(walletId)
                        }
                    }) {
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
            when (send.phase) {
                MainViewModel.SendPhase.INPUT -> {
                    // A background build is running (e.g. an RBF replacement requested
                    // from a transaction's detail page).
                    if (send.busy) {
                        SectionCard {
                            Text(
                                "Building replacement transaction…",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "You will land on the review screen in a moment.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    send.error?.let {
                        ErrorBox(it)
                        Spacer(Modifier.height(12.dp))
                    }
                    // ============ send method
                    SectionCard {
                        Text("Send method", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "From: " + wallet.name + " · " + (
                                if (wallet.kind == com.bitcoinwallet.core.wallet.WalletKind.MULTISIG) {
                                    "Multisig (P2WSH)"
                                } else {
                                    wallet.scriptType.displayName
                                }
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SelectableChip("Simple", !utxoMode, onClick = { setUtxoMode(false) })
                            SelectableChip("Per-output UTXOs", utxoMode, onClick = { setUtxoMode(true) })
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (!utxoMode) {
                                "Type addresses and amounts — the wallet picks the inputs " +
                                    "automatically. Optional coin control further below."
                            } else {
                                "Assign UTXOs to each output yourself. A UTXO can be split across " +
                                    "outputs, and the fee comes from the fee UTXOs or the leftover."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(12.dp))

                    // ============ outputs (payments, OP_RETURNs, change — any order)
                    outEntries.forEachIndexed { i, e ->
                        SectionCard {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    when (e) {
                                        is OutUi.Pay -> "Output ${i + 1} · payment"
                                        is OutUi.Data -> "Output ${i + 1} · OP_RETURN"
                                        is OutUi.Change -> "Output ${i + 1} · change"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row {
                                    TextButton(onClick = { moveEntry(i, -1) }, enabled = i > 0) { Text("↑") }
                                    TextButton(onClick = { moveEntry(i, 1) }, enabled = i < outEntries.lastIndex) { Text("↓") }
                                    if (e is OutUi.Pay) TextButton(onClick = { pickerFor = i }) { Text("book") }
                                    if (e !is OutUi.Change) {
                                        TextButton(onClick = {
                                            outEntries = outEntries.filterIndexed { j, _ -> j != i }
                                        }) {
                                            Text("✕", color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                            when (e) {
                                is OutUi.Pay -> {
                                    Spacer(Modifier.height(8.dp))
                                    val parsed = if (e.address.isBlank()) null else runCatching {
                                            Addresses.parse(e.address.trim(), wallet.network)
                                        }.getOrNull()
                                    val addressError = if (e.address.isBlank() || parsed != null) null
                                    else "Not a valid ${wallet.network.displayName} address"
                                    OutlinedTextField(
                                        value = e.address,
                                        onValueChange = { new -> updateEntry(i, e.copy(address = new)) },
                                        label = { Text("Bitcoin address") },
                                        isError = addressError != null,
                                        supportingText = {
                                            when {
                                                addressError != null -> Text(addressError)
                                                parsed != null -> Text("Destination type: " + parsed.type.label)
                                                else -> Text("")
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    if (!utxoMode) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            OutlinedTextField(
                                                value = e.amountBtc,
                                                onValueChange = { new -> updateEntry(i, e.copy(amountBtc = new)) },
                                                label = { Text("Amount in BTC") },
                                                supportingText = {
                                                    Text(
                                                        Units.parseBtcToSats(e.amountBtc)?.let { Units.toSatsString(it) + " sats" }
                                                            ?: "e.g. 0.001",
                                                    )
                                                },
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                                modifier = Modifier.weight(1f),
                                                singleLine = true,
                                            )
                                            TextButton(onClick = {
                                                val m = maxSpend[walletId]
                                                    ?: vm.maxSpendableNow(walletId, chosenRate ?: 1)
                                                when {
                                                    m != null && m > 0 -> updateEntry(i, e.copy(amountBtc = Units.toBtcString(m)))
                                                    m != null -> vm.setSendError(
                                                        walletId,
                                                        "Nothing spendable at this fee rate — no confirmed, unfrozen UTXOs?",
                                                    )
                                                    else -> {
                                                        vm.computeMax(walletId, chosenRate ?: 1)
                                                        vm.setSendError(walletId, "Computing max spendable — tap MAX again in a moment")
                                                    }
                                                }
                                            }) { Text("MAX") }
                                        }
                                    } else if (e.utxoIds.isEmpty()) {
                                        Text(
                                            "Assign the UTXOs this output may spend.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        TextButton(onClick = { utxoPickerFor = i }) {
                                            Text("assign UTXOs")
                                        }
                                    } else {
                                        val byId = utxoList.associateBy { "${it.txid}:${it.vout}" }
                                        val assignedSats = e.utxoIds.sumOf { byId[it]?.valueSats ?: 0L }
                                        val shared = e.utxoIds.any { id ->
                                            payRows.any { it !== e && id in it.utxoIds } ||
                                                (changeRow?.feeUtxoIds?.contains(id) == true)
                                        }
                                        Text(
                                            "UTXO-backed: ${e.utxoIds.size} input(s) · " +
                                                Units.toSatsString(assignedSats) + " sats assigned" +
                                                (if (shared) " — shared with another row or the fee, so split it with amounts below"
                                                else " — leave the amount blank to send all of it after the fee"),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.secondary,
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            OutlinedTextField(
                                                value = e.amountBtc,
                                                onValueChange = { new ->
                                                    updateEntry(i, e.copy(amountBtc = new.filter { c -> c.isDigit() }))
                                                },
                                                label = { Text("Amount in sats (blank = all after fee)") },
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                modifier = Modifier.weight(1f),
                                                singleLine = true,
                                            )
                                            TextButton(onClick = {
                                                try {
                                                    val byId2 = utxoList.associateBy { "${it.txid}:${it.vout}" }
                                                    val amounts = TxBuilder.resolveModeB(
                                                        account = Accounts.fromWallet(wallet),
                                                        network = wallet.network,
                                                        utxoValueById = byId2.mapValues { it.value.valueSats },
                                                        rows = payRows.map {
                                                            ModeBRow(it.address.trim(), it.amountBtc.trim().toLongOrNull(), it.utxoIds)
                                                        },
                                                        opReturnScripts = dataRows.mapNotNull { opReturnPayloadOf(it.mode, it.text) },
                                                        feeUtxoIds = changeRow?.feeUtxoIds.orEmpty(),
                                                        changeNone = (changeRow?.mode ?: 0) == 2,
                                                        feeRateSatVb = chosenRate ?: 1,
                                                        feeSats = chosenFeeSats,
                                                    )
                                                    val rowIdx = payRows.indexOf(e)
                                                    if (rowIdx >= 0) updateEntry(i, e.copy(amountBtc = amounts[rowIdx].toString()))
                                                } catch (err: Exception) {
                                                    vm.setSendError(walletId, err.message ?: "Could not compute the amount")
                                                }
                                            }) {
                                                Text("MAX")
                                            }
                                        }
                                        Row {
                                            TextButton(onClick = { utxoPickerFor = i }) { Text("change UTXOs") }
                                            TextButton(onClick = { updateEntry(i, e.copy(utxoIds = emptyList(), amountBtc = "")) }) {
                                                Text("clear")
                                            }
                                        }
                                    }
                                }

                                is OutUi.Data -> {
                                    Spacer(Modifier.height(8.dp))
                                    Row {
                                        SelectableChip("UTF-8", e.mode == 0, onClick = { updateEntry(i, e.copy(mode = 0)) })
                                        Spacer(Modifier.padding(3.dp))
                                        SelectableChip("ASCII", e.mode == 1, onClick = { updateEntry(i, e.copy(mode = 1)) })
                                        Spacer(Modifier.padding(3.dp))
                                        SelectableChip("HEX", e.mode == 2, onClick = { updateEntry(i, e.copy(mode = 2)) })
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedTextField(
                                        value = e.text,
                                        onValueChange = { updateEntry(i, e.copy(text = it)) },
                                        label = { Text(if (e.mode == 2) "hex bytes" else "text to embed") },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    val data = opReturnPayloadOf(e.mode, e.text)
                                    if (data != null) {
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            if (e.mode == 2) {
                                                "Decoded text: " + data.decodeToString(throwOnInvalidSequence = false).take(60)
                                            } else {
                                                "HEX: " + Hex.encode(data).take(72)
                                            },
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            "Size: ${data.size} bytes" +
                                                (chosenRate?.let { " · extra fee ≈ ${TxSizes.outputVb(2 + data.size + (if (data.size > 75) 2 else 1)) * it} sats" } ?: ""),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (data.size > 80) {
                                            Text(
                                                "Data exceeds the 80-byte standardness limit",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    } else if (e.text.isNotBlank() && e.mode == 2) {
                                        Text(
                                            "Not valid hex",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }

                                is OutUi.Change -> {
                                    Spacer(Modifier.height(8.dp))
                                    Row {
                                        SelectableChip("Wallet", e.mode == 0, onClick = { updateEntry(i, e.copy(mode = 0)) })
                                        Spacer(Modifier.padding(3.dp))
                                        SelectableChip("Custom", e.mode == 1, onClick = { updateEntry(i, e.copy(mode = 1)) })
                                        Spacer(Modifier.padding(3.dp))
                                        SelectableChip("None (fee)", e.mode == 2, onClick = { updateEntry(i, e.copy(mode = 2)) })
                                    }
                                    when (e.mode) {
                                        1 -> {
                                            Spacer(Modifier.height(8.dp))
                                            OutlinedTextField(
                                                value = e.address,
                                                onValueChange = { updateEntry(i, e.copy(address = it)) },
                                                label = { Text("Custom change address") },
                                                isError = e.address.isNotBlank() && runCatching {
                                                    Addresses.parse(e.address.trim(), wallet.network)
                                                }.isFailure,
                                                supportingText = {
                                                    val t = if (e.address.isBlank()) null else runCatching {
                                                        Addresses.parse(e.address.trim(), wallet.network)
                                                    }.getOrNull()?.type
                                                    if (t != null) {
                                                        Text("Leftover returns here · type: " + t.label)
                                                    } else {
                                                        Text("Leftover returns here instead of the wallet")
                                                    }
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                                singleLine = true,
                                            )
                                        }
                                        2 -> {
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                "No change output — the leftover input value becomes fee. " +
                                                    "With no payment rows this is a burn transaction: pick " +
                                                    "the UTXOs to burn in coin control.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                        else -> {
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                "Leftover returns to the next change address of this wallet.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (utxoMode && e.mode != 2) {
                                        if (e.feeUtxoIds.isEmpty()) {
                                            TextButton(onClick = { utxoPickerFor = -1 }) {
                                                Text("pick fee UTXOs (fee + change come from them)")
                                            }
                                        } else {
                                            val byId = utxoList.associateBy { "${it.txid}:${it.vout}" }
                                            val feeSats = e.feeUtxoIds.sumOf { byId[it]?.valueSats ?: 0L }
                                            Text(
                                                "Fee source: ${e.feeUtxoIds.size} UTXO(s) · " +
                                                    Units.toSatsString(feeSats) +
                                                    " sats — the fee is taken from these, the rest returns as change",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.secondary,
                                            )
                                            Row {
                                                TextButton(onClick = { utxoPickerFor = -1 }) { Text("change UTXOs") }
                                                TextButton(onClick = { updateEntry(i, e.copy(feeUtxoIds = emptyList())) }) {
                                                    Text("clear")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { outEntries = outEntries + OutUi.Pay("", "") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Payment")
                        }
                        OutlinedButton(
                            onClick = { outEntries = outEntries + OutUi.Data(0, "") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("OP_RETURN")
                        }
                    }
                    Spacer(Modifier.height(12.dp))

                    // ============ fee
                    SectionCard {
                        Text("Fee", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Live estimates from mempool.space, quick rates, a custom sat/vB rate — or an exact total fee in sats.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        if (feePresets != null && feePresets.halfHour != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SelectableChip("fastest · ${feePresets.fastest}", feeChoice == -1, onClick = { feeChoice = -1 })
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "fastest ${feePresets.fastest} · ½h ${feePresets.halfHour} · 1h ${feePresets.hour} · economy ${feePresets.economy} sat/vB",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                "Fee estimates unavailable (offline?) — pick a quick rate or enter a custom value.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            quickRates.forEachIndexed { i, rate ->
                                SelectableChip("$rate", feeChoice == i, onClick = { feeChoice = i; vm.clearMax(walletId) })
                            }
                            SelectableChip("custom", feeChoice == 5, onClick = { feeChoice = 5 })
                            SelectableChip("total sats", feeChoice == 6, onClick = { feeChoice = 6 })
                        }
                        if (feeChoice == 5) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = customFee,
                                onValueChange = { customFee = it.filter { c -> c.isDigit() }; feeChoice = 5 },
                                label = { Text("sat/vB (0 allowed)") },
                                supportingText = { Text("0 = no fee; most nodes won't relay it") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.width(220.dp),
                                singleLine = true,
                            )
                        }
                        if (feeChoice == 6) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = customFeeSats,
                                onValueChange = { customFeeSats = it.filter { c -> c.isDigit() }.take(9) },
                                label = { Text("Total fee (sats)") },
                                supportingText = { Text("e.g. 245 — the exact fee for the whole transaction, any size") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.width(220.dp),
                                singleLine = true,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        chosenRate?.let { rate ->
                            KeyValueRow("Transaction size", "≈ $previewVsize vB")
                            KeyValueRow("Fee rate", "$rate sat/vB")
                            KeyValueRow("Total fee", "≈ ${previewVsize * rate} sats")
                            if (rate > 200) {
                                Spacer(Modifier.height(6.dp))
                                Tag("⚠ fee rate is unusually high", MaterialTheme.colorScheme.error)
                            }
                            if (rate == 0L) {
                                Spacer(Modifier.height(6.dp))
                                Tag("⚠ zero fee: most nodes won't relay this", MaterialTheme.colorScheme.error)
                            }
                        }
                        if (feeChoice == 6 && customFeeSats.toLongOrNull() != null) {
                            val fs = customFeeSats.toLong()
                            KeyValueRow("Transaction size", "≈ $previewVsize vB")
                            KeyValueRow("Total fee", "$fs sats (exact)")
                            KeyValueRow("Effective rate", "≈ ${if (previewVsize > 0) fs / previewVsize else 0} sat/vB")
                        }
                        Spacer(Modifier.height(6.dp))
                        TextButton(onClick = { vm.computeMax(walletId, chosenRate ?: 1) }) { Text("Compute max spendable") }
                        maxSpend[walletId]?.let { m ->
                            Text(
                                "Max spendable ≈ ${Units.toBtcString(m)} BTC",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))

                    // ============ spending path (taproot trees)
                    if (tapLeaves.isNotEmpty()) {
                        SectionCard {
                            Text("Spending path", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "This output has a taproot script tree — spend through the key path or one of its conditions.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = spendLeaf == -1, onClick = { spendLeaf = -1 })
                                Column {
                                    Text("Key path", style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        if (keyPathSignable) {
                                            "One signature (or a FROST aggregate) — leaves nothing else on chain."
                                        } else {
                                            "⚠ Not signable on this device — the internal key is " +
                                                "not here. Pick a condition below, or export the PSBT."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            tapLeaves.forEach { leaf ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = spendLeaf == leaf.index, onClick = { spendLeaf = leaf.index })
                                    Column {
                                        Text(
                                            "🍃 ${leaf.summary}",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        val keyInfo = if (leaf.keysTotal == 0) "no keys needed"
                                        else "${leaf.keysHeld} of ${leaf.keysTotal} keys on this device"
                                        val status = listOfNotNull(
                                            keyInfo,
                                            leaf.lockText,
                                            if (leaf.needsPreimage) "needs the secret preimage" else null,
                                        ).joinToString(" · ")
                                        Text(
                                            status,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            val chosenLeaf = tapLeaves.firstOrNull { it.index == spendLeaf }
                            if (chosenLeaf?.needsPreimage == true) {
                                Spacer(Modifier.height(6.dp))
                                OutlinedTextField(
                                    value = preimageText,
                                    onValueChange = { preimageText = it.trim() },
                                    label = { Text("Secret preimage (hex)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    // ============ options
                    SectionCard {
                        Text("Options", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text("Replace-by-fee (RBF)", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Allows increasing the fee later",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = rbf, onCheckedChange = { rbf = it })
                        }
                        Spacer(Modifier.height(10.dp))
                        Row {
                            SelectableChip("No locktime", locktimeMode == 0, onClick = { locktimeMode = 0 })
                            Spacer(Modifier.padding(3.dp))
                            SelectableChip("Block height", locktimeMode == 1, onClick = { locktimeMode = 1 })
                            Spacer(Modifier.padding(3.dp))
                            SelectableChip("Date & time", locktimeMode == 2, onClick = { locktimeMode = 2 })
                        }
                        if (locktimeMode == 1) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = locktimeValue,
                                onValueChange = { locktimeValue = it.filter { c -> c.isDigit() } },
                                label = { Text("block height (e.g. 900000)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                        } else if (locktimeMode == 2) {
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = locktimeDate,
                                    onValueChange = { locktimeDate = it.filter { c -> c.isDigit() || c == '/' || c == '-' || c == '.' } },
                                    label = { Text("date, e.g. 2026/10/03") },
                                    modifier = Modifier.weight(1.4f),
                                    singleLine = true,
                                )
                                OutlinedTextField(
                                    value = locktimeTime,
                                    onValueChange = { locktimeTime = it.filter { c -> c.isDigit() || c == ':' } },
                                    label = { Text("time (opt.)") },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                )
                            }
                            val parsedTs = Locktime.parseDateTime(locktimeDate, locktimeTime)
                            if (parsedTs != null) {
                                Text(
                                    "Unlockable from ${Locktime.format(parsedTs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text(
                                    "Enter a valid date (YYYY/MM/DD) — it is converted to a Unix timestamp locktime.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Transaction version", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.padding(4.dp))
                            SelectableChip(
                                "1",
                                txVersion == 1 && relLockMode == 0,
                                onClick = { if (relLockMode == 0) txVersion = 1 },
                            )
                            Spacer(Modifier.padding(3.dp))
                            SelectableChip("2 (default)", txVersion == 2 || relLockMode != 0, onClick = { txVersion = 2 })
                        }
                        Text(
                            if (relLockMode != 0) {
                                "Version 2 is forced while a relative timelock is active — BIP-68 requires it."
                            } else {
                                "Version 2 is standard (needed for relative locktimes); pick 1 only for old tooling."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("Relative timelock (BIP-68)", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(6.dp))
                        Row {
                            SelectableChip("Off", relLockMode == 0, onClick = { relLockMode = 0 })
                            Spacer(Modifier.padding(3.dp))
                            SelectableChip("Blocks", relLockMode == 1, onClick = { relLockMode = 1; txVersion = 2 })
                            Spacer(Modifier.padding(3.dp))
                            SelectableChip("512-second units", relLockMode == 2, onClick = { relLockMode = 2; txVersion = 2 })
                        }
                        if (relLockMode != 0) {
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = relLockValue,
                                onValueChange = { relLockValue = it.filter { c -> c.isDigit() }.take(5) },
                                label = { Text(if (relLockMode == 1) "blocks (1-65535, 144 ≈ 1 day)" else "units (1-65535, 70 ≈ 10 hours)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                        }
                        Text(
                            "Delays this whole transaction until N blocks (or N × 512-second intervals) have passed " +
                                "after each spent UTXO was confirmed. Used by vaults and Lightning. These sequence " +
                                "numbers also signal RBF.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        if (!utxoMode) {
                            KeyValueRow("Coin control", if (selectedUtxoIds.isEmpty()) "automatic" else "${selectedUtxoIds.size} selected")
                            Spacer(Modifier.height(6.dp))
                            Row {
                                OutlinedButton(onClick = onOpenUtxos) { Text("Pick UTXOs") }
                                Spacer(Modifier.padding(4.dp))
                                if (selectedUtxoIds.isNotEmpty()) {
                                    OutlinedButton(onClick = { selectedUtxoIds = emptyList() }) { Text("Clear") }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))

                    send.error?.let { ErrorBox(it); Spacer(Modifier.height(12.dp)) }

                    if (modeBOk) {
                        Text(
                            "Per-output mode: a blank amount sends that row's UTXOs minus the fee. The fee " +
                                "comes from the fee UTXOs (their remainder returns as change) or, with " +
                                "change = None, from the leftover.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                        Spacer(Modifier.height(8.dp))
                    } else if (modeB) {
                        Text(
                            "Per-output mode: assign UTXOs to every payment row, then pick fee UTXOs on " +
                                "the change row or set change to None.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (burnSend) {
                        Text(
                            if (selectedUtxoIds.isEmpty()) {
                                "Burn build: with no outputs, every input becomes the fee. " +
                                    "Pick the UTXOs to burn first (Coin control → Pick UTXOs) — this " +
                                    "destroys their value permanently."
                            } else {
                                "Burn build: ${selectedUtxoIds.size} selected input(s) — their full value " +
                                    "becomes the fee. This destroys it permanently."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(8.dp))
                    }

                    PrimaryBigButton(
                        text = when {
                            send.busy -> "Building…"
                            burnSend -> "Review burn transaction"
                            else -> "Review transaction"
                        },
                        enabled = canBuild,
                        onClick = { doBuild() },
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { saveDialog = true }, modifier = Modifier.weight(1f)) {
                            Text("Save draft")
                        }
                        OutlinedButton(onClick = onOpenSaved, modifier = Modifier.weight(1f)) {
                            Text("Saved txs")
                        }
                        OutlinedButton(
                            onClick = { vm.loadUtxos(walletId) },
                            enabled = !utxoSyncing,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (utxoSyncing) "Syncing…" else "↻ Refresh")
                        }
                    }
                }

                MainViewModel.SendPhase.CONFIRM -> {
                    val review = send.review
                    SectionCard {
                        Text("Review transaction", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Check every detail before signing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (review != null) {
                        Spacer(Modifier.height(12.dp))
                        SectionCard {
                            Text(
                                "INPUTS — total ${Units.toBtcString(review.inputs.sumOf { it.valueSats })} BTC · " + (
                                    if (wallet.kind == com.bitcoinwallet.core.wallet.WalletKind.MULTISIG) {
                                        "Multisig (P2WSH)"
                                    } else {
                                        wallet.scriptType.displayName
                                    }
                                    ),
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                            )
                            review.inputs.forEachIndexed { i, inputInfo ->
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "#${i + 1}  ${Units.toBtcString(inputInfo.valueSats)} BTC" +
                                        if (inputInfo.confirmed) "" else "  ·  ⚡ unconfirmed",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "${inputInfo.address}\n${inputInfo.txid.take(24)}…:${inputInfo.vout}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        SectionCard {
                            Text("OUTPUTS", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            review.outputs.forEach { o ->
                                Spacer(Modifier.height(6.dp))
                                Row {
                                    Text(
                                        "${Units.toBtcString(o.valueSats)} BTC",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    if (o.isChange) Tag("change", MaterialTheme.colorScheme.primary)
                                    val outType = o.address?.let { a ->
                                        runCatching { Addresses.parse(a, wallet.network).type }.getOrNull()
                                    }
                                    if (outType != null) Tag(outType.short, MaterialTheme.colorScheme.outline)
                                    if (o.opReturn != null) Tag("OP_RETURN", MaterialTheme.colorScheme.tertiary)
                                }
                                Text(
                                    o.opReturn?.let { it.utf8 ?: it.hex } ?: o.address ?: "",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        SectionCard {
                            KeyValueRow("Payment total", "${Units.toBtcString(review.amountSats)} BTC")
                            KeyValueRow("Fee", "${Units.toBtcString(review.feeSats)} BTC (${Units.toSatsString(review.feeSats)} sats)")
                            KeyValueRow("Fee rate", effectiveRateLabel(review))
                            KeyValueRow("Size", "${review.vsize} vB")
                            KeyValueRow("RBF", if (review.rbf) "Enabled" else "Disabled", valueMono = false)
                            KeyValueRow("Locktime", Locktime.format(review.locktime), valueMono = false)
                            KeyValueRow("Version", "${review.version}", valueMono = false)
                            review.relativeLocktime?.let { KeyValueRow("Relative locktime", it, valueMono = false) }
                            KeyValueRow("Version", "${review.version}", valueMono = false)
                            review.relativeLocktime?.let { KeyValueRow("Relative locktime", it, valueMono = false) }
                            KeyValueRow("OP_RETURN", if (review.outputs.any { it.opReturn != null }) "present" else "None", valueMono = false)
                        }
                        if (review.warnings.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            review.warnings.forEach { w ->
                                Tag("⚠ $w", MaterialTheme.colorScheme.error)
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        SectionCard {
                            Text(
                                "Sighash types",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Optional. How much of the transaction each signature commits to. " +
                                    "Leave on Auto for SIGHASH_ALL (taproot: DEFAULT).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(6.dp))
                            review.inputs.forEachIndexed { i, _ ->
                                SighashSelector(
                                    index = i,
                                    declared = null,
                                    selected = sighashChoices[i],
                                    onSelect = { choice ->
                                        if (choice == null) sighashChoices.remove(i) else sighashChoices[i] = choice
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    send.error?.let { ErrorBox(it); Spacer(Modifier.height(12.dp)) }
                    if (vm.canSignNow(wallet) || (wallet.encrypted && !vm.isUnlocked(wallet.id))) {
                        Button(
                            onClick = {
                                if (vm.walletNeedsPassword(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.SIGN_TRANSACTION)) {
                                    askSignPassword = true
                                } else {
                                    vm.signPendingPsbt(walletId, sighashChoices.toMap())
                                }
                            },
                            enabled = !send.busy,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.secondary,
                                contentColor = MaterialTheme.colorScheme.onSecondary,
                            ),
                        ) {
                            if (send.busy) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("Signing…")
                            } else {
                                Text("Sign transaction", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        Button(
                            onClick = { vm.exportUnsignedPsbt(walletId, sighashChoices.toMap()) },
                            enabled = !send.busy,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.secondary,
                                contentColor = MaterialTheme.colorScheme.onSecondary,
                            ),
                        ) {
                            Text("Export unsigned PSBT", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { vm.resetSend(walletId) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Reject / edit", color = MaterialTheme.colorScheme.error)
                    }
                }

                MainViewModel.SendPhase.SIGNED -> {
                    send.txHex?.let { signedHexHolder.value = it }
                    SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "✓ Signed",
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                fontWeight = FontWeight.Bold,
                            )
                            Tag("NOT broadcast", MaterialTheme.colorScheme.tertiary)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "The transaction is signed but has not been sent to the network. " +
                                "You can export it now and broadcast it later from any device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        send.txid?.let {
                            Text("txid", style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.height(4.dp))
                            CopyableMono(text = it, label = "txid")
                        }
                        Spacer(Modifier.height(8.dp))
                        if (showSignedTx) {
                            Text("Raw transaction (hex)", style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.height(4.dp))
                            send.txHex?.let { CopyableMono(text = it, label = "raw transaction", maxLines = 5) }
                            Spacer(Modifier.height(8.dp))
                            if (showTxQr) {
                                QrFormatPicker(current = txQrFormat, onChange = { txQrFormat = it })
                                Spacer(Modifier.height(8.dp))
                                MultiFrameQr(
                                    data = send.txHex ?: "",
                                    size = 240.dp,
                                    format = txQrFormat,
                                    payloadIsHex = true,
                                    bbqrFileType = 'T',
                                    urType = "bytes",
                                )
                                Spacer(Modifier.height(10.dp))
                            }
                            OutlinedButton(onClick = { showTxQr = !showTxQr }, modifier = Modifier.fillMaxWidth()) {
                                Text(if (showTxQr) "Hide QR code" else "Show QR code")
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    send.txHex?.let {
                                        com.bitcoinwallet.app.util.copyToClipboard(context, "raw transaction", it)
                                    }
                                }) { Text("Copy hex") }
                                OutlinedButton(onClick = { txFileSaver.launch("transaction-${send.txid?.take(8) ?: "signed"}.tx") }) {
                                    Text("Save file")
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(onClick = { showSignedTx = false }, modifier = Modifier.fillMaxWidth()) {
                                Text("Hide signed transaction")
                            }
                        } else {
                            OutlinedButton(onClick = { showSignedTx = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Show signed transaction")
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "The signed transaction is hidden. Tap \"Show signed transaction\" to reveal, copy or export it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    send.review?.let { review ->
                        SectionCard {
                            KeyValueRow("Payment", "${Units.toBtcString(review.amountSats)} BTC")
                            KeyValueRow("Fee", "${Units.toBtcString(review.feeSats)} BTC")
                            KeyValueRow("Fee rate", effectiveRateLabel(review))
                            KeyValueRow("RBF", if (review.rbf) "Enabled" else "Disabled", valueMono = false)
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    send.error?.let { ErrorBox(it); Spacer(Modifier.height(12.dp)) }
                    Button(
                        onClick = { vm.broadcastDraft(walletId) },
                        enabled = !send.broadcasting,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary,
                        ),
                    ) {
                        if (send.broadcasting) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("Broadcasting…")
                        } else {
                            Text("Broadcast now", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(onClick = { vm.resetSend(walletId) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Discard", color = MaterialTheme.colorScheme.error)
                    }
                }

                MainViewModel.SendPhase.PSBT -> {
                    val review = send.review
                    SectionCard {
                        Text("Collect signatures", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (wallet.kind == com.bitcoinwallet.core.wallet.WalletKind.WATCH_ONLY)
                                "This is a watch-only wallet: export the PSBT, sign it with your offline signer, then import the signed PSBT back here."
                            else "This transaction needs more signatures. Export the PSBT to each remaining signer, then import the signed PSBT back here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Tag("signatures ${send.sigsHave} / ${send.sigsNeed}", MaterialTheme.colorScheme.primary)
                    }
                    if (review != null) {
                        Spacer(Modifier.height(12.dp))
                        SectionCard {
                            KeyValueRow("Payment", "${Units.toBtcString(review.amountSats)} BTC")
                            KeyValueRow("Fee", "${Units.toBtcString(review.feeSats)} BTC")
                            KeyValueRow("Fee rate", effectiveRateLabel(review))
                            KeyValueRow("Size", "≈ ${review.vsize} vB")
                            KeyValueRow("RBF", if (review.rbf) "Enabled" else "Disabled", valueMono = false)
                            KeyValueRow("Locktime", Locktime.format(review.locktime), valueMono = false)
                            review.outputs.forEach { o ->
                                if (!o.isChange && o.opReturn == null) {
                                    KeyValueRow("To", o.address ?: "?")
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    SectionCard {
                        Text("Export PSBT", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Forest frames scan on this wallet; BBQr and UR scan on other wallets.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        if (showPsbtQr) {
                            QrFormatPicker(current = psbtQrFormat, onChange = { psbtQrFormat = it })
                            Spacer(Modifier.height(8.dp))
                            MultiFrameQr(
                                data = send.psbtBase64 ?: "",
                                size = 240.dp,
                                format = psbtQrFormat,
                                bbqrFileType = 'P',
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        OutlinedButton(onClick = { showPsbtQr = !showPsbtQr }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (showPsbtQr) "Hide QR code" else "Show QR code")
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                send.psbtBase64?.let {
                                    com.bitcoinwallet.app.util.copyToClipboard(context, "PSBT", it)
                                }
                            }) { Text("Copy") }
                            OutlinedButton(onClick = { psbtFileSaver.launch("transaction.psbt") }) {
                                Text("Save file")
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    SectionCard {
                        Text("Import signed PSBT", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            QrScanButton("Scan", onResult = { vm.importSignedPsbt(walletId, it) })
                            OutlinedButton(onClick = { psbtFilePicker.launch(arrayOf("*/*")) }) {
                                Text("Open file")
                            }
                            OutlinedButton(onClick = { showPsbtImport = true }) {
                                Text("Paste")
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    send.error?.let { ErrorBox(it); Spacer(Modifier.height(12.dp)) }
                    OutlinedButton(onClick = { vm.resetSend(walletId) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Cancel send", color = MaterialTheme.colorScheme.error)
                    }
                }

                MainViewModel.SendPhase.SUCCESS -> {
                    SectionCard {
                        Text(
                            "✓ Sent",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Your transaction was broadcast. It usually appears in the history within a minute.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("Transaction ID", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        CopyableMono(send.txid ?: "", label = "txid")
                    }
                    Spacer(Modifier.height(16.dp))
                    PrimaryBigButton(text = "Done", onClick = { leave() })
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    // ------------------------- dialogs

    if (askSignPassword) {
        com.bitcoinwallet.app.ui.components.PasswordDialog(
            title = "Password required",
            supportingText = if (wallet.encrypted && !vm.isUnlocked(wallet.id)) {
                "This wallet is encrypted — enter its password to unlock signing for this session."
            } else {
                "Signing transactions is protected by this wallet's password."
            },
            verify = { pw ->
                (vm.authorize(wallet, com.bitcoinwallet.core.wallet.ProtectedAction.SIGN_TRANSACTION, pw) == null)
                    .also { ok -> if (ok) vm.signPendingPsbt(walletId, sighashChoices.toMap()) }
            },
            onDismiss = { askSignPassword = false },
        )
    }
    if (saveDialog) {
        AlertDialog(
            onDismissRequest = { saveDialog = false },
            title = { Text("Save transaction draft") },
            text = {
                Column {
                    Text("Save the outputs, fee rate and options to finish later.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = saveName,
                        onValueChange = { saveName = it },
                        label = { Text("Name (e.g. Cold Storage Transfer)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.saveTransaction(
                        walletId = walletId,
                        name = saveName,
                        outputs = parsedRecipients().map { (r, sats) -> com.bitcoinwallet.app.SavedOutput(r.address.trim(), sats) },
                        opReturnHex = dataRows.firstNotNullOfOrNull { opReturnPayloadOf(it.mode, it.text) }
                            ?.let { Hex.encode(it) },
                        feeRateSatVb = chosenRate ?: 5,
                        rbf = rbf,
                        locktime = locktimeEpoch,
                        version = (if (relLockMode != 0) 2 else txVersion).toLong(),
                        relLockBlocks = if (relLockMode == 1) (relLockValue.toIntOrNull() ?: 0) else 0,
                        relLock512s = if (relLockMode == 2) (relLockValue.toIntOrNull() ?: 0) else 0,
                        selectedUtxoIds = selectedUtxoIds,
                    )
                    saveDialog = false
                    saveName = ""
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { saveDialog = false }) { Text("Cancel") } },
        )
    }

    if (showPsbtImport) {
        AlertDialog(
            onDismissRequest = { showPsbtImport = false },
            title = { Text("Paste signed PSBT") },
            text = {
                Column {
                    OutlinedTextField(
                        value = psbtInput,
                        onValueChange = { psbtInput = it },
                        modifier = Modifier.fillMaxWidth().height(140.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPsbtImport = false
                        vm.importSignedPsbt(walletId, psbtInput)
                        psbtInput = ""
                    },
                    enabled = psbtInput.isNotBlank(),
                ) { Text("Merge") }
            },
            dismissButton = { TextButton(onClick = { showPsbtImport = false }) { Text("Cancel") } },
        )
    }

    if (pickerFor >= 0) {
        val matching = addressBook.filter { it.networkName == wallet.network.displayName }
        AlertDialog(
            onDismissRequest = { pickerFor = -1 },
            title = { Text("Choose saved address") },
            text = {
                Column {
                    if (matching.isEmpty()) {
                        Text("The address book is empty for this network.")
                    } else {
                        matching.forEach { entry ->
                            TextButton(onClick = {
                                outEntries = outEntries.toMutableList().also {
                                    val target = it.getOrNull(pickerFor)
                                    if (target is OutUi.Pay) it[pickerFor] = target.copy(address = entry.address)
                                }
                                pickerFor = -1
                            }) {
                                Column {
                                    Text(entry.label.ifBlank { "Untitled" }, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        entry.address,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickerFor = -1 }) { Text("Close") } },
        )
    }

    // Per-output / fee UTXO picker.
    if (utxoPickerFor >= -1) {
        val targetIsFee = utxoPickerFor == -1
        val targetPay = if (!targetIsFee) outEntries.getOrNull(utxoPickerFor) as? OutUi.Pay else null
        val targetChange = if (targetIsFee) changeRow else null
        if (targetPay != null || targetChange != null) {
            val currentIds = targetPay?.utxoIds ?: targetChange?.feeUtxoIds ?: emptyList()
            val takenIds = buildSet {
                outEntries.forEachIndexed { j, ent -> when (ent) {
                    is OutUi.Pay -> if (j != utxoPickerFor) addAll(ent.utxoIds)
                    is OutUi.Change -> if (!targetIsFee) addAll(ent.feeUtxoIds)
                    else -> {}
                } }
            }
            // NOTE: a UTXO may be shared between rows on purpose (splitting one
            // coin across several outputs) — takenIds is a hint, not a lock.
            fun toggle(id: String) {
                val next = if (id in currentIds) currentIds - id else currentIds + id
                if (targetIsFee) {
                    val ci = outEntries.indexOfFirst { it is OutUi.Change }
                    if (ci >= 0) updateEntry(ci, (outEntries[ci] as OutUi.Change).copy(feeUtxoIds = next))
                } else {
                    updateEntry(utxoPickerFor, targetPay!!.copy(utxoIds = next))
                }
            }
            AlertDialog(
                onDismissRequest = { utxoPickerFor = -2 },
                title = {
                    Text(
                        if (targetIsFee) "Fee UTXOs" else "UTXOs for output ${utxoPickerFor + 1}",
                    )
                },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            if (targetIsFee) {
                                "The fee comes out of these UTXOs; whatever remains returns as change."
                            } else {
                                "The full value of the selected UTXOs goes to this output's address."
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        if (utxoList.isEmpty()) {
                            Text("No UTXOs yet (or still loading — try refreshing).")
                        }
                        utxoList.forEach { u ->
                            val id = "${u.txid}:${u.vout}"
                            val disabled = u.frozen
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = id in currentIds,
                                    enabled = disabled.not(),
                                    onCheckedChange = { toggle(id) },
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        Units.toSatsString(u.valueSats) + " sats" +
                                            (if (u.frozen) " · frozen" else "") +
                                            (if (id in takenIds) " · also in another row" else "") +
                                            (if (!u.confirmed) " · unconfirmed" else ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (disabled) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    )
                                    Text(
                                        u.address,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { utxoPickerFor = -2 }) { Text("Done") }
                },
            )
        }
    }
}

