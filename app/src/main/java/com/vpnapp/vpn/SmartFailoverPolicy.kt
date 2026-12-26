package com.vpnapp.vpn

import com.vpnapp.data.TunnelEncryptionPolicy
import com.vpnapp.data.VpnProfile

/**
 * Policy and pure candidate-selection rules for Sticky, Timeout-Driven Smart Auto-Failover.
 *
 * Guarantees:
 * - Never switches away from the user's selected server at connect time or while healthy.
 * - Triggers failover ONLY after [FAILURE_THRESHOLD] consecutive end-to-end probe failures
 *   spanning ~10-13 seconds.
 * - Excludes both the currently failed server and any active Proxy Chaining / Relay entry server.
 */
object SmartFailoverPolicy {
    const val INITIAL_GRACE_MS = 6_000L
    const val POST_SWITCH_GRACE_MS = 10_000L
    const val HEALTHY_INTERVAL_INTERACTIVE_MS = 6_000L
    const val HEALTHY_INTERVAL_IDLE_MS = 30_000L
    const val PROBE_TIMEOUT_MS = 3_500
    const val FAILURE_THRESHOLD = 3
    const val TARGET_FAILURE_STEP_MS = 3_500L
    const val MIN_RETRY_GAP_MS = 1_500L
    const val NO_BACKUP_COOLDOWN_MS = 25_000L
    const val MAX_BACKUP_CANDIDATES = 12

    fun retryDelayMs(probeElapsedMs: Long): Long {
        val remaining = TARGET_FAILURE_STEP_MS - probeElapsedMs.coerceAtLeast(0L)
        return remaining.coerceAtLeast(MIN_RETRY_GAP_MS)
    }

    fun selectBackupCandidates(
        active: VpnProfile,
        savedProfiles: List<VpnProfile>,
        chainProxyProfileId: String
    ): List<VpnProfile> {
        if (!active.protocol.usesV2RaySettings) return emptyList()
        val relayId = chainProxyProfileId.trim()
        val activeSaved = savedProfiles.firstOrNull { it.id == active.id }
        val subId = active.subscriptionId ?: activeSaved?.subscriptionId
        val eligible = savedProfiles.filter { cand ->
            cand.id != active.id &&
                (relayId.isEmpty() || cand.id != relayId) &&
                cand.protocol.usesV2RaySettings &&
                TunnelEncryptionPolicy.blockingReason(cand) == null
        }
        val sameSub = if (!subId.isNullOrBlank()) {
            eligible.filter { it.subscriptionId == subId }
        } else {
            emptyList()
        }
        val pool = if (sameSub.isNotEmpty()) sameSub else eligible
        return pool.take(MAX_BACKUP_CANDIDATES)
    }
}
