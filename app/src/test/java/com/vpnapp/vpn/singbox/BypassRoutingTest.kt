package com.vpnapp.vpn.singbox

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BypassRoutingTest {
    @Test fun allSwitchCombinationsKeepLanIndependent() {
        for (iran in listOf(false, true)) for (lan in listOf(false, true)) {
            val rules = BypassRouting.rules(iran, lan, listOf("example.ir"),
                listOf("5.160.0.0/13", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))
            assertEquals("proxy", rules.getJSONObject(0).getString("outbound"))
            val privateRule = rules.getJSONObject(1)
            assertTrue(privateRule.getBoolean("ip_is_private"))
            assertEquals(if (lan) "direct" else "proxy", privateRule.getString("outbound"))
            assertEquals(if (iran) 4 else 2, rules.length())
            if (iran) {
                val domRule = rules.getJSONObject(2)
                assertEquals("direct", domRule.getString("outbound"))
                val suffixes = (0 until domRule.getJSONArray("domain_suffix").length()).map {
                    domRule.getJSONArray("domain_suffix").getString(it)
                }
                assertFalse("Fallback rules must never apply blanket .ir bypass", "ir" in suffixes || ".ir" in suffixes)
                val cidrs = rules.getJSONObject(3).getJSONArray("ip_cidr")
                assertEquals(1, cidrs.length())
                assertEquals("5.160.0.0/13", cidrs.getString(0))
            }
        }
    }

    @Test fun precisionRouteRulesAvoidBlanketIrAndRespectLanIndependently() {
        for (iran in listOf(false, true)) for (lan in listOf(false, true)) {
            val rules = BypassRouting.precisionRouteRules(iran, lan, includeFakeIpRule = true)
            assertEquals("proxy", rules.getJSONObject(0).getString("outbound"))
            val privateRule = rules.getJSONObject(1)
            assertTrue(privateRule.getBoolean("ip_is_private"))
            assertEquals(if (lan) "direct" else "proxy", privateRule.getString("outbound"))
            assertEquals(if (iran) 5 else 2, rules.length())
            if (iran) {
                val raw = rules.toString()
                assertFalse("geosite-category-ir must never be in direct route rules", raw.contains(IranRulesManager.IRAN_EVAL_DOMAIN_TAG))
                assertTrue(raw.contains("geosite-gov-ir"))
                assertTrue(raw.contains("geosite-bank-ir"))
                assertTrue(raw.contains("geosite-payment-ir"))
                assertTrue(raw.contains(".gov.ir"))
                assertTrue(raw.contains(".shaparak.ir"))
                assertTrue(raw.contains("geoip-ir"))
                assertTrue(raw.contains("geoip-arvancloud"))
                for (i in 0 until rules.length()) {
                    val obj = rules.getJSONObject(i)
                    if (obj.has("domain_suffix")) {
                        val arr = obj.getJSONArray("domain_suffix")
                        for (j in 0 until arr.length()) {
                            val s = arr.getString(j)
                            assertNotEquals("ir", s)
                            assertNotEquals(".ir", s)
                        }
                    }
                }
            }
        }
    }

    @Test fun precisionDnsRulesEvaluateAndVerifyIranResponseIps() {
        assertEquals(0, BypassRouting.precisionDnsRules(false).length())
        val dnsRules = BypassRouting.precisionDnsRules(true)
        assertEquals(4, dnsRules.length())

        // Tier 1 critical portals use direct-dns
        assertEquals("direct-dns", dnsRules.getJSONObject(0).getString("server"))
        assertEquals("direct-dns", dnsRules.getJSONObject(1).getString("server"))

        // Tier 2 evaluate via direct-dns with 2s timeout
        val evalRule = dnsRules.getJSONObject(2)
        assertEquals("evaluate", evalRule.getString("action"))
        assertEquals("direct-dns", evalRule.getString("server"))
        assertEquals("2s", evalRule.getString("timeout"))
        assertEquals(IranRulesManager.IRAN_EVAL_DOMAIN_TAG, evalRule.getJSONArray("rule_set").getString(0))

        // Tier 2 respond logical AND rule short-circuits non-Iran and rejects private/injected IPs
        val respondRule = dnsRules.getJSONObject(3)
        assertEquals("logical", respondRule.getString("type"))
        assertEquals("and", respondRule.getString("mode"))
        assertEquals("respond", respondRule.getString("action"))
        val subRules = respondRule.getJSONArray("rules")
        assertEquals(5, subRules.length())
        assertEquals(IranRulesManager.IRAN_EVAL_DOMAIN_TAG, subRules.getJSONObject(0).getJSONArray("rule_set").getString(0))
        assertTrue(subRules.getJSONObject(1).getBoolean("match_response"))
        assertTrue(subRules.getJSONObject(1).getBoolean("ip_accept_any"))
        assertTrue(subRules.getJSONObject(2).getBoolean("match_response"))
        assertTrue(subRules.getJSONObject(3).getBoolean("ip_is_private"))
        assertTrue(subRules.getJSONObject(3).getBoolean("invert"))
        assertEquals(IranRulesManager.IRAN_INJECTED_IP_TAG, subRules.getJSONObject(4).getJSONArray("rule_set").getString(0))
        assertTrue(subRules.getJSONObject(4).getBoolean("invert"))
    }

    @Test fun precisionRuleSetsEmitsAll12LocalBinaryEntries() {
        val dir = File("fake_rules_dir")
        val sets = BypassRouting.precisionRuleSets(dir)
        assertEquals(12, sets.length())
        for (i in 0 until sets.length()) {
            val item = sets.getJSONObject(i)
            assertEquals("local", item.getString("type"))
            assertEquals("binary", item.getString("format"))
            assertTrue(item.getString("path").endsWith(".srs"))
        }
    }

    @Test fun filtersPrivateOverlapsAndMalformedCidrs() {
        listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10",
            "198.18.0.0/15", "127.0.0.0/8", "169.254.0.0/16", "0.0.0.0/0",
            "192.0.0.0/8", "invalid", "5.1.2.999/24", "5.1.2.3/33").forEach {
            assertFalse(it, BypassRouting.isPublicIpv4Cidr(it))
        }
        listOf("5.160.0.0/13", "172.32.0.0/16", "192.169.0.0/16", "8.8.8.8/32").forEach {
            assertTrue(it, BypassRouting.isPublicIpv4Cidr(it))
        }
    }

    @Test fun iranSwitchDoesNotLeaveRulesBehindWhenTurnedOff() {
        assertEquals(4, BypassRouting.rules(true, false, listOf("example.ir"), listOf("5.160.0.0/13")).length())
        val disabled = BypassRouting.rules(false, false, listOf("example.ir"), listOf("5.160.0.0/13"))
        assertEquals(2, disabled.length())
        assertEquals("proxy", disabled.getJSONObject(1).getString("outbound"))
    }
}
