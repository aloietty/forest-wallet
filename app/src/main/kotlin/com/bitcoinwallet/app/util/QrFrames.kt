package com.bitcoinwallet.app.util

/**
 * Multi-frame QR transfer for large payloads (e.g. PSBTs).
 *
 * Frame format: `P<index>/<total>:<chunk>` (1-based). A scanner accumulates
 * frames until all `total` pieces are present, then joins them in order.
 * A payload short enough for a single QR is used verbatim.
 */
object QrFrames {
    const val SINGLE_QR_LIMIT = 900
    const val CHUNK_SIZE = 600

    private val FRAME = Regex("^P(\\d+)/(\\d+):(.*)$", RegexOption.DOT_MATCHES_ALL)

    /** Whether [text] is a single, unsplit payload (not a frame). */
    fun isWhole(text: String): Boolean = !text.startsWith("P") || FRAME.find(text) == null

    fun split(data: String): List<String> {
        if (data.length <= SINGLE_QR_LIMIT) return listOf(data)
        val chunks = data.chunked(CHUNK_SIZE)
        return chunks.mapIndexed { i, c -> "P${i + 1}/${chunks.size}:$c" }
    }

    /** Parses one frame; null when [text] is not a frame. */
    fun parseFrame(text: String): Triple<Int, Int, String>? {
        val m = FRAME.find(text.trim()) ?: return null
        val (i, n, data) = m.destructured
        val idx = i.toIntOrNull() ?: return null
        val total = n.toIntOrNull() ?: return null
        if (idx < 1 || total < 1 || idx > total) return null
        return Triple(idx, total, data)
    }

    /** Joins collected frames/texts into the full payload, or null if incomplete. */
    fun tryJoin(parts: List<String>): String? {
        val cleaned = parts.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return null
        if (cleaned.size == 1 && isWhole(cleaned[0])) return cleaned[0]
        val map = HashMap<Int, Pair<Int, String>>()
        var total = -1
        for (p in cleaned) {
            val f = parseFrame(p) ?: return null
            if (f.first == f.second && f.second == 1 && isWhole(p)) return p
            if (total == -1) total = f.second
            if (f.second != total) return null
            map[f.first] = f.second to f.third
        }
        if (total <= 0 || map.size < total) return null
        return (1..total).mapNotNull { map[it]?.second }.joinToString("")
    }
}
