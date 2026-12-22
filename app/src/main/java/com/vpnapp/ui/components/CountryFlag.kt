package com.vpnapp.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vpnapp.ui.theme.CurrentTextMuted
import com.vpnapp.ui.theme.isAppInDarkTheme

/**
 * Smart country detection and flag-emoji stripping for VPN profile names.
 */
object CountryFlagParser {
    val COUNTRY_NAMES: Map<String, String> = mapOf(
        "US" to "United States",
        "GB" to "United Kingdom",
        "DE" to "Germany",
        "FR" to "France",
        "NL" to "Netherlands",
        "CA" to "Canada",
        "AU" to "Australia",
        "JP" to "Japan",
        "SG" to "Singapore",
        "HK" to "Hong Kong",
        "IR" to "Iran",
        "TR" to "Turkey",
        "AE" to "United Arab Emirates",
        "RU" to "Russia",
        "CH" to "Switzerland",
        "SE" to "Sweden",
        "NO" to "Norway",
        "FI" to "Finland",
        "IT" to "Italy",
        "ES" to "Spain",
        "BR" to "Brazil",
        "IN" to "India",
        "KR" to "South Korea",
        "PL" to "Poland",
        "CZ" to "Czech Republic",
        "AT" to "Austria",
        "BE" to "Belgium",
        "DK" to "Denmark",
        "IE" to "Ireland",
        "UA" to "Ukraine",
        "GE" to "Georgia",
        "AM" to "Armenia",
        "RO" to "Romania",
        "BG" to "Bulgaria",
        "HU" to "Hungary",
        "GR" to "Greece",
        "PT" to "Portugal",
        "TW" to "Taiwan",
        "SK" to "Slovakia",
        "LT" to "Lithuania",
        "LV" to "Latvia",
        "EE" to "Estonia",
        "IS" to "Iceland",
        "LU" to "Luxembourg",
        "MD" to "Moldova",
        "KZ" to "Kazakhstan",
        "AZ" to "Azerbaijan",
        "IL" to "Israel",
        "MX" to "Mexico",
        "AR" to "Argentina",
        "ZA" to "South Africa",
        "ID" to "Indonesia",
        "MY" to "Malaysia",
        "TH" to "Thailand",
        "VN" to "Vietnam"
    )

    private val VALID_CODES = COUNTRY_NAMES.keys + "UK"
    private val AMBIGUOUS_LOWERCASE = setOf("IN", "IT", "IS", "NO", "AM", "AT", "BE", "MY", "ID", "US")

    private val KEYWORD_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("(?i)(?:^|[^a-z])(germany|deutschland|frankfurt|berlin|munich|münchen|nuremberg|falkenstein|düsseldorf|hamburg|hesse|hessen)(?:$|[^a-z])|آلمان|فرانکفورت") to "DE",
        Regex("(?i)(?:^|[^a-z])(netherlands|holland|amsterdam|rotterdam|utrecht|haarlem|dronten)(?:$|[^a-z])|هلند|آمستردام") to "NL",
        Regex("(?i)(?:^|[^a-z])(france|paris|marseille|strasbourg|roubaix|gravelines|lyon)(?:$|[^a-z])|فرانسه|پاریس") to "FR",
        Regex("(?i)(?:^|[^a-z])(united[\\s_-]*kingdom|great[\\s_-]*britain|britain|england|london|manchester|edinburgh|coventry)(?:$|[^a-z])|انگلیس|انگلستان|لندن|بریتانیا") to "GB",
        Regex("(?i)(?:^|[^a-z])(united[\\s_-]*states|usa|america|new[\\s_-]*york|los[\\s_-]*angeles|dallas|miami|seattle|chicago|ashburn|atlanta|san[\\s_-]*jose|virginia|texas|california|phoenix|buffalo|denver)(?:$|[^a-z])|آمریکا|امریکا") to "US",
        Regex("(?i)(?:^|[^a-z])(finland|helsinki|tuusula|espoo)(?:$|[^a-z])|فنلاند|هلسینکی") to "FI",
        Regex("(?i)(?:^|[^a-z])(sweden|stockholm|gothenburg)(?:$|[^a-z])|سوئد|استکهلم") to "SE",
        Regex("(?i)(?:^|[^a-z])(switzerland|zurich|zürich|geneva|basel|bern)(?:$|[^a-z])|سوئیس|زوریخ") to "CH",
        Regex("(?i)(?:^|[^a-z])(turkey|türkiye|turkiye|istanbul|ankara|izmir)(?:$|[^a-z])|ترکیه|استانبول") to "TR",
        Regex("(?i)(?:^|[^a-z])(united[\\s_-]*arab[\\s_-]*emirates|uae|dubai|fujairah|abu[\\s_-]*dhabi)(?:$|[^a-z])|امارات|دبی") to "AE",
        Regex("(?i)(?:^|[^a-z])(canada|toronto|montreal|vancouver|beauharnois|quebec)(?:$|[^a-z])|کانادا|تورنتو") to "CA",
        Regex("(?i)(?:^|[^a-z])(japan|tokyo|osaka|yokohama)(?:$|[^a-z])|ژاپن|توکیو") to "JP",
        Regex("(?i)(?:^|[^a-z])(singapore)(?:$|[^a-z])|سنگاپور") to "SG",
        Regex("(?i)(?:^|[^a-z])(hong[\\s_-]*kong)(?:$|[^a-z])|هنگ[\\s‌]*کنگ") to "HK",
        Regex("(?i)(?:^|[^a-z])(australia|sydney|melbourne|brisbane|perth)(?:$|[^a-z])|استرالیا|سیدنی") to "AU",
        Regex("(?i)(?:^|[^a-z])(austria|vienna|wien)(?:$|[^a-z])|اتریش|وین") to "AT",
        Regex("(?i)(?:^|[^a-z])(poland|warsaw|krakow|gdansk)(?:$|[^a-z])|لهستان|ورشو") to "PL",
        Regex("(?i)(?:^|[^a-z])(italy|italia|milan|milano|rome|roma|palermo)(?:$|[^a-z])|ایتالیا|میلان") to "IT",
        Regex("(?i)(?:^|[^a-z])(spain|españa|madrid|barcelona)(?:$|[^a-z])|اسپانیا|مادرید") to "ES",
        Regex("(?i)(?:^|[^a-z])(russia|moscow|saint[\\s_-]*petersburg)(?:$|[^a-z])|روسیه|مسکو") to "RU",
        Regex("(?i)(?:^|[^a-z])(ukraine|kyiv|kiev|kharkiv|odesa)(?:$|[^a-z])|اوکراین") to "UA",
        Regex("(?i)(?:^|[^a-z])(georgia|tbilisi)(?:$|[^a-z])|گرجستان") to "GE",
        Regex("(?i)(?:^|[^a-z])(armenia|yerevan)(?:$|[^a-z])|ارمنستان") to "AM",
        Regex("(?i)(?:^|[^a-z])(ireland|dublin)(?:$|[^a-z])|ایرلند") to "IE",
        Regex("(?i)(?:^|[^a-z])(norway|oslo)(?:$|[^a-z])|نروژ") to "NO",
        Regex("(?i)(?:^|[^a-z])(denmark|copenhagen)(?:$|[^a-z])|دانمارک") to "DK",
        Regex("(?i)(?:^|[^a-z])(belgium|brussels|antwerp)(?:$|[^a-z])|بلژیک") to "BE",
        Regex("(?i)(?:^|[^a-z])(czechia|czech|prague|praha)(?:$|[^a-z])|پراگ") to "CZ",
        Regex("(?i)(?:^|[^a-z])(romania|bucharest)(?:$|[^a-z])|رومانی") to "RO",
        Regex("(?i)(?:^|[^a-z])(bulgaria|sofia)(?:$|[^a-z])|بلغارستان") to "BG",
        Regex("(?i)(?:^|[^a-z])(hungary|budapest)(?:$|[^a-z])|مجارستان") to "HU",
        Regex("(?i)(?:^|[^a-z])(greece|athens)(?:$|[^a-z])|یونان") to "GR",
        Regex("(?i)(?:^|[^a-z])(portugal|lisbon|porto)(?:$|[^a-z])|پرتغال") to "PT",
        Regex("(?i)(?:^|[^a-z])(brazil|sao[\\s_-]*paulo)(?:$|[^a-z])|برزیل") to "BR",
        Regex("(?i)(?:^|[^a-z])(india|mumbai|bangalore|bengaluru|chennai|delhi)(?:$|[^a-z])|هند") to "IN",
        Regex("(?i)(?:^|[^a-z])(south[\\s_-]*korea|korea|seoul)(?:$|[^a-z])|سئول") to "KR",
        Regex("(?i)(?:^|[^a-z])(taiwan|taipei)(?:$|[^a-z])|تایوان") to "TW",
        Regex("(?i)(?:^|[^a-z])(estonia|tallinn)(?:$|[^a-z])|استونی") to "EE",
        Regex("(?i)(?:^|[^a-z])(latvia|riga)(?:$|[^a-z])|لتونی") to "LV",
        Regex("(?i)(?:^|[^a-z])(lithuania|vilnius)(?:$|[^a-z])|لیتوانی") to "LT",
        Regex("(?i)(?:^|[^a-z])(iceland|reykjavik)(?:$|[^a-z])|ایسلند") to "IS",
        Regex("(?i)(?:^|[^a-z])(luxembourg)(?:$|[^a-z])|لوکزامبورگ") to "LU",
        Regex("(?i)(?:^|[^a-z])(iran|tehran)(?:$|[^a-z])|ایران|تهران") to "IR"
    )

    private val NUMBERED_TOKEN = Regex("(?:^|[\\s|,.;:()\\[\\]{}\\-_/#@])([A-Za-z]{2})(?:[\\s\\-_]*\\d+)(?=$|[\\s|,.;:()\\[\\]{}\\-_/#@])")
    private val UPPER_TOKEN = Regex("(?:^|[\\s|,.;:()\\[\\]{}\\-_/#@])([A-Z]{2})(?=$|[\\s|,.;:()\\[\\]{}\\-_/#@])")
    private val HOST_PREFIX = Regex("^([a-z]{2})(?:\\d+|-\\d+)?$")
    private val IPV4_LITERAL = Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")

    fun normalizeCode(code: String?): String {
        if (code.isNullOrBlank()) return ""
        val upper = code.trim().uppercase()
        if (upper == "UK") return "GB"
        return if (upper in VALID_CODES) upper else ""
    }

    fun extractFlagEmojiCode(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var i = 0
        while (i < text.length) {
            val cp1 = text.codePointAt(i)
            val len1 = Character.charCount(cp1)
            if (cp1 in 0x1F1E6..0x1F1FF && i + len1 < text.length) {
                val cp2 = text.codePointAt(i + len1)
                if (cp2 in 0x1F1E6..0x1F1FF) {
                    val c1 = ('A'.code + (cp1 - 0x1F1E6)).toChar()
                    val c2 = ('A'.code + (cp2 - 0x1F1E6)).toChar()
                    val normalized = normalizeCode("$c1$c2")
                    if (normalized.isNotEmpty()) return normalized
                }
            }
            i += len1
        }
        return ""
    }

    fun detectCountryCode(name: String?, explicitCode: String? = null, serverAddress: String? = null): String {
        val explicit = normalizeCode(explicitCode)
        if (explicit.isNotEmpty()) return explicit

        val rawName = name?.trim().orEmpty()
        if (rawName.isNotEmpty()) {
            val emojiCode = extractFlagEmojiCode(rawName)
            if (emojiCode.isNotEmpty()) return emojiCode

            for ((pattern, code) in KEYWORD_PATTERNS) {
                if (pattern.containsMatchIn(rawName)) return code
            }

            for (m in NUMBERED_TOKEN.findAll(rawName)) {
                val raw = m.groupValues[1]
                val upper = raw.uppercase()
                if (upper !in VALID_CODES) continue
                if (upper in AMBIGUOUS_LOWERCASE && raw != upper) continue
                return normalizeCode(upper)
            }

            for (m in UPPER_TOKEN.findAll(rawName)) {
                val upper = m.groupValues[1]
                if (upper in VALID_CODES) return normalizeCode(upper)
            }
        }

        val host = serverAddress?.trim()?.lowercase().orEmpty()
        if (host.isNotEmpty() && !IPV4_LITERAL.matches(host) && !host.contains(':')) {
            val firstLabel = host.substringBefore('.')
            HOST_PREFIX.matchEntire(firstLabel)?.let { m ->
                val upper = m.groupValues[1].uppercase()
                if (upper in VALID_CODES && upper !in AMBIGUOUS_LOWERCASE) {
                    return normalizeCode(upper)
                }
            }
        }
        return ""
    }

    /**
     * Strips Unicode regional-indicator flag emoji pairs when displaying the profile name
     * alongside our large circular vector flag badge.
     */
    fun stripFlagEmojis(name: String?): String {
        if (name.isNullOrBlank()) return name.orEmpty()
        val sb = StringBuilder(name.length)
        var i = 0
        while (i < name.length) {
            val cp1 = name.codePointAt(i)
            val len1 = Character.charCount(cp1)
            if (cp1 in 0x1F1E6..0x1F1FF && i + len1 < name.length) {
                val cp2 = name.codePointAt(i + len1)
                if (cp2 in 0x1F1E6..0x1F1FF) {
                    i += len1 + Character.charCount(cp2)
                    continue
                }
            }
            sb.appendCodePoint(cp1)
            i += len1
        }
        val cleaned = sb.toString().replace(Regex("\\s{2,}"), " ").trim()
        return cleaned.ifEmpty { name.trim() }
    }
}

@Composable
fun CircularCountryFlag(
    countryCode: String,
    size: Dp = 32.dp,
    modifier: Modifier = Modifier
) {
    val code = CountryFlagParser.normalizeCode(countryCode)
    val dark = isAppInDarkTheme()
    val ringColor = if (dark) Color.White.copy(alpha = 0.20f) else Color.Black.copy(alpha = 0.14f)

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(if (dark) Color(0xFF1F2633) else Color(0xFFE5EAF2))
            .border(1.dp, ringColor, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (code.isNotEmpty() && isSupportedFlagCode(code)) {
            Canvas(Modifier.fillMaxSize()) {
                drawCircularFlag(code)
            }
        } else {
            Icon(
                imageVector = Icons.Default.Public,
                contentDescription = null,
                tint = CurrentTextMuted,
                modifier = Modifier.size(size * 0.62f)
            )
        }
    }
}

private fun isSupportedFlagCode(code: String): Boolean = code in setOf(
    "DE", "NL", "FR", "GB", "US", "FI", "SE", "CH", "TR", "AE", "CA", "JP", "SG", "HK",
    "AU", "AT", "PL", "IT", "ES", "RU", "UA", "GE", "AM", "IE", "NO", "DK", "BE", "CZ",
    "RO", "BG", "HU", "GR", "PT", "BR", "IN", "KR", "TW", "EE", "LV", "LT", "IS", "LU",
    "IR", "ID", "TH", "VN", "IL"
)

private fun DrawScope.hTri(c1: Color, c2: Color, c3: Color) {
    val h = size.height / 3f
    drawRect(c1, Offset(0f, 0f), Size(size.width, h + 1f))
    drawRect(c2, Offset(0f, h), Size(size.width, h + 1f))
    drawRect(c3, Offset(0f, h * 2f), Size(size.width, h + 1f))
}

private fun DrawScope.vTri(c1: Color, c2: Color, c3: Color) {
    val w = size.width / 3f
    drawRect(c1, Offset(0f, 0f), Size(w + 1f, size.height))
    drawRect(c2, Offset(w, 0f), Size(w + 1f, size.height))
    drawRect(c3, Offset(w * 2f, 0f), Size(w + 1f, size.height))
}

private fun DrawScope.hBi(top: Color, bottom: Color) {
    val h = size.height / 2f
    drawRect(top, Offset(0f, 0f), Size(size.width, h + 1f))
    drawRect(bottom, Offset(0f, h), Size(size.width, h + 1f))
}

private fun DrawScope.nordicCross(bg: Color, cross: Color, innerCross: Color? = null) {
    drawRect(bg)
    val outerW = size.width * (if (innerCross != null) 0.22f else 0.17f)
    val cx = size.width * 0.38f
    val cy = size.height * 0.5f
    drawRect(cross, Offset(cx - outerW / 2f, 0f), Size(outerW, size.height))
    drawRect(cross, Offset(0f, cy - outerW / 2f), Size(size.width, outerW))
    if (innerCross != null) {
        val innerW = outerW * 0.52f
        drawRect(innerCross, Offset(cx - innerW / 2f, 0f), Size(innerW, size.height))
        drawRect(innerCross, Offset(0f, cy - innerW / 2f), Size(size.width, innerW))
    }
}

private fun DrawScope.drawCircularFlag(code: String) {
    val w = size.width
    val h = size.height
    when (code) {
        "DE" -> hTri(Color(0xFF111111), Color(0xFFDD0000), Color(0xFFFFCE00))
        "NL" -> hTri(Color(0xFFAE1C28), Color.White, Color(0xFF21468B))
        "LU" -> hTri(Color(0xFFEF3340), Color.White, Color(0xFF00A1DE))
        "RU" -> hTri(Color.White, Color(0xFF0039A6), Color(0xFFD52B1E))
        "AT" -> hTri(Color(0xFFED2939), Color.White, Color(0xFFED2939))
        "BG" -> hTri(Color.White, Color(0xFF00966E), Color(0xFFD62612))
        "HU" -> hTri(Color(0xFFCD2A3E), Color.White, Color(0xFF436F4D))
        "AM" -> hTri(Color(0xFFD90012), Color(0xFF0033A0), Color(0xFFF2A800))
        "EE" -> hTri(Color(0xFF0072CE), Color(0xFF111111), Color.White)
        "LT" -> hTri(Color(0xFFFDB913), Color(0xFF006A44), Color(0xFFC1272D))
        "LV" -> {
            drawRect(Color(0xFF9E3039))
            drawRect(Color.White, Offset(0f, h * 0.40f), Size(w, h * 0.20f))
        }
        "IR" -> {
            hTri(Color(0xFF239F40), Color.White, Color(0xFFDA0000))
            drawCircle(Color(0xFFDA0000), radius = w * 0.10f, style = Stroke(w * 0.04f))
        }
        "IN" -> {
            hTri(Color(0xFFFF9933), Color.White, Color(0xFF138808))
            drawCircle(Color(0xFF000080), radius = w * 0.11f, style = Stroke(w * 0.035f))
        }
        "FR" -> vTri(Color(0xFF002395), Color.White, Color(0xFFED2939))
        "IT" -> vTri(Color(0xFF009246), Color.White, Color(0xFFCE2B37))
        "IE" -> vTri(Color(0xFF169B62), Color.White, Color(0xFFFF883E))
        "BE" -> vTri(Color(0xFF111111), Color(0xFFFFD90C), Color(0xFFF31830))
        "RO" -> vTri(Color(0xFF002B7F), Color(0xFFFCD116), Color(0xFFCE1126))
        "PL" -> hBi(Color.White, Color(0xFFDC143C))
        "ID" -> hBi(Color(0xFFCE1126), Color.White)
        "UA" -> hBi(Color(0xFF0057B7), Color(0xFFFFD700))
        "ES" -> {
            drawRect(Color(0xFFAA151B))
            drawRect(Color(0xFFF1BF00), Offset(0f, h * 0.25f), Size(w, h * 0.50f))
        }
        "SE" -> nordicCross(Color(0xFF006AA7), Color(0xFFFECC00))
        "FI" -> nordicCross(Color.White, Color(0xFF003580))
        "DK" -> nordicCross(Color(0xFFC8102E), Color.White)
        "NO" -> nordicCross(Color(0xFFEF2B2D), Color.White, Color(0xFF002868))
        "IS" -> nordicCross(Color(0xFF02529C), Color.White, Color(0xFFDC1E35))
        "CH" -> {
            drawRect(Color(0xFFD52B1E))
            drawRect(Color.White, Offset(w * 0.40f, h * 0.20f), Size(w * 0.20f, h * 0.60f))
            drawRect(Color.White, Offset(w * 0.20f, h * 0.40f), Size(w * 0.60f, h * 0.20f))
        }
        "JP" -> {
            drawRect(Color.White)
            drawCircle(Color(0xFFBC002D), radius = w * 0.27f)
        }
        "KR" -> {
            drawRect(Color.White)
            drawCircle(Color(0xFFC60C30), radius = w * 0.24f)
            drawArc(Color(0xFF003478), 0f, 180f, true, Offset(w * 0.26f, h * 0.26f), Size(w * 0.48f, h * 0.48f))
        }
        "TR" -> {
            drawRect(Color(0xFFE30A17))
            drawCircle(Color.White, radius = w * 0.22f, center = Offset(w * 0.41f, h * 0.50f))
            drawCircle(Color(0xFFE30A17), radius = w * 0.175f, center = Offset(w * 0.46f, h * 0.50f))
            drawCircle(Color.White, radius = w * 0.065f, center = Offset(w * 0.68f, h * 0.50f))
        }
        "GB" -> {
            drawRect(Color(0xFF012169))
            drawLine(Color.White, Offset(0f, 0f), Offset(w, h), strokeWidth = w * 0.19f)
            drawLine(Color.White, Offset(w, 0f), Offset(0f, h), strokeWidth = w * 0.19f)
            drawLine(Color(0xFFC8102E), Offset(0f, 0f), Offset(w, h), strokeWidth = w * 0.08f)
            drawLine(Color(0xFFC8102E), Offset(w, 0f), Offset(0f, h), strokeWidth = w * 0.08f)
            drawLine(Color.White, Offset(w / 2f, 0f), Offset(w / 2f, h), strokeWidth = w * 0.27f)
            drawLine(Color.White, Offset(0f, h / 2f), Offset(w, h / 2f), strokeWidth = w * 0.27f)
            drawLine(Color(0xFFC8102E), Offset(w / 2f, 0f), Offset(w / 2f, h), strokeWidth = w * 0.15f)
            drawLine(Color(0xFFC8102E), Offset(0f, h / 2f), Offset(w, h / 2f), strokeWidth = w * 0.15f)
        }
        "US" -> {
            drawRect(Color(0xFFB22234))
            val stripeH = h / 11f
            for (i in 1 until 11 step 2) {
                drawRect(Color.White, Offset(0f, i * stripeH), Size(w, stripeH))
            }
            drawRect(Color(0xFF3C3B6E), Offset.Zero, Size(w * 0.54f, h * 0.54f))
            for (row in 0..2) {
                for (col in 0..3) {
                    drawCircle(
                        Color.White,
                        radius = w * 0.028f,
                        center = Offset(w * (0.11f + col * 0.115f), h * (0.13f + row * 0.15f))
                    )
                }
            }
        }
        "CA" -> {
            drawRect(Color.White)
            drawRect(Color(0xFFD80621), Offset.Zero, Size(w * 0.25f, h))
            drawRect(Color(0xFFD80621), Offset(w * 0.75f, 0f), Size(w * 0.25f, h))
            val leaf = Path().apply {
                moveTo(w * 0.50f, h * 0.24f)
                lineTo(w * 0.62f, h * 0.52f)
                lineTo(w * 0.54f, h * 0.52f)
                lineTo(w * 0.54f, h * 0.72f)
                lineTo(w * 0.46f, h * 0.72f)
                lineTo(w * 0.46f, h * 0.52f)
                lineTo(w * 0.38f, h * 0.52f)
                close()
            }
            drawPath(leaf, Color(0xFFD80621))
        }
        "AE" -> {
            hTri(Color(0xFF00732F), Color.White, Color(0xFF111111))
            drawRect(Color(0xFFFF0000), Offset.Zero, Size(w * 0.30f, h))
        }
        "CZ" -> {
            hBi(Color.White, Color(0xFFD7141A))
            val tri = Path().apply {
                moveTo(0f, 0f)
                lineTo(w * 0.54f, h * 0.50f)
                lineTo(0f, h)
                close()
            }
            drawPath(tri, Color(0xFF11457E))
        }
        "SG" -> {
            hBi(Color(0xFFED2939), Color.White)
            drawCircle(Color.White, radius = w * 0.15f, center = Offset(w * 0.36f, h * 0.27f))
            drawCircle(Color(0xFFED2939), radius = w * 0.13f, center = Offset(w * 0.41f, h * 0.27f))
        }
        "HK" -> {
            drawRect(Color(0xFFDE2910))
            drawCircle(Color.White, radius = w * 0.18f)
            drawCircle(Color(0xFFDE2910), radius = w * 0.06f)
        }
        "AU" -> {
            drawRect(Color(0xFF00008B))
            drawRect(Color(0xFF012169), Offset.Zero, Size(w * 0.52f, h * 0.50f))
            drawLine(Color.White, Offset(w * 0.26f, 0f), Offset(w * 0.26f, h * 0.50f), strokeWidth = w * 0.11f)
            drawLine(Color.White, Offset(0f, h * 0.25f), Offset(w * 0.52f, h * 0.25f), strokeWidth = w * 0.11f)
            drawLine(Color(0xFFC8102E), Offset(w * 0.26f, 0f), Offset(w * 0.26f, h * 0.50f), strokeWidth = w * 0.06f)
            drawLine(Color(0xFFC8102E), Offset(0f, h * 0.25f), Offset(w * 0.52f, h * 0.25f), strokeWidth = w * 0.06f)
            drawCircle(Color.White, radius = w * 0.06f, center = Offset(w * 0.26f, h * 0.74f))
            drawCircle(Color.White, radius = w * 0.045f, center = Offset(w * 0.74f, h * 0.34f))
            drawCircle(Color.White, radius = w * 0.045f, center = Offset(w * 0.76f, h * 0.68f))
        }
        "BR" -> {
            drawRect(Color(0xFF009B3A))
            val diamond = Path().apply {
                moveTo(w * 0.50f, h * 0.14f)
                lineTo(w * 0.88f, h * 0.50f)
                lineTo(w * 0.50f, h * 0.86f)
                lineTo(w * 0.12f, h * 0.50f)
                close()
            }
            drawPath(diamond, Color(0xFFFEDF00))
            drawCircle(Color(0xFF002776), radius = w * 0.19f)
        }
        "GE" -> {
            drawRect(Color.White)
            drawRect(Color(0xFFFF0000), Offset(w * 0.42f, 0f), Size(w * 0.16f, h))
            drawRect(Color(0xFFFF0000), Offset(0f, h * 0.42f), Size(w, h * 0.16f))
            for ((cx, cy) in listOf(0.22f to 0.22f, 0.78f to 0.22f, 0.22f to 0.78f, 0.78f to 0.78f)) {
                drawRect(Color(0xFFFF0000), Offset(w * (cx - 0.025f), h * (cy - 0.07f)), Size(w * 0.05f, h * 0.14f))
                drawRect(Color(0xFFFF0000), Offset(w * (cx - 0.07f), h * (cy - 0.025f)), Size(w * 0.14f, h * 0.05f))
            }
        }
        "GR" -> {
            drawRect(Color(0xFF0D5EAF))
            val stripeH = h / 9f
            for (i in 1 until 9 step 2) {
                drawRect(Color.White, Offset(0f, i * stripeH), Size(w, stripeH))
            }
            drawRect(Color(0xFF0D5EAF), Offset.Zero, Size(w * 0.50f, h * 0.55f))
            drawRect(Color.White, Offset(w * 0.20f, 0f), Size(w * 0.10f, h * 0.55f))
            drawRect(Color.White, Offset(0f, h * 0.22f), Size(w * 0.50f, h * 0.10f))
        }
        "PT" -> {
            drawRect(Color(0xFF006600), Offset.Zero, Size(w * 0.40f, h))
            drawRect(Color(0xFFFF0000), Offset(w * 0.40f, 0f), Size(w * 0.60f, h))
            drawCircle(Color(0xFFFFCC00), radius = w * 0.16f, center = Offset(w * 0.40f, h * 0.50f))
        }
        "TW" -> {
            drawRect(Color(0xFFFE0000))
            drawRect(Color(0xFF000095), Offset.Zero, Size(w * 0.54f, h * 0.54f))
            drawCircle(Color.White, radius = w * 0.11f, center = Offset(w * 0.28f, h * 0.28f))
        }
        "TH" -> {
            drawRect(Color(0xFFA51931))
            drawRect(Color.White, Offset(0f, h / 6f), Size(w, h * 4f / 6f))
            drawRect(Color(0xFF2D2A4A), Offset(0f, h / 3f), Size(w, h / 3f))
        }
        "VN" -> {
            drawRect(Color(0xFFDA251D))
            drawCircle(Color(0xFFFFFF00), radius = w * 0.18f)
        }
        "IL" -> {
            drawRect(Color.White)
            drawRect(Color(0xFF0038B8), Offset(0f, h * 0.14f), Size(w, h * 0.12f))
            drawRect(Color(0xFF0038B8), Offset(0f, h * 0.74f), Size(w, h * 0.12f))
            drawCircle(Color(0xFF0038B8), radius = w * 0.14f, style = Stroke(w * 0.04f))
        }
    }
}
