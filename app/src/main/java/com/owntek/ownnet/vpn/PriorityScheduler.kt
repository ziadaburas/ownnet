package com.owntek.ownnet.vpn

import android.content.Context
import com.owntek.ownnet.data.PriorityRepository
import com.owntek.ownnet.data.PrioritySettings
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.exp

/**
 * محرك الأولوية المعتمد على التنافس الفعلي (Contention-Aware QoS):
 *
 * 1) صفر إبطاء للتطبيق ذي الأولوية الأعلى:
 *    - لا يمر عبر أي طابور أو قفل أو خيط وسيط (كتابة مباشرة للـ TUN).
 *    - لا يضيف وسم DSCP/TOS الذي كان يدخل التطبيقات عالية الأولوية في طابور الصوت (WMM AC_VO)
 *      على الواي فاي أو تقييد مزود الخدمة فيجعل التطبيق أضعف كلما رُفعت أولويته.
 *    - لا ينتظر أبداً (0ms) ولا يُصغَّر مخزن الاستقبال الخاص به.
 *
 * 2) لا إبطاء عند عدم وجود ازدحام حقيقي:
 *    - نبضات الخلفية (keep-alive) لا تفعّل التقييد إطلاقاً؛ يشترط نشاطاً فعلياً للتطبيق المفضّل
 *      (≥ 8 KB/s أو ≥ 6 حزم/ث مثل الألعاب والمكالمات) مع حركة ثقيلة في التطبيقات الأقل أولوية
 *      ووصول الخط للتشبّع الفعلي.
 *    - استكشاف سريع لسعة الخط (BBR-style 2x Probe) يمنع بقاء التقدير عالقاً على سرعة منخفضة.
 *
 * 3) حماية حقيقية عند التنافس:
 *    - تُقيَّد التطبيقات الأقل أولوية إلى (85% من سعة الخط − استهلاك الأعلى أولوية) مع تصغير
 *      مخزن الاستقبال (SO_RCVBUF) لها فقط، فيفرغ طابور الراوتر ويبقى الـ Ping منخفضاً،
 *      مع حد أدنى متدرج حسب فارق الأولوية (من ~41% عند فرق 1 إلى 10% عند فرق 10) لمنع المجاعة.
 *    - الحزم التفاعلية الصغيرة لا تنتظر أبداً، وUDP الثقيل يُمرَّر أو يُسقط فوراً دون تأخير.
 */
object PriorityTrafficEngine {

    private data class ActivePriorityConfig(
        val version: Int,
        val active: Boolean,
        val uidPriorities: Map<Int, Int>
    )

    internal const val LEVELS = PrioritySettings.MAX_PRIORITY + 1

    private const val INTERACTIVE_TCP_BYTES = 384
    private const val INTERACTIVE_UDP_BYTES = 512
    private const val UDP_MAX_DEBT_SEC = 0.03
    private const val MAX_PARK_SLICE_NANOS = 20_000_000L

    private val versionCounter = AtomicInteger(1)

    @Volatile
    private var config = ActivePriorityConfig(
        version = 0,
        active = false,
        uidPriorities = emptyMap()
    )

    private val downlink = LinkController(isDownload = true)
    private val uplink = LinkController(isDownload = false)

    fun reloadFromRepository(context: Context) {
        applySettings(context, PriorityRepository.load(context))
    }

    fun applySettings(context: Context, settings: PrioritySettings) {
        val resolved = if (settings.enabled && settings.priorities.isNotEmpty()) {
            PriorityRepository.resolveUidPriorities(context, settings.priorities)
        } else {
            emptyMap()
        }
        val nextVer = versionCounter.incrementAndGet()
        config = ActivePriorityConfig(
            version = nextVer,
            active = settings.enabled && resolved.values.any { it > 0 },
            uidPriorities = resolved
        )
        // نحتفظ بتقدير سرعة الخط (خاصية للشبكة) ونصفّر حالة النشاط والتقييد فقط
        downlink.resetActivity()
        uplink.resetActivity()
    }

    fun isActive(): Boolean = config.active

    fun priorityFor(uid: Int): Int {
        val c = config
        if (!c.active || uid <= 0) return 0
        return (c.uidPriorities[uid] ?: 0).coerceIn(0, LEVELS - 1)
    }

    /**
     * نُبقي وسم DSCP على 0 (الافتراضي) لأن وسم EF/AF41/AF11 يسبب على الواي فاي (WMM AC_VO/AC_BK)
     * وكثير من الراوترات ومزودي الخدمة هبوطاً كبيراً في سرعة التطبيق المفضّل مقارنةً بالوضع الطبيعي.
     */
    @Suppress("UNUSED_PARAMETER")
    fun dscpTrafficClassFor(uid: Int, isUdp: Boolean = false, destPort: Int = 0): Int = 0

    /**
     * حجم مخزن الاستقبال (SO_RCVBUF) المقترح لاتصال TCP منخفض الأولوية أثناء التنافس الفعلي فقط.
     * يعيد 0 (لا تعدّل شيئاً) للتطبيق عالي الأولوية أو عند عدم وجود تنافس حقيقي.
     */
    fun recommendedReceiveBuffer(uid: Int, destPort: Int): Int {
        val c = config
        if (!c.active || destPort == 53) return 0
        val prio = if (uid > 0) (c.uidPriorities[uid] ?: 0).coerceIn(0, LEVELS - 1) else 0
        if (!downlink.shouldThrottle(prio)) return 0
        val budget = downlink.currentBudgetFor(prio)
        if (budget <= 0L) return 0
        return (budget * 35L / 100L).coerceIn(16_384L, 1_048_576L).toInt()
    }

    /**
     * يُستدعى لكل دفعة بيانات تمر عبر النفق.
     * - يقيس الحركة لتقدير سرعة الخط واكتشاف التنافس الحقيقي.
     * - لا يؤخر التطبيق الأعلى أولوية أبداً، ولا يؤخر غيره إلا عند وجود تنافس فعلي على خط مشبّع.
     * يعيد false فقط لحزم UDP الثقيلة التي يجب إسقاطها بدلاً من تكديسها وتأخيرها.
     */
    fun acquire(
        uid: Int,
        destPort: Int,
        bytes: Int,
        isDownload: Boolean,
        isUdp: Boolean,
        isCancelled: () -> Boolean
    ): Boolean {
        if (bytes <= 0) return true
        val c = config
        if (!c.active) return true
        val prio = if (uid > 0) (c.uidPriorities[uid] ?: 0).coerceIn(0, LEVELS - 1) else 0
        val link = if (isDownload) downlink else uplink
        val now = System.nanoTime()
        link.record(prio, bytes, now)

        if (destPort == 53) return true
        if (!link.shouldThrottle(prio)) return true

        val interactive = bytes <= if (isUdp) INTERACTIVE_UDP_BYTES else INTERACTIVE_TCP_BYTES
        if (interactive) {
            link.chargeInteractive(prio, bytes)
            return true
        }

        if (isUdp) {
            val ok = link.tryPass(prio, bytes, UDP_MAX_DEBT_SEC)
            if (!ok) link.markBinding(now)
            return ok
        }

        val waitNanos = link.reserve(prio, bytes)
        if (waitNanos > 0L) {
            link.markBinding(now)
            val deadline = now + waitNanos
            while (!isCancelled() && config.version == c.version && link.shouldThrottle(prio)) {
                val rem = deadline - System.nanoTime()
                if (rem <= 0L) break
                LockSupport.parkNanos(minOf(rem, MAX_PARK_SLICE_NANOS))
                if (Thread.interrupted()) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        return true
    }

    /**
     * متحكم اتجاه واحد (تحميل أو رفع): قياس، تقدير سعة الخط، اكتشاف التشبّع، وتوزيع الميزانية.
     * كل الحسابات تتم مرة كل 100ms عبر tryLock بدون أي خيط إضافي.
     */
    private class LinkController(isDownload: Boolean) {

        companion object {
            private const val TICK_NANOS = 100_000_000L
            private const val RATE_TAU_SEC = 0.4
            private const val HISTORY = 6                         // ≈ 600ms من العينات لاكتشاف الاستقرار
            private const val ACTIVE_WINDOW_NANOS = 500_000_000L  // تحرير سريع خلال 0.5 ثانية عند توقف المفضّل
            private const val BINDING_HOLD_NANOS = 2_500_000_000L
            private const val BINDING_NOW_NANOS = 300_000_000L
            private const val CAPACITY_DECAY_TAU_SEC = 180.0

            // عتبات النشاط الحقيقي (تمنع تفعيل التقييد بسبب نبضة keep-alive عابرة)
            private const val HIGH_ACTIVE_RATE = 8_192.0          // ≥ 8 KB/s
            private const val HIGH_ACTIVE_PPS = 6.0               // أو ≥ 6 حزم/ث (ألعاب/مكالمات)
            private const val LOW_BULK_ENGAGE_RATE = 32_768.0     // ≥ 32 KB/s في المستويات الأقل لبدء التقييد

            private const val MIN_CAPACITY = 65_536.0             // 64 KB/s
            private const val MIN_ENGAGE_RATE = 65_536.0
            private const val MIN_LOW_BUDGET = 16_384.0
            private const val ENGAGE_RATIO = 0.80                 // الخط مشبّع عند ≥ 80% من السعة المقدّرة
            private const val PLATEAU_GROWTH = 1.12               // نمو < 12% خلال 600ms = استقرار
            private const val TARGET_UTILIZATION = 0.85           // إبقاء 15% فراغ لمنع طابور الراوتر
            private const val HEAVY_LEVEL_SHARE = 0.03

            // استكشاف سريع لسعة الخط (BBR-style) حتى لا يعلق التقدير أبداً على سرعة منخفضة
            private const val PROBE_BOOST_FACTOR = 1.00           // +100% (مضاعفة السقف مؤقتاً)
            private const val PROBE_SUCCESS_RATIO = 1.10
            private const val PROBE_JUMP_FACTOR = 1.40
            private const val PROBE_DURATION_NANOS = 700_000_000L
            private const val PROBE_WARMUP_NANOS = 250_000_000L
            private const val PROBE_MIN_INTERVAL_NANOS = 1_500_000_000L
            private const val PROBE_MAX_INTERVAL_NANOS = 24_000_000_000L
        }

        private val burstFraction = if (isDownload) 0.20 else 0.12
        private val maxBurstCap = if (isDownload) 262_144.0 else 131_072.0

        private val pendingBytes = AtomicLongArray(LEVELS)
        private val pendingPackets = AtomicLongArray(LEVELS)
        private val lastSeenNanos = AtomicLongArray(LEVELS)
        private val tickLock = ReentrantLock()

        @Volatile private var nextTickNanos = 0L
        @Volatile private var lastBindingNanos = 0L
        @Volatile private var engaged = false
        @Volatile private var topLevel = 0
        @Volatile private var cappedMask = 0
        @Volatile private var currentAggregateBudget = 0L
        @Volatile private var resetRequested = false

        // الحالة التالية محمية بـ tickLock
        private var lastTickNanos = 0L
        private val levelRate = DoubleArray(LEVELS)
        private val levelPps = DoubleArray(LEVELS)
        private var totalRate = 0.0
        private val history = DoubleArray(HISTORY)
        private var historyIdx = 0
        private var historyCount = 0
        private var capacity = MIN_CAPACITY
        private var probing = false
        private var probeStartNanos = 0L
        private var probeMeasureStartNanos = 0L
        private var probeMeasureBytes = 0L
        private var nextProbeNanos = 0L
        private var probeIntervalNanos = PROBE_MIN_INTERVAL_NANOS

        private val aggregateBucket = RateTokenBucket(0L, burstFraction, maxBurstCap)
        private val levelBuckets = Array(LEVELS) { RateTokenBucket(0L, burstFraction, maxBurstCap) }

        fun record(prio: Int, bytes: Int, now: Long) {
            pendingBytes.addAndGet(prio, bytes.toLong())
            pendingPackets.incrementAndGet(prio)
            lastSeenNanos.lazySet(prio, now)
            if (now >= nextTickNanos) maybeTick()
        }

        fun shouldThrottle(prio: Int): Boolean = engaged && prio < topLevel

        fun currentBudgetFor(prio: Int): Long {
            val agg = currentAggregateBudget
            if (agg <= 0L) return 0L
            if (isLevelCapped(prio)) {
                val lvl = levelBuckets[prio].rateBytesPerSec
                if (lvl > 0L) return minOf(agg, lvl)
            }
            return agg
        }

        fun markBinding(now: Long) {
            lastBindingNanos = now
        }

        private fun isLevelCapped(prio: Int): Boolean = ((cappedMask ushr prio) and 1) != 0

        fun reserve(prio: Int, bytes: Int): Long {
            var wait = aggregateBucket.reserve(bytes)
            if (isLevelCapped(prio)) wait = maxOf(wait, levelBuckets[prio].reserve(bytes))
            return wait
        }

        fun chargeInteractive(prio: Int, bytes: Int) {
            aggregateBucket.charge(bytes)
            if (isLevelCapped(prio)) levelBuckets[prio].charge(bytes)
        }

        fun tryPass(prio: Int, bytes: Int, maxDebtSec: Double): Boolean {
            if (!aggregateBucket.tryPass(bytes, maxDebtSec)) return false
            if (isLevelCapped(prio) && !levelBuckets[prio].tryPass(bytes, maxDebtSec)) return false
            return true
        }

        fun resetActivity() {
            engaged = false
            topLevel = 0
            cappedMask = 0
            currentAggregateBudget = 0L
            for (p in 0 until LEVELS) lastSeenNanos.set(p, 0L)
            resetRequested = true
        }

        private fun maybeTick() {
            if (!tickLock.tryLock()) return
            try {
                val now = System.nanoTime()
                if (now < nextTickNanos) return
                tickLocked(now)
                nextTickNanos = now + TICK_NANOS
            } finally {
                tickLock.unlock()
            }
        }

        private fun tickLocked(now: Long) {
            if (resetRequested) {
                resetRequested = false
                for (p in 0 until LEVELS) {
                    levelRate[p] = 0.0
                    levelPps[p] = 0.0
                    pendingBytes.set(p, 0L)
                    pendingPackets.set(p, 0L)
                }
                totalRate = 0.0
                historyCount = 0
                historyIdx = 0
                probing = false
                lastTickNanos = now
                return
            }
            if (lastTickNanos == 0L) {
                lastTickNanos = now
                for (p in 0 until LEVELS) {
                    pendingBytes.set(p, 0L)
                    pendingPackets.set(p, 0L)
                }
                return
            }
            val dtNanos = now - lastTickNanos
            if (dtNanos <= 0L) return
            lastTickNanos = now
            val dt = dtNanos / 1_000_000_000.0
            val alpha = 1.0 - exp(-dt / RATE_TAU_SEC)

            // 1) معدلات كل مستوى (بايت/ث وحزم/ث) والمعدل الكلي
            var tickBytes = 0L
            for (p in 0 until LEVELS) {
                val b = pendingBytes.getAndSet(p, 0L)
                val pkts = pendingPackets.getAndSet(p, 0L)
                tickBytes += b
                levelRate[p] += alpha * (b / dt - levelRate[p])
                levelPps[p] += alpha * (pkts / dt - levelPps[p])
            }
            totalRate += alpha * (tickBytes / dt - totalRate)

            val prevRate = if (historyCount >= HISTORY) history[historyIdx] else -1.0
            history[historyIdx] = totalRate
            historyIdx = (historyIdx + 1) % HISTORY
            if (historyCount < HISTORY) historyCount++

            // 2) أعلى مستوى أولوية ذو نشاط حقيقي (وليس مجرد نبضة keep-alive)
            var top = 0
            for (p in LEVELS - 1 downTo 1) {
                val ts = lastSeenNanos.get(p)
                if (ts != 0L && now - ts <= ACTIVE_WINDOW_NANOS &&
                    (levelRate[p] >= HIGH_ACTIVE_RATE || levelPps[p] >= HIGH_ACTIVE_PPS)
                ) {
                    top = p
                    break
                }
            }

            var lowerActive = false
            var lowerRate = 0.0
            var highestActiveLower = 0
            for (p in 0 until top) {
                val ts = lastSeenNanos.get(p)
                if (ts != 0L && now - ts <= ACTIVE_WINDOW_NANOS) {
                    lowerActive = true
                    highestActiveLower = p
                }
                lowerRate += levelRate[p]
            }

            // 3) تقدير سعة الخط (أعلى معدل فعلي مُسلَّم) مع تجاهل مرحلة إحماء الاستكشاف
            val inProbeWarmup = probing && now - probeStartNanos < PROBE_WARMUP_NANOS
            if (!inProbeWarmup && totalRate > capacity) capacity = totalRate
            if (probing && !inProbeWarmup) {
                if (probeMeasureStartNanos == 0L) {
                    probeMeasureStartNanos = now
                    probeMeasureBytes = 0L
                } else {
                    probeMeasureBytes += tickBytes
                }
            }

            // 4) قرار التقييد (فقط عند تنافس فعلي على خط مشبّع)
            var nextEngaged = engaged
            if (top == 0 || !lowerActive) {
                nextEngaged = false
            } else if (!engaged) {
                val plateau = prevRate >= 0.0 && totalRate <= prevRate * PLATEAU_GROWTH + 2048.0
                if (lowerRate >= LOW_BULK_ENGAGE_RATE &&
                    totalRate >= MIN_ENGAGE_RATE &&
                    totalRate >= capacity * ENGAGE_RATIO &&
                    plateau
                ) {
                    nextEngaged = true
                    lastBindingNanos = now
                    probing = false
                    probeIntervalNanos = PROBE_MIN_INTERVAL_NANOS
                    nextProbeNanos = now + probeIntervalNanos
                }
            } else if (now - lastBindingNanos > BINDING_HOLD_NANOS) {
                // المستويات الأقل لم تعد تصطدم بالميزانية: الخط غير مشبّع الآن
                nextEngaged = false
            }

            if (!nextEngaged) {
                probing = false
                val decay = exp(-dt / CAPACITY_DECAY_TAU_SEC)
                capacity = maxOf(capacity * decay, totalRate, MIN_CAPACITY)
                engaged = false
                cappedMask = 0
                topLevel = 0
                currentAggregateBudget = 0L
                return
            }

            // 5) استكشاف سريع لسعة الخط عند التصادم المستمر مع الميزانية
            if (!probing) {
                if (now >= nextProbeNanos && now - lastBindingNanos <= BINDING_NOW_NANOS) {
                    probing = true
                    probeStartNanos = now
                    probeMeasureStartNanos = 0L
                    probeMeasureBytes = 0L
                }
            } else if (now - probeStartNanos >= PROBE_DURATION_NANOS) {
                val span = now - probeMeasureStartNanos
                val measured = if (probeMeasureStartNanos != 0L && span > 0L) {
                    probeMeasureBytes / (span / 1_000_000_000.0)
                } else {
                    0.0
                }
                if (measured >= capacity * PROBE_SUCCESS_RATIO) {
                    capacity = maxOf(measured, capacity * PROBE_JUMP_FACTOR)
                    probeIntervalNanos = PROBE_MIN_INTERVAL_NANOS
                } else {
                    probeIntervalNanos = minOf(probeIntervalNanos * 2, PROBE_MAX_INTERVAL_NANOS)
                }
                probing = false
                nextProbeNanos = now + probeIntervalNanos
            }

            // 6) حساب ميزانية المستويات الأقل مع حد أدنى متدرج حسب فارق الأولوية
            var highRate = 0.0
            for (p in top until LEVELS) highRate += levelRate[p]
            val effectiveGap = (top - highestActiveLower).coerceIn(1, LEVELS - 1)
            val minLowShare = (0.45 - effectiveGap * 0.035).coerceIn(0.10, 0.42)
            var budget = maxOf(
                capacity * TARGET_UTILIZATION - highRate,
                capacity * minLowShare,
                MIN_LOW_BUDGET
            )
            if (probing) budget += capacity * PROBE_BOOST_FACTOR
            val budgetLong = budget.toLong()
            aggregateBucket.setRate(budgetLong)
            currentAggregateBudget = budgetLong

            // توزيع موزون بين المستويات الأقل الثقيلة فقط عند تنافس مستويين فأكثر منها
            var heavyMask = 0
            var heavyCount = 0
            var weightSum = 0.0
            for (p in 0 until top) {
                if (levelRate[p] >= capacity * HEAVY_LEVEL_SHARE) {
                    heavyMask = heavyMask or (1 shl p)
                    heavyCount++
                    weightSum += (p + 1).toDouble()
                }
            }
            if (heavyCount >= 2 && weightSum > 0.0) {
                for (p in 0 until top) {
                    if (((heavyMask ushr p) and 1) != 0) {
                        val share = budget * (p + 1) / weightSum
                        levelBuckets[p].setRate(maxOf(share, MIN_LOW_BUDGET / 2).toLong())
                    }
                }
                cappedMask = heavyMask
            } else {
                cappedMask = 0
            }

            topLevel = top
            engaged = true
        }
    }
}

/**
 * كاتب TUN مباشر بدون طابور أو خيط إضافي أو أقفال عامة.
 * كل عملية write() على جهاز TUN في لينكس ذرية على مستوى الحزمة الواحدة، وترتيب حزم كل جلسة TCP
 * مضمون بقفل الجلسة نفسها.
 */
class DirectTunWriter(private val output: FileOutputStream) : NetVpnService.TunWriter {

    private val closed = AtomicBoolean(false)

    override fun write(b: ByteArray, priority: Int, isControl: Boolean, droppable: Boolean) {
        if (closed.get()) return
        try {
            output.write(b)
        } catch (_: Exception) {
            // النفق أُغلق أو الحزمة غير صالحة: نتجاهلها بأمان
        }
    }

    fun close() {
        closed.set(true)
    }
}
