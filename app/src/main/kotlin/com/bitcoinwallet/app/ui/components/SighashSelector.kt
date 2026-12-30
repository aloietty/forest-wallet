package com.bitcoinwallet.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.core.transaction.Sighash

/** Human-readable name of a sighash type value. */
fun sighashLabel(type: Int): String = when (type) {
    Sighash.SIGHASH_ALL -> "SIGHASH_ALL"
    Sighash.SIGHASH_NONE -> "SIGHASH_NONE"
    Sighash.SIGHASH_SINGLE -> "SIGHASH_SINGLE"
    Sighash.SIGHASH_DEFAULT_TAPROOT -> "DEFAULT (taproot)"
    Sighash.SIGHASH_ALL or Sighash.SIGHASH_ANYONECANPAY -> "ALL | ANYONECANPAY"
    Sighash.SIGHASH_NONE or Sighash.SIGHASH_ANYONECANPAY -> "NONE | ANYONECANPAY"
    Sighash.SIGHASH_SINGLE or Sighash.SIGHASH_ANYONECANPAY -> "SINGLE | ANYONECANPAY"
    else -> "custom 0x%02x".format(type)
}

/**
 * Per-input sighash picker: Auto (the PSBT's own type / ALL), or any of the
 * six standard combinations plus taproot DEFAULT. Used on the send review
 * screen and in Sign PSBT.
 */
@Composable
fun SighashSelector(
    index: Int,
    declared: Int?,
    selected: Int?,
    onSelect: (Int?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    ) {
        Text(
            "#${index + 1}",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        )
        Box {
            OutlinedButton(onClick = { open = true }) {
                Text(
                    selected?.let { sighashLabel(it) }
                        ?: (declared?.let { "PSBT: " + sighashLabel(it) } ?: "Auto (ALL)"),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = { Text("Auto (from PSBT / ALL)") },
                    onClick = {
                        onSelect(null)
                        open = false
                    },
                )
                listOf(
                    Sighash.SIGHASH_ALL,
                    Sighash.SIGHASH_NONE,
                    Sighash.SIGHASH_SINGLE,
                    Sighash.SIGHASH_ALL or Sighash.SIGHASH_ANYONECANPAY,
                    Sighash.SIGHASH_NONE or Sighash.SIGHASH_ANYONECANPAY,
                    Sighash.SIGHASH_SINGLE or Sighash.SIGHASH_ANYONECANPAY,
                    Sighash.SIGHASH_DEFAULT_TAPROOT,
                ).forEach { t ->
                    DropdownMenuItem(
                        text = { Text(sighashLabel(t)) },
                        onClick = {
                            onSelect(t)
                            open = false
                        },
                    )
                }
            }
        }
    }
}
