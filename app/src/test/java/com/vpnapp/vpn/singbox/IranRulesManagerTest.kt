package com.vpnapp.vpn.singbox

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class IranRulesManagerTest {

    @Test fun validatesSrsMagicAndRejectsCorruptPayloads() {
        val valid = byteArrayOf('S'.code.toByte(), 'R'.code.toByte(), 'S'.code.toByte()) + ByteArray(32)
        assertTrue(IranRulesManager.isValidSrsBytes(valid))

        assertFalse(IranRulesManager.isValidSrsBytes(ByteArray(0)))
        assertFalse(IranRulesManager.isValidSrsBytes("SRS".toByteArray())) // too small
        assertFalse(IranRulesManager.isValidSrsBytes("<html>404 Not Found</html>".toByteArray()))
        assertFalse(IranRulesManager.isValidSrsBytes("JSON{\"rules\":[]}".toByteArray()))
    }

    @Test fun comparesRuleVersionsAndParsesGitHubCommitMetadata() {
        assertTrue(IranRulesManager.isNewerVersion("202612231152", "202612240900"))
        assertFalse(IranRulesManager.isNewerVersion("202612231152", "202612231152"))
        assertFalse(IranRulesManager.isNewerVersion("202612240900", "202612231152"))
        assertTrue(IranRulesManager.isNewerVersion(null, "202612231152"))
        assertFalse(IranRulesManager.isNewerVersion("202612231152", ""))

        assertEquals("202612231152", IranRulesManager.versionFromIsoDate("2026-12-23T11:52:29Z"))

        val commitJson = """
            {
              "sha": "cb5dc2a681fa9146f38274331807cca146f450af",
              "commit": {
                "committer": { "date": "2026-12-24T09:15:00Z" }
              }
            }
        """.trimIndent()
        val parsed = IranRulesManager.parseLatestCommitResponse(commitJson)
        assertNotNull(parsed)
        assertEquals("cb5dc2a681fa9146f38274331807cca146f450af", parsed!!.first)
        assertEquals("202612240915", parsed.second)
        assertEquals("2026-12-24T09:15:00Z", parsed.third)
    }

    @Test fun bundledAssetsContainAll18ValidSrsFilesAndManifest() {
        val candidates = listOf(
            File("src/main/assets/rules"),
            File("app/src/main/assets/rules")
        )
        val rulesDir = candidates.firstOrNull { it.isDirectory }
        assertNotNull("Expected bundled assets/rules directory", rulesDir)
        assertEquals(18, IranRulesManager.RULE_SETS.size)
        assertTrue("All 18 bundled .srs files must exist and have valid SRS headers", IranRulesManager.isCompleteRulesDir(rulesDir!!))

        val manifestFile = File(rulesDir, "manifest.json")
        assertTrue(manifestFile.isFile)
        val manifest = IranRulesManager.parseManifest(manifestFile.readText())
        assertNotNull(manifest)
        assertTrue(IranRulesManager.versionKey(manifest!!.version) >= 202612250000L)
        assertEquals(IranRulesManager.RULES_REPO, manifest.source)
    }
}
