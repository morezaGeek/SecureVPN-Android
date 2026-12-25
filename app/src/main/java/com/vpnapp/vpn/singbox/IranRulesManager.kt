package com.vpnapp.vpn.singbox

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class IranRuleSetSpec(
    val tag: String,
    val fileName: String
)

data class IranRulesManifest(
    val version: String,
    val commit: String,
    val updatedAt: String,
    val source: String
)

data class IranRulesStatus(
    val currentVersion: String?,
    val currentUpdatedAt: String?,
    val latestVersion: String? = null,
    val latestUpdatedAt: String? = null,
    val latestCommit: String? = null,
    val updateAvailable: Boolean = false,
    val rulesCount: Int = IranRulesManager.RULE_SETS.size,
    val source: String = IranRulesManager.RULES_REPO,
    val usingUpdatedRules: Boolean = false,
    val error: String? = null,
    val checkedAtMs: Long = System.currentTimeMillis()
)

data class IranRulesProgress(
    val completed: Int,
    val total: Int,
    val currentFile: String,
    val phase: String
)

data class IranRulesInstallResult(
    val version: String,
    val updatedAt: String,
    val fileCount: Int,
    val totalBytes: Long
)

/**
 * Manages precision Iran binary `.srs` rule-sets bundled in `assets/rules/` and
 * supports in-app updates directly from `chocolate4u/Iran-sing-box-rules` (with
 * jsDelivr CDN fallback). All files are pure data rule-sets (no executable code).
 */
object IranRulesManager {
    private const val TAG = "IranRulesManager"
    const val RULES_REPO = "chocolate4u/Iran-sing-box-rules"
    const val RULES_BRANCH = "rule-set"
    private const val ASSETS_DIR = "rules"
    private const val LOCAL_DIR = "rules"
    private const val STAGING_DIR = "rules_staging"
    private const val MANIFEST_FILE = "manifest.json"
    private const val MIN_SRS_BYTES = 16
    private const val MAX_SRS_BYTES = 10 * 1024 * 1024
    private const val CHECK_CACHE_TTL_MS = 6 * 3600_000L

    val IRAN_RULE_SETS: List<IranRuleSetSpec> = listOf(
        // Iranian public IPs & domestic CDN ranges (Tier 3 IP-verified direct routing)
        IranRuleSetSpec("geoip-ir", "geoip-ir.srs"),
        IranRuleSetSpec("geoip-arvancloud", "geoip-arvancloud.srs"),
        IranRuleSetSpec("geoip-derakcloud", "geoip-derakcloud.srs"),
        IranRuleSetSpec("geoip-parspack", "geoip-parspack.srs"),
        IranRuleSetSpec("geoip-iranserver", "geoip-iranserver.srs"),
        // Known Iran GFW DNS-poisoning / injected IPs (rejected during DNS evaluate)
        IranRuleSetSpec("geoip-ir-injected", "geoip-irgfw-other-injected-ips.srs"),
        // Tier 1 critical domestic portals (always direct, even on strict/anti-VPN gateways)
        IranRuleSetSpec("geosite-gov-ir", "geosite-category-gov-ir.srs"),
        IranRuleSetSpec("geosite-bank-ir", "geosite-category-bank-ir.srs"),
        IranRuleSetSpec("geosite-payment-ir", "geosite-category-payment-ir.srs"),
        IranRuleSetSpec("geosite-bourse-ir", "geosite-category-bourse-ir.srs"),
        IranRuleSetSpec("geosite-insurance-ir", "geosite-category-insurance-ir.srs"),
        // Tier 2 candidate Iranian domains (contains `.ir` — ONLY for DNS evaluate + IP-verified respond)
        IranRuleSetSpec("geosite-category-ir", "geosite-category-ir.srs")
    )

    val ADS_RULE_SETS: List<IranRuleSetSpec> = listOf(
        IranRuleSetSpec("geosite-ads-all", "geosite-category-ads-all.srs"),
        IranRuleSetSpec("geosite-ads-ir", "geosite-category-ads-ir.srs"),
        IranRuleSetSpec("geoip-ad", "geoip-ad.srs")
    )

    val MALWARE_RULE_SETS: List<IranRuleSetSpec> = listOf(
        IranRuleSetSpec("geosite-cryptominers", "geosite-cryptominers.srs"),
        IranRuleSetSpec("geoip-malware", "geoip-malware.srs"),
        IranRuleSetSpec("geoip-phishing", "geoip-phishing.srs")
    )

    val RULE_SETS: List<IranRuleSetSpec> = IRAN_RULE_SETS + ADS_RULE_SETS + MALWARE_RULE_SETS

    val IRAN_IP_RULE_TAGS: List<String> = listOf(
        "geoip-ir",
        "geoip-arvancloud",
        "geoip-derakcloud",
        "geoip-parspack",
        "geoip-iranserver"
    )

    val CRITICAL_IRAN_DOMAIN_TAGS: List<String> = listOf(
        "geosite-gov-ir",
        "geosite-bank-ir",
        "geosite-payment-ir",
        "geosite-bourse-ir",
        "geosite-insurance-ir"
    )

    val ADS_DOMAIN_RULE_TAGS: List<String> = listOf("geosite-ads-all", "geosite-ads-ir")
    val ADS_IP_RULE_TAGS: List<String> = listOf("geoip-ad")
    val MALWARE_DOMAIN_RULE_TAGS: List<String> = listOf("geosite-cryptominers")
    val MALWARE_IP_RULE_TAGS: List<String> = listOf("geoip-malware", "geoip-phishing")

    const val IRAN_EVAL_DOMAIN_TAG = "geosite-category-ir"
    const val IRAN_INJECTED_IP_TAG = "geoip-ir-injected"

    private val syncLock = Any()

    @Volatile
    var cachedStatus: IranRulesStatus? = null
        private set

    fun isValidSrsBytes(bytes: ByteArray): Boolean =
        bytes.size in MIN_SRS_BYTES..MAX_SRS_BYTES &&
            bytes[0] == 'S'.code.toByte() &&
            bytes[1] == 'R'.code.toByte() &&
            bytes[2] == 'S'.code.toByte()

    fun isValidSrsFile(file: File): Boolean {
        if (!file.isFile) return false
        val len = file.length()
        if (len < MIN_SRS_BYTES || len > MAX_SRS_BYTES) return false
        return try {
            file.inputStream().use { input ->
                val header = ByteArray(3)
                input.read(header) == 3 &&
                    header[0] == 'S'.code.toByte() &&
                    header[1] == 'R'.code.toByte() &&
                    header[2] == 'S'.code.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isCompleteRulesDir(dir: File): Boolean =
        dir.isDirectory && RULE_SETS.all { spec -> isValidSrsFile(File(dir, spec.fileName)) }

    fun versionKey(raw: String?): Long =
        raw.orEmpty().filter(Char::isDigit).toLongOrNull() ?: 0L

    fun isNewerVersion(current: String?, candidate: String): Boolean {
        val candKey = versionKey(candidate)
        if (candKey == 0L) return false
        val currKey = versionKey(current)
        if (currKey == 0L) return true
        return candKey > currKey
    }

    internal fun versionFromIsoDate(isoDate: String): String {
        val digits = isoDate.filter(Char::isDigit)
        return if (digits.length >= 12) digits.substring(0, 12) else digits
    }

    internal fun parseManifest(raw: String): IranRulesManifest? = try {
        val obj = JSONObject(raw)
        val version = obj.optString("version").trim()
        if (version.isEmpty()) null
        else IranRulesManifest(
            version = version,
            commit = obj.optString("commit").trim().ifEmpty { obj.optString("commitSha").trim() },
            updatedAt = obj.optString("updated_at").trim().ifEmpty { obj.optString("updatedAt").trim() },
            source = obj.optString("source").trim().ifEmpty { RULES_REPO }
        )
    } catch (_: Exception) {
        null
    }

    internal fun serializeManifest(manifest: IranRulesManifest): String = JSONObject().apply {
        put("version", manifest.version)
        put("commit", manifest.commit)
        put("updated_at", manifest.updatedAt)
        put("source", manifest.source)
    }.toString(2)

    private fun readBundledManifest(context: Context): IranRulesManifest? = try {
        context.assets.open("$ASSETS_DIR/$MANIFEST_FILE").bufferedReader().use {
            parseManifest(it.readText())
        }
    } catch (_: Exception) {
        null
    }

    private fun readLocalManifest(dir: File): IranRulesManifest? {
        val file = File(dir, MANIFEST_FILE)
        if (!file.isFile) return null
        return try {
            parseManifest(file.readText())
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Ensures app-private `files/rules/` contains all 12 valid `.srs` binary rule-sets,
     * extracting bundled assets on first run or when an app update ships newer bundled rules.
     */
    fun ensureRulesDir(context: Context): File? {
        synchronized(syncLock) {
            val localDir = File(context.filesDir, LOCAL_DIR)
            val bundledManifest = readBundledManifest(context)
            val localManifest = readLocalManifest(localDir)
            val localComplete = isCompleteRulesDir(localDir)
            val bundledIsNewer = bundledManifest != null &&
                (localManifest == null || versionKey(bundledManifest.version) > versionKey(localManifest.version))

            if (localComplete && !bundledIsNewer) {
                return localDir
            }

            // Extract bundled assets into localDir via staging
            val staging = File(context.filesDir, "${STAGING_DIR}_bundled")
            return try {
                staging.deleteRecursively()
                staging.mkdirs()
                for (spec in RULE_SETS) {
                    val bytes = context.assets.open("$ASSETS_DIR/${spec.fileName}").use { it.readBytes() }
                    if (!isValidSrsBytes(bytes)) {
                        throw IOException("Bundled rule-set ${spec.fileName} is invalid")
                    }
                    File(staging, spec.fileName).writeBytes(bytes)
                }
                bundledManifest?.let {
                    File(staging, MANIFEST_FILE).writeText(serializeManifest(it))
                }
                swapStagingIntoLocal(staging, localDir)
                Log.i(TAG, "Extracted ${RULE_SETS.size} bundled Iran SRS rule-sets (version=${bundledManifest?.version ?: "unknown"})")
                localDir
            } catch (e: Exception) {
                Log.w(TAG, "Failed to extract bundled Iran rules: ${e.message}")
                staging.deleteRecursively()
                if (localComplete) localDir else null
            }
        }
    }

    private fun swapStagingIntoLocal(staging: File, localDir: File) {
        localDir.mkdirs()
        for (spec in RULE_SETS) {
            val src = File(staging, spec.fileName)
            val dst = File(localDir, spec.fileName)
            if (dst.exists()) dst.delete()
            if (!src.renameTo(dst)) {
                src.copyTo(dst, overwrite = true)
                src.delete()
            }
        }
        val manifestSrc = File(staging, MANIFEST_FILE)
        if (manifestSrc.isFile) {
            val manifestDst = File(localDir, MANIFEST_FILE)
            if (manifestDst.exists()) manifestDst.delete()
            if (!manifestSrc.renameTo(manifestDst)) {
                manifestSrc.copyTo(manifestDst, overwrite = true)
                manifestSrc.delete()
            }
        }
        staging.deleteRecursively()
    }

    fun getLocalStatus(context: Context): IranRulesStatus {
        val localDir = ensureRulesDir(context)
        val bundled = readBundledManifest(context)
        val local = localDir?.let(::readLocalManifest)
        val active = local ?: bundled
        val usingUpdated = local != null && bundled != null &&
            versionKey(local.version) > versionKey(bundled.version)
        return IranRulesStatus(
            currentVersion = active?.version,
            currentUpdatedAt = active?.updatedAt,
            rulesCount = if (localDir != null) RULE_SETS.size else 0,
            source = active?.source ?: RULES_REPO,
            usingUpdatedRules = usingUpdated
        )
    }

    internal fun parseLatestCommitResponse(rawJson: String): Triple<String, String, String>? {
        val obj = JSONObject(rawJson)
        val sha = obj.optString("sha").trim()
        val commitObj = obj.optJSONObject("commit")
        val updatedAt = commitObj?.optJSONObject("committer")?.optString("date")?.trim().orEmpty()
            .ifEmpty { commitObj?.optJSONObject("author")?.optString("date")?.trim().orEmpty() }
        val version = versionFromIsoDate(updatedAt)
        if (sha.isEmpty() || version.isEmpty()) return null
        return Triple(sha, version, updatedAt)
    }

    suspend fun checkForUpdates(context: Context, forceRefresh: Boolean = false): IranRulesStatus =
        withContext(Dispatchers.IO) {
            val cached = cachedStatus
            if (!forceRefresh && cached != null && cached.error == null &&
                System.currentTimeMillis() - cached.checkedAtMs < CHECK_CACHE_TTL_MS
            ) {
                return@withContext cached
            }

            val base = getLocalStatus(context)
            val updated = try {
                val raw = fetchText("https://api.github.com/repos/$RULES_REPO/commits/$RULES_BRANCH")
                val latest = parseLatestCommitResponse(raw)
                    ?: throw IOException("Unexpected GitHub commit metadata")
                val (sha, latestVersion, latestUpdatedAt) = latest
                base.copy(
                    latestVersion = latestVersion,
                    latestUpdatedAt = latestUpdatedAt,
                    latestCommit = sha,
                    updateAvailable = isNewerVersion(base.currentVersion, latestVersion),
                    error = null,
                    checkedAtMs = System.currentTimeMillis()
                )
            } catch (e: Exception) {
                base.copy(
                    error = e.message ?: "Could not reach GitHub",
                    checkedAtMs = System.currentTimeMillis()
                )
            }
            cachedStatus = updated
            updated
        }

    suspend fun installUpdate(
        context: Context,
        onProgress: (IranRulesProgress) -> Unit = {}
    ): IranRulesInstallResult = withContext(Dispatchers.IO) {
        onProgress(IranRulesProgress(0, RULE_SETS.size, "", "checking"))
        val commitRaw = fetchText("https://api.github.com/repos/$RULES_REPO/commits/$RULES_BRANCH")
        val (sha, version, updatedAt) = parseLatestCommitResponse(commitRaw)
            ?: throw IOException("Could not parse latest Iran rule-set version")

        val staging = File(context.filesDir, STAGING_DIR)
        staging.deleteRecursively()
        staging.mkdirs()

        var totalBytes = 0L
        try {
            RULE_SETS.forEachIndexed { idx, spec ->
                onProgress(IranRulesProgress(idx, RULE_SETS.size, spec.fileName, "downloading"))
                val bytes = downloadRuleFile(sha, spec.fileName)
                if (!isValidSrsBytes(bytes)) {
                    throw IOException("Downloaded ${spec.fileName} failed SRS binary validation")
                }
                File(staging, spec.fileName).writeBytes(bytes)
                totalBytes += bytes.size
            }

            onProgress(IranRulesProgress(RULE_SETS.size, RULE_SETS.size, MANIFEST_FILE, "installing"))
            val manifest = IranRulesManifest(
                version = version,
                commit = sha,
                updatedAt = updatedAt,
                source = RULES_REPO
            )
            File(staging, MANIFEST_FILE).writeText(serializeManifest(manifest))

            synchronized(syncLock) {
                if (!isCompleteRulesDir(staging)) {
                    throw IOException("Staged rule-sets failed integrity verification")
                }
                swapStagingIntoLocal(staging, File(context.filesDir, LOCAL_DIR))
            }

            cachedStatus = IranRulesStatus(
                currentVersion = version,
                currentUpdatedAt = updatedAt,
                latestVersion = version,
                latestUpdatedAt = updatedAt,
                latestCommit = sha,
                updateAvailable = false,
                rulesCount = RULE_SETS.size,
                source = RULES_REPO,
                usingUpdatedRules = true,
                error = null,
                checkedAtMs = System.currentTimeMillis()
            )
            onProgress(IranRulesProgress(RULE_SETS.size, RULE_SETS.size, "", "done"))
            Log.i(TAG, "Updated Iran SRS rules to $version (${RULE_SETS.size} files, $totalBytes bytes)")
            IranRulesInstallResult(
                version = version,
                updatedAt = updatedAt,
                fileCount = RULE_SETS.size,
                totalBytes = totalBytes
            )
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    private fun downloadRuleFile(commitSha: String, fileName: String): ByteArray {
        val urls = listOf(
            "https://raw.githubusercontent.com/$RULES_REPO/$commitSha/$fileName",
            "https://cdn.jsdelivr.net/gh/$RULES_REPO@$commitSha/$fileName"
        )
        var lastError: Exception? = null
        for (url in urls) {
            try {
                return fetchBytes(url)
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Download failed from $url: ${e.message}")
            }
        }
        throw lastError ?: IOException("Failed to download $fileName")
    }

    private fun fetchText(urlString: String): String {
        val bytes = fetchBytes(urlString, maxBytes = 1024 * 1024, accept = "application/vnd.github+json")
        return String(bytes, Charsets.UTF_8)
    }

    private fun fetchBytes(
        urlString: String,
        maxBytes: Int = MAX_SRS_BYTES,
        accept: String? = null
    ): ByteArray {
        val connection = (URL(urlString).openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", "SecureVPN-Android")
            if (accept != null) setRequestProperty("Accept", accept)
        }
        return try {
            if (connection.responseCode != 200) {
                throw IOException("HTTP ${connection.responseCode} for $urlString")
            }
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw IOException("Response exceeds max size ($maxBytes bytes)")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }
}
