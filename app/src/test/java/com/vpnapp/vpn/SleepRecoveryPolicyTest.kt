package com.vpnapp.vpn

import com.vpnapp.data.VpnProfile
import com.vpnapp.data.VpnProtocol
import com.vpnapp.vpn.singbox.SingBoxConfigGenerator
import org.junit.Assert.assertEquals
import org.junit.Test

class SleepRecoveryPolicyTest {

    @Test
    fun briefScreenOffDoesNotTriggerSocketReset() {
        val policy = SleepRecoveryPolicy(staleSleepThresholdMs = 45_000L, recoveryDebounceMs = 10_000L)
        policy.onScreenOff(1_000L)
        assertEquals(SleepRecoveryPolicy.Action.WAKE_ONLY, policy.onScreenWakeOrUnlock(20_000L))
    }

    @Test
    fun prolongedScreenOffTriggersRecoveryOnceWithDebounce() {
        val policy = SleepRecoveryPolicy(staleSleepThresholdMs = 45_000L, recoveryDebounceMs = 10_000L)
        policy.onScreenOff(1_000L)
        // Screen on after 2 minutes triggers immediate recovery
        assertEquals(SleepRecoveryPolicy.Action.RECOVER, policy.onScreenWakeOrUnlock(121_000L))
        // Unlocking 2 seconds later must not trigger a duplicate reset
        assertEquals(SleepRecoveryPolicy.Action.WAKE_ONLY, policy.onScreenWakeOrUnlock(123_000L))
    }

    @Test
    fun dozeEntryPausesAndExitRecoversWithoutDuplicateOnUnlock() {
        val policy = SleepRecoveryPolicy(staleSleepThresholdMs = 45_000L, recoveryDebounceMs = 10_000L)
        policy.onScreenOff(10_000L)
        assertEquals(SleepRecoveryPolicy.Action.PAUSE, policy.onDeviceIdleChanged(true, 15_000L))
        // Exiting Doze recovers immediately
        assertEquals(SleepRecoveryPolicy.Action.RECOVER, policy.onDeviceIdleChanged(false, 200_000L))
        // Subsequent screen-on right after Doze exit is debounced
        assertEquals(SleepRecoveryPolicy.Action.WAKE_ONLY, policy.onScreenWakeOrUnlock(202_000L))
    }

    @Test
    fun screenWakeAfterDozeRecoversEvenBeforeIdleBroadcastArrives() {
        val policy = SleepRecoveryPolicy(staleSleepThresholdMs = 45_000L, recoveryDebounceMs = 10_000L)
        policy.onScreenOff(10_000L)
        assertEquals(SleepRecoveryPolicy.Action.PAUSE, policy.onDeviceIdleChanged(true, 20_000L))
        // User turns on screen after 25s (< 45s threshold) while Doze was entered -> still recovers
        assertEquals(SleepRecoveryPolicy.Action.RECOVER, policy.onScreenWakeOrUnlock(35_000L))
    }

    @Test
    fun v2rayOutboundsIncludeTcpKeepAliveAndGrpcPingTimeouts() {
        val vlessGrpc = VpnProfile(
            id = "test-1",
            name = "VLESS gRPC",
            serverAddress = "1.2.3.4",
            port = 443,
            protocol = VpnProtocol.VLESS,
            v2rayUuid = "00000000-0000-4000-8000-000000000001",
            v2rayNetwork = "grpc",
            v2rayPath = "gun",
            v2raySecurity = "tls",
            v2raySni = "example.com"
        )
        val outbounds = SingBoxConfigGenerator.buildOutbounds(vlessGrpc)
        val proxy = outbounds.getJSONObject(0)
        assertEquals("30s", proxy.getString("tcp_keep_alive"))
        assertEquals("15s", proxy.getString("tcp_keep_alive_interval"))
        val transport = proxy.getJSONObject("transport")
        assertEquals("15s", transport.getString("idle_timeout"))
        assertEquals("10s", transport.getString("ping_timeout"))
    }
}
