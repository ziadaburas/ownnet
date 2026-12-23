package com.owntek.ownnet.vpn

import android.content.Context
import com.owntek.ownnet.data.AppDatabase
import com.owntek.ownnet.data.ConnectionEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** لقطة غير قابلة للتعديل لحالة اتصال حي لعرضها في الواجهة بكفاءة عالية. */
data class LiveConnection(
    val flowKey: String,
    val uid: Int,
    val packageName: String,
    val appName: String,
    val protocol: String,
    val host: String,           // عنوان الـ IP الوجهة
    val port: Int,
    val startedAt: Long,
    val lastActiveAt: Long,
    val bytesUp: Long,
    val bytesDown: Long,
    val state: String,          // ACTIVE / FINISHED / ERROR
    val error: String? = null,
    val domain: String? = null, // اسم المضيف (Host/Domain من HTTP أو TLS SNI أو DNS)
    val url: String = "",       // الرابط الكامل (أو رابط المضيف مع البروتوكول)
    val httpMethod: String? = null
)

/**
 * مركز الحالة المشترك بين خدمة VPN والواجهة بأداء فائق (Lock-Free Hot Path):
 * - تحديث العدادات على كل حزمة يتم عبر AtomicLong بدون أقفال عالمية وبدون نسخ الخريطة.
 * - يتم نشر لقطة مجمّعة للواجهة كل 350ms فقط عند وجود تغييرات فعلية (يخفّض استهلاك CPU والـ GC جذرياً).
 * - الحفظ في قاعدة البيانات يتم بمعاملة واحدة مجمّعة (Batch Transaction) فقط للاتصالات المتغيرة وأثناء عمل VPN فقط.
 */
object TrafficHub {

    private const val MAX_LIVE_ENTRIES = 300
    private const val UI_PUBLISH_INTERVAL_MS = 350L
    private const val DB_PERSIST_INTERVAL_MS = 15_000L
    private const val RECONCILE_INTERVAL_MS = 1_000L
    private const val STALE_ACTIVE_GRACE_MS = 3_000L

    private class MutableEntry(
        val flowKey: String,
        val uid: Int,
        val packageName: String,
        val appName: String,
        val protocol: String,
        val host: String,
        val port: Int,
        val startedAt: Long,
        initialDomain: String?,
        initialUrl: String,
        initialHttpMethod: String?
    ) {
        val lastActiveAt = AtomicLong(startedAt)
        val bytesUp = AtomicLong(0L)
        val bytesDown = AtomicLong(0L)
        @Volatile var state: String = "ACTIVE"
        @Volatile var error: String? = null
        @Volatile var domain: String? = initialDomain
        @Volatile var url: String = initialUrl
        @Volatile var httpMethod: String? = initialHttpMethod
        val dbDirty = AtomicBoolean(true)

        fun toSnapshot(): LiveConnection {
            val s = state
            val err = error
            return LiveConnection(
                flowKey = flowKey,
                uid = uid,
                packageName = packageName,
                appName = appName,
                protocol = protocol,
                host = host,
                port = port,
                startedAt = startedAt,
                lastActiveAt = lastActiveAt.get(),
                bytesUp = bytesUp.get(),
                bytesDown = bytesDown.get(),
                state = s,
                error = err,
                domain = domain,
                url = url,
                httpMethod = httpMethod
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _live = MutableStateFlow<Map<String, LiveConnection>>(emptyMap())
    val live: StateFlow<Map<String, LiveConnection>> = _live

    private val _totalDown = MutableStateFlow(0L)
    val totalDown: StateFlow<Long> = _totalDown

    private val _totalUp = MutableStateFlow(0L)
    val totalUp: StateFlow<Long> = _totalUp

    private val totalDownAtomic = AtomicLong(0L)
    private val totalUpAtomic = AtomicLong(0L)

    private val entries = ConcurrentHashMap<String, MutableEntry>()
    private val uiDirty = AtomicBoolean(false)
    private val pruneLock = Any()

    @Volatile private var appCtx: Context? = null
    @Volatile private var publishJob: Job? = null
    @Volatile private var persistJob: Job? = null
    @Volatile private var activeFlowChecker: ((String) -> Boolean)? = null

    fun setActiveFlowChecker(checker: ((String) -> Boolean)?) {
        activeFlowChecker = checker
    }

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        startBackgroundWorkers()
    }

    /** يُشغّل مهام النشر المجمّع والحفظ الدوري فقط أثناء نشاط خدمة VPN. */
    fun onVpnStarted(ctx: Context) {
        appCtx = ctx.applicationContext
        startBackgroundWorkers()
    }

    /** يوقف الحلقات الدورية فور إيقاف VPN مع إنهاء جميع الاتصالات النشطة ونشر آخر حالة للواجهة. */
    fun onVpnStopped() {
        activeFlowChecker = null
        finishAllActive()
        publishSnapshotNow()
        persistNow(prune = true)
        publishJob?.cancel()
        publishJob = null
        persistJob?.cancel()
        persistJob = null
    }

    private fun startBackgroundWorkers() {
        if (publishJob?.isActive != true) {
            publishJob = scope.launch {
                var lastReconcileAt = 0L
                while (isActive) {
                    delay(UI_PUBLISH_INTERVAL_MS)
                    val now = System.currentTimeMillis()
                    if (now - lastReconcileAt >= RECONCILE_INTERVAL_MS) {
                        lastReconcileAt = now
                        reconcileStaleActiveEntries(now)
                    }
                    if (uiDirty.compareAndSet(true, false)) {
                        publishSnapshotNow()
                    }
                    if (!NetVpnService.isRunning && !uiDirty.get()) {
                        break
                    }
                }
            }
        }
        if (persistJob?.isActive != true) {
            persistJob = scope.launch {
                while (isActive) {
                    delay(DB_PERSIST_INTERVAL_MS)
                    if (!NetVpnService.isRunning) {
                        persistDirtyBatch(prune = true)
                        break
                    }
                    persistDirtyBatch(prune = false)
                }
            }
        }
    }

    fun isConnectionActive(flowKey: String): Boolean = entries[flowKey]?.state == "ACTIVE"

    fun startConnection(
        flowKey: String,
        uid: Int,
        packageName: String,
        appName: String,
        protocol: String,
        host: String,
        port: Int,
        now: Long,
        domain: String? = null,
        url: String? = null,
        httpMethod: String? = null
    ) {
        val effectiveUrl = url?.takeIf { it.isNotBlank() }
            ?: ConnectionInspector.buildDefaultUrl(protocol, domain, host, port)
        val entry = MutableEntry(
            flowKey = flowKey,
            uid = uid,
            packageName = packageName,
            appName = appName,
            protocol = protocol,
            host = host,
            port = port,
            startedAt = now,
            initialDomain = domain,
            initialUrl = effectiveUrl,
            initialHttpMethod = httpMethod
        )
        entries[flowKey] = entry
        if (entries.size > MAX_LIVE_ENTRIES) {
            trimEntries()
        }
        uiDirty.set(true)
    }

    /** يحدّث اسم المضيف والرابط الكامل لاتصال حي بعد استخراج HTTP/TLS SNI/DNS. */
    fun updateConnectionMeta(
        flowKey: String,
        domain: String? = null,
        url: String? = null,
        httpMethod: String? = null
    ) {
        val e = entries[flowKey] ?: return
        var changed = false
        if (!domain.isNullOrBlank() && e.domain != domain) {
            e.domain = domain
            changed = true
        }
        if (!url.isNullOrBlank() && e.url != url) {
            e.url = url
            changed = true
        }
        if (!httpMethod.isNullOrBlank() && e.httpMethod != httpMethod) {
            e.httpMethod = httpMethod
            changed = true
        }
        if (changed) {
            e.dbDirty.set(true)
            uiDirty.set(true)
        }
    }

    /** يحذف جميع الاتصالات المعروضة حالياً من الشاشة فوراً. */
    fun clearConnections() {
        entries.clear()
        uiDirty.set(false)
        _live.value = emptyMap()
    }

    /** المسار الساخن — خالٍ تماماً من الأقفال والتخصيصات (Zero-Lock, Zero-Allocation). */
    fun updateBytes(flowKey: String, up: Long, down: Long) {
        if (up > 0L) totalUpAtomic.addAndGet(up)
        if (down > 0L) totalDownAtomic.addAndGet(down)
        val e = entries[flowKey]
        if (e != null) {
            if (up > 0L) e.bytesUp.addAndGet(up)
            if (down > 0L) e.bytesDown.addAndGet(down)
            e.lastActiveAt.set(System.currentTimeMillis())
            e.dbDirty.set(true)
        }
        uiDirty.set(true)
    }

    fun finishConnection(flowKey: String, error: String? = null, expectedStartedAt: Long? = null) {
        val e = entries[flowKey] ?: return
        val changed = synchronized(e) {
            if (e.state != "ACTIVE") {
                false
            } else if (expectedStartedAt != null && e.startedAt != expectedStartedAt) {
                false
            } else {
                e.error = error
                e.state = if (error == null) "FINISHED" else "ERROR"
                e.lastActiveAt.set(System.currentTimeMillis())
                e.dbDirty.set(true)
                true
            }
        }
        if (changed) {
            uiDirty.set(true)
        }
    }

    /** ينهي جميع الاتصالات التي ما زالت في حالة ACTIVE (عند إيقاف VPN أو إعادة تهيئة النفق). */
    fun finishAllActive(now: Long = System.currentTimeMillis()) {
        var anyChanged = false
        for (e in entries.values) {
            if (e.state != "ACTIVE") continue
            val changed = synchronized(e) {
                if (e.state != "ACTIVE") {
                    false
                } else {
                    e.state = "FINISHED"
                    e.lastActiveAt.set(now)
                    e.dbDirty.set(true)
                    true
                }
            }
            if (changed) anyChanged = true
        }
        if (anyChanged) {
            uiDirty.set(true)
        }
    }

    /**
     * يتحقق دورياً من أن كل اتصال معروض كـ ACTIVE ما زال له جلسة/سوكت حي فعلاً في الـ Forwarders،
     * ويحوّل الاتصالات المنتهية أو المتوقفة إلى FINISHED لمنع بقائها نشطة للأبد.
     */
    private fun reconcileStaleActiveEntries(now: Long) {
        if (!NetVpnService.isRunning) {
            finishAllActive(now)
            return
        }
        val checker = activeFlowChecker ?: return
        var anyChanged = false
        for (e in entries.values) {
            if (e.state != "ACTIVE") continue
            if (now - e.startedAt < STALE_ACTIVE_GRACE_MS) continue
            if (now - e.lastActiveAt.get() < STALE_ACTIVE_GRACE_MS) continue
            if (checker(e.flowKey)) continue
            val changed = synchronized(e) {
                if (e.state != "ACTIVE") {
                    false
                } else {
                    e.state = "FINISHED"
                    e.dbDirty.set(true)
                    true
                }
            }
            if (changed) anyChanged = true
        }
        if (anyChanged) {
            uiDirty.set(true)
        }
    }

    private fun trimEntries() {
        synchronized(pruneLock) {
            if (entries.size <= MAX_LIVE_ENTRIES) return
            val excess = entries.size - MAX_LIVE_ENTRIES
            val toRemove = entries.values
                .sortedWith(compareBy<MutableEntry> { it.state == "ACTIVE" }.thenBy { it.lastActiveAt.get() })
                .take(excess)
            for (item in toRemove) {
                entries.remove(item.flowKey, item)
            }
        }
    }

    private fun publishSnapshotNow() {
        _totalUp.value = totalUpAtomic.get()
        _totalDown.value = totalDownAtomic.get()
        val snap = LinkedHashMap<String, LiveConnection>(entries.size)
        for ((k, v) in entries) {
            snap[k] = v.toSnapshot()
        }
        _live.value = snap
    }

    /** حفظ مجمّع فوري للاتصالات المتغيرة فقط في معاملة SQLite واحدة. */
    fun persistNow(prune: Boolean = false) {
        scope.launch {
            persistDirtyBatch(prune = prune)
        }
    }

    private suspend fun persistDirtyBatch(prune: Boolean) {
        val ctx = appCtx ?: return
        val batch = ArrayList<ConnectionEntity>()
        for (e in entries.values) {
            if (e.dbDirty.compareAndSet(true, false)) {
                batch.add(e.toSnapshot().toEntity())
            }
        }
        if (batch.isEmpty() && !prune) return
        runCatching {
            val dao = AppDatabase.get(ctx).connectionDao()
            if (batch.isNotEmpty()) {
                dao.upsertAll(batch)
            }
            if (prune) {
                dao.pruneOld(keep = 500)
            }
        }
    }

    private fun LiveConnection.toEntity() = ConnectionEntity(
        flowKey, uid, packageName, appName, protocol, host, port,
        startedAt, lastActiveAt, bytesUp, bytesDown, state, error
    )
}
