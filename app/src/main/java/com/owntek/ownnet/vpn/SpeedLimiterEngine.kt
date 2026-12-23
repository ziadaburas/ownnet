package com.owntek.ownnet.vpn

import android.content.Context
import com.owntek.ownnet.data.SpeedLimitScope
import com.owntek.ownnet.data.SpeedLimiterRepository
import com.owntek.ownnet.data.SpeedLimiterSettings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

/**
 * دلو رموز (Token Bucket) عالي الكفاءة مشترك بين محدد السرعة ومحرك الأولوية:
 * - دفعة (Burst) مخصصة لكل اتجاه:
 *   * للتحميل (~250ms): تمتص تذبذب الواي فاي و4G فلا تهبط السرعة أبداً عندما يساوي الحد سرعة الخط.
 *   * للرفع (~120ms): تمنع تكديس حزم الرفع في الراوتر وتبقي الـ Ping منخفضاً.
 * - دمج الانتظار الصغير (Coalescing < 2ms): يمنع آلاف عمليات النوم والاستيقاظ (futex) في الثانية
 *   عند السرعات العالية مع بقاء متوسط المعدل دقيقاً 100%.
 * - [charge]: للحزم التفاعلية الصغيرة (ألعاب/صوت/طلبات خفيفة) — تُخصم من الرصيد دون أي تأخير.
 * - [tryPass]: لحزم UDP الثقيلة — تمرير فوري أو إسقاط (Policing) دون أي انتظار يرفع الـ Ping.
 */
internal class RateTokenBucket(
    initialRate: Long,
    private val burstFraction: Double = 0.20,
    private val maxBurstCap: Double = 524_288.0
) {

    @Volatile
    var rateBytesPerSec: Long = initialRate
        private set

    private var tokens: Double = maxBurstFor(initialRate)
    private var lastRefillNanos: Long = System.nanoTime()

    private fun maxBurstFor(rate: Long): Double {
        if (rate <= 0L) return 0.0
        val r = rate.toDouble()
        return maxOf(r * burstFraction, minOf(r, 4096.0)).coerceAtMost(maxBurstCap)
    }

    private fun refillLocked(now: Long) {
        val rate = rateBytesPerSec
        val elapsed = now - lastRefillNanos
        lastRefillNanos = now
        if (elapsed <= 0L || rate <= 0L) return
        tokens = (tokens + elapsed * 1e-9 * rate.toDouble()).coerceAtMost(maxBurstFor(rate))
    }

    @Synchronized
    fun setRate(newRate: Long) {
        if (newRate == rateBytesPerSec) return
        refillLocked(System.nanoTime())
        rateBytesPerSec = newRate
        if (newRate <= 0L) {
            tokens = 0.0
            return
        }
        val maxBurst = maxBurstFor(newRate)
        if (tokens > maxBurst) tokens = maxBurst
        // لا نترك ديناً قديماً يعاقب المعدل الجديد بعد تغييره
        val maxDebt = maxOf(newRate * 0.20, 4096.0)
        if (tokens < -maxDebt) tokens = -maxDebt
    }

    /**
     * يحجز [bytes] ويعيد مدة الانتظار المطلوبة بالنانوثانية (0 = مرور فوري).
     * إذا كان التأخير المطلوب أقل من [minWaitNanos] نمرر الحزمة الآن ونبقي الدين للحزمة التالية
     * لتفادي تبديل الخيوط المفرط عند السرعات العالية.
     */
    @Synchronized
    fun reserve(bytes: Int, minWaitNanos: Long = 2_000_000L): Long {
        val rate = rateBytesPerSec
        if (rate <= 0L || bytes <= 0) return 0L
        refillLocked(System.nanoTime())
        tokens -= bytes.toDouble()
        if (tokens >= 0.0) return 0L
        val waitNanos = ((-tokens) / rate.toDouble() * 1_000_000_000.0).toLong()
        return if (waitNanos >= minWaitNanos) waitNanos else 0L
    }

    /** خصم بدون انتظار مع سقف للدين (للحزم التفاعلية الصغيرة). */
    @Synchronized
    fun charge(bytes: Int) {
        val rate = rateBytesPerSec
        if (rate <= 0L || bytes <= 0) return
        refillLocked(System.nanoTime())
        val floor = -maxOf(rate * 0.20, 4096.0)
        tokens = (tokens - bytes.toDouble()).coerceAtLeast(floor)
    }

    /**
     * تمرير فوري إذا لم يتجاوز التراكم [maxDebtSec] من المعدل، وإلا إسقاط فوري بدون خصم.
     * صفر انتظار لـ UDP حتى لا تتراكم حزم قديمة ولا يرتفع Ping الألعاب.
     */
    @Synchronized
    fun tryPass(bytes: Int, maxDebtSec: Double): Boolean {
        val rate = rateBytesPerSec
        if (rate <= 0L || bytes <= 0) return true
        refillLocked(System.nanoTime())
        val allowedDebt = maxOf(rate * maxDebtSec, 2048.0)
        if (tokens - bytes < -allowedDebt) return false
        tokens -= bytes.toDouble()
        return true
    }
}

/**
 * محرك تحديد السرعة:
 * - TCP: تنظيم دقيق + تصغير مخزن الاستقبال (SO_RCVBUF) بنسبة 400ms من الحد، فيتباطأ الخادم
 *   نفسه عبر نافذة TCP بدلاً من تكديس ميجابايتات داخل الهاتف والراوتر (السبب الرئيسي لارتفاع الـ Ping).
 * - دفعة تحميل 250ms ودمج نوم (< 2ms): تضمن بلوغ 100% من الحد فعلياً حتى عندما يساوي الحد سرعة النت.
 * - UDP: لا انتظار إطلاقاً. الحزم الصغيرة (ألعاب/صوت <= 512B) تمر فوراً وتُحتسب من الرصيد،
 *   والحزم الثقيلة (مثل QUIC) تُمرَّر أو تُسقط فوراً دون تكديس أو تأخير.
 * - يستثني DNS (المنفذ 53) افتراضياً.
 */
object SpeedLimiterEngine {

    private data class ActiveConfig(
        val version: Int,
        val enabled: Boolean,
        val downloadBytesPerSec: Long,
        val uploadBytesPerSec: Long,
        val scope: SpeedLimitScope,
        val exemptDns: Boolean,
        val limitedUids: Set<Int>
    )

    private const val SHARED_KEY = -1
    private const val MAX_PARK_SLICE_NANOS = 20_000_000L

    private const val DOWNLOAD_BURST_FRACTION = 0.25
    private const val DOWNLOAD_MAX_BURST_BYTES = 524_288.0 // 512 KB
    private const val UPLOAD_BURST_FRACTION = 0.12
    private const val UPLOAD_MAX_BURST_BYTES = 131_072.0   // 128 KB

    /** الحزم الأصغر من هذا تُعتبر تفاعلية (ألعاب، رسائل، طلبات خفيفة) فلا تنتظر أبداً. */
    private const val INTERACTIVE_TCP_BYTES = 384
    private const val INTERACTIVE_UDP_BYTES = 512
    /** تحت هذا المعدل (14 KB/s) يكون التقييد صارماً لكل البايتات. */
    private const val INTERACTIVE_BYPASS_MIN_RATE = 14_000L
    /** تسامح إضافي بسيط بعد الدفعة لحزم UDP الثقيلة قبل الإسقاط الفوري. */
    private const val UDP_MAX_DEBT_SEC = 0.04

    /** حجم مخزن الاستقبال عند إزالة الحد عن اتصال كان مقيّداً. */
    const val UNLIMITED_RCVBUF_BYTES = 4 * 1024 * 1024

    private val versionCounter = AtomicInteger(1)

    @Volatile
    private var config = ActiveConfig(
        version = 0,
        enabled = false,
        downloadBytesPerSec = 0L,
        uploadBytesPerSec = 0L,
        scope = SpeedLimitScope.PER_APP,
        exemptDns = true,
        limitedUids = emptySet()
    )

    private val downloadBuckets = ConcurrentHashMap<Int, RateTokenBucket>()
    private val uploadBuckets = ConcurrentHashMap<Int, RateTokenBucket>()

    fun reloadFromRepository(context: Context) {
        val settings = SpeedLimiterRepository.load(context)
        applySettings(context, settings)
    }

    fun applySettings(context: Context, settings: SpeedLimiterSettings) {
        val uids = if (settings.enabled && settings.limitedPackages.isNotEmpty()) {
            SpeedLimiterRepository.resolveLimitedUids(context, settings.limitedPackages)
        } else {
            emptySet()
        }
        val nextVersion = versionCounter.incrementAndGet()
        val nextDown = settings.downloadLimitBytesPerSec
        val nextUp = settings.uploadLimitBytesPerSec

        val next = ActiveConfig(
            version = nextVersion,
            enabled = settings.enabled && uids.isNotEmpty() && (nextDown > 0L || nextUp > 0L),
            downloadBytesPerSec = nextDown,
            uploadBytesPerSec = nextUp,
            scope = settings.scope,
            exemptDns = settings.exemptDns,
            limitedUids = uids
        )
        config = next

        if (!next.enabled) {
            downloadBuckets.clear()
            uploadBuckets.clear()
        } else {
            downloadBuckets.entries.removeIf { (k, b) ->
                val keep = (next.scope == SpeedLimitScope.SHARED && k == SHARED_KEY) ||
                    (next.scope == SpeedLimitScope.PER_APP && k in uids)
                if (keep) b.setRate(nextDown)
                !keep
            }
            uploadBuckets.entries.removeIf { (k, b) ->
                val keep = (next.scope == SpeedLimitScope.SHARED && k == SHARED_KEY) ||
                    (next.scope == SpeedLimitScope.PER_APP && k in uids)
                if (keep) b.setRate(nextUp)
                !keep
            }
        }
    }

    fun downloadLimitFor(uid: Int, destPort: Int): Long {
        val c = config
        if (!c.enabled || c.downloadBytesPerSec <= 0L) return 0L
        if (c.exemptDns && destPort == 53) return 0L
        if (uid <= 0 || uid !in c.limitedUids) return 0L
        return c.downloadBytesPerSec
    }

    fun uploadLimitFor(uid: Int, destPort: Int): Long {
        val c = config
        if (!c.enabled || c.uploadBytesPerSec <= 0L) return 0L
        if (c.exemptDns && destPort == 53) return 0L
        if (uid <= 0 || uid !in c.limitedUids) return 0L
        return c.uploadBytesPerSec
    }

    /**
     * حجم القطعة المثالي لقراءة/كتابة TCP بحيث يكون التقييد سلساً حتى عند السرعات المنخفضة جداً.
     */
    fun recommendedTcpChunkSize(limitBytesPerSec: Long, maxPayload: Int): Int {
        if (limitBytesPerSec <= 0L) return maxPayload
        return when {
            limitBytesPerSec >= 140_000L -> maxPayload
            limitBytesPerSec >= 14_000L -> (limitBytesPerSec / 20L).toInt().coerceIn(256, maxPayload)
            else -> (limitBytesPerSec / 5L).toInt().coerceIn(64, 512).coerceAtMost(maxPayload)
        }
    }

    /**
     * حجم مخزن الاستقبال (SO_RCVBUF) المناسب لاتصال TCP مقيّد التحميل.
     * ≈ 400ms من الحد: يكفي لبلوغ 100% من الحد حتى مع زمن استجابة مرتفع على 4G/سيرفرات بعيدة،
     * ويمنع في الوقت نفسه تكديس ميجابايتات داخل الهاتف والراوتر.
     * يعيد 0 إذا لم يكن هناك حد (اترك الضبط التلقائي للنظام دون تغيير).
     */
    fun recommendedReceiveBuffer(limitBytesPerSec: Long): Int {
        if (limitBytesPerSec <= 0L) return 0
        return (limitBytesPerSec * 2L / 5L).coerceIn(16_384L, 4_194_304L).toInt()
    }

    /**
     * حجم نافذة الاستقبال المعلَنة في TCP للرفع (Flow Control) لمنع تراكم الطابور عند تقييد الرفع.
     */
    fun recommendedUploadWindowCap(uid: Int, destPort: Int): Int {
        val upLimit = uploadLimitFor(uid, destPort)
        if (upLimit <= 0L) return 65535
        return upLimit.coerceIn(2048L, 65535L).toInt()
    }

    private fun bucketFor(c: ActiveConfig, uid: Int, isDownload: Boolean, rate: Long): RateTokenBucket {
        val key = if (c.scope == SpeedLimitScope.SHARED) SHARED_KEY else uid
        val map = if (isDownload) downloadBuckets else uploadBuckets
        val bucket = map.computeIfAbsent(key) {
            if (isDownload) {
                RateTokenBucket(rate, DOWNLOAD_BURST_FRACTION, DOWNLOAD_MAX_BURST_BYTES)
            } else {
                RateTokenBucket(rate, UPLOAD_BURST_FRACTION, UPLOAD_MAX_BURST_BYTES)
            }
        }
        if (bucket.rateBytesPerSec != rate) bucket.setRate(rate)
        return bucket
    }

    /**
     * استهلاك رصيد لتدفق TCP (تحميل أو رفع). ينتظر بدقة ويتوقف فوراً إذا أُغلق الاتصال أو تغير الإعداد.
     * الحزم التفاعلية الصغيرة تُحتسب بدون انتظار حتى لا يرتفع زمن الاستجابة.
     */
    fun acquireTcp(
        uid: Int,
        destPort: Int,
        bytes: Int,
        isDownload: Boolean,
        isCancelled: () -> Boolean
    ) {
        if (bytes <= 0) return
        val c = config
        if (!c.enabled) return
        if (c.exemptDns && destPort == 53) return
        if (uid <= 0 || uid !in c.limitedUids) return

        val rate = if (isDownload) c.downloadBytesPerSec else c.uploadBytesPerSec
        if (rate <= 0L) return

        val bucket = bucketFor(c, uid, isDownload, rate)
        if (bytes <= INTERACTIVE_TCP_BYTES && rate >= INTERACTIVE_BYPASS_MIN_RATE) {
            bucket.charge(bytes)
            return
        }
        val waitNanos = bucket.reserve(bytes)
        if (waitNanos > 0L) {
            sleepInterruptible(waitNanos, c.version, isCancelled)
        }
    }

    /**
     * استهلاك رصيد لحزمة UDP (تحميل أو رفع) بدون أي انتظار.
     * يعيد `true` لتمرير الحزمة فوراً، و `false` لإسقاطها عند تجاوز الحد.
     */
    @Suppress("UNUSED_PARAMETER")
    fun acquireUdp(
        uid: Int,
        destPort: Int,
        bytes: Int,
        isDownload: Boolean,
        isCancelled: () -> Boolean
    ): Boolean {
        if (bytes <= 0) return true
        val c = config
        if (!c.enabled) return true
        if (c.exemptDns && destPort == 53) return true
        if (uid <= 0 || uid !in c.limitedUids) return true

        val rate = if (isDownload) c.downloadBytesPerSec else c.uploadBytesPerSec
        if (rate <= 0L) return true

        val bucket = bucketFor(c, uid, isDownload, rate)
        if (bytes <= INTERACTIVE_UDP_BYTES && rate >= INTERACTIVE_BYPASS_MIN_RATE) {
            bucket.charge(bytes)
            return true
        }
        return bucket.tryPass(bytes, UDP_MAX_DEBT_SEC)
    }

    private fun sleepInterruptible(
        totalWaitNanos: Long,
        expectedVersion: Int,
        isCancelled: () -> Boolean
    ) {
        val deadline = System.nanoTime() + totalWaitNanos
        while (!isCancelled() && config.version == expectedVersion) {
            val remainingNanos = deadline - System.nanoTime()
            if (remainingNanos <= 0L) break
            LockSupport.parkNanos(minOf(remainingNanos, MAX_PARK_SLICE_NANOS))
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt()
                break
            }
        }
    }
}
