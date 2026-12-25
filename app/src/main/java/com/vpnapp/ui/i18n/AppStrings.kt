package com.vpnapp.ui.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import java.util.Locale

enum class AppLanguage(val key: String, val displayName: String) {
    SYSTEM("system", "System Default"),
    ENGLISH("en", "English (LTR)"),
    PERSIAN("fa", "فارسی / Persian (RTL)");

    companion object {
        fun parse(raw: String?): AppLanguage =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: SYSTEM
    }
}

data class AppStrings(
    val settingsTitle: String,
    val languageTitle: String,
    val languageSubtitle: String,
    val networkAndUsage: String,
    val connectionSection: String,
    val customBypassSection: String,
    val antiCensorshipSection: String,
    val backupSection: String,
    val backupSubtitle: String,
    val exportBackup: String,
    val importBackup: String,
    val backupPasswordHint: String,
    val logsTitle: String,
    val connectedLabel: String,
    val connectingLabel: String,
    val disconnectedLabel: String,
    val saveLabel: String,
    val cancelLabel: String
)

val EnglishStrings = AppStrings(
    settingsTitle = "Settings",
    languageTitle = "Language / زبان",
    languageSubtitle = "Switch between English (LTR) and Persian / فارسی (RTL)",
    networkAndUsage = "Network & usage",
    connectionSection = "Connection",
    customBypassSection = "Custom Bypass Rules",
    antiCensorshipSection = "Anti-Censorship & Chaining",
    backupSection = "Encrypted Backup & Restore (.svpn)",
    backupSubtitle = "Export or import all profiles and subscriptions in a password-encrypted .svpn archive (AES-256-GCM, compatible with Windows).",
    exportBackup = "Export .svpn",
    importBackup = "Import .svpn",
    backupPasswordHint = "Backup password (min 4 chars)",
    logsTitle = "Connection Logs",
    connectedLabel = "Connected",
    connectingLabel = "Connecting...",
    disconnectedLabel = "Disconnected",
    saveLabel = "Save",
    cancelLabel = "Cancel"
)

val PersianStrings = AppStrings(
    settingsTitle = "تنظیمات",
    languageTitle = "زبان برنامه / Language",
    languageSubtitle = "تغییر زبان و جهت رابط کاربری بین انگلیسی و فارسی (راست‌به‌چپ)",
    networkAndUsage = "شبکه و مصرف حجم",
    connectionSection = "اتصال و مسیریابی",
    customBypassSection = "قوانین بایپس سفارشی",
    antiCensorshipSection = "دور زدن فیلترینگ و زنجیره‌سازی",
    backupSection = "پشتیبان‌گیری رمزنگاری‌شده (.svpn)",
    backupSubtitle = "خروجی و بازیابی همه سرورها و اشتراک‌ها با رمزنگاری AES-256-GCM (سازگار با نسخه ویندوز).",
    exportBackup = "خروجی .svpn",
    importBackup = "بازیابی .svpn",
    backupPasswordHint = "رمز عبور فایل پشتیبان (حداقل ۴ کاراکتر)",
    logsTitle = "گزارش‌های اتصال",
    connectedLabel = "متصل شد",
    connectingLabel = "در حال اتصال...",
    disconnectedLabel = "قطع شده",
    saveLabel = "ذخیره",
    cancelLabel = "انصراف"
)

val LocalAppStrings = staticCompositionLocalOf { EnglishStrings }

@Composable
fun ProvideAppLanguage(language: AppLanguage, content: @Composable () -> Unit) {
    val isPersian = when (language) {
        AppLanguage.PERSIAN -> true
        AppLanguage.ENGLISH -> false
        AppLanguage.SYSTEM -> Locale.getDefault().language.equals("fa", ignoreCase = true)
    }
    val strings = if (isPersian) PersianStrings else EnglishStrings
    val direction = if (isPersian) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(
        LocalAppStrings provides strings,
        LocalLayoutDirection provides direction,
        content = content
    )
}
