package com.bitcoinwallet.core.util

/** Bitcoin units: sats <-> BTC display strings. */
object Units {
    const val COIN = 100_000_000L
    const val DUST_LIMIT = 546L

    /** Formats sats as a BTC decimal string, trimming trailing zeros (e.g. "0.000482"). */
    fun toBtcString(sats: Long): String {
        val sign = if (sats < 0) "-" else ""
        val abs = kotlin.math.abs(sats)
        val whole = abs / COIN
        val frac = abs % COIN
        val fracStr = frac.toString().padStart(8, '0').trimEnd('0')
        return if (fracStr.isEmpty()) "$sign$whole" else "$sign$whole.$fracStr"
    }

    /** Formats sats with grouping, e.g. "12,345,678 sats". */
    fun toSatsString(sats: Long): String = "%,d".format(sats)

    /** Parses a user-entered BTC amount into sats; null when invalid. */
    fun parseBtcToSats(input: String): Long? {
        val cleaned = input.trim().replace(",", ".")
        if (cleaned.isEmpty()) return null
        val parts = cleaned.split(".")
        if (parts.size > 2) return null
        val whole = parts[0].ifEmpty { "0" }
        val frac = if (parts.size == 2) parts[1] else ""
        if (whole.length > 10) return null
        if (frac.length > 8) return null
        if (!whole.all { it.isDigit() } || !frac.all { it.isDigit() }) return null
        val wholeVal = whole.toLongOrNull() ?: return null
        val fracVal = if (frac.isEmpty()) 0L else frac.padEnd(8, '0').toLongOrNull() ?: return null
        val sats = wholeVal * COIN + fracVal
        return if (sats <= 21_000_000 * COIN) sats else null
    }

    fun fiatString(sats: Long, btcPrice: Double, currency: String): String {
        val value = sats.toDouble() / COIN * btcPrice
        return when {
            value >= 1000 -> "%,.0f %s".format(value, currency)
            value >= 1 -> "%,.2f %s".format(value, currency)
            else -> "%,.4f %s".format(value, currency)
        }
    }
}
