package com.dextral.fileshare.transfer.protocol

import java.security.SecureRandom

/**
 * Brute-force protection for the short browser PIN.
 *
 * - Per client IP: after [maxFailuresPerIp] wrong PINs the IP is locked for [baseLockMs],
 *   doubling with every further lockout (capped at [maxLockMs]).
 * - Globally: after [maxGlobalFailures] wrong PINs from anyone, PIN login is disabled for the
 *   rest of the session (scanning the QR, which carries the full token, still works).
 */
class PinGate(
    private val pin: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxFailuresPerIp: Int = 5,
    private val baseLockMs: Long = 30_000,
    private val maxLockMs: Long = 15 * 60_000L,
    private val maxGlobalFailures: Int = 30,
) {
    sealed interface Result {
        data object Ok : Result
        data class Wrong(val attemptsLeft: Int) : Result
        data class Locked(val retryAfterMs: Long) : Result
        data object Disabled : Result
    }

    private class IpState(var failures: Int = 0, var lockouts: Int = 0, var lockedUntil: Long = 0)

    private val perIp = HashMap<String, IpState>()
    private var globalFailures = 0

    @Synchronized
    fun attempt(remote: String, provided: String?): Result {
        if (globalFailures >= maxGlobalFailures) return Result.Disabled
        val now = clock()
        val st = perIp.getOrPut(remote) { IpState() }
        if (now < st.lockedUntil) return Result.Locked(st.lockedUntil - now)
        if (Tokens.matches(pin, provided?.trim())) {
            perIp.remove(remote)
            return Result.Ok
        }
        globalFailures++
        st.failures++
        if (globalFailures >= maxGlobalFailures) return Result.Disabled
        if (st.failures >= maxFailuresPerIp) {
            val lock = (baseLockMs shl st.lockouts.coerceAtMost(10)).coerceAtMost(maxLockMs)
            st.lockouts++
            st.failures = 0
            st.lockedUntil = now + lock
            return Result.Locked(lock)
        }
        return Result.Wrong(maxFailuresPerIp - st.failures)
    }

    companion object {
        private val random = SecureRandom()

        /** Random numeric PIN, e.g. "048213". */
        fun generatePin(digits: Int = 6): String = buildString { repeat(digits) { append(random.nextInt(10)) } }
    }
}
