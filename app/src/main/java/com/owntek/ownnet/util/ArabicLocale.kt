package com.owntek.ownnet.util

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * أدوات توحيد اللغة العربية واتجاه العرض من اليمين إلى اليسار (RTL) وعزل النصوص التقنية/الرقمية (BiDi)
 * لضمان عرض عربي سليم وموحّد في جميع شاشات التطبيق ونوافذه بغض النظر عن لغة النظام.
 */
object ArabicLocale {

    /** لغة عربية مع الحفاظ على الأرقام القياسية (0-9) لتوحيد الأرقام والسرعات والتواريخ. */
    val locale: Locale = Locale.forLanguageTag("ar-u-nu-latn")

    private const val LRI = "\u2066"
    private const val RLI = "\u2067"
    private const val PDI = "\u2069"

    /**
     * يغلّف النص التقني أو الرقمي (مثل host:port، اسم الحزمة، +12.5%، 08:00 - 09:00، ↓ 1.2 MB)
     * بعازل اتجاه من اليسار إلى اليمين حتى لا ينعكس أو تتبعثر رموزه داخل جملة عربية RTL.
     */
    fun ltr(text: String): String = "$LRI$text$PDI"

    /** يغلّف مقطعاً عربياً بعازل اتجاه من اليمين إلى اليسار. */
    fun rtl(text: String): String = "$RLI$text$PDI"

    /** يضبط لغة التطبيق واتجاه العرض العربي على سياق النشاط أو التطبيق. */
    fun wrapContext(base: Context): Context {
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.setLocales(LocaleList(locale))
        }
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    /** يترجم رموز أخطاء الاتصال التقنية إلى وصف عربي واضح للمستخدم. */
    fun formatConnectionError(rawError: String): String = when {
        rawError == "BLOCKED_BY_FIREWALL" -> "محظور بواسطة جدار الحماية"
        rawError.startsWith("CONNECT_ERROR:") -> {
            val detail = rawError.removePrefix("CONNECT_ERROR:").trim()
            if (detail.isEmpty()) "فشل الاتصال بالخادم" else "فشل الاتصال: ${ltr(detail)}"
        }
        rawError.startsWith("UDP_ERROR:") -> {
            val detail = rawError.removePrefix("UDP_ERROR:").trim()
            if (detail.isEmpty()) "خطأ في اتصال UDP" else "خطأ UDP: ${ltr(detail)}"
        }
        else -> ltr(rawError)
    }

    /** تنسيق المدة الزمنية بصيغة عربية سليمة (مفرد / مثنى / جمع). */
    fun formatDuration(durationMs: Long): String {
        val totalMinutes = (durationMs / 60_000L).coerceAtLeast(1L)
        val days = totalMinutes / (24L * 60L)
        val hours = (totalMinutes % (24L * 60L)) / 60L
        val minutes = totalMinutes % 60L
        val parts = mutableListOf<String>()
        if (days > 0L) parts.add(pluralize(days, "يوم واحد", "يومان", "أيام", "يوماً"))
        if (hours > 0L) parts.add(pluralize(hours, "ساعة واحدة", "ساعتان", "ساعات", "ساعة"))
        if (minutes > 0L && days == 0L) parts.add(pluralize(minutes, "دقيقة واحدة", "دقيقتان", "دقائق", "دقيقة"))
        return parts.joinToString(" و ")
    }

    private fun pluralize(
        n: Long,
        one: String,
        two: String,
        few: String,
        many: String
    ): String = when {
        n == 1L -> one
        n == 2L -> two
        n in 3L..10L -> "$n $few"
        else -> "$n $many"
    }
}
