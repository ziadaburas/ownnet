package com.owntek.ownnet.data

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToLong

enum class BandwidthUnit(val shortLabel: String, val arabicLabel: String, val bytesMultiplier: Long) {
    B_S("B/s", "بايت/ث (B/s)", 1L),
    KB_S("KB/s", "كيلوبايت/ث (KB/s)", 1024L),
    MB_S("MB/s", "ميجابايت/ث (MB/s)", 1024L * 1024L),
    GB_S("GB/s", "جيجابايت/ث (GB/s)", 1024L * 1024L * 1024L)
}

enum class SpeedLimitScope {
    PER_APP,
    SHARED
}

enum class LimiterAppSort {
    NAME_ASC,
    NAME_DESC,
    LIMITED_FIRST,
    UNLIMITED_FIRST
}

data class SpeedLimiterSettings(
    val enabled: Boolean = false,
    val downloadValue: String = "500",
    val downloadUnit: BandwidthUnit = BandwidthUnit.KB_S,
    val uploadValue: String = "250",
    val uploadUnit: BandwidthUnit = BandwidthUnit.KB_S,
    val scope: SpeedLimitScope = SpeedLimitScope.PER_APP,
    val exemptDns: Boolean = true,
    val limitedPackages: Set<String> = emptySet(),
    val appTypeFilter: AppTypeFilter = AppTypeFilter.ALL,
    val appSort: LimiterAppSort = LimiterAppSort.NAME_ASC
) {
    /** الحد بالبايت/ثانية للتحميل (0 يعني غير محدود). */
    val downloadLimitBytesPerSec: Long
        get() = parseBandwidthToBytesPerSec(downloadValue, downloadUnit)

    /** الحد بالبايت/ثانية للرفع (0 يعني غير محدود). */
    val uploadLimitBytesPerSec: Long
        get() = parseBandwidthToBytesPerSec(uploadValue, uploadUnit)

    companion object {
        private const val MAX_BYTES_PER_SEC = 10L * 1024L * 1024L * 1024L // 10 GB/s

        fun normalizeNumericInput(raw: String): String {
            val sb = StringBuilder()
            var hasDot = false
            for (ch in raw) {
                when (ch) {
                    in '0'..'9' -> sb.append(ch)
                    in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                    '.', ',', '٫' -> if (!hasDot) {
                        if (sb.isEmpty()) sb.append('0')
                        sb.append('.')
                        hasDot = true
                    }
                }
            }
            return sb.toString().take(12)
        }

        fun parseBandwidthToBytesPerSec(rawValue: String, unit: BandwidthUnit): Long {
            val normalized = normalizeNumericInput(rawValue)
            val parsed = normalized.toDoubleOrNull() ?: return 0L
            if (parsed <= 0.0 || !parsed.isFinite()) return 0L
            val bytes = parsed * unit.bytesMultiplier.toDouble()
            if (!bytes.isFinite() || bytes <= 0.0) return 0L
            return bytes.roundToLong().coerceIn(1L, MAX_BYTES_PER_SEC)
        }
    }
}

/**
 * مستودع إعدادات محدد سرعة الإنترنت (محفوظ محلياً في SharedPreferences ومشارك فورياً بين الواجهة وخدمة VPN).
 */
object SpeedLimiterRepository {

    private const val PREFS_NAME = "speed_limiter_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_DOWN_VAL = "down_val"
    private const val KEY_DOWN_UNIT = "down_unit"
    private const val KEY_UP_VAL = "up_val"
    private const val KEY_UP_UNIT = "up_unit"
    private const val KEY_SCOPE = "scope"
    private const val KEY_EXEMPT_DNS = "exempt_dns"
    private const val KEY_LIMITED_PKGS = "limited_packages"
    private const val KEY_APP_FILTER = "app_filter"
    private const val KEY_APP_SORT = "app_sort"

    private val _state = MutableStateFlow<SpeedLimiterSettings?>(null)

    fun state(context: Context): StateFlow<SpeedLimiterSettings> {
        ensureLoaded(context)
        @Suppress("UNCHECKED_CAST")
        return _state as StateFlow<SpeedLimiterSettings>
    }

    @Synchronized
    fun load(context: Context): SpeedLimiterSettings {
        val current = _state.value
        if (current != null) return current
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = SpeedLimiterSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            downloadValue = prefs.getString(KEY_DOWN_VAL, "500") ?: "500",
            downloadUnit = runCatching {
                BandwidthUnit.valueOf(prefs.getString(KEY_DOWN_UNIT, BandwidthUnit.KB_S.name) ?: BandwidthUnit.KB_S.name)
            }.getOrDefault(BandwidthUnit.KB_S),
            uploadValue = prefs.getString(KEY_UP_VAL, "250") ?: "250",
            uploadUnit = runCatching {
                BandwidthUnit.valueOf(prefs.getString(KEY_UP_UNIT, BandwidthUnit.KB_S.name) ?: BandwidthUnit.KB_S.name)
            }.getOrDefault(BandwidthUnit.KB_S),
            scope = runCatching {
                SpeedLimitScope.valueOf(prefs.getString(KEY_SCOPE, SpeedLimitScope.PER_APP.name) ?: SpeedLimitScope.PER_APP.name)
            }.getOrDefault(SpeedLimitScope.PER_APP),
            exemptDns = prefs.getBoolean(KEY_EXEMPT_DNS, true),
            limitedPackages = prefs.getStringSet(KEY_LIMITED_PKGS, emptySet())?.toSet() ?: emptySet(),
            appTypeFilter = runCatching {
                AppTypeFilter.valueOf(prefs.getString(KEY_APP_FILTER, AppTypeFilter.ALL.name) ?: AppTypeFilter.ALL.name)
            }.getOrDefault(AppTypeFilter.ALL),
            appSort = runCatching {
                LimiterAppSort.valueOf(prefs.getString(KEY_APP_SORT, LimiterAppSort.NAME_ASC.name) ?: LimiterAppSort.NAME_ASC.name)
            }.getOrDefault(LimiterAppSort.NAME_ASC)
        )
        _state.value = loaded
        return loaded
    }

    private fun ensureLoaded(context: Context) {
        if (_state.value == null) load(context)
    }

    @Synchronized
    fun update(context: Context, transform: (SpeedLimiterSettings) -> SpeedLimiterSettings): SpeedLimiterSettings {
        val next = transform(load(context))
        _state.value = next
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putString(KEY_DOWN_VAL, next.downloadValue)
            .putString(KEY_DOWN_UNIT, next.downloadUnit.name)
            .putString(KEY_UP_VAL, next.uploadValue)
            .putString(KEY_UP_UNIT, next.uploadUnit.name)
            .putString(KEY_SCOPE, next.scope.name)
            .putBoolean(KEY_EXEMPT_DNS, next.exemptDns)
            .putStringSet(KEY_LIMITED_PKGS, HashSet(next.limitedPackages))
            .putString(KEY_APP_FILTER, next.appTypeFilter.name)
            .putString(KEY_APP_SORT, next.appSort.name)
            .apply()
        return next
    }

    /** يحول أسماء الحزم المحددة إلى مجموعة UIDs فعلية لاستخدامها فائقة السرعة داخل محرك VPN. */
    fun resolveLimitedUids(context: Context, packages: Set<String>): Set<Int> {
        if (packages.isEmpty()) return emptySet()
        val pm = context.packageManager
        val result = HashSet<Int>(packages.size)
        for (pkg in packages) {
            runCatching {
                val info = pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
                if (info.uid > 0) result.add(info.uid)
            }.onFailure {
                runCatching {
                    val info = pm.getApplicationInfo(pkg, 0)
                    if (info.uid > 0) result.add(info.uid)
                }
            }
        }
        return result
    }
}
