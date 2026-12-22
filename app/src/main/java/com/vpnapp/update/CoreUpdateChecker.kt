package com.vpnapp.update

import com.vpnapp.BuildConfig
import com.vpnapp.vpn.xray.VpnCoreEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class CoreReleaseStatus(
    val id: String,
    val displayName: String,
    val currentVersion: String,
    val latestVersion: String?,
    val updateAvailable: Boolean,
    val releaseUrl: String?,
    val error: String? = null
)

data class CoreUpdateReport(
    val singbox: CoreReleaseStatus,
    val xray: CoreReleaseStatus,
    val appUpdateVersion: String? = null,
    val checkedAtMs: Long = System.currentTimeMillis()
) {
    val anyCoreUpdateAvailable: Boolean
        get() = singbox.updateAvailable || xray.updateAvailable
}

/**
 * Checks official upstream GitHub releases for sing-box (Leadaxe/sing-box-lx) and
 * Xray-core (XTLS/Xray-core), plus signed SecureVPN Android releases on GitHub builds.
 *
 * Note: Android 10+ (targetSdk 36) enforces SELinux W^X restrictions that prohibit executing
 * downloaded native binaries from writable app data directories; signed native cores are
 * therefore delivered via signed SecureVPN APK updates.
 */
object CoreUpdateChecker {
    private const val SINGBOX_REPO = "Leadaxe/sing-box-lx"
    private const val XRAY_REPO = "XTLS/Xray-core"
    private val PRERELEASE_TOKENS = listOf("alpha", "beta", "rc", "preview", "dev", "nightly")

    @Volatile
    var cachedReport: CoreUpdateReport? = null
        private set

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V")

    /**
     * Compares both SemVer+suffix versions (`1.14.9-lx.55` vs `1.14.10-lx.60`)
     * and CalVer versions (`26.11.9` vs `26.12.22`).
     * Returns negative if a < b, 0 if equal, positive if a > b.
     */
    fun compareCoreVersions(a: String, b: String): Int {
        val (aBase, aSuffix) = splitBaseAndSuffix(normalizeVersion(a))
        val (bBase, bSuffix) = splitBaseAndSuffix(normalizeVersion(b))

        val aNums = parseNumericSegments(aBase)
        val bNums = parseNumericSegments(bBase)
        val maxLen = maxOf(aNums.size, bNums.size)
        for (i in 0 until maxLen) {
            val av = aNums.getOrElse(i) { 0L }
            val bv = bNums.getOrElse(i) { 0L }
            if (av != bv) return av.compareTo(bv)
        }

        if (aSuffix == bSuffix) return 0
        if (aSuffix.isEmpty()) return -1
        if (bSuffix.isEmpty()) return 1

        val aParts = aSuffix.split('.', '-', '_')
        val bParts = bSuffix.split('.', '-', '_')
        val suffixLen = maxOf(aParts.size, bParts.size)
        for (i in 0 until suffixLen) {
            val ap = aParts.getOrElse(i) { "" }
            val bp = bParts.getOrElse(i) { "" }
            val aNum = ap.toLongOrNull()
            val bNum = bp.toLongOrNull()
            val cmp = if (aNum != null && bNum != null) aNum.compareTo(bNum) else ap.compareTo(bp)
            if (cmp != 0) return cmp
        }
        return 0
    }

    fun isNewerVersion(current: String?, candidate: String): Boolean {
        if (current.isNullOrBlank()) return true
        return compareCoreVersions(candidate, current) > 0
    }

    private fun splitBaseAndSuffix(v: String): Pair<String, String> {
        val idx = v.indexOf('-')
        return if (idx < 0) v to "" else v.substring(0, idx) to v.substring(idx + 1)
    }

    private fun parseNumericSegments(base: String): List<Long> =
        base.split('.').mapNotNull { it.takeWhile(Char::isDigit).toLongOrNull() }

    private fun isPreReleaseTag(tag: String): Boolean {
        val lower = tag.lowercase()
        return PRERELEASE_TOKENS.any { token ->
            Regex("(^|[.\\-_])$token([.\\-_0-9]|$)").containsMatchIn(lower)
        }
    }

    internal fun selectLatestStableRelease(releasesJson: String): Pair<String, String>? {
        val trimmed = releasesJson.trim()
        val list = if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            (0 until arr.length()).mapNotNull(arr::optJSONObject)
        } else {
            listOf(JSONObject(trimmed))
        }
        for (rel in list) {
            if (rel.optBoolean("draft") || rel.optBoolean("prerelease")) continue
            val tag = rel.optString("tag_name").trim()
            if (tag.isEmpty() || isPreReleaseTag(tag)) continue
            val version = normalizeVersion(tag)
            val htmlUrl = rel.optString("html_url").trim()
            return version to htmlUrl
        }
        return null
    }

    suspend fun checkAll(forceRefresh: Boolean = false): CoreUpdateReport = withContext(Dispatchers.IO) {
        val cached = cachedReport
        if (!forceRefresh && cached != null && System.currentTimeMillis() - cached.checkedAtMs < 6 * 3600_000L) {
            return@withContext cached
        }

        val report = coroutineScope {
            val sbDeferred = async {
                fetchCoreStatus(
                    id = "singbox",
                    displayName = "sing-box",
                    repo = SINGBOX_REPO,
                    currentVersion = VpnCoreEngine.SINGBOX_VERSION
                )
            }
            val xrDeferred = async {
                fetchCoreStatus(
                    id = "xray",
                    displayName = "Xray-core",
                    repo = XRAY_REPO,
                    currentVersion = VpnCoreEngine.XRAY_VERSION
                )
            }
            val appDeferred = async {
                if (BuildConfig.GITHUB_UPDATES) {
                    runCatching { GitHubUpdate.latest(BuildConfig.VERSION_NAME)?.version }.getOrNull()
                } else null
            }
            CoreUpdateReport(
                singbox = sbDeferred.await(),
                xray = xrDeferred.await(),
                appUpdateVersion = appDeferred.await(),
                checkedAtMs = System.currentTimeMillis()
            )
        }
        cachedReport = report
        report
    }

    private fun fetchCoreStatus(
        id: String,
        displayName: String,
        repo: String,
        currentVersion: String
    ): CoreReleaseStatus {
        return try {
            val raw = fetchJson("https://api.github.com/repos/$repo/releases?per_page=8")
            val latest = selectLatestStableRelease(raw)
                ?: throw IOException("No stable release found")
            val (latestVersion, releaseUrl) = latest
            CoreReleaseStatus(
                id = id,
                displayName = displayName,
                currentVersion = currentVersion,
                latestVersion = latestVersion,
                updateAvailable = isNewerVersion(currentVersion, latestVersion),
                releaseUrl = releaseUrl.ifBlank { "https://github.com/$repo/releases" },
                error = null
            )
        } catch (e: Exception) {
            CoreReleaseStatus(
                id = id,
                displayName = displayName,
                currentVersion = currentVersion,
                latestVersion = null,
                updateAvailable = false,
                releaseUrl = "https://github.com/$repo/releases",
                error = e.message ?: "Could not reach GitHub"
            )
        }
    }

    private fun fetchJson(urlString: String): String {
        val connection = (URL(urlString).openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "SecureVPN-Android")
        }
        return try {
            if (connection.responseCode != 200) {
                throw IOException("GitHub HTTP ${connection.responseCode}")
            }
            connection.inputStream.bufferedReader().use { reader ->
                val buf = CharArray(4096)
                buildString {
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        if (length + n > 1024 * 1024) throw IOException("Response too large")
                        append(buf, 0, n)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}
