package com.vpnapp.vpn

/**
 * Decides how the VPN core should react to Android screen-off, screen-on, unlock, and Doze
 * transitions so stale carrier/router NAT sockets recover immediately without holding a
 * permanent CPU wake lock or interrupting brief screen toggles.
 */
internal class SleepRecoveryPolicy(
    private val staleSleepThresholdMs: Long = DEFAULT_STALE_SLEEP_THRESHOLD_MS,
    private val recoveryDebounceMs: Long = DEFAULT_RECOVERY_DEBOUNCE_MS
) {
    enum class Action {
        NONE,
        PAUSE,
        WAKE_ONLY,
        RECOVER
    }

    private var screenOffAtElapsedMs: Long? = null
    private var enteredDozeSinceLastRecovery: Boolean = false
    private var lastRecoveryAtElapsedMs: Long = Long.MIN_VALUE

    @Synchronized
    fun onScreenOff(nowElapsedMs: Long) {
        if (screenOffAtElapsedMs == null) {
            screenOffAtElapsedMs = nowElapsedMs
        }
    }

    @Synchronized
    fun onDeviceIdleChanged(isDeviceIdle: Boolean, nowElapsedMs: Long): Action {
        if (isDeviceIdle) {
            enteredDozeSinceLastRecovery = true
            return Action.PAUSE
        }
        val shouldRecover = enteredDozeSinceLastRecovery && canRecoverNow(nowElapsedMs)
        return if (shouldRecover) {
            markRecovered(nowElapsedMs)
            Action.RECOVER
        } else {
            Action.WAKE_ONLY
        }
    }

    @Synchronized
    fun onScreenWakeOrUnlock(nowElapsedMs: Long): Action {
        val sleptMs = screenOffAtElapsedMs?.let { (nowElapsedMs - it).coerceAtLeast(0L) } ?: 0L
        screenOffAtElapsedMs = null
        val staleBySleep = sleptMs >= staleSleepThresholdMs
        return if ((enteredDozeSinceLastRecovery || staleBySleep) && canRecoverNow(nowElapsedMs)) {
            markRecovered(nowElapsedMs)
            Action.RECOVER
        } else {
            Action.WAKE_ONLY
        }
    }

    @Synchronized
    fun reset() {
        screenOffAtElapsedMs = null
        enteredDozeSinceLastRecovery = false
        lastRecoveryAtElapsedMs = Long.MIN_VALUE
    }

    private fun canRecoverNow(nowElapsedMs: Long): Boolean =
        lastRecoveryAtElapsedMs == Long.MIN_VALUE ||
            (nowElapsedMs - lastRecoveryAtElapsedMs) >= recoveryDebounceMs

    private fun markRecovered(nowElapsedMs: Long) {
        enteredDozeSinceLastRecovery = false
        lastRecoveryAtElapsedMs = nowElapsedMs
    }

    companion object {
        const val DEFAULT_STALE_SLEEP_THRESHOLD_MS: Long = 45_000L
        const val DEFAULT_RECOVERY_DEBOUNCE_MS: Long = 10_000L
    }
}
