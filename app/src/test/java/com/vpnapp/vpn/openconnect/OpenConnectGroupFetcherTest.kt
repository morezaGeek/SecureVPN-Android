package com.vpnapp.vpn.openconnect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenConnectGroupFetcherTest {

    @Test
    fun parsesAnyConnectXmlGroupListAndEntities() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <config-auth client="vpn" type="auth-request">
              <auth id="main">
                <message>Please enter your username &amp; password.</message>
                <form method="post" action="/auth">
                  <input type="text" name="username" label="Username:" />
                  <input type="password" name="password" label="Password:" />
                  <select name="group_list" label="Group:">
                    <option value="us">USA - Washington / Ashburn (Surfshark)</option>
                    <option value="fr-par" selected="true">France - Paris (NordVPN)</option>
                    <option value="de-fra">Germany &amp; EU</option>
                  </select>
                </form>
              </auth>
            </config-auth>
        """.trimIndent()

        val result = OpenConnectGroupFetcher.parseGroups(xml)
        assertEquals("Please enter your username & password.", result.promptMessage)
        assertEquals(3, result.groups.size)
        assertEquals(OpenConnectAuthGroup("us", "USA - Washington / Ashburn (Surfshark)", false), result.groups[0])
        assertEquals(OpenConnectAuthGroup("fr-par", "France - Paris (NordVPN)", true), result.groups[1])
        assertEquals("Germany & EU", result.groups[2].label)
    }

    @Test
    fun returnsEmptyListWhenFormHasNoGroupSelect() {
        val xml = """<config-auth><auth><form method="post" action="/auth"><input name="username"/></form></auth></config-auth>"""
        val result = OpenConnectGroupFetcher.parseGroups(xml)
        assertTrue(result.groups.isEmpty())
        assertNull(result.promptMessage)
    }

    @Test
    fun buildsProbeUrlWithHostPortAndOptionalPath() {
        assertEquals("https://open.rahanetmci.com:443/", OpenConnectGroupFetcher.buildProbeUrl("open.rahanetmci.com", 443))
        assertEquals("https://vpn.example.com:8443/corp", OpenConnectGroupFetcher.buildProbeUrl("https://vpn.example.com/corp", 8443))
        assertEquals("https://[2001:db8::1]:443/", OpenConnectGroupFetcher.buildProbeUrl("2001:db8::1", 443))
    }
}
