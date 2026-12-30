package com.bitcoinwallet.app.util

import android.content.Context
import android.net.Uri

/** Writes text to a SAF content Uri (from CreateDocument). */
fun writeTextToUri(context: Context, uri: Uri, text: String): Boolean = try {
    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    true
} catch (e: Exception) {
    false
}

/** Reads text from a SAF content Uri (from OpenDocument). */
fun readTextFromUri(context: Context, uri: Uri): String? = try {
    context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
} catch (e: Exception) {
    null
}

/**
 * Reads a .psbt file as text for the PSBT import fields. Binary PSBT files
 * (as saved by Sparrow & co.) are detected by their magic bytes and converted
 * to base64; text files (base64/hex) pass through unchanged.
 */
fun readPsbtTextFromUri(context: Context, uri: Uri): String? = try {
    context.contentResolver.openInputStream(uri)?.use { input ->
        val bytes = input.readBytes()
        val magic = byteArrayOf(0x70, 0x73, 0x62, 0x74, 0xFF.toByte())
        if (bytes.size > 5 && bytes.copyOfRange(0, 5).contentEquals(magic)) {
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        } else {
            bytes.toString(Charsets.UTF_8)
        }
    }
} catch (e: Exception) {
    null
}
