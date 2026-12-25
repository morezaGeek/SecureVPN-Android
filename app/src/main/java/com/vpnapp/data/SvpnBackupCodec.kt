package com.vpnapp.data

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cross-platform encrypted `.svpn` backup codec (format: `svpn-v1`).
 * Cryptography: PBKDF2-HMAC-SHA256 (600,000 iterations, 16-byte random salt) + AES-256-GCM (12-byte IV, 128-bit tag).
 * Byte-for-byte interoperable with SecureVPN Windows (`svpnBackup.ts`).
 */
object SvpnBackupCodec {
    const val FORMAT = "svpn-v1"
    const val DEFAULT_ITERATIONS = 600_000

    data class RestoredSubscription(val name: String, val url: String)
    data class RestoredBackup(
        val profiles: List<VpnProfile>,
        val subscriptions: List<RestoredSubscription>
    )

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        return try {
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    /** Pure-JVM URI export fallback so unit tests and Android runtime both produce portable shareLinks. */
    internal fun exportPortableUri(profile: VpnProfile): String? = runCatching {
        ShareLinkCodec.export(profile)
    }.getOrNull()

    fun encrypt(
        profiles: List<VpnProfile>,
        subscriptions: List<VpnSubscription>,
        password: String,
        iterations: Int = DEFAULT_ITERATIONS,
        uriExporter: (VpnProfile) -> String? = ::exportPortableUri
    ): String {
        require(password.length >= 4) { "Backup password must be at least 4 characters" }
        val shareLinks = JSONArray()
        for (p in profiles) {
            uriExporter(p)?.takeIf { it.isNotBlank() }?.let { shareLinks.put(it) }
        }
        val subsArr = JSONArray()
        for (s in subscriptions) {
            subsArr.put(JSONObject().apply {
                put("name", s.name)
                put("url", s.url)
            })
        }
        val payload = JSONObject().apply {
            put("version", 1)
            put("exportedAt", System.currentTimeMillis())
            put("platform", "android")
            put("shareLinks", shareLinks)
            put("subscriptions", subsArr)
        }

        val rng = SecureRandom()
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(payload.toString().toByteArray(StandardCharsets.UTF_8))

        val encoder = Base64.getEncoder()
        return JSONObject().apply {
            put("format", FORMAT)
            put("kdf", "PBKDF2-SHA256")
            put("iterations", iterations)
            put("cipher", "AES-256-GCM")
            put("salt", encoder.encodeToString(salt))
            put("iv", encoder.encodeToString(iv))
            put("ciphertext", encoder.encodeToString(ciphertext))
        }.toString(2)
    }

    fun decrypt(rawEnvelope: String, password: String): RestoredBackup {
        val env = runCatching { JSONObject(rawEnvelope) }.getOrNull()
            ?: throw IllegalArgumentException("Invalid .svpn backup file")
        if (env.optString("format") != FORMAT ||
            env.optString("kdf") != "PBKDF2-SHA256" ||
            env.optString("cipher") != "AES-256-GCM"
        ) {
            throw IllegalArgumentException("Unsupported backup format (expected svpn-v1)")
        }
        val iterations = env.optInt("iterations", -1)
        if (iterations !in 10_000..2_000_000) {
            throw IllegalArgumentException("Invalid KDF iteration count in backup")
        }

        val decoder = Base64.getDecoder()
        val salt = decoder.decode(env.getString("salt").trim())
        val iv = decoder.decode(env.getString("iv").trim())
        val ciphertext = decoder.decode(env.getString("ciphertext").trim())

        val key = deriveKey(password, salt, iterations)
        val plainBytes = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            throw IllegalArgumentException("Incorrect password or corrupted .svpn backup file")
        }

        val payload = JSONObject(String(plainBytes, StandardCharsets.UTF_8))
        val profiles = mutableListOf<VpnProfile>()
        val linksArr = payload.optJSONArray("shareLinks")
        if (linksArr != null) {
            for (i in 0 until linksArr.length()) {
                val uri = linksArr.optString(i, "").trim()
                if (uri.isEmpty()) continue
                val parsed = V2RayLinkParser.parseLink(uri)
                    ?: runCatching { (ShareLinkCodec.parseImport(uri) as? LinkImport.Profile)?.profile }.getOrNull()
                if (parsed != null) {
                    profiles.add(parsed)
                }
            }
        }

        val subs = mutableListOf<RestoredSubscription>()
        val subsArr = payload.optJSONArray("subscriptions")
        if (subsArr != null) {
            for (i in 0 until subsArr.length()) {
                val obj = subsArr.optJSONObject(i) ?: continue
                val url = obj.optString("url", "").trim()
                if (url.isNotEmpty()) {
                    subs.add(RestoredSubscription(obj.optString("name", "").ifBlank { "Subscription" }, url))
                }
            }
        }

        return RestoredBackup(profiles = profiles, subscriptions = subs)
    }
}
