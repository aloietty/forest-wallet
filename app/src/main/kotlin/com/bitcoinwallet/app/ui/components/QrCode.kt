package com.bitcoinwallet.app.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * Renders content as an inverted QR code (light modules on a dark canvas),
 * framed with a quiet zone. Bitcoin-lightning style, screen friendly.
 */
@Composable
fun QrCode(content: String, size: Dp, modifier: Modifier = Modifier) {
    val bitmap = remember(content) { encodeQr(content, 512) }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF05070B))
            .padding(12.dp),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "QR code",
                modifier = Modifier.size(size - 24.dp),
                contentScale = ContentScale.Fit,
            )
        }
    }
}

private fun encodeQr(content: String, dimension: Int): Bitmap? = try {
    val matrix = QRCodeWriter().encode(
        content,
        BarcodeFormat.QR_CODE,
        dimension,
        dimension,
        mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.CHARACTER_SET to "UTF-8"),
    )
    val scale = dimension / matrix.width.coerceAtLeast(1)
    val quiet = (matrix.width * 0.08f).toInt().coerceAtLeast(2)
    val total = matrix.width + quiet * 2
    val pixels = IntArray(total * total) { idx ->
        val x = idx % total - quiet
        val y = idx / total - quiet
        val on = x in 0 until matrix.width && y in 0 until matrix.height &&
            matrix.get(x, y)
        if (on) 0xFFE9EDF5.toInt() else 0xFF05070B.toInt()
    }
    Bitmap.createBitmap(pixels, total, total, Bitmap.Config.ARGB_8888).let { bmp ->
        if (scale > 1) Bitmap.createScaledBitmap(bmp, total * scale, total * scale, true) else bmp
    }
} catch (e: Exception) {
    null
}
