package com.owntek.ownnet.vpn

import android.content.Context
import com.owntek.ownnet.data.PriorityRepository
import com.owntek.ownnet.data.PrioritySettings
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock

/**
 * محرك الأولوية فائق السلاسة والآمن للألعاب (Game-Safe QoS Priority Engine):
 * 1) طابور أولوية من 12 مستوى (0..10 للتطبيقات + مسار فوري 11 لحزم التحكم و DNS) بدون إسقاط حزم TCP أبداً.
 * 2) إفساح ديناميكي خالٍ من الأقفال العالمية (Lock-Free عبر LockSupport.parkNanos):
 *    - يستثني الحزم التفاعلية الصغيرة وحزم الألعاب (UDP < 512B و TCP < 256B) من أي تأخير حتى لا يتأثر الـ Ping أبداً.
 *    - يفسح فقط حزم التحميل الثقيلة (Bulk Traffic) في التطبيقات الأقل أولوية أثناء نشاط تطبيق أعلى أولوية خلال آخر 250ms.
 * 3) وسم DSCP/TOS للسوكت لتفعيل أولوية Wi-Fi WMM على الراوتر ونظام التشغيل.
 */
object PriorityTrafficEngine {

    private data class ActivePriorityConfig(
        val version: Int,
        val active: Boolean,
        val uidPriorities: Map<Int, Int>
    )

    private const val ACTIVE_WINDOW_NANOS = 250_000_000L // 250ms نافذة رصد نشاط الأولوية العالية
    private const val MIN_YIELD_TCP_BYTES = 256          // لا تأخير للرسائل التفاعلية الصغيرة في TCP
    private const val MIN_YIELD_UDP_BYTES = 512          // لا تأخير لحزم الألعاب والمكالمات الصوتية في UDP
    private const val MAX_YIELD_NANOS = 8_000_000L       // سقف 8ms ناعم للتحميل الثقيل لمنع أي انقطاع أو ارتفاع Ping

    private val versionCounter = AtomicInteger(1)
    private val lastActiveNanos = AtomicLongArray(PrioritySettings.MAX_PRIORITY + 1)

    @Volatile
    private var config = ActivePriorityConfig(
        version = 0,
        active = false,
        uidPriorities = emptyMap()
    )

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
            active = settings.enabled && resolved.isNotEmpty(),
            uidPriorities = resolved
        )
    }

    fun isActive(): Boolean = config.active

    fun priorityFor(uid: Int): Int {
        val c = config
        if (!c.active || uid <= 0) return 0
        return c.uidPriorities[uid] ?: 0
    }

    /** وسم DSCP/TOS للسوكت لتفعيل أولوية Wi-Fi WMM على مستوى الراوتر والنظام. */
    fun dscpTrafficClassFor(uid: Int): Int {
        val prio = priorityFor(uid)
        return when {
            prio >= 8 -> 0xB8 // EF (Expedited Forwarding - ألعاب وصوت فوري)
            prio >= 4 -> 0x88 // AF41 (فيديو وبث وتطبيقات تفاعلية)
            prio >= 1 -> 0x28 // AF11 (بيانات ذات أولوية)
            else -> 0x00      // Best Effort الافتراضي
        }
    }

    /** يسجل نشاط تطبيق ذي أولوية > 0 بصورة خالية من الأقفال (Lock-Free). */
    fun markActivity(uid: Int) {
        val prio = priorityFor(uid)
        if (prio > 0) {
            lastActiveNanos.lazySet(prio, System.nanoTime())
        }
    }

    private fun highestActivePriority(nowNanos: Long): Int {
        for (p in PrioritySettings.MAX_PRIORITY downTo 1) {
            val ts = lastActiveNanos.get(p)
            if (ts > 0L && (nowNanos - ts) <= ACTIVE_WINDOW_NANOS) {
                return p
            }
        }
        return 0
    }

    /**
     * حجم نافذة TCP المقترح للرفع عند وجود تطبيق أعلى أولوية نشط حالياً
     * لتقليل تضخم الطوابير (Bufferbloat) مع إبقاء اتصال التطبيق الأقل أولوية سليماً.
     */
    fun recommendedUploadWindowCap(uid: Int, destPort: Int): Int {
        val c = config
        if (!c.active || destPort == 53) return 65535
        val myPrio = priorityFor(uid)
        val top = highestActivePriority(System.nanoTime())
        val gap = top - myPrio
        return when {
            gap <= 2 -> 65535
            gap <= 5 -> 32768
            gap <= 8 -> 16384
            else -> 8192
        }
    }

    /**
     * إفساح سلس خالٍ من الأقفال للتطبيقات الأعلى أولوية أثناء التنافس الفعلي فقط:
     * - الألعاب والحزم الصغيرة (UDP < 512B، TCP < 256B، DNS) تمر فوراً (0 انتظار).
     * - التطبيقات ذات الأولوية الأعلى أو المساوية للأعلى النشط تمر فوراً (0 انتظار).
     * - عند خمول التطبيقات عالية الأولوية (> 250ms) تعود السرعة 100% للجميع فوراً.
     */
    fun yieldIfContended(
        uid: Int,
        destPort: Int,
        bytes: Int,
        isUdp: Boolean = false,
        isCancelled: () -> Boolean
    ) {
        val c = config
        if (!c.active || destPort == 53) return

        val myPrio = if (uid > 0) (c.uidPriorities[uid] ?: 0) else 0
        val now = System.nanoTime()
        // نسجل نشاط التطبيق عالي الأولوية حتى على الحزم الصغيرة (مثل حزم الألعاب) لتفسح لها التحميلات الثقيلة
        if (myPrio > 0) {
            lastActiveNanos.lazySet(myPrio, now)
        }

        val minBytes = if (isUdp) MIN_YIELD_UDP_BYTES else MIN_YIELD_TCP_BYTES
        if (bytes < minBytes) return

        val topActive = highestActivePriority(now)
        val gap = topActive - myPrio
        if (gap <= 0) return

        // زمن إفساح لطيف وخالٍ من الأقفال (من ~0.2ms عند فرق 1 إلى سقف 8ms للتحميلات الضخمة فقط)
        val basePerMtuMs = gap * gap * 0.06 + gap * 0.12
        val scale = (bytes / 1400.0).coerceIn(0.20, 1.2)
        val yieldNanos = (basePerMtuMs * scale * 1_000_000.0)
            .toLong()
            .coerceIn(150_000L, MAX_YIELD_NANOS)

        val deadline = now + yieldNanos
        while (!isCancelled() && config.version == c.version) {
            val rem = deadline - System.nanoTime()
            if (rem <= 0L) break
            LockSupport.parkNanos(rem)
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt()
                break
            }
        }
    }
}

/**
 * كاتب TUN مزوّد بطابور أولوية من 12 مستوى (0..10 + مسار فوري 11 لحزم التحكم و DNS):
 * - لا يُسقط حزم TCP نهائياً (يطبّق ضغطاً خلفياً لطيفاً فقط على القنوات منخفضة الأولوية عند الامتلاء).
 * - يضمن الترتيب الدقيق للحزم عند الانتقال بين المسار السريع والمسار المجدول بدون Data Race.
 * - يدعم إسقاط حزم UDP المتراكمة القديمة فقط (Anti-Bufferbloat) عند تفعيل droppable = true.
 */
class PriorityTunWriter(private val output: FileOutputStream) : NetVpnService.TunWriter {

    companion object {
        private const val CONTROL_LANE = 11
        private const val LANE_COUNT = 12
        private const val MAX_HIGH_LANE_PACKETS = 512
        private const val MAX_LOW_LANE_PACKETS = 256
        private const val BACKPRESSURE_MAX_WAIT_NANOS = 12_000_000L // 12ms كحد أقصى للضغط الخلفي لمنع أي توقف
    }

    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val laneNotFull = lock.newCondition()
    private val directWriteLock = Any()
    private val lanes = Array(LANE_COUNT) { ArrayDeque<ByteArray>(64) }
    private var totalQueued = 0
    @Volatile private var hasPendingScheduledWork = false
    private val closed = AtomicBoolean(false)

    private val writerThread = Thread({ drainLoop() }, "tun-priority-writer").apply {
        isDaemon = false
        priority = (Thread.MAX_PRIORITY - 1).coerceIn(Thread.NORM_PRIORITY, Thread.MAX_PRIORITY)
        start()
    }

    override fun write(b: ByteArray, priority: Int, isControl: Boolean, droppable: Boolean) {
        if (closed.get()) return

        // المسار السريع (Fast-Path): يعمل فقط عند إيقاف الأولوية وعدم وجود أي حزم مجدولة قيد الإرسال
        if (!PriorityTrafficEngine.isActive() && !hasPendingScheduledWork) {
            synchronized(directWriteLock) {
                if (!hasPendingScheduledWork && !closed.get()) {
                    runCatching { output.write(b) }
                    return
                }
            }
        }

        val lane = if (isControl) CONTROL_LANE else priority.coerceIn(0, PrioritySettings.MAX_PRIORITY)
        val cap = if (lane >= 6) MAX_HIGH_LANE_PACKETS else MAX_LOW_LANE_PACKETS

        lock.lock()
        try {
            if (closed.get()) return
            val q = lanes[lane]
            if (q.size >= cap) {
                when {
                    lane == CONTROL_LANE -> {
                        // حزم التحكم و DNS لا تُسقط ولا تنتظر أبداً
                        q.addLast(b)
                        totalQueued++
                    }
                    droppable -> {
                        // حزم UDP فقط: إسقاط أقدم حزمة متأخرة لمنع Bufferbloat في الألعاب
                        q.pollFirst()
                        q.addLast(b)
                    }
                    else -> {
                        // حزم TCP: لا تُسقط أبداً! نطبّق ضغطاً خلفياً لطيفاً على القناة منخفضة الأولوية فقط
                        if (lane < 6) {
                            var waitRem = BACKPRESSURE_MAX_WAIT_NANOS
                            while (q.size >= cap && waitRem > 0L && !closed.get()) {
                                waitRem = try {
                                    laneNotFull.awaitNanos(waitRem)
                                } catch (_: InterruptedException) {
                                    Thread.currentThread().interrupt()
                                    break
                                }
                            }
                        }
                        if (closed.get()) return
                        q.addLast(b)
                        totalQueued++
                    }
                }
            } else {
                q.addLast(b)
                totalQueued++
            }
            hasPendingScheduledWork = true
            notEmpty.signal()
        } finally {
            lock.unlock()
        }
    }

    private fun drainLoop() {
        val batch = ArrayList<ByteArray>(32)
        while (!closed.get()) {
            batch.clear()
            lock.lock()
            try {
                while (totalQueued == 0 && !closed.get()) {
                    hasPendingScheduledWork = false
                    notEmpty.await()
                }
                if (closed.get()) break

                // 1) مسار التحكم و DNS (المستوى 11) يُمرّر دائماً قبل كل شيء
                drainLaneLocked(CONTROL_LANE, 64, batch)

                // 2) جدولة الأولوية الموزونة من الأعلى (10) إلى الأدنى (0) مع منع المجاعة
                if (batch.isEmpty()) {
                    var pickedHigh = false
                    for (lane in PrioritySettings.MAX_PRIORITY downTo 0) {
                        val q = lanes[lane]
                        if (q.isEmpty()) continue
                        val quantum = if (!pickedHigh) {
                            pickedHigh = true
                            2 + lane * 3
                        } else {
                            if (lane >= 5) 2 else 1
                        }
                        drainLaneLocked(lane, quantum, batch)
                        if (lanes[CONTROL_LANE].isNotEmpty() || batch.size >= 40) break
                    }
                }
                if (batch.isNotEmpty()) {
                    laneNotFull.signalAll()
                }
            } catch (_: InterruptedException) {
                if (closed.get()) break
            } finally {
                lock.unlock()
            }

            if (batch.isNotEmpty()) {
                synchronized(directWriteLock) {
                    for (i in 0 until batch.size) {
                        if (closed.get()) break
                        runCatching { output.write(batch[i]) }
                    }
                    // لا نعيد تفعيل المسار السريع إلا بعد انتهاء كتابة الدفعة الحالية لضمان الترتيب التام
                    if (totalQueued == 0) {
                        lock.lock()
                        try {
                            if (totalQueued == 0) {
                                hasPendingScheduledWork = false
                            }
                        } finally {
                            lock.unlock()
                        }
                    }
                }
            }
        }
    }

    private fun drainLaneLocked(lane: Int, limit: Int, out: MutableList<ByteArray>) {
        val q = lanes[lane]
        var count = 0
        while (count < limit && q.isNotEmpty()) {
            out.add(q.removeFirst())
            totalQueued--
            count++
        }
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            lock.lock()
            try {
                for (q in lanes) q.clear()
                totalQueued = 0
                hasPendingScheduledWork = false
                notEmpty.signalAll()
                laneNotFull.signalAll()
            } finally {
                lock.unlock()
            }
            writerThread.interrupt()
        }
    }
}
