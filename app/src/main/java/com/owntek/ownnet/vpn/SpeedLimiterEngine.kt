package com.owntek.ownnet.vpn

import android.content.Context
import com.owntek.ownnet.data.SpeedLimitScope
import com.owntek.ownnet.data.SpeedLimiterRepository
import com.owntek.ownnet.data.SpeedLimiterSettings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * محرك تحديد السرعة عالي الكفاءة (Token Bucket بدقة النانوثانية):
 * - يعمل خارج خيط قراءة TUN حتى لا يؤثر مطلقاً على التطبيقات غير المقيّدة.
 * - يدعم TCP و UDP والسوكتات المستمرة مع تحكم ديناميكي بنافذة الاستقبال (TCP Flow Control)
 *   ومنع تضخم الطابور (Bufferbloat) للحفاظ على استقرار الألعاب والاتصالات الحية.
 * - يستثني DNS (المنفذ 53) وحزم التحكم (SYN/ACK/FIN/RST) افتراضياً لتجنب انقطاع الاتصال أو ارتفاع الـ Ping.
 * - يطبق التعديلات لحظياً دون قطع أي اتصال مفتوح.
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

    private class TokenBucket(@Volatile var rateBytesPerSec: Long) {
        private var tokens: Double = initialBurst(rateBytesPerSec)
        private var lastRefillNanos: Long = System.nanoTime()

        private fun initialBurst(rate: Long): Double {
            if (rate <= 0L) return 0.0
            return if (rate >= 1500L) {
                (rate * 0.20).coerceIn(1500.0, 262_144.0)
            } else {
                rate.toDouble().coerceAtLeast(64.0)
            }
        }

        @Synchronized
        fun updateRate(newRate: Long) {
            if (rateBytesPerSec == newRate) return
            rateBytesPerSec = newRate
            val maxBurst = initialBurst(newRate)
            tokens = tokens.coerceIn(0.0, maxBurst)
            lastRefillNanos = System.nanoTime()
        }

        /**
         * يحجز [bytes] من الرصيد ويعيد مدة الانتظار بالنانوثانية (>= 0).
         * في وضع [rejectIfOverloaded] (لـ UDP)، يعيد -1 إذا تجاوز التراكم الحد الأقصى للتأخير
         * لمنع تراكم حزم قديمة في الألعاب والمكالمات.
         */
        @Synchronized
        fun reserveNanos(bytes: Int, rejectIfOverloaded: Boolean): Long {
            val rate = rateBytesPerSec
            if (rate <= 0L || bytes <= 0) return 0L

            val now = System.nanoTime()
            val elapsedNanos = (now - lastRefillNanos).coerceAtLeast(0L)
            lastRefillNanos = now

            val maxBurst = initialBurst(rate)
            val refill = (elapsedNanos / 1_000_000_000.0) * rate.toDouble()
            tokens = (tokens + refill).coerceAtMost(maxBurst)

            if (rejectIfOverloaded) {
                // أقصى دين مسموح لـ UDP: ~400ms أو حزمتان كحد أدنى لمنع Bufferbloat في الألعاب
                val maxDebt = maxOf(3000.0, rate * 0.40)
                if (tokens < -maxDebt) {
                    return -1L
                }
            }

            tokens -= bytes.toDouble()
            if (tokens >= 0.0) return 0L

            val waitSec = (-tokens) / rate.toDouble()
            return (waitSec * 1_000_000_000.0).toLong().coerceAtLeast(0L)
        }
    }

    private const val SHARED_KEY = -1

    private val versionCounter = AtomicInteger(1)
    private val wakeMonitor = Object()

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

    private val downloadBuckets = ConcurrentHashMap<Int, TokenBucket>()
    private val uploadBuckets = ConcurrentHashMap<Int, TokenBucket>()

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

        config = ActiveConfig(
            version = nextVersion,
            enabled = settings.enabled && uids.isNotEmpty() && (nextDown > 0L || nextUp > 0L),
            downloadBytesPerSec = nextDown,
            uploadBytesPerSec = nextUp,
            scope = settings.scope,
            exemptDns = settings.exemptDns,
            limitedUids = uids
        )

        // تحديث معدلات الـ Buckets الحالية وتنظيف غير المستخدمة
        if (!config.enabled) {
            downloadBuckets.clear()
            uploadBuckets.clear()
        } else {
            downloadBuckets.entries.removeIf { (k, b) ->
                val keep = (config.scope == SpeedLimitScope.SHARED && k == SHARED_KEY) ||
                    (config.scope == SpeedLimitScope.PER_APP && k in uids)
                if (keep) b.updateRate(nextDown)
                !keep
            }
            uploadBuckets.entries.removeIf { (k, b) ->
                val keep = (config.scope == SpeedLimitScope.SHARED && k == SHARED_KEY) ||
                    (config.scope == SpeedLimitScope.PER_APP && k in uids)
                if (keep) b.updateRate(nextUp)
                !keep
            }
        }

        // إيقاظ أي خيط ينتظر فوراً لتطبيق السرعة الجديدة أو الإيقاف بدون تأخير
        synchronized(wakeMonitor) {
            wakeMonitor.notifyAll()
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
     * حجم القطعة المثالي لقراءة/كتابة TCP بحيث يكون التقييد سلساً حتى عند السرعات المنخفضة بالبايت أو الكيلو.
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
     * حجم نافذة الاستقبال المعلَنة في TCP للرفع (Flow Control) لمنع تراكم الطابور عند تقييد الرفع.
     */
    fun recommendedUploadWindowCap(uid: Int, destPort: Int): Int {
        val upLimit = uploadLimitFor(uid, destPort)
        if (upLimit <= 0L) return 65535
        return upLimit.coerceIn(2048L, 65535L).toInt()
    }

    /**
     * استهلاك رصيد لتدفق TCP (تحميل أو رفع). ينتظر بدقة عالية ويتوقف فوراً إذا أُغلق الاتصال أو تغير الإعداد.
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

        val key = if (c.scope == SpeedLimitScope.SHARED) SHARED_KEY else uid
        val map = if (isDownload) downloadBuckets else uploadBuckets
        val bucket = map.computeIfAbsent(key) { TokenBucket(rate) }
        if (bucket.rateBytesPerSec != rate) bucket.updateRate(rate)

        val waitNanos = bucket.reserveNanos(bytes, rejectIfOverloaded = false)
        if (waitNanos > 0L) {
            sleepInterruptible(waitNanos, c.version, isCancelled)
        }
    }

    /**
     * استهلاك رصيد لحزمة UDP (تحميل أو رفع).
     * يعيد `true` إذا ينبغي تمرير الحزمة، و `false` إذا كانت الحزمة زائدة عن الحد بشكل يسبب تأخيراً عالياً (Anti-Bufferbloat).
     */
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

        val key = if (c.scope == SpeedLimitScope.SHARED) SHARED_KEY else uid
        val map = if (isDownload) downloadBuckets else uploadBuckets
        val bucket = map.computeIfAbsent(key) { TokenBucket(rate) }
        if (bucket.rateBytesPerSec != rate) bucket.updateRate(rate)

        val waitNanos = bucket.reserveNanos(bytes, rejectIfOverloaded = true)
        if (waitNanos < 0L) return false
        if (waitNanos > 0L) {
            sleepInterruptible(waitNanos, c.version, isCancelled)
        }
        return !isCancelled()
    }

    private fun sleepInterruptible(
        totalWaitNanos: Long,
        expectedVersion: Int,
        isCancelled: () -> Boolean
    ) {
        val deadline = System.nanoTime() + totalWaitNanos
        synchronized(wakeMonitor) {
            while (!isCancelled() && config.version == expectedVersion) {
                val remainingNanos = deadline - System.nanoTime()
                if (remainingNanos <= 0L) break
                val ms = remainingNanos / 1_000_000L
                val ns = (remainingNanos % 1_000_000L).toInt()
                try {
                    // نقسم الانتظار الطويل (مثل حدود B/s الصغيرة جداً) لفحص الإغلاق دورياً كل 150ms
                    if (ms > 150L) {
                        wakeMonitor.wait(150L)
                    } else {
                        wakeMonitor.wait(ms, ns)
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
    }
}
