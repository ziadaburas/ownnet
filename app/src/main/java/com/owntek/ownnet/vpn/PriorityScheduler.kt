package com.owntek.ownnet.vpn

import android.content.Context
import com.owntek.ownnet.data.PriorityRepository
import com.owntek.ownnet.data.PrioritySettings
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.locks.ReentrantLock

/**
 * محرك الأولوية عالي الكفاءة (QoS Priority Engine):
 * يجمع بين 3 آليات متكاملة بدون التأثير على استقرار الاتصالات أو الألعاب:
 * 1) طابور أولوية من 12 مستوى (0..10 للتطبيقات + مسار فوري 11 لحزم التحكم و DNS) مع حماية ضد المجاعة (Anti-Starvation).
 * 2) إفساح ديناميكي لحظي (Active Contention Yielding): يفسح جزءاً من عرض النطاق من التطبيقات الأقل أولوية
 *    فقط أثناء نشاط تطبيق أعلى أولوية خلال آخر 250ms، ويعيد السرعة 100% فوراً عند خموله.
 * 3) وسم حزم الشبكة على مستوى نظام التشغيل والراوتر عبر DSCP/TOS (Wi-Fi WMM QoS).
 *
 * عند بقاء جميع التطبيقات على الأولوية الافتراضية 0 (أو إيقاف الميزة)، يعمل المسار السريع (Fast-Path)
 * بدون أي طوابير أو تأخير إضافي نهائياً.
 */
object PriorityTrafficEngine {

    private data class ActivePriorityConfig(
        val version: Int,
        val active: Boolean,
        val uidPriorities: Map<Int, Int>
    )

    private const val ACTIVE_WINDOW_NANOS = 250_000_000L // 250ms نافذة رصد نشاط الأولوية العالية
    private const val MIN_YIELD_PAYLOAD_BYTES = 128
    private const val MAX_YIELD_NANOS = 18_000_000L      // سقف 18ms للحزمة لمنع أي انقطاع أو timeout

    private val versionCounter = AtomicInteger(1)
    private val wakeMonitor = Object()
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
        synchronized(wakeMonitor) {
            wakeMonitor.notifyAll()
        }
    }

    fun isActive(): Boolean = config.active

    fun priorityFor(uid: Int): Int {
        val c = config
        if (!c.active || uid <= 0) return 0
        return c.uidPriorities[uid] ?: 0
    }

    /**
     * وسم DSCP/TOS للسوكت لتفعيل أولوية Wi-Fi WMM على مستوى الراوتر والنظام.
     */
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
            gap <= 5 -> 24576
            gap <= 8 -> 12288
            else -> 6144
        }
    }

    /**
     * إفساح سلس للتطبيقات الأعلى أولوية أثناء التنافس الفعلي فقط:
     * - التطبيقات ذات الأولوية الأعلى أو المساوية للأعلى النشط تمر فوراً (0 انتظار).
     * - DNS وحزم التحكم والرسائل الصغيرة (< 128 بايت) لا تُؤخّر أبداً.
     * - التطبيقات الأقل أولوية تُفسح برفق فقط أثناء وجود تطبيق أعلى أولوية نشط فعلياً.
     */
    fun yieldIfContended(
        uid: Int,
        destPort: Int,
        bytes: Int,
        isCancelled: () -> Boolean
    ) {
        val c = config
        if (!c.active || destPort == 53) return

        val myPrio = if (uid > 0) (c.uidPriorities[uid] ?: 0) else 0
        val now = System.nanoTime()
        if (myPrio > 0) {
            lastActiveNanos.lazySet(myPrio, now)
        }

        if (bytes < MIN_YIELD_PAYLOAD_BYTES) return

        val topActive = highestActivePriority(now)
        val gap = topActive - myPrio
        if (gap <= 0) return

        // زمن إفساح تناسبي سلس (من ~0.35ms عند فرق 1 إلى ~12ms عند فرق 10 لكل حزمة MTU 1400B)
        val basePerMtuMs = gap * gap * 0.12 + gap * 0.20
        val scale = (bytes / 1400.0).coerceIn(0.15, 1.5)
        val yieldNanos = (basePerMtuMs * scale * 1_000_000.0)
            .toLong()
            .coerceIn(200_000L, MAX_YIELD_NANOS)

        val deadline = now + yieldNanos
        synchronized(wakeMonitor) {
            while (!isCancelled() && config.version == c.version) {
                val rem = deadline - System.nanoTime()
                if (rem <= 0L) break
                val ms = rem / 1_000_000L
                val ns = (rem % 1_000_000L).toInt()
                try {
                    wakeMonitor.wait(ms, ns)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
    }
}

/**
 * كاتب TUN مزوّد بطابور أولوية من 12 مستوى (0..10 + مسار فوري 11 لحزم التحكم و DNS)
 * مع جدولة موزونة (Weighted Priority Queue) تضمن تمرير الأعلى أولوية أولاً بدون مجاعة للأقل أولوية.
 */
class PriorityTunWriter(private val output: FileOutputStream) : NetVpnService.TunWriter {

    companion object {
        private const val CONTROL_LANE = 11
        private const val LANE_COUNT = 12
        private const val MAX_HIGH_LANE_PACKETS = 512
        private const val MAX_LOW_LANE_PACKETS = 256
    }

    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val directWriteLock = Any()
    private val lanes = Array(LANE_COUNT) { ArrayDeque<ByteArray>(64) }
    private var totalQueued = 0
    private val closed = AtomicBoolean(false)

    private val writerThread = Thread({ drainLoop() }, "tun-priority-writer").apply {
        isDaemon = false
        priority = (Thread.MAX_PRIORITY - 1).coerceIn(Thread.NORM_PRIORITY, Thread.MAX_PRIORITY)
        start()
    }

    override fun write(b: ByteArray, priority: Int, isControl: Boolean) {
        if (closed.get()) return

        // المسار السريع (Fast-Path): عند عدم تفعيل أي أولوية فوق 0 وفراغ الطوابير، نكتب مباشرة بدون أي تأخير
        if (!PriorityTrafficEngine.isActive() && totalQueued == 0) {
            synchronized(directWriteLock) {
                runCatching { output.write(b) }
            }
            return
        }

        val lane = if (isControl) CONTROL_LANE else priority.coerceIn(0, PrioritySettings.MAX_PRIORITY)
        val cap = if (lane >= 6) MAX_HIGH_LANE_PACKETS else MAX_LOW_LANE_PACKETS

        lock.lock()
        try {
            if (closed.get()) return
            val q = lanes[lane]
            if (q.size >= cap) {
                // حماية الذاكرة ومنع Bufferbloat في حال امتلاء طابور منخفض الأولوية
                if (lane == CONTROL_LANE) {
                    // حزم التحكم لا تُسقط أبداً
                    q.addLast(b)
                    totalQueued++
                } else {
                    q.pollFirst()
                    q.addLast(b)
                }
            } else {
                q.addLast(b)
                totalQueued++
            }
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
                    notEmpty.await()
                }
                if (closed.get()) break

                // 1) مسار التحكم و DNS (المستوى 11) يُمرّر دائماً قبل كل شيء
                drainLaneLocked(CONTROL_LANE, 64, batch)

                // 2) جدولة الأولوية الموزونة من الأعلى (10) إلى الأدنى (0)
                // الأعلى أولوية يحصل على حصة أكبر ويُمرّر أولاً، مع حصة دنيا مضمونة للأقل أولوية منعاً للمجاعة
                if (batch.isEmpty()) {
                    var pickedHigh = false
                    for (lane in PrioritySettings.MAX_PRIORITY downTo 0) {
                        val q = lanes[lane]
                        if (q.isEmpty()) continue
                        val quantum = if (!pickedHigh) {
                            // أعلى مستوى نشط حالياً يأخذ حصته الكاملة المتناسبة مع أولويته (2..32 حزمة)
                            pickedHigh = true
                            2 + lane * 3
                        } else {
                            // مستويات أقل منتظرة تأخذ حصة صغيرة مضمونة (1..2 حزمة) لمنع المجاعة وانقطاع TCP
                            if (lane >= 5) 2 else 1
                        }
                        drainLaneLocked(lane, quantum, batch)
                        // نتحقق باستمرار إذا وصلت حزمة تحكم أو أولوية أعلى لتقليل التأخير لأدنى حد
                        if (lanes[CONTROL_LANE].isNotEmpty() || batch.size >= 40) break
                    }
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
                notEmpty.signalAll()
            } finally {
                lock.unlock()
            }
            writerThread.interrupt()
        }
    }
}
