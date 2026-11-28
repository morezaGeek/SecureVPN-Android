package com.vpnapp.vpn.openconnect

import android.net.Network
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class OpenConnectAuthGroup(
    val value: String,
    val label: String,
    val selected: Boolean = false
)

data class OpenConnectGroupsResult(
    val groups: List<OpenConnectAuthGroup>,
    val promptMessage: String? = null
)

object OpenConnectGroupFetcher {
    private const val USER_AGENT = "AnyConnect Android 4.10.05085"

    private val messageRegex = Regex("<message\\b[^>]*>(.*?)</message>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val selectRegex = Regex("<select\\b([^>]*)>(.*?)</select>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val optionRegex = Regex("<option\\b([^>]*)>(.*?)</option>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val selectedRegex = Regex("\\bselected(?:\\s*=\\s*(?:\"(?:true|selected|1)\"|'(?:true|selected|1)'))?(?:\\s|$)", RegexOption.IGNORE_CASE)

    internal fun decodeXmlEntities(input: String): String {
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            if (input[i] == '&') {
                val semi = input.indexOf(';', i + 1)
                if (semi > i + 1 && semi - i <= 12) {
                    val entity = input.substring(i + 1, semi)
                    val decoded = when {
                        entity == "amp" -> "&"
                        entity == "lt" -> "<"
                        entity == "gt" -> ">"
                        entity == "quot" -> "\""
                        entity == "apos" -> "'"
                        entity.startsWith("#x", ignoreCase = true) ->
                            entity.substring(2).toIntOrNull(16)?.let { Character.toChars(it).concatToString() }
                        entity.startsWith("#") ->
                            entity.substring(1).toIntOrNull()?.let { Character.toChars(it).concatToString() }
                        else -> null
                    }
                    if (decoded != null) {
                        sb.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            sb.append(input[i])
            i++
        }
        return sb.toString()
    }

    private fun xmlAttr(attrs: String, name: String): String? {
        val regex = Regex("\\b${Regex.escape(name)}\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val match = regex.find(attrs) ?: return null
        val raw = match.groupValues[1].ifEmpty { match.groupValues[2] }
        return decodeXmlEntities(raw).trim()
    }

    fun parseGroups(xml: String): OpenConnectGroupsResult {
        val promptMessage = messageRegex.find(xml)
            ?.groupValues?.getOrNull(1)
            ?.let { decodeXmlEntities(it).trim() }
            ?.takeIf { it.isNotEmpty() }

        var chosenInner: String? = null
        for (match in selectRegex.findAll(xml)) {
            val attrs = match.groupValues[1]
            val inner = match.groupValues[2]
            val selectName = xmlAttr(attrs, "name")?.lowercase().orEmpty()
            if (selectName == "group_list") {
                chosenInner = inner
                break
            }
            if (chosenInner == null && (selectName.contains("group") || selectName.isEmpty())) {
                chosenInner = inner
            }
        }

        val groups = mutableListOf<OpenConnectAuthGroup>()
        if (chosenInner != null) {
            for (match in optionRegex.findAll(chosenInner)) {
                val attrs = match.groupValues[1]
                val text = decodeXmlEntities(match.groupValues[2]).trim()
                val value = xmlAttr(attrs, "value")?.ifEmpty { text } ?: text
                val label = text.ifEmpty { value }
                if (value.isEmpty() && label.isEmpty()) continue
                val selected = selectedRegex.containsMatchIn(attrs)
                if (groups.none { it.value == value && it.label == label }) {
                    groups.add(OpenConnectAuthGroup(value = value, label = label, selected = selected))
                }
            }
        }
        return OpenConnectGroupsResult(groups = groups, promptMessage = promptMessage)
    }

    internal fun buildProbeUrl(serverAddress: String, port: Int): String {
        val trimmed = serverAddress.trim()
        require(trimmed.isNotEmpty()) { "Server address is empty" }
        val withoutScheme = trimmed
            .removePrefix("https://")
            .removePrefix("http://")
        val slashIdx = withoutScheme.indexOf('/')
        val hostPart = (if (slashIdx >= 0) withoutScheme.substring(0, slashIdx) else withoutScheme).trimEnd('/')
        val pathPart = if (slashIdx >= 0) withoutScheme.substring(slashIdx).ifEmpty { "/" } else "/"
        val colonCount = hostPart.count { it == ':' }
        val hasPort = if (hostPart.startsWith("[")) hostPart.contains("]:") else colonCount == 1
        val authority = when {
            hasPort -> hostPart
            colonCount > 1 && !hostPart.startsWith("[") -> "[$hostPart]:$port"
            else -> "$hostPart:$port"
        }
        return "https://$authority$pathPart"
    }

    private fun openConnection(url: URL, skipCertVerify: Boolean, network: Network?): HttpsURLConnection {
        val conn = (if (network != null) network.openConnection(url) else url.openConnection()) as HttpsURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = true
        conn.useCaches = false
        if (skipCertVerify) {
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            })
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, trustAll, SecureRandom())
            conn.sslSocketFactory = ctx.socketFactory
            conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
        }
        return conn
    }

    fun fetch(
        serverAddress: String,
        port: Int,
        skipCertVerify: Boolean,
        network: Network? = null
    ): OpenConnectGroupsResult {
        val probeUrl = buildProbeUrl(serverAddress, port)
        val url = URL(probeUrl)
        val initXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<config-auth client=\"vpn\" type=\"init\">" +
            "<version who=\"vpn\">4.10.05085</version>" +
            "<device-id>android</device-id>" +
            "<group-access>$probeUrl</group-access>" +
            "</config-auth>"

        var postResult: OpenConnectGroupsResult? = null
        var postBody = ""
        runCatching {
            val conn = openConnection(url, skipCertVerify, network)
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("X-Transcend-Version", "1")
                conn.setRequestProperty("X-Aggregate-Auth", "1")
                conn.setRequestProperty("Content-Type", "application/xml")
                conn.outputStream.use { it.write(initXml.toByteArray(Charsets.UTF_8)) }
                val stream = if (conn.responseCode in 200..399) conn.inputStream else conn.errorStream
                postBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                postResult = parseGroups(postBody)
            } finally {
                conn.disconnect()
            }
        }

        val parsedPost = postResult
        if (parsedPost != null && (parsedPost.groups.isNotEmpty() || postBody.contains("<form", ignoreCase = true))) {
            return parsedPost
        }

        val getConn = openConnection(url, skipCertVerify, network)
        return try {
            getConn.requestMethod = "GET"
            getConn.setRequestProperty("User-Agent", USER_AGENT)
            val stream = if (getConn.responseCode in 200..399) getConn.inputStream else getConn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            parseGroups(body)
        } finally {
            getConn.disconnect()
        }
    }
}
