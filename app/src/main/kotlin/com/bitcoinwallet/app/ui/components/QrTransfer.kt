package com.bitcoinwallet.app.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.activity.result.contract.ActivityResultContracts
import com.bitcoinwallet.app.util.QrFrames
import com.bitcoinwallet.core.qr.Bbqr
import com.bitcoinwallet.core.qr.QrIngest
import com.bitcoinwallet.core.qr.Ur
import kotlinx.coroutines.delay
import java.util.Base64

/**
 * QR scanner button (camera). Handles the CAMERA permission and accumulates
 * animated-QR frames in ANY supported format — BBQr (B$…), BC-UR
 * (UR:CRYPTO-PSBT/…), this wallet's own P-frames, or a plain single QR —
 * calling [onResult] once the full payload is ready.
 */
@Composable
fun QrScanButton(
    label: String,
    onResult: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val collector = remember { QrIngest.Collector() }
    var status by remember { mutableStateOf<String?>(null) }

    val scanLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val content = result.data?.getStringExtra("SCAN_RESULT")
        if (result.resultCode == android.app.Activity.RESULT_OK && content != null) {
            when (val r = collector.feed(content)) {
                is QrIngest.Result.Done -> {
                    status = null
                    collector.reset()
                    onResult(r.payload)
                }
                is QrIngest.Result.NeedMore -> status = r.status
                is QrIngest.Result.Invalid -> {
                    status = r.message
                    collector.reset()
                }
            }
        }
    }
    fun launchScan() {
        // Custom scanner: square frame, no laser line.
        scanLauncher.launch(android.content.Intent(context, com.bitcoinwallet.app.ui.SquareScanActivity::class.java))
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> if (granted) launchScan() }

    OutlinedButton(
        onClick = {
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.CAMERA,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (granted) launchScan() else permissionLauncher.launch(android.Manifest.permission.CAMERA)
        },
        modifier = modifier,
    ) {
        Text("⌖", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.width(8.dp))
        if (status != null) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(6.dp))
            Text(status!!, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        } else {
            Text(label)
        }
    }
}

/**
 * Animated-QR export format: this wallet's original text frames, or one of the
 * two interoperable binary formats other wallets speak.
 */
enum class QrExportFormat(val label: String) {
    // The enum name stays BITKEY (and the P<index>/<total> wire format is
    // untouched) so frames made by older installs keep scanning.
    BITKEY("Forest frames"),
    BBQR("BBQr (Sparrow…)"),
    UR("UR (BC-UR)"),
}

/**
 * Animated QR display. Splits large payloads into frames and cycles through
 * them automatically; tap to pause/resume. For PSBTs and transactions the
 * payload text ([data], base64 or hex) is decoded to bytes and re-encoded in
 * the chosen [format] so other wallets can scan it.
 */
@Composable
fun MultiFrameQr(
    data: String,
    size: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    format: QrExportFormat = QrExportFormat.BITKEY,
    payloadIsHex: Boolean = false,
    bbqrFileType: Char = Bbqr.TYPE_PSBT,
    urType: String = Ur.TYPE_CRYPTO_PSBT,
) {
    val frames = remember(data, format, payloadIsHex, bbqrFileType, urType) {
        framesFor(data, format, payloadIsHex, bbqrFileType, urType)
    }
    var index by remember(data, format) { mutableStateOf(0) }
    var paused by remember { mutableStateOf(false) }

    LaunchedEffect(data, format, paused) {
        while (!paused && frames.size > 1) {
            delay(2600)
            index = (index + 1) % frames.size
        }
    }

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        QrCode(
            content = frames[index],
            size = size,
            modifier = if (frames.size > 1) Modifier.clickable { paused = !paused } else Modifier,
        )
        Spacer(Modifier.height(10.dp))
        if (frames.size > 1) {
            Text(
                if (paused) "Frame ${index + 1} / ${frames.size} — tap QR to resume" else "Frame ${index + 1} / ${frames.size} — tap QR to pause",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun framesFor(
    data: String,
    format: QrExportFormat,
    payloadIsHex: Boolean,
    bbqrFileType: Char,
    urType: String,
): List<String> = try {
    when (format) {
        QrExportFormat.BITKEY -> QrFrames.split(data)
        QrExportFormat.BBQR -> Bbqr.split(decodePayloadBytes(data, payloadIsHex), bbqrFileType)
        QrExportFormat.UR -> {
            val bytes = decodePayloadBytes(data, payloadIsHex)
            val encoder = Ur.Encoder(bytes, urType)
            // cycle: the seqLen pure parts plus an equal number of mixed parts
            val count = encoder.seqLen * 2
            (1..count).map { encoder.nextPart() }
        }
    }
} catch (e: Exception) {
    // binary formats need decodable payload bytes; fall back to text frames
    listOf(data)
}

private fun decodePayloadBytes(data: String, isHex: Boolean): ByteArray {
    val cleaned = data.trim().filter { !it.isWhitespace() }
    return if (isHex) com.bitcoinwallet.core.util.Hex.decode(cleaned)
    else Base64.getDecoder().decode(cleaned)
}

/**
 * Format picker shown above QR exports so the receiving wallet can understand
 * the animated QR. "Forest frames" is only readable by this wallet; BBQr and
 * UR are the cross-wallet standards.
 */
@Composable
fun QrFormatPicker(
    current: QrExportFormat,
    onChange: (QrExportFormat) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Two chips per row: three labels ("Forest frames", "BBQr (Sparrow…)",
    // "UR (BC-UR)") do not fit side by side inside a dialog, and the last chip
    // was squeezed to an empty husk on narrow screens.
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        QrExportFormat.entries.chunked(2).forEach { rowEntries ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowEntries.forEach { f ->
                    FilterChip(
                        selected = current == f,
                        onClick = { onChange(f) },
                        label = {
                            Text(
                                f.label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }
    }
}
