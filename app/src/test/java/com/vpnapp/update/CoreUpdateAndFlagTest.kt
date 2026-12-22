package com.vpnapp.update

import com.vpnapp.ui.components.CountryFlagParser
import org.junit.Assert.*
import org.junit.Test

class CoreUpdateAndFlagTest {

    @Test
    fun comparesSingBoxLxAndXrayCalVerAccurately() {
        assertTrue(CoreUpdateChecker.compareCoreVersions("1.14.9-lx.55", "1.14.10-lx.60") < 0)
        assertTrue(CoreUpdateChecker.compareCoreVersions("1.14.10-lx.60", "1.14.10-lx.100") < 0)
        assertEquals(0, CoreUpdateChecker.compareCoreVersions("v1.14.10-lx.60", "1.14.10-lx.60"))
        assertTrue(CoreUpdateChecker.compareCoreVersions("26.11.9", "26.12.22") < 0)
        assertTrue(CoreUpdateChecker.compareCoreVersions("26.12.22", "26.12.9") > 0)
        assertTrue(CoreUpdateChecker.isNewerVersion("1.14.9-lx.55", "1.14.10-lx.60"))
        assertFalse(CoreUpdateChecker.isNewerVersion("1.14.10-lx.60", "1.14.10-lx.60"))
        assertTrue(CoreUpdateChecker.isNewerVersion("26.11.9", "26.12.22"))
        assertFalse(CoreUpdateChecker.isNewerVersion("26.12.22", "26.11.9"))
    }

    @Test
    fun selectsFirstNonPrereleaseStableTag() {
        val json = """
            [
              {"tag_name": "v1.14.11-beta.1", "draft": false, "prerelease": true, "html_url": "https://example.com/beta"},
              {"tag_name": "v1.14.11-rc1", "draft": false, "prerelease": false, "html_url": "https://example.com/rc"},
              {"tag_name": "v1.14.10-lx.60", "draft": false, "prerelease": false, "html_url": "https://example.com/60"}
            ]
        """.trimIndent()
        val selected = CoreUpdateChecker.selectLatestStableRelease(json)
        assertEquals("1.14.10-lx.60" to "https://example.com/60", selected)
    }

    @Test
    fun parsesCountryCodesAndStripsRedundantFlagEmojis() {
        assertEquals("DE", CountryFlagParser.detectCountryCode("\uD83C\uDDE9\uD83C\uDDEA DE2"))
        assertEquals("DE", CountryFlagParser.detectCountryCode("DE2"))
        assertEquals("FR", CountryFlagParser.detectCountryCode("FR2"))
        assertEquals("NL", CountryFlagParser.detectCountryCode("NL2"))
        assertEquals("DE", CountryFlagParser.detectCountryCode("Frankfurt am Main, Hesse, DE | MohammadReza"))
        assertEquals("GB", CountryFlagParser.detectCountryCode("United-Kingdom"))
        assertEquals("GB", CountryFlagParser.detectCountryCode("\uD83C\uDDEC\uD83C\uDDE7 UK-1"))
        assertEquals("DE", CountryFlagParser.detectCountryCode("سرور آلمان"))
        assertEquals("NL", CountryFlagParser.detectCountryCode("custom-node", serverAddress = "nl.rahanetmci.com"))
        assertEquals("", CountryFlagParser.detectCountryCode("gozar-1", serverAddress = "example.com"))
        assertEquals("DE2", CountryFlagParser.stripFlagEmojis("\uD83C\uDDE9\uD83C\uDDEA DE2"))
        assertEquals("France • My connected profile", CountryFlagParser.stripFlagEmojis("France • My connected profile"))
    }
}
