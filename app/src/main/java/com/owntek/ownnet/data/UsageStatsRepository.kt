package com.owntek.ownnet.data

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import com.owntek.ownnet.util.ArabicLocale
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class StatsPeriod {
    TODAY,
    YESTERDAY,
    LAST_7_DAYS,
    LAST_30_DAYS,
    THIS_MONTH,
    LAST_MONTH,
    CUSTOM
}

enum class StatsNetworkFilter { ALL, WIFI, MOBILE }

enum class TimelineGranularity { HOURLY, DAILY, WEEKLY }

enum class AppUsageSort { TOTAL, WIFI, MOBILE, DOWNLOAD, UPLOAD, BACKGROUND }

data class NetworkBreakdown(
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val rxPackets: Long = 0L,
    val txPackets: Long = 0L,
    val foregroundBytes: Long = 0L,
    val backgroundBytes: Long = 0L,
    val roamingBytes: Long = 0L
) {
    val totalBytes: Long get() = rxBytes + txBytes
    val totalPackets: Long get() = rxPackets + txPackets
}

data class TimelineBucket(
    val startMs: Long,
    val endMs: Long,
    val shortLabel: String,
    val dateLabel: String,
    val timeLabel: String,
    val fullLabel: String,
    val wifiRx: Long,
    val wifiTx: Long,
    val mobileRx: Long,
    val mobileTx: Long,
    val wifiPackets: Long = 0L,
    val mobilePackets: Long = 0L
) {
    val wifiTotal: Long get() = wifiRx + wifiTx
    val mobileTotal: Long get() = mobileRx + mobileTx
    val totalRx: Long get() = wifiRx + mobileRx
    val totalTx: Long get() = wifiTx + mobileTx
    val totalPackets: Long get() = wifiPackets + mobilePackets
    val total: Long get() = wifiTotal + mobileTotal

    fun totalFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> total
        StatsNetworkFilter.WIFI -> wifiTotal
        StatsNetworkFilter.MOBILE -> mobileTotal
    }

    fun rxFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalRx
        StatsNetworkFilter.WIFI -> wifiRx
        StatsNetworkFilter.MOBILE -> mobileRx
    }

    fun txFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalTx
        StatsNetworkFilter.WIFI -> wifiTx
        StatsNetworkFilter.MOBILE -> mobileTx
    }
}

data class AppUsageEntry(
    val uid: Int,
    val packageName: String,
    val appName: String,
    val isSystem: Boolean,
    val wifiRx: Long,
    val wifiTx: Long,
    val wifiFg: Long,
    val wifiBg: Long,
    val wifiPackets: Long,
    val mobileRx: Long,
    val mobileTx: Long,
    val mobileFg: Long,
    val mobileBg: Long,
    val mobileRoaming: Long,
    val mobilePackets: Long
) {
    val wifiTotal: Long get() = wifiRx + wifiTx
    val mobileTotal: Long get() = mobileRx + mobileTx
    val totalRx: Long get() = wifiRx + mobileRx
    val totalTx: Long get() = wifiTx + mobileTx
    val totalFg: Long get() = wifiFg + mobileFg
    val totalBg: Long get() = wifiBg + mobileBg
    val totalPackets: Long get() = wifiPackets + mobilePackets
    val total: Long get() = wifiTotal + mobileTotal

    fun totalFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> total
        StatsNetworkFilter.WIFI -> wifiTotal
        StatsNetworkFilter.MOBILE -> mobileTotal
    }

    fun rxFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalRx
        StatsNetworkFilter.WIFI -> wifiRx
        StatsNetworkFilter.MOBILE -> mobileRx
    }

    fun txFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalTx
        StatsNetworkFilter.WIFI -> wifiTx
        StatsNetworkFilter.MOBILE -> mobileTx
    }

    fun fgFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalFg
        StatsNetworkFilter.WIFI -> wifiFg
        StatsNetworkFilter.MOBILE -> mobileFg
    }

    fun bgFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalBg
        StatsNetworkFilter.WIFI -> wifiBg
        StatsNetworkFilter.MOBILE -> mobileBg
    }

    fun packetsFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalPackets
        StatsNetworkFilter.WIFI -> wifiPackets
        StatsNetworkFilter.MOBILE -> mobilePackets
    }
}

data class UsageReport(
    val startMs: Long,
    val endMs: Long,
    val granularity: TimelineGranularity,
    val wifi: NetworkBreakdown,
    val mobile: NetworkBreakdown,
    val previousPeriodWifiTotal: Long,
    val previousPeriodMobileTotal: Long,
    val timeline: List<TimelineBucket>,
    val appUsages: List<AppUsageEntry>,
    val queriedAtMs: Long = System.currentTimeMillis()
) {
    val totalRx: Long get() = wifi.rxBytes + mobile.rxBytes
    val totalTx: Long get() = wifi.txBytes + mobile.txBytes
    val grandTotal: Long get() = wifi.totalBytes + mobile.totalBytes
    val totalFg: Long get() = wifi.foregroundBytes + mobile.foregroundBytes
    val totalBg: Long get() = wifi.backgroundBytes + mobile.backgroundBytes
    val totalPackets: Long get() = wifi.totalPackets + mobile.totalPackets

    fun totalFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> grandTotal
        StatsNetworkFilter.WIFI -> wifi.totalBytes
        StatsNetworkFilter.MOBILE -> mobile.totalBytes
    }

    fun rxFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalRx
        StatsNetworkFilter.WIFI -> wifi.rxBytes
        StatsNetworkFilter.MOBILE -> mobile.rxBytes
    }

    fun txFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalTx
        StatsNetworkFilter.WIFI -> wifi.txBytes
        StatsNetworkFilter.MOBILE -> mobile.txBytes
    }

    fun fgFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalFg
        StatsNetworkFilter.WIFI -> wifi.foregroundBytes
        StatsNetworkFilter.MOBILE -> mobile.foregroundBytes
    }

    fun bgFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalBg
        StatsNetworkFilter.WIFI -> wifi.backgroundBytes
        StatsNetworkFilter.MOBILE -> mobile.backgroundBytes
    }

    fun packetsFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> totalPackets
        StatsNetworkFilter.WIFI -> wifi.totalPackets
        StatsNetworkFilter.MOBILE -> mobile.totalPackets
    }

    fun rxPacketsFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> wifi.rxPackets + mobile.rxPackets
        StatsNetworkFilter.WIFI -> wifi.rxPackets
        StatsNetworkFilter.MOBILE -> mobile.rxPackets
    }

    fun txPacketsFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> wifi.txPackets + mobile.txPackets
        StatsNetworkFilter.WIFI -> wifi.txPackets
        StatsNetworkFilter.MOBILE -> mobile.txPackets
    }

    fun previousTotalFor(filter: StatsNetworkFilter): Long = when (filter) {
        StatsNetworkFilter.ALL -> previousPeriodWifiTotal + previousPeriodMobileTotal
        StatsNetworkFilter.WIFI -> previousPeriodWifiTotal
        StatsNetworkFilter.MOBILE -> previousPeriodMobileTotal
    }

    fun deltaPercentFor(filter: StatsNetworkFilter): Double? {
        val prev = previousTotalFor(filter)
        if (prev <= 0L) return null
        val cur = totalFor(filter)
        return ((cur - prev).toDouble() / prev.toDouble()) * 100.0
    }

    fun peakBucketFor(filter: StatsNetworkFilter): TimelineBucket? =
        timeline.maxByOrNull { it.totalFor(filter) }?.takeIf { it.totalFor(filter) > 0L }

    fun activeBucketsCountFor(filter: StatsNetworkFilter): Int =
        timeline.count { it.totalFor(filter) > 0L }

    fun averageActiveSlotFor(filter: StatsNetworkFilter): Long {
        val active = activeBucketsCountFor(filter)
        return if (active > 0) totalFor(filter) / active else 0L
    }
}

/**
 * مستودع إحصائيات الشبكة المعتمد كلياً على إحصائيات نظام أندرويد الرسمية (NetworkStatsManager)
 * بدون أي خدمة تسجيل تعمل في الخلفية — يتم الاستعلام المباشر عند الطلب فقط.
 */
object UsageStatsRepository {

    private const val ONE_HOUR_MS = 3_600_000L
    private const val ONE_DAY_MS = 24L * ONE_HOUR_MS
    private const val MAX_AUTO_HOURLY_SPAN_MS = 36L * ONE_HOUR_MS
    private const val MAX_MANUAL_HOURLY_SPAN_MS = 72L * ONE_HOUR_MS
    private const val MAX_DAILY_SPAN_MS = 62L * ONE_DAY_MS

    /** كاش مؤقت لمعلومات الـ UID لتجنب استدعاءات PackageManager المتكررة عند تغيير الفترات أو الفلاتر. */
    private val uidInfoCache = ConcurrentHashMap<Int, Triple<String, String, Boolean>>()

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M

    fun hasUsageAccess(context: Context): Boolean {
        if (!isSupported()) return false
        return runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    fun computeRange(
        period: StatsPeriod,
        customStartMs: Long,
        customEndMs: Long
    ): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance()
        return when (period) {
            StatsPeriod.TODAY -> {
                cal.setToStartOfDay()
                cal.timeInMillis to now
            }
            StatsPeriod.YESTERDAY -> {
                cal.add(Calendar.DAY_OF_YEAR, -1)
                cal.setToStartOfDay()
                val start = cal.timeInMillis
                cal.setToEndOfDay()
                start to cal.timeInMillis
            }
            StatsPeriod.LAST_7_DAYS -> {
                cal.add(Calendar.DAY_OF_YEAR, -6)
                cal.setToStartOfDay()
                cal.timeInMillis to now
            }
            StatsPeriod.LAST_30_DAYS -> {
                cal.add(Calendar.DAY_OF_YEAR, -29)
                cal.setToStartOfDay()
                cal.timeInMillis to now
            }
            StatsPeriod.THIS_MONTH -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.setToStartOfDay()
                cal.timeInMillis to now
            }
            StatsPeriod.LAST_MONTH -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.add(Calendar.MONTH, -1)
                cal.setToStartOfDay()
                val start = cal.timeInMillis
                cal.set(Calendar.DAY_OF_MONTH, cal.getActualMaximum(Calendar.DAY_OF_MONTH))
                cal.setToEndOfDay()
                start to cal.timeInMillis
            }
            StatsPeriod.CUSTOM -> {
                val s = minOf(customStartMs, customEndMs).coerceAtMost(now)
                val e = maxOf(customStartMs, customEndMs).coerceAtMost(now)
                s to e.coerceAtLeast(s + 60_000L)
            }
        }
    }

    fun canToggleHourlyManually(startMs: Long, endMs: Long): Boolean {
        val span = (endMs - startMs).coerceAtLeast(0L)
        return span in (20L * ONE_HOUR_MS)..MAX_MANUAL_HOURLY_SPAN_MS
    }

    fun resolveGranularity(
        startMs: Long,
        endMs: Long,
        override: TimelineGranularity?
    ): TimelineGranularity {
        val span = (endMs - startMs).coerceAtLeast(0L)
        if (override != null) {
            if (override == TimelineGranularity.HOURLY && span <= MAX_MANUAL_HOURLY_SPAN_MS) {
                return TimelineGranularity.HOURLY
            }
            if (override == TimelineGranularity.DAILY && span <= 95L * ONE_DAY_MS) {
                return TimelineGranularity.DAILY
            }
            if (override == TimelineGranularity.WEEKLY && span > 7L * ONE_DAY_MS) {
                return TimelineGranularity.WEEKLY
            }
        }
        return when {
            span <= MAX_AUTO_HOURLY_SPAN_MS -> TimelineGranularity.HOURLY
            span <= MAX_DAILY_SPAN_MS -> TimelineGranularity.DAILY
            else -> TimelineGranularity.WEEKLY
        }
    }

    /**
     * يحرك الفترة الزمنية خطوة للخلف (-1) أو للأمام (+1) مع احترام عدم تجاوز الوقت الحالي.
     */
    fun shiftRange(
        period: StatsPeriod,
        currentStartMs: Long,
        currentEndMs: Long,
        direction: Int
    ): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val dir = if (direction < 0) -1 else 1
        val span = (currentEndMs - currentStartMs).coerceAtLeast(ONE_HOUR_MS)

        // إذا كانت الفترة شهراً كاملاً، نحرك بشهر تقويمي
        if (period == StatsPeriod.THIS_MONTH || period == StatsPeriod.LAST_MONTH) {
            val cal = Calendar.getInstance().apply {
                timeInMillis = currentStartMs
                set(Calendar.DAY_OF_MONTH, 1)
                add(Calendar.MONTH, dir)
                setToStartOfDay()
            }
            val newStart = cal.timeInMillis
            if (newStart > now) return currentStartMs to currentEndMs
            cal.set(Calendar.DAY_OF_MONTH, cal.getActualMaximum(Calendar.DAY_OF_MONTH))
            cal.setToEndOfDay()
            val newEnd = cal.timeInMillis.coerceAtMost(now)
            return newStart to newEnd
        }

        // إذا كانت الفترة يوماً واحداً (اليوم / أمس / يوم مخصص <= 25 ساعة)، نحرك يوماً كاملاً
        if (span <= 25L * ONE_HOUR_MS &&
            (period == StatsPeriod.TODAY || period == StatsPeriod.YESTERDAY || isAlignedSingleDay(currentStartMs, currentEndMs))
        ) {
            val cal = Calendar.getInstance().apply {
                timeInMillis = currentStartMs
                add(Calendar.DAY_OF_YEAR, dir)
                setToStartOfDay()
            }
            val newStart = cal.timeInMillis
            if (newStart > now) return currentStartMs to currentEndMs
            cal.setToEndOfDay()
            val newEnd = cal.timeInMillis.coerceAtMost(now)
            return newStart to newEnd
        }

        val stepMs = when (period) {
            StatsPeriod.LAST_7_DAYS -> 7L * ONE_DAY_MS
            StatsPeriod.LAST_30_DAYS -> 30L * ONE_DAY_MS
            else -> span + 1000L
        }
        val newStart = currentStartMs + dir * stepMs
        if (newStart >= now) return currentStartMs to currentEndMs
        val newEnd = (currentEndMs + dir * stepMs).coerceAtMost(now)
        return newStart to newEnd.coerceAtLeast(newStart + 60_000L)
    }

    private fun isAlignedSingleDay(startMs: Long, endMs: Long): Boolean {
        val c1 = Calendar.getInstance().apply { timeInMillis = startMs }
        val c2 = Calendar.getInstance().apply { timeInMillis = endMs }
        return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
            c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR) &&
            c1.get(Calendar.HOUR_OF_DAY) == 0 &&
            c1.get(Calendar.MINUTE) == 0
    }

    @RequiresApi(Build.VERSION_CODES.M)
    @Suppress("DEPRECATION")
    fun querySystemReport(
        context: Context,
        startMs: Long,
        endMs: Long,
        granularityOverride: TimelineGranularity? = null
    ): UsageReport {
        val safeEnd = endMs.coerceAtLeast(startMs + 1000L)
        val granularity = resolveGranularity(startMs, safeEnd, granularityOverride)
        val windows = buildTimeWindows(startMs, safeEnd, granularity)
        val nsm = context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager

        // 1) إجمالي الجهاز من النظام (واي فاي + بيانات الجوال)
        val wifiSummary = queryDeviceSummary(nsm, ConnectivityManager.TYPE_WIFI, startMs, safeEnd)
        val mobileSummary = queryDeviceSummary(nsm, ConnectivityManager.TYPE_MOBILE, startMs, safeEnd)

        // 2) مقارنة مع الفترة السابقة المساوية في الطول
        val spanMs = (safeEnd - startMs).coerceAtLeast(1000L)
        val prevEnd = startMs
        val prevStart = (startMs - spanMs).coerceAtLeast(0L)
        val prevWifi = queryDeviceSummary(nsm, ConnectivityManager.TYPE_WIFI, prevStart, prevEnd)
        val prevMobile = queryDeviceSummary(nsm, ConnectivityManager.TYPE_MOBILE, prevStart, prevEnd)

        // 3) التوزيع الزمني حسب الفترات (ساعة / يوم / أسبوع):
        // عند كثرة الفترات (> 10)، نستخدم استعلاماً واحداً (queryDetails) بدلاً من عشرات استعلامات IPC المتسلسلة
        val timeline = if (windows.size > 10) {
            buildTimelineViaSingleQuery(nsm, startMs, safeEnd, windows, wifiSummary, mobileSummary)
        } else {
            windows.map { w ->
                val wStats = queryDeviceSummary(nsm, ConnectivityManager.TYPE_WIFI, w.startMs, w.endMs)
                val mStats = queryDeviceSummary(nsm, ConnectivityManager.TYPE_MOBILE, w.startMs, w.endMs)
                TimelineBucket(
                    startMs = w.startMs,
                    endMs = w.endMs,
                    shortLabel = w.shortLabel,
                    dateLabel = w.dateLabel,
                    timeLabel = w.timeLabel,
                    fullLabel = w.fullLabel,
                    wifiRx = wStats.rxBytes,
                    wifiTx = wStats.txBytes,
                    mobileRx = mStats.rxBytes,
                    mobileTx = mStats.txBytes,
                    wifiPackets = wStats.rxPackets + wStats.txPackets,
                    mobilePackets = mStats.rxPackets + mStats.txPackets
                )
            }
        }

        // 4) تفاصيل كل تطبيق + حالة الواجهة/الخلفية والتجوال
        val wifiPerUid = queryPerUidDetailed(nsm, ConnectivityManager.TYPE_WIFI, startMs, safeEnd)
        val mobilePerUid = queryPerUidDetailed(nsm, ConnectivityManager.TYPE_MOBILE, startMs, safeEnd)
        val appUsages = buildAppUsageList(context.packageManager, wifiPerUid, mobilePerUid)

        val wifiFgSum = wifiPerUid.values.sumOf { it.fgBytes }
        val wifiBgSum = wifiPerUid.values.sumOf { it.bgBytes }
        val wifiUidRx = wifiPerUid.values.sumOf { it.rxBytes }
        val wifiUidTx = wifiPerUid.values.sumOf { it.txBytes }

        val mobileFgSum = mobilePerUid.values.sumOf { it.fgBytes }
        val mobileBgSum = mobilePerUid.values.sumOf { it.bgBytes }
        val mobileRoamingSum = mobilePerUid.values.sumOf { it.roamingBytes }
        val mobileUidRx = mobilePerUid.values.sumOf { it.rxBytes }
        val mobileUidTx = mobilePerUid.values.sumOf { it.txBytes }

        val wifiBreakdown = NetworkBreakdown(
            rxBytes = maxOf(wifiSummary.rxBytes, if (wifiSummary.rxBytes == 0L) wifiUidRx else 0L),
            txBytes = maxOf(wifiSummary.txBytes, if (wifiSummary.txBytes == 0L) wifiUidTx else 0L),
            rxPackets = wifiSummary.rxPackets,
            txPackets = wifiSummary.txPackets,
            foregroundBytes = wifiFgSum,
            backgroundBytes = wifiBgSum,
            roamingBytes = 0L
        )
        val mobileBreakdown = NetworkBreakdown(
            rxBytes = maxOf(mobileSummary.rxBytes, if (mobileSummary.rxBytes == 0L) mobileUidRx else 0L),
            txBytes = maxOf(mobileSummary.txBytes, if (mobileSummary.txBytes == 0L) mobileUidTx else 0L),
            rxPackets = mobileSummary.rxPackets,
            txPackets = mobileSummary.txPackets,
            foregroundBytes = mobileFgSum,
            backgroundBytes = mobileBgSum,
            roamingBytes = mobileRoamingSum
        )

        return UsageReport(
            startMs = startMs,
            endMs = safeEnd,
            granularity = granularity,
            wifi = wifiBreakdown,
            mobile = mobileBreakdown,
            previousPeriodWifiTotal = prevWifi.rxBytes + prevWifi.txBytes,
            previousPeriodMobileTotal = prevMobile.rxBytes + prevMobile.txBytes,
            timeline = timeline,
            appUsages = appUsages
        )
    }

    /**
     * استعلام فوري عند الطلب لتطبيقات فترة زمنية محددة (ساعة أو يوم معيّن) عند النقر عليها.
     */
    @RequiresApi(Build.VERSION_CODES.M)
    @Suppress("DEPRECATION")
    fun queryAppsForWindow(
        context: Context,
        startMs: Long,
        endMs: Long
    ): List<AppUsageEntry> {
        val safeEnd = endMs.coerceAtLeast(startMs + 1000L)
        val nsm = context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val wifiPerUid = queryPerUidDetailed(nsm, ConnectivityManager.TYPE_WIFI, startMs, safeEnd)
        val mobilePerUid = queryPerUidDetailed(nsm, ConnectivityManager.TYPE_MOBILE, startMs, safeEnd)
        return buildAppUsageList(context.packageManager, wifiPerUid, mobilePerUid)
    }

    /**
     * استعلام فوري عند الطلب للتوزيع الزمني الخاص بتطبيق معين داخل الفترة المختارة.
     */
    @RequiresApi(Build.VERSION_CODES.M)
    @Suppress("DEPRECATION")
    fun queryAppTimeline(
        context: Context,
        uid: Int,
        startMs: Long,
        endMs: Long,
        granularity: TimelineGranularity
    ): List<TimelineBucket> {
        val safeEnd = endMs.coerceAtLeast(startMs + 1000L)
        val windows = buildTimeWindows(startMs, safeEnd, granularity)
        if (windows.isEmpty()) return emptyList()

        val nsm = context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val wifiRxArr = LongArray(windows.size)
        val wifiTxArr = LongArray(windows.size)
        val mobRxArr = LongArray(windows.size)
        val mobTxArr = LongArray(windows.size)

        accumulateUidDetailsIntoWindows(
            nsm = nsm,
            networkType = ConnectivityManager.TYPE_WIFI,
            uid = uid,
            startMs = startMs,
            endMs = safeEnd,
            windows = windows,
            rxOut = wifiRxArr,
            txOut = wifiTxArr
        )
        accumulateUidDetailsIntoWindows(
            nsm = nsm,
            networkType = ConnectivityManager.TYPE_MOBILE,
            uid = uid,
            startMs = startMs,
            endMs = safeEnd,
            windows = windows,
            rxOut = mobRxArr,
            txOut = mobTxArr
        )

        return windows.mapIndexed { idx, w ->
            TimelineBucket(
                startMs = w.startMs,
                endMs = w.endMs,
                shortLabel = w.shortLabel,
                dateLabel = w.dateLabel,
                timeLabel = w.timeLabel,
                fullLabel = w.fullLabel,
                wifiRx = wifiRxArr[idx],
                wifiTx = wifiTxArr[idx],
                mobileRx = mobRxArr[idx],
                mobileTx = mobTxArr[idx]
            )
        }
    }

    private data class DeviceSummaryRaw(
        val rxBytes: Long = 0L,
        val txBytes: Long = 0L,
        val rxPackets: Long = 0L,
        val txPackets: Long = 0L
    )

    private data class UidAcc(
        var rxBytes: Long = 0L,
        var txBytes: Long = 0L,
        var rxPackets: Long = 0L,
        var txPackets: Long = 0L,
        var fgBytes: Long = 0L,
        var bgBytes: Long = 0L,
        var roamingBytes: Long = 0L
    )

    private data class TimeWindow(
        val startMs: Long,
        val endMs: Long,
        val shortLabel: String,
        val dateLabel: String,
        val timeLabel: String,
        val fullLabel: String
    )

    @RequiresApi(Build.VERSION_CODES.M)
    private fun queryDeviceSummary(
        nsm: NetworkStatsManager,
        networkType: Int,
        startMs: Long,
        endMs: Long
    ): DeviceSummaryRaw {
        fun execute(subscriberId: String?): DeviceSummaryRaw {
            val bucket = nsm.querySummaryForDevice(networkType, subscriberId, startMs, endMs)
            return DeviceSummaryRaw(
                rxBytes = (bucket?.rxBytes ?: 0L).coerceAtLeast(0L),
                txBytes = (bucket?.txBytes ?: 0L).coerceAtLeast(0L),
                rxPackets = (bucket?.rxPackets ?: 0L).coerceAtLeast(0L),
                txPackets = (bucket?.txPackets ?: 0L).coerceAtLeast(0L)
            )
        }
        return runCatching { execute(null) }
            .recoverCatching { execute("") }
            .getOrDefault(DeviceSummaryRaw())
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun queryPerUidDetailed(
        nsm: NetworkStatsManager,
        networkType: Int,
        startMs: Long,
        endMs: Long
    ): Map<Int, UidAcc> {
        fun execute(subscriberId: String?): Map<Int, UidAcc> {
            val acc = HashMap<Int, UidAcc>()
            val stats = nsm.querySummary(networkType, subscriberId, startMs, endMs)
            try {
                val bucket = NetworkStats.Bucket()
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket)
                    val rx = bucket.rxBytes.coerceAtLeast(0L)
                    val tx = bucket.txBytes.coerceAtLeast(0L)
                    if (rx == 0L && tx == 0L) continue

                    val entry = acc.getOrPut(bucket.uid) { UidAcc() }
                    val total = rx + tx
                    entry.rxBytes += rx
                    entry.txBytes += tx
                    entry.rxPackets += bucket.rxPackets.coerceAtLeast(0L)
                    entry.txPackets += bucket.txPackets.coerceAtLeast(0L)

                    if (bucket.state == NetworkStats.Bucket.STATE_FOREGROUND) {
                        entry.fgBytes += total
                    } else {
                        // STATE_DEFAULT يمثل استهلاك الخلفية / الحالة الافتراضية في Android NetworkStats
                        entry.bgBytes += total
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                        bucket.roaming == NetworkStats.Bucket.ROAMING_YES
                    ) {
                        entry.roamingBytes += total
                    }
                }
            } finally {
                stats.close()
            }
            return acc
        }
        return runCatching { execute(null) }
            .recoverCatching { execute("") }
            .getOrDefault(emptyMap())
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun accumulateUidDetailsIntoWindows(
        nsm: NetworkStatsManager,
        networkType: Int,
        uid: Int,
        startMs: Long,
        endMs: Long,
        windows: List<TimeWindow>,
        rxOut: LongArray,
        txOut: LongArray
    ) {
        fun execute(subscriberId: String?) {
            val stats = nsm.queryDetailsForUid(networkType, subscriberId, startMs, endMs, uid)
            try {
                val bucket = NetworkStats.Bucket()
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket)
                    val rx = bucket.rxBytes.coerceAtLeast(0L)
                    val tx = bucket.txBytes.coerceAtLeast(0L)
                    if (rx == 0L && tx == 0L) continue

                    val bStart = bucket.startTimeStamp
                    val bEnd = bucket.endTimeStamp.coerceAtLeast(bStart + 1L)
                    val bDuration = (bEnd - bStart).toDouble()

                    for (i in windows.indices) {
                        val w = windows[i]
                        if (w.endMs <= bStart || w.startMs >= bEnd) continue
                        val overlapStart = maxOf(w.startMs, bStart)
                        val overlapEnd = minOf(w.endMs, bEnd)
                        val overlap = (overlapEnd - overlapStart).coerceAtLeast(0L)
                        if (overlap <= 0L) continue
                        val ratio = (overlap / bDuration).coerceIn(0.0, 1.0)
                        rxOut[i] += (rx * ratio).toLong()
                        txOut[i] += (tx * ratio).toLong()
                    }
                }
            } finally {
                stats.close()
            }
        }
        runCatching { execute(null) }.recoverCatching { execute("") }
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun buildAppUsageList(
        pm: PackageManager,
        wifiPerUid: Map<Int, UidAcc>,
        mobilePerUid: Map<Int, UidAcc>
    ): List<AppUsageEntry> {
        val allUids = (wifiPerUid.keys + mobilePerUid.keys).toSet()
        return allUids.mapNotNull { uid ->
            val w = wifiPerUid[uid]
            val m = mobilePerUid[uid]
            val wRx = w?.rxBytes ?: 0L
            val wTx = w?.txBytes ?: 0L
            val mRx = m?.rxBytes ?: 0L
            val mTx = m?.txBytes ?: 0L
            if (wRx + wTx + mRx + mTx <= 0L) return@mapNotNull null

            val (pkg, name, isSystem) = resolveUidInfo(pm, uid)
            AppUsageEntry(
                uid = uid,
                packageName = pkg,
                appName = name,
                isSystem = isSystem,
                wifiRx = wRx,
                wifiTx = wTx,
                wifiFg = w?.fgBytes ?: 0L,
                wifiBg = w?.bgBytes ?: 0L,
                wifiPackets = (w?.rxPackets ?: 0L) + (w?.txPackets ?: 0L),
                mobileRx = mRx,
                mobileTx = mTx,
                mobileFg = m?.fgBytes ?: 0L,
                mobileBg = m?.bgBytes ?: 0L,
                mobileRoaming = m?.roamingBytes ?: 0L,
                mobilePackets = (m?.rxPackets ?: 0L) + (m?.txPackets ?: 0L)
            )
        }.sortedByDescending { it.total }
    }

    @RequiresApi(Build.VERSION_CODES.M)
    @Suppress("DEPRECATION")
    private fun buildTimelineViaSingleQuery(
        nsm: NetworkStatsManager,
        startMs: Long,
        endMs: Long,
        windows: List<TimeWindow>,
        wifiSummary: DeviceSummaryRaw,
        mobileSummary: DeviceSummaryRaw
    ): List<TimelineBucket> {
        val n = windows.size
        val wRx = LongArray(n); val wTx = LongArray(n); val wPkts = LongArray(n)
        val mRx = LongArray(n); val mTx = LongArray(n); val mPkts = LongArray(n)

        val wifiOk = accumulateAllDetailsIntoWindows(nsm, ConnectivityManager.TYPE_WIFI, startMs, endMs, windows, wRx, wTx, wPkts)
        val mobOk = accumulateAllDetailsIntoWindows(nsm, ConnectivityManager.TYPE_MOBILE, startMs, endMs, windows, mRx, mTx, mPkts)

        val wifiSumFromDetails = wRx.sum() + wTx.sum()
        val mobSumFromDetails = mRx.sum() + mTx.sum()
        val wifiTotalExpected = wifiSummary.rxBytes + wifiSummary.txBytes
        val mobTotalExpected = mobileSummary.rxBytes + mobileSummary.txBytes

        // احتياطي تلقائي في حال لم يُرجع queryDetails بيانات على جهاز معيّن رغم وجود استهلاك
        if ((!wifiOk && wifiTotalExpected > 0L) || (wifiTotalExpected > 0L && wifiSumFromDetails == 0L)) {
            for (i in windows.indices) {
                val s = queryDeviceSummary(nsm, ConnectivityManager.TYPE_WIFI, windows[i].startMs, windows[i].endMs)
                wRx[i] = s.rxBytes; wTx[i] = s.txBytes; wPkts[i] = s.rxPackets + s.txPackets
            }
        }
        if ((!mobOk && mobTotalExpected > 0L) || (mobTotalExpected > 0L && mobSumFromDetails == 0L)) {
            for (i in windows.indices) {
                val s = queryDeviceSummary(nsm, ConnectivityManager.TYPE_MOBILE, windows[i].startMs, windows[i].endMs)
                mRx[i] = s.rxBytes; mTx[i] = s.txBytes; mPkts[i] = s.rxPackets + s.txPackets
            }
        }

        return windows.mapIndexed { idx, w ->
            TimelineBucket(
                startMs = w.startMs,
                endMs = w.endMs,
                shortLabel = w.shortLabel,
                dateLabel = w.dateLabel,
                timeLabel = w.timeLabel,
                fullLabel = w.fullLabel,
                wifiRx = wRx[idx],
                wifiTx = wTx[idx],
                mobileRx = mRx[idx],
                mobileTx = mTx[idx],
                wifiPackets = wPkts[idx],
                mobilePackets = mPkts[idx]
            )
        }
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun accumulateAllDetailsIntoWindows(
        nsm: NetworkStatsManager,
        networkType: Int,
        startMs: Long,
        endMs: Long,
        windows: List<TimeWindow>,
        rxOut: LongArray,
        txOut: LongArray,
        pktsOut: LongArray
    ): Boolean {
        fun execute(subscriberId: String?): Boolean {
            val stats = nsm.queryDetails(networkType, subscriberId, startMs, endMs)
            try {
                val bucket = NetworkStats.Bucket()
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket)
                    val rx = bucket.rxBytes.coerceAtLeast(0L)
                    val tx = bucket.txBytes.coerceAtLeast(0L)
                    if (rx == 0L && tx == 0L) continue
                    val pkts = bucket.rxPackets.coerceAtLeast(0L) + bucket.txPackets.coerceAtLeast(0L)

                    val bStart = bucket.startTimeStamp
                    val bEnd = bucket.endTimeStamp.coerceAtLeast(bStart + 1L)
                    val bDuration = (bEnd - bStart).toDouble()

                    for (i in windows.indices) {
                        val w = windows[i]
                        if (w.endMs <= bStart || w.startMs >= bEnd) continue
                        val overlapStart = maxOf(w.startMs, bStart)
                        val overlapEnd = minOf(w.endMs, bEnd)
                        val overlap = (overlapEnd - overlapStart).coerceAtLeast(0L)
                        if (overlap <= 0L) continue
                        val ratio = (overlap / bDuration).coerceIn(0.0, 1.0)
                        rxOut[i] += (rx * ratio).toLong()
                        txOut[i] += (tx * ratio).toLong()
                        pktsOut[i] += (pkts * ratio).toLong()
                    }
                }
            } finally {
                stats.close()
            }
            return true
        }
        return runCatching { execute(null) }
            .recoverCatching { execute("") }
            .getOrDefault(false)
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun resolveUidInfo(pm: PackageManager, uid: Int): Triple<String, String, Boolean> {
        uidInfoCache[uid]?.let { return it }
        val resolved = when (uid) {
            NetworkStats.Bucket.UID_TETHERING -> Triple("system", "نقطة الاتصال", true)
            NetworkStats.Bucket.UID_REMOVED -> Triple("system", "تطبيقات محذوفة", true)
            0, Process.SYSTEM_UID -> Triple("system", "نظام أندرويد", true)
            else -> {
                if (uid < 0) Triple("system", "خدمات النظام", true)
                else {
                    val packages = runCatching { pm.getPackagesForUid(uid) }.getOrNull()
                    val pkg = packages?.firstOrNull()
                    if (pkg == null) {
                        Triple("uid:$uid", "عملية النظام ($uid)", true)
                    } else {
                        val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                        val label = if (appInfo != null) {
                            runCatching { pm.getApplicationLabel(appInfo).toString() }.getOrDefault(pkg)
                        } else {
                            pkg
                        }
                        val isSystem = appInfo == null || (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        Triple(pkg, label, isSystem)
                    }
                }
            }
        }
        if (uidInfoCache.size > 1024) uidInfoCache.clear()
        uidInfoCache[uid] = resolved
        return resolved
    }

    private fun buildTimeWindows(
        startMs: Long,
        endMs: Long,
        granularity: TimelineGranularity
    ): List<TimeWindow> {
        val hourFmt = SimpleDateFormat("HH:mm", Locale.US)
        val shortDayFmt = SimpleDateFormat("dd/MM", Locale.US)
        val dateOnlyFmt = SimpleDateFormat("dd/MM/yyyy", Locale.US)
        val fullDayNameFmt = SimpleDateFormat("EEEE", ArabicLocale.locale)
        val shortDayNameFmt = SimpleDateFormat("EEE", ArabicLocale.locale)

        val windows = mutableListOf<TimeWindow>()
        val cal = Calendar.getInstance().apply { timeInMillis = startMs }

        when (granularity) {
            TimelineGranularity.HOURLY -> {
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                while (cal.timeInMillis < endMs) {
                    val wStart = maxOf(cal.timeInMillis, startMs)
                    cal.add(Calendar.HOUR_OF_DAY, 1)
                    val wEnd = minOf(cal.timeInMillis, endMs)
                    val startDate = Date(wStart)
                    val startStr = hourFmt.format(startDate)
                    val endStr = hourFmt.format(Date(wEnd))
                    val dateStr = dateOnlyFmt.format(startDate)
                    val rangeStr = ArabicLocale.ltr("$startStr - $endStr")
                    windows.add(
                        TimeWindow(
                            startMs = wStart,
                            endMs = wEnd,
                            shortLabel = startStr,
                            dateLabel = "${shortDayNameFmt.format(startDate)} ${ArabicLocale.ltr(shortDayFmt.format(startDate))}",
                            timeLabel = rangeStr,
                            fullLabel = "${ArabicLocale.ltr(dateStr)}  •  $rangeStr"
                        )
                    )
                }
            }
            TimelineGranularity.DAILY -> {
                cal.setToStartOfDay()
                while (cal.timeInMillis < endMs) {
                    val wStart = maxOf(cal.timeInMillis, startMs)
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                    val wEnd = minOf(cal.timeInMillis, endMs)
                    val dayStart = Date(wStart)
                    val startTimeStr = hourFmt.format(dayStart)
                    val endTimeStr = hourFmt.format(Date((wEnd - 1000L).coerceAtLeast(wStart)))
                    val fullDayText = "${fullDayNameFmt.format(dayStart)} ${ArabicLocale.ltr(dateOnlyFmt.format(dayStart))}"
                    windows.add(
                        TimeWindow(
                            startMs = wStart,
                            endMs = wEnd,
                            shortLabel = shortDayFmt.format(dayStart),
                            dateLabel = fullDayText,
                            timeLabel = ArabicLocale.ltr("$startTimeStr - $endTimeStr"),
                            fullLabel = fullDayText
                        )
                    )
                }
            }
            TimelineGranularity.WEEKLY -> {
                cal.setToStartOfDay()
                while (cal.timeInMillis < endMs) {
                    val wStart = maxOf(cal.timeInMillis, startMs)
                    cal.add(Calendar.DAY_OF_YEAR, 7)
                    val wEnd = minOf(cal.timeInMillis, endMs)
                    val startDate = Date(wStart)
                    val endDate = Date((wEnd - 1000L).coerceAtLeast(wStart))
                    val sShort = shortDayFmt.format(startDate)
                    val eShort = shortDayFmt.format(endDate)
                    windows.add(
                        TimeWindow(
                            startMs = wStart,
                            endMs = wEnd,
                            shortLabel = sShort,
                            dateLabel = "${ArabicLocale.ltr(sShort)} ← ${ArabicLocale.ltr(eShort)}",
                            timeLabel = "أسبوع",
                            fullLabel = "${ArabicLocale.ltr(dateOnlyFmt.format(startDate))} ← ${ArabicLocale.ltr(dateOnlyFmt.format(endDate))}"
                        )
                    )
                }
            }
        }
        return windows
    }

    private fun Calendar.setToStartOfDay() {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    private fun Calendar.setToEndOfDay() {
        set(Calendar.HOUR_OF_DAY, 23)
        set(Calendar.MINUTE, 59)
        set(Calendar.SECOND, 59)
        set(Calendar.MILLISECOND, 999)
    }
}
