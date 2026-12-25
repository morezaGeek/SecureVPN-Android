package com.vpnapp.vpn.singbox

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Shared by the config generator and route regression tests. Order matters. */
object BypassRouting {

    val CRITICAL_DOMAIN_SUFFIXES: List<String> = listOf(".gov.ir", ".shaparak.ir")

    /** Direct DNS rules for user-defined custom bypass domains and their subdomains. */
    fun customDnsRules(customDomains: List<String>): JSONArray = JSONArray().apply {
        if (customDomains.isEmpty()) return@apply
        val suffixes = customDomains.flatMap { listOf(it, ".$it") }.distinct()
        put(JSONObject().apply {
            put("domain", JSONArray(customDomains))
            put("server", "direct-dns")
        })
        put(JSONObject().apply {
            put("domain_suffix", JSONArray(suffixes))
            put("server", "direct-dns")
        })
    }

    /** Direct route rules for user-defined custom bypass domains. */
    fun customDomainRouteRules(customDomains: List<String>): JSONArray = JSONArray().apply {
        if (customDomains.isEmpty()) return@apply
        val suffixes = customDomains.flatMap { listOf(it, ".$it") }.distinct()
        put(JSONObject().apply {
            put("domain", JSONArray(customDomains))
            put("outbound", "direct")
        })
        put(JSONObject().apply {
            put("domain_suffix", JSONArray(suffixes))
            put("outbound", "direct")
        })
    }

    /** Direct route rules for user-defined custom bypass IPs / CIDRs. */
    fun customIpRouteRules(customIps: List<String>): JSONArray = JSONArray().apply {
        if (customIps.isEmpty()) return@apply
        put(JSONObject().apply {
            put("ip_cidr", JSONArray(customIps))
            put("outbound", "direct")
        })
    }

    /** Local binary `.srs` rule-set definitions for sing-box 1.14 `route.rule_set`, selectively loaded by enabled features. */
    fun precisionRuleSets(
        rulesDir: File,
        includeIran: Boolean = true,
        includeAds: Boolean = false,
        includeMalware: Boolean = false
    ): JSONArray = JSONArray().apply {
        val selected = buildList {
            if (includeIran) addAll(IranRulesManager.IRAN_RULE_SETS)
            if (includeAds) addAll(IranRulesManager.ADS_RULE_SETS)
            if (includeMalware) addAll(IranRulesManager.MALWARE_RULE_SETS)
        }
        for (spec in selected) {
            put(JSONObject().apply {
                put("tag", spec.tag)
                put("type", "local")
                put("format", "binary")
                put("path", File(rulesDir, spec.fileName).absolutePath)
            })
        }
    }

    /**
     * Precision DNS rules for sing-box 1.14:
     * - AdBlock / Malware: `action: "reject"` BEFORE Iran & proxy DNS rules.
     * - Tier 1: Critical domestic portals (gov, bank, payment, bourse, insurance, `.gov.ir`, `.shaparak.ir`)
     *   always resolve via `direct-dns` (real Iran IP, never FakeIP).
     * - Tier 2: Candidate Iran domains (`geosite-category-ir`, which includes `.ir`) use `evaluate`
     *   via `direct-dns` (2s timeout) and only `respond` when the answer IP is a verified public
     *   Iranian/Iran-CDN IP and NOT private or GFW-injected (`10.10.34.x`). Foreign-hosted or
     *   poisoned `.ir` domains fall through cleanly to `proxy-dns` (or `fakeip`).
     */
    fun precisionDnsRules(
        iran: Boolean,
        blockAds: Boolean = false,
        blockMalware: Boolean = false
    ): JSONArray = JSONArray().apply {
        if (blockAds) {
            put(JSONObject().apply {
                put("rule_set", JSONArray(IranRulesManager.ADS_DOMAIN_RULE_TAGS))
                put("action", "reject")
            })
        }
        if (blockMalware) {
            put(JSONObject().apply {
                put("rule_set", JSONArray(IranRulesManager.MALWARE_DOMAIN_RULE_TAGS))
                put("action", "reject")
            })
        }
        if (!iran) return@apply
        // Tier 1: Always-direct critical Iranian services
        put(JSONObject().apply {
            put("rule_set", JSONArray(IranRulesManager.CRITICAL_IRAN_DOMAIN_TAGS))
            put("server", "direct-dns")
        })
        put(JSONObject().apply {
            put("domain_suffix", JSONArray(CRITICAL_DOMAIN_SUFFIXES))
            put("server", "direct-dns")
        })
        // Tier 2: Smart DNS evaluation for `.ir` & Iranian catalog domains
        put(JSONObject().apply {
            put("rule_set", JSONArray().put(IranRulesManager.IRAN_EVAL_DOMAIN_TAG))
            put("action", "evaluate")
            put("server", "direct-dns")
            put("timeout", "2s")
        })
        put(JSONObject().apply {
            put("type", "logical")
            put("mode", "and")
            put("rules", JSONArray().apply {
                // Short-circuit immediately for non-Iran domains before response matching
                put(JSONObject().put("rule_set", JSONArray().put(IranRulesManager.IRAN_EVAL_DOMAIN_TAG)))
                put(JSONObject().put("match_response", true).put("ip_accept_any", true))
                put(JSONObject().put("match_response", true).put("rule_set", JSONArray(IranRulesManager.IRAN_IP_RULE_TAGS)))
                put(JSONObject().put("match_response", true).put("ip_is_private", true).put("invert", true))
                put(JSONObject().put("match_response", true).put("rule_set", JSONArray().put(IranRulesManager.IRAN_INJECTED_IP_TAG)).put("invert", true))
            })
            put("action", "respond")
        })
    }

    /**
     * Precision route rules using binary `.srs` rule-sets.
     * NEVER applies blanket `domain_suffix: [".ir"] -> direct` or `geosite-category-ir -> direct`,
     * so foreign-hosted `.ir` domains stay routed through `proxy`.
     */
    fun precisionRouteRules(
        iran: Boolean,
        lan: Boolean,
        includeFakeIpRule: Boolean = true,
        blockAds: Boolean = false,
        blockMalware: Boolean = false
    ): JSONArray =
        JSONArray().apply {
            if (blockAds) {
                put(JSONObject().apply {
                    put("rule_set", JSONArray(IranRulesManager.ADS_DOMAIN_RULE_TAGS + IranRulesManager.ADS_IP_RULE_TAGS))
                    put("action", "reject")
                })
            }
            if (blockMalware) {
                put(JSONObject().apply {
                    put("rule_set", JSONArray(IranRulesManager.MALWARE_DOMAIN_RULE_TAGS + IranRulesManager.MALWARE_IP_RULE_TAGS))
                    put("action", "reject")
                })
            }
            if (includeFakeIpRule) {
                // FakeIP must never be mistaken for a local/reserved address.
                put(JSONObject().put("ip_cidr", JSONArray().put("198.18.0.0/15")).put("outbound", "proxy"))
            }
            // A private destination always obeys the LAN switch, even on an Iranian domain.
            put(JSONObject().put("ip_is_private", true).put("outbound", if (lan) "direct" else "proxy"))
            if (iran) {
                // Tier 1: Critical domestic portals (gov, bank, payment, bourse, insurance)
                put(JSONObject().put("rule_set", JSONArray(IranRulesManager.CRITICAL_IRAN_DOMAIN_TAGS)).put("outbound", "direct"))
                put(JSONObject().put("domain_suffix", JSONArray(CRITICAL_DOMAIN_SUFFIXES)).put("outbound", "direct"))
                // Tier 3: IP-verified Iranian IPs and domestic CDNs (ArvanCloud, DerakCloud, ParsPack, IranServer)
                put(JSONObject().put("rule_set", JSONArray(IranRulesManager.IRAN_IP_RULE_TAGS)).put("outbound", "direct"))
            }
        }

    /**
     * Fallback static rules used only when `.srs` rule-set assets are unavailable (e.g., pure JVM tests).
     * Still avoids blanket `.ir` direct routing — only critical `.gov.ir`/`.shaparak.ir` + public Iran CIDRs.
     */
    fun rules(iran: Boolean, lan: Boolean, domains: List<String>, cidrs: List<String>): JSONArray =
        JSONArray().apply {
            // FakeIP must never be mistaken for a local/reserved address.
            put(JSONObject().put("ip_cidr", JSONArray().put("198.18.0.0/15")).put("outbound", "proxy"))
            // A private destination always obeys the LAN switch, even on an Iranian domain.
            put(JSONObject().put("ip_is_private", true).put("outbound", if (lan) "direct" else "proxy"))
            if (iran) {
                val safeDomains = (CRITICAL_DOMAIN_SUFFIXES + domains).distinct()
                if (safeDomains.isNotEmpty()) {
                    put(JSONObject().put("domain_suffix", JSONArray(safeDomains)).put("outbound", "direct"))
                }
                val publicCidrs = cidrs.filter(::isPublicIpv4Cidr)
                if (publicCidrs.isNotEmpty()) {
                    put(JSONObject().put("ip_cidr", JSONArray(publicCidrs)).put("outbound", "direct"))
                }
            }
        }

    fun isPublicIpv4Cidr(cidr: String): Boolean {
        val parts = cidr.split('/')
        val prefix = parts.getOrNull(1)?.toIntOrNull() ?: return false
        val octets = parts[0].split('.').map { it.toIntOrNull() ?: return false }
        if (parts.size != 2 || prefix !in 0..32 || octets.size != 4 || octets.any { it !in 0..255 }) return false
        val address = octets.fold(0L) { value, octet -> (value shl 8) or octet.toLong() }
        val mask = (0xffffffffL shl (32 - prefix)) and 0xffffffffL
        val start = address and mask
        val end = start or (0xffffffffL xor mask)
        val reserved = listOf(
            0x00000000L to 0x00ffffffL, 0x0a000000L to 0x0affffffL,
            0x64400000L to 0x647fffffL, 0x7f000000L to 0x7fffffffL,
            0xa9fe0000L to 0xa9feffffL, 0xac100000L to 0xac1fffffL,
            0xc0a80000L to 0xc0a8ffffL, 0xc6120000L to 0xc613ffffL,
            0xe0000000L to 0xffffffffL
        )
        return reserved.none { (low, high) -> start <= high && end >= low }
    }
}
