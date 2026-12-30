package com.bitcoinwallet.app.util

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Bitcoin absolute locktimes come in two flavours: below 500,000,000 they are
 * block heights, at or above it they are Unix timestamps (seconds). These
 * helpers let the UI work in calendar dates and convert for the user.
 */
object Locktime {

    /** The consensus threshold at which a locktime is a timestamp, not a height. */
    const val TIMESTAMP_THRESHOLD = 500_000_000L

    /**
     * Parses a date like "2026/10/03" (also accepts "-" and "." separators) plus
     * an optional time like "13:45" or "13:45:30", interpreted in the device's
     * timezone, into a Bitcoin timestamp locktime. Null when unparseable or the
     * result would fall below the timestamp threshold (before Nov 1985).
     */
    fun parseDateTime(date: String, time: String): Long? {
        val d = date.trim().replace('-', '/').replace('.', '/')
        if (d.isEmpty()) return null
        val dp = d.split('/').map { it.trim() }
        if (dp.size != 3 || dp.any { it.isEmpty() || it.any { c -> !c.isDigit() } }) return null
        val t = time.trim()
        val tp = if (t.isEmpty()) emptyList() else t.split(':').map { it.trim() }
        if (tp.any { it.isEmpty() || it.any { c -> !c.isDigit() } }) return null
        if (tp.size !in 0..3) return null
        return try {
            val ld = LocalDate.of(dp[0].toInt(), dp[1].toInt(), dp[2].toInt())
            val lt = when (tp.size) {
                0 -> LocalTime.MIN
                1 -> LocalTime.of(tp[0].toInt(), 0)
                2 -> LocalTime.of(tp[0].toInt(), tp[1].toInt())
                else -> LocalTime.of(tp[0].toInt(), tp[1].toInt(), tp[2].toInt())
            }
            val epoch = ld.atTime(lt).atZone(ZoneId.systemDefault()).toEpochSecond()
            if (epoch < TIMESTAMP_THRESHOLD) null else epoch
        } catch (e: Exception) {
            null
        }
    }

    /** Splits an existing timestamp locktime back into date / time field strings. */
    fun epochToFields(epoch: Long): Pair<String, String>? {
        if (epoch < TIMESTAMP_THRESHOLD) return null
        return try {
            val zdt = Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault())
            val date = "%04d/%02d/%02d".format(zdt.year, zdt.monthValue, zdt.dayOfMonth)
            val time = "%02d:%02d".format(zdt.hour, zdt.minute)
            date to time
        } catch (e: Exception) {
            null
        }
    }

    /** Human-readable locktime: "None", "block height N" or a full date. */
    fun format(locktime: Long): String = when {
        locktime <= 0L -> "None"
        locktime < TIMESTAMP_THRESHOLD -> "Block height $locktime"
        else -> {
            val zdt = Instant.ofEpochSecond(locktime).atZone(ZoneId.systemDefault())
            "${
                zdt.format(DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm"))
            } (${zdt.zone.id}) — epoch $locktime"
        }
    }
}
