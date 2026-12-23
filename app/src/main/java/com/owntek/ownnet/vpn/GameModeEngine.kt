package com.owntek.ownnet.vpn

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import com.owntek.ownnet.data.GameIsolationMode
import com.owntek.ownnet.data.GameModeRepository
import com.owntek.ownnet.data.GameModeSettings
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

/**
 * محرك «وضع الألعاب» (Game Mode QoS & Anti-Bufferbloat Engine):
 * - الألعاب المختارة تخرج أصلاً عبر المسار المباشر لنواة لينكس (addDisallowedApplication) بصفر تأخير VPN.
 * - كل ما يدخل نفق الـ VPN أثناء تفعيل وضع الألعاب هو حركة التطبيقات الأخرى في الخلفية:
 *   1) في وضع العزل الكامل (STRICT_BLOCK): تُمنع اتصالات الخلفية كلياً (باستثناء DNS الأساسي للنظام).
 *   2) في وضع الخنق الذكي (SMART_SQUEEZE):
 *      - حجب بروتوكول QUIC (UDP 443/80) عن الخلفية لإجبار التطبيقات الثقيلة على TCP المنضبط بنافذة ضيقة.
 *      - تحديد سقف لاتصالات TCP المتزامنة للخلفية لمنع امتلاء جدول NAT في الراوتر وضياع حزم اللعبة.
 *      - خنق إجمالي الخلفية إلى 32 KB/s تحميل و 16 KB/s رفع مع مخزن استقبال صغير 8 KB (صفر Bufferbloat).
 */
object GameModeEngine {

    private const val BG_DOWNLOAD_BYTES_PER_SEC = 32 * 1024L // 32 KB/s لكل برامج الخلفية مجتمعة
    private const val BG_UPLOAD_BYTES_PER_SEC = 16 * 1024L   // 16 KB/s لكل برامج الخلفية مجتمعة
    private const val BG_TCP_RCVBUF_BYTES = 8 * 1024         // 8 KB نافذة استقبال ضيقة تمنع تضخم طابور الراوتر
    private const val BG_UPLOAD_WINDOW_CAP = 4 * 1024        // 4 KB نافذة رفع معلنة للخلفية
    private const val MAX_CONCURRENT_BG_TCP_FLOWS = 24       // منع عواصف الاتصالات التي تسبب Packet Loss
    private const val MAX_PARK_SLICE_NANOS = 20_000_000L

    private data class ActiveGameState(
        val version: Int = 0,
        val enabled: Boolean = false,
        val mode: GameIsolationMode = GameIsolationMode.SMART_SQUEEZE,
        val blockBgQuic: Boolean = true,
        val exemptUids: Set<Int> = emptySet()
    )

    private val versionCounter = AtomicInteger(1)
    private val activeBgTcpFlows = AtomicInteger(0)

    @Volatile
    private var state = ActiveGameState()

    private val bgDownBucket = RateTokenBucket(
        initialRate = BG_DOWNLOAD_BYTES_PER_SEC,
        burstFraction = 0.10,
        maxBurstCap = 4_096.0
    )
    private val bgUpBucket = RateTokenBucket(
        initialRate = BG_UPLOAD_BYTES_PER_SEC,
        burstFraction = 0.10,
        maxBurstCap = 4_096.0
    )

    fun reloadFromRepository(context: Context) {
        applySettings(context, GameModeRepository.load(context))
    }

    fun applySettings(context: Context, settings: GameModeSettings) {
        val exempt = if (settings.enabled && settings.selectedGames.isNotEmpty()) {
            GameModeRepository.resolveUids(context, settings.selectedGames)
        } else {
            emptySet()
        }
        val nextVer = versionCounter.incrementAndGet()
        state = ActiveGameState(
            version = nextVer,
            enabled = settings.enabled,
            mode = settings.isolationMode,
            blockBgQuic = settings.blockBackgroundQuic,
            exemptUids = exempt
        )
        val shouldHoldWifiLock = settings.enabled && settings.lowLatencyWifi && NetVpnService.isRunning
        WifiLowLatencyController.setEnabled(context, shouldHoldWifiLock)
    }

    fun isEnabled(): Boolean = state.enabled

    private fun isExempt(s: ActiveGameState, uid: Int, destPort: Int): Boolean {
        if (!s.enabled) return true
        if (destPort == 53) return true
        if (uid > 0 && uid in s.exemptUids) return true
        return false
    }

    /** هل يُسمح بإنشاء/استمرار اتصال TCP لهذا التطبيق؟ */
    fun isTcpAllowed(uid: Int, destPort: Int): Boolean {
        val s = state
        if (!s.enabled) return true
        if (isExempt(s, uid, destPort)) return true
        if (s.mode == GameIsolationMode.STRICT_BLOCK) {
            return false
        }
        return true
    }

    /** هل يُسمح ببقاء جلسات هذا الـ UID المفتوحة حالياً عند تحديث القواعد؟ */
    fun isUidAllowedToStayOpen(uid: Int): Boolean {
        val s = state
        if (!s.enabled) return true
        if (uid > 0 && uid in s.exemptUids) return true
        if (s.mode == GameIsolationMode.STRICT_BLOCK) {
            return false
        }
        return true
    }

    /** هل يُسمح بحزمة UDP لهذا التطبيق؟ يحجب QUIC (UDP 443/80) عن الخلفية ويمنعها في العزل الكامل. */
    fun isUdpAllowed(uid: Int, destPort: Int): Boolean {
        val s = state
        if (!s.enabled) return true
        if (isExempt(s, uid, destPort)) return true
        if (s.mode == GameIsolationMode.STRICT_BLOCK) return false
        if (s.blockBgQuic && (destPort == 443 || destPort == 80)) return false
        return true
    }

    /**
     * حجز مقعد اتصال TCP لتطبيق خلفي لمنع فتح مئات الاتصالات المتزامنة التي تسقط حزم اللعبة في الراوتر.
     * يعيد `true` إذا سُمح بالاتصال (مع تسجيل `countedSlot = true` إن تم احتسابه في العداد).
     */
    fun tryAcquireBackgroundTcpSlot(uid: Int, destPort: Int): Pair<Boolean, Boolean> {
        val s = state
        if (!s.enabled || isExempt(s, uid, destPort)) return true to false
        if (s.mode == GameIsolationMode.STRICT_BLOCK) return false to false
        val current = activeBgTcpFlows.incrementAndGet()
        if (current > MAX_CONCURRENT_BG_TCP_FLOWS) {
            activeBgTcpFlows.decrementAndGet()
            return false to false
        }
        return true to true
    }

    fun releaseBackgroundTcpSlot(counted: Boolean) {
        if (counted) {
            val left = activeBgTcpFlows.decrementAndGet()
            if (left < 0) activeBgTcpFlows.set(0)
        }
    }

    fun resetFlowCounters() {
        activeBgTcpFlows.set(0)
    }

    /** حجم مخزن الاستقبال (SO_RCVBUF) المقترح لتطبيقات الخلفية أثناء اللعب (0 = بدون تقييد). */
    fun recommendedReceiveBuffer(uid: Int, destPort: Int): Int {
        val s = state
        if (!s.enabled || isExempt(s, uid, destPort)) return 0
        return BG_TCP_RCVBUF_BYTES
    }

    /** حجم نافذة الرفع المعلنة في TCP لتطبيقات الخلفية أثناء اللعب (65535 = بدون تقييد). */
    fun recommendedUploadWindowCap(uid: Int, destPort: Int): Int {
        val s = state
        if (!s.enabled || isExempt(s, uid, destPort)) return 65535
        return BG_UPLOAD_WINDOW_CAP
    }

    /** خنق حركة TCP لتطبيقات الخلفية أثناء تفعيل وضع الألعاب. */
    fun throttleBackgroundTcp(
        uid: Int,
        destPort: Int,
        bytes: Int,
        isDownload: Boolean,
        isCancelled: () -> Boolean
    ) {
        if (bytes <= 0) return
        val s = state
        if (!s.enabled || isExempt(s, uid, destPort)) return
        val bucket = if (isDownload) bgDownBucket else bgUpBucket
        val waitNanos = bucket.reserve(bytes, minWaitNanos = 1_000_000L)
        if (waitNanos > 0L) {
            val deadline = System.nanoTime() + waitNanos
            while (!isCancelled() && state.version == s.version && state.enabled) {
                val rem = deadline - System.nanoTime()
                if (rem <= 0L) break
                LockSupport.parkNanos(minOf(rem, MAX_PARK_SLICE_NANOS))
                if (Thread.interrupted()) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
    }

    /** تمرير أو إسقاط فوري لحزم UDP الخاصة بالخلفية بدون أي انتظار. */
    fun allowBackgroundUdpPacket(uid: Int, destPort: Int, bytes: Int, isDownload: Boolean): Boolean {
        if (!isUdpAllowed(uid, destPort)) return false
        if (bytes <= 0) return true
        val s = state
        if (!s.enabled || isExempt(s, uid, destPort)) return true
        val bucket = if (isDownload) bgDownBucket else bgUpBucket
        return bucket.tryPass(bytes, maxDebtSec = 0.02)
    }

    /** التحقق مما إذا كان إذن الوصول لبيانات الاستخدام ممنوحاً (للتفعيل التلقائي عند فتح اللعبة). */
    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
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
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** يعيد اسم حزمة التطبيق الموجود في المقدمة حالياً إن أمكن قراءته. */
    fun currentForegroundPackage(context: Context, lastKnown: String?): String? {
        if (!hasUsageStatsPermission(context)) return null
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return lastKnown
        val now = System.currentTimeMillis()
        val events = runCatching { usm.queryEvents(now - 8_000L, now) }.getOrNull() ?: return lastKnown
        val event = UsageEvents.Event()
        var latestPkg: String? = null
        var latestTs = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            @Suppress("DEPRECATION")
            val isResumed = event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            if (isResumed && event.timeStamp >= latestTs && !event.packageName.isNullOrBlank()) {
                latestTs = event.timeStamp
                latestPkg = event.packageName
            }
        }
        return latestPkg ?: lastKnown
    }
}
