package com.bitcoinwallet.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitcoinwallet.core.NetworkType

/** A chip with clear selected/unselected visuals. */
@Composable
fun SelectableChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(10.dp),
        color = if (selected) colors.primary.copy(alpha = 0.18f) else colors.surfaceVariant,
        contentColor = if (selected) colors.primary else colors.onSurfaceVariant,
        border = if (selected) {
            BorderStroke(1.dp, colors.primary)
        } else {
            BorderStroke(1.dp, colors.outlineVariant)
        },
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

/** Row of selectable network chips. */
@Composable
fun NetworkPicker(
    selected: NetworkType,
    onSelect: (NetworkType) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (net in listOf(NetworkType.MAINNET, NetworkType.TESTNET3, NetworkType.TESTNET4)) {
            SelectableChip(
                text = net.displayName,
                selected = selected == net,
                onClick = { onSelect(net) },
            )
        }
    }
}
