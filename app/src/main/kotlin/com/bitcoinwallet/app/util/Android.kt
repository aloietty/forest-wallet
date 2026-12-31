package com.bitcoinwallet.app.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.widget.Toast
import java.util.UUID
import androidx.core.content.ContextCompat

private object SensitiveClipboard {
    @Volatile
    private var ownedLabel: String? = null

    fun remember(label: String) {
        ownedLabel = label
    }

    fun clearIfOwned(context: Context, expectedLabel: String? = ownedLabel) {
        if (expectedLabel == null) return
        val clipboard = ContextCompat.getSystemService(context, ClipboardManager::class.java) ?: return
        if (clipboard.primaryClipDescription?.label?.toString() == expectedLabel) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
        if (ownedLabel == expectedLabel) ownedLabel = null
    }
}

/** Clear a sensitive item copied by this app, but never overwrite a newer clipboard item. */
fun clearSensitiveClipboard(context: Context) {
    SensitiveClipboard.clearIfOwned(context)
}

fun copyToClipboard(context: Context, label: String, text: String, sensitive: Boolean = false) {
    val clipboard = ContextCompat.getSystemService(context, ClipboardManager::class.java) ?: return
    if (sensitive) {
        // A unique description label lets us identify our clip without retaining its secret text.
        val ownedLabel = "Forest Wallet sensitive item ${UUID.randomUUID()}"
        val clip = ClipData.newPlainText(ownedLabel, text)
        // EXTRA_IS_SENSITIVE is available from Android 13 (API 33).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)
        SensitiveClipboard.remember(ownedLabel)
        // Best-effort cleanup after one minute, only if this exact clip is still current.
        Handler(Looper.getMainLooper()).postDelayed({
            SensitiveClipboard.clearIfOwned(context, ownedLabel)
        }, 60_000L)
    } else {
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }
    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
}

fun shareText(context: Context, title: String, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    try {
        context.startActivity(Intent.createChooser(intent, title))
    } catch (e: Exception) {
        Toast.makeText(context, "No app available to share", Toast.LENGTH_SHORT).show()
    }
}

fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
    } catch (e: Exception) {
        Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
    }
}
