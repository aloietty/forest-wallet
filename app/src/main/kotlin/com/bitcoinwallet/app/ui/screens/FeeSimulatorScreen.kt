package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.app.ui.components.KeyValueRow
import com.bitcoinwallet.app.ui.components.SectionCard
import com.bitcoinwallet.app.ui.components.SelectableChip
import com.bitcoinwallet.core.wallet.ScriptType
import com.bitcoinwallet.core.wallet.TxSizes

private val INPUT_TYPES = listOf("P2PKH", "P2SH-P2WPKH", "P2WPKH", "P2TR", "Multisig")
private val OUTPUT_TYPES = listOf("P2PKH", "P2SH-P2WPKH", "P2WPKH", "P2TR", "P2WSH")

/** Fee / size estimator that updates as you tweak the transaction shape. */
@Composable
fun FeeSimulatorScreen(onBack: () -> Unit) {
    var inputs by rememberSaveable { mutableStateOf("3") }
    var outputs by rememberSaveable { mutableStateOf("2") }
    var inputType by rememberSaveable { mutableStateOf("P2WPKH") }
    var outputType by rememberSaveable { mutableStateOf("P2WPKH") }
    var m by rememberSaveable { mutableStateOf("2") }
    var n by rememberSaveable { mutableStateOf("3") }
    var opReturnBytes by rememberSaveable { mutableStateOf("0") }
    var feeRate by rememberSaveable { mutableStateOf("10") }

    val inputCount = inputs.toIntOrNull()?.coerceIn(1, 100) ?: 1
    val outputCount = outputs.toIntOrNull()?.coerceIn(1, 50) ?: 1
    val isMultisig = inputType == "Multisig"
    val mVal = m.toIntOrNull()?.coerceIn(1, 16) ?: 2
    val nVal = n.toIntOrNull()?.coerceIn(mVal, 16) ?: 3
    val opBytes = opReturnBytes.toIntOrNull()?.coerceIn(0, 80) ?: 0
    val rate = feeRate.toLongOrNull()?.coerceIn(0, 1000) ?: 1

    // Same size tables the wallet itself uses for fee estimation.
    val inputVb = when (inputType) {
        "P2PKH" -> ScriptType.P2PKH.inputVb()
        "P2SH-P2WPKH" -> ScriptType.P2SH_P2WPKH.inputVb()
        "P2TR" -> ScriptType.P2TR.inputVb()
        "Multisig" -> TxSizes.multisigInputVb(mVal, nVal) // always P2WSH in this wallet
        else -> ScriptType.P2WPKH.inputVb()
    }
    val outVb = when (outputType) {
        "P2PKH" -> TxSizes.legacyOutputVb()
        "P2SH-P2WPKH" -> TxSizes.p2shOutputVb()
        "P2TR" -> TxSizes.p2trOutputVb()
        "P2WSH" -> TxSizes.p2wshOutputVb()
        else -> TxSizes.p2wpkhOutputVb()
    }
    val vsize = TxSizes.TX_OVERHEAD_VB +
        inputCount * inputVb +
        outputCount * outVb +
        if (opBytes > 0) TxSizes.outputVb(2 + opBytes + (if (opBytes > 75) 2 else 1)) else 0L
    val fee = vsize * rate

    val inputTypeLabel = when (inputType) {
        "P2PKH" -> "P2PKH (legacy)"
        "P2SH-P2WPKH" -> "P2SH-P2WPKH (nested SegWit)"
        "P2TR" -> "P2TR (Taproot)"
        "Multisig" -> "$mVal-of-$nVal multisig (P2WSH)"
        else -> "P2WPKH (native SegWit)"
    }
    val outputTypeLabel = when (outputType) {
        "P2PKH" -> "P2PKH (legacy)"
        "P2SH-P2WPKH" -> "P2SH-P2WPKH (nested SegWit)"
        "P2TR" -> "P2TR (Taproot)"
        "P2WSH" -> "P2WSH"
        else -> "P2WPKH (native SegWit)"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Fee simulator", fontWeight = FontWeight.SemiBold) },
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
            SectionCard {
                Text("Transaction shape", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                NumberField("Inputs", inputs, { inputs = it })
                NumberField("Outputs", outputs, { outputs = it })
                Spacer(Modifier.height(8.dp))
                Text(
                    "Input type",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    INPUT_TYPES.chunked(2).forEach { rowTypes ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            rowTypes.forEach { type ->
                                SelectableChip(type, inputType == type, onClick = { inputType = type })
                            }
                        }
                    }
                }
                if (isMultisig) {
                    Spacer(Modifier.height(8.dp))
                    NumberField("m (required)", m, { v -> m = v })
                    NumberField("n (total keys)", n, { v -> n = v })
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Output type",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OUTPUT_TYPES.chunked(2).forEach { rowTypes ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            rowTypes.forEach { type ->
                                SelectableChip(type, outputType == type, onClick = { outputType = type })
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                NumberField("OP_RETURN bytes (0-80)", opReturnBytes, { opReturnBytes = it })
                Spacer(Modifier.height(8.dp))
                NumberField("Fee rate (sat/vB)", feeRate, { feeRate = it })
            }
            Spacer(Modifier.height(12.dp))
            SectionCard {
                Text("Estimate", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                KeyValueRow("Inputs", "$inputCount × $inputTypeLabel")
                KeyValueRow("Outputs", "$outputCount × $outputTypeLabel" + if (opBytes > 0) " + OP_RETURN" else "")
                KeyValueRow("Size per input / output", "$inputVb vB / $outVb vB")
                KeyValueRow("Transaction size", "$vsize vB")
                KeyValueRow("Fee rate", "$rate sat/vB")
                KeyValueRow(
                    "Estimated fee",
                    "${fee} sats (${com.bitcoinwallet.core.util.Units.toBtcString(fee)} BTC)",
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.filter { c -> c.isDigit() }) },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        singleLine = true,
    )
}
