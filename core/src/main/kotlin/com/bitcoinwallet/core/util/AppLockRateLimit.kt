package com.bitcoinwallet.core.util

/**
 * Local app-lock throttling policy. The caller persists the failure count and
 * lockout deadline; this class stays platform-independent and deterministic.
 *
 * This is defense-in-depth for the app UI, not a replacement for wallet
 * encryption or Android device authentication.
 */
object AppLockRateLimit {
    const val MAX_FAILURES_BEFORE_LOCKOUT = 5
    const val BASE_LOCKOUT_MS = 30_000L
    const val MAX_LOCKOUT_MS = 15 * 60_000L

    fun lockoutDurationMs(failureCount: Int): Long {
        if (failureCount < MAX_FAILURES_BEFORE_LOCKOUT) return 0L
        val exponent = (failureCount - MAX_FAILURES_BEFORE_LOCKOUT).coerceIn(0, 5)
        return (BASE_LOCKOUT_MS shl exponent).coerceAtMost(MAX_LOCKOUT_MS)
    }

    fun remainingMs(nowMs: Long, lockedUntilMs: Long): Long =
        (lockedUntilMs - nowMs).coerceAtLeast(0L)
}
