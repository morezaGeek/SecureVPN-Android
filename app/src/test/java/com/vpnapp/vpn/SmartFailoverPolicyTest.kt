package com.vpnapp.vpn

import com.vpnapp.data.VpnProfile
import com.vpnapp.data.VpnProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartFailoverPolicyTest {

    private fun vless(id: String, sub: String? = "sub-1") = VpnProfile(
        id = id,
        name = id,
        serverAddress = "192.0.2.10",
        port = 443,
        protocol = VpnProtocol.VLESS,
        v2rayUuid = "00000000-0000-4000-8000-000000000001",
        v2rayTls = "tls",
        v2raySni = "$id.example.com",
        subscriptionId = sub
    )

    @Test
    fun selectsSameSubscriptionBackupsAndExcludesActiveAndRelayEntry() {
        val active = vless("de-1", "sub-1")
        val backup1 = vless("de-2", "sub-1")
        val relay = vless("fr-relay", "sub-1")
        val otherSub = vless("nl-other", "sub-2")
        val openConnect = VpnProfile(
            id = "oc-1",
            name = "oc-1",
            serverAddress = "192.0.2.99",
            protocol = VpnProtocol.OPENCONNECT,
            subscriptionId = "sub-1"
        )

        val candidates = SmartFailoverPolicy.selectBackupCandidates(
            active = active,
            savedProfiles = listOf(active, backup1, relay, otherSub, openConnect),
            chainProxyProfileId = relay.id
        )

        assertEquals(listOf("de-2"), candidates.map { it.id })
        assertFalse(candidates.any { it.id == active.id })
        assertFalse(candidates.any { it.id == relay.id })
    }

    @Test
    fun fallsBackToOtherCompatibleProfilesWhenSubscriptionHasNoOtherServers() {
        val active = vless("de-solo", "sub-solo")
        val backup = vless("nl-1", "sub-other")

        val candidates = SmartFailoverPolicy.selectBackupCandidates(
            active = active,
            savedProfiles = listOf(active, backup),
            chainProxyProfileId = ""
        )

        assertEquals(listOf("nl-1"), candidates.map { it.id })
    }

    @Test
    fun capsCandidatePoolAndGuaranteesMinimumSustainedTimeoutWindow() {
        val active = vless("de-0", "sub-1")
        val many = listOf(active) + (1..20).map { vless("srv-$it", "sub-1") }
        val candidates = SmartFailoverPolicy.selectBackupCandidates(active, many, "")
        assertEquals(SmartFailoverPolicy.MAX_BACKUP_CANDIDATES, candidates.size)

        // Even on instant 0ms RSTs, 3 failures must span >= 7 seconds before switching.
        assertEquals(SmartFailoverPolicy.TARGET_FAILURE_STEP_MS, SmartFailoverPolicy.retryDelayMs(0L))
        // On a full 3.5s timeout, wait at least MIN_RETRY_GAP_MS before re-probing.
        assertEquals(SmartFailoverPolicy.MIN_RETRY_GAP_MS, SmartFailoverPolicy.retryDelayMs(3_500L))
        assertTrue(SmartFailoverPolicy.FAILURE_THRESHOLD >= 3)
    }
}
