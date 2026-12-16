package com.owntek.ownnet.vpn

import android.content.Context
import android.net.ConnectivityManager
import com.owntek.ownnet.data.AppDatabase
import com.owntek.ownnet.data.ConnectionEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** حالة اتصال حية — نفس بيانات Room لكن يمكن تحديثها بكثافة دون كتابة للقرص كل بايت. */
data class LiveConnection(
    val flowKey: String,
    val uid: Int,
    val packageName: String,
    val appName: String,
    val protocol: String,
    val host: String,
    val port: Int,
    val startedAt: Long,
    var lastActiveAt: Long,
    var bytesUp: Long,
    var bytesDown: Long,
    var state: String,      // ACTIVE / FINISHED / ERROR
    var error: String? = null
)

/** مركز الحالة المشترك بين خدمة الـ VPN والواجهة. */
object TrafficHub {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _live = MutableStateFlow<Map<String, LiveConnection>>(emptyMap())
    val live: StateFlow<Map<String, LiveConnection>> = _live

    private val _totalDown = MutableStateFlow(0L)
    val totalDown: StateFlow<Long> = _totalDown
    private val _totalUp = MutableStateFlow(0L)
    val totalUp: StateFlow<Long> = _totalUp

    // عدادات دلتا لسرعة اللحظية (TrafficStats بديل)
    @Volatile var lastDownSnapshot: Long = 0
    @Volatile var lastUpSnapshot: Long = 0

    // منع إنذار الكتابة المتكرر: حفظ دوري للاتصالات في Room
    private val db by lazy { AppDatabase.get(appCtx) }
    private lateinit var appCtx: Context
    @Volatile private var initialized = false

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        if (initialized) return
        initialized = true
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(3000)
                persistNow()
            }
        }
    }

    private val mapLock = Any()
    private val connectionsMap = LinkedHashMap<String, LiveConnection>()

    private fun publishSnapshotLocked() {
        while (connectionsMap.size > 300) {
            val oldestInactive = connectionsMap.entries.firstOrNull { it.value.state != "ACTIVE" }?.key
                ?: connectionsMap.keys.first()
            connectionsMap.remove(oldestInactive)
        }
        _live.value = connectionsMap.toMap()
    }

    fun startConnection(
        flowKey: String, uid: Int, packageName: String, appName: String,
        protocol: String, host: String, port: Int, now: Long
    ) {
        synchronized(mapLock) {
            connectionsMap[flowKey] = LiveConnection(
                flowKey, uid, packageName, appName, protocol, host, port, now, now, 0, 0, "ACTIVE", null
            )
            publishSnapshotLocked()
        }
    }

    fun updateBytes(flowKey: String, up: Long, down: Long) {
        synchronized(mapLock) {
            val c = connectionsMap[flowKey] ?: return
            connectionsMap[flowKey] = c.copy(
                bytesUp = c.bytesUp + up,
                bytesDown = c.bytesDown + down,
                lastActiveAt = System.currentTimeMillis()
            )
            _totalUp.value += up
            _totalDown.value += down
            publishSnapshotLocked()
        }
    }

    fun finishConnection(flowKey: String, error: String? = null) {
        val entity: ConnectionEntity
        synchronized(mapLock) {
            val c = connectionsMap[flowKey] ?: return
            val updated = c.copy(
                state = if (error == null) "FINISHED" else "ERROR",
                error = error,
                lastActiveAt = System.currentTimeMillis()
            )
            connectionsMap[flowKey] = updated
            publishSnapshotLocked()
            entity = updated.toEntity()
        }
        if (::appCtx.isInitialized) {
            scope.launch { db.connectionDao().upsert(entity) }
        }
    }

    /** حفظ الاتصالات النشطة حاليا في قاعدة البيانات (snapshot). */
    fun persistNow() {
        if (!::appCtx.isInitialized) return
        val list = _live.value.values.map { it.toEntity() }
        if (list.isEmpty()) return
        scope.launch { list.forEach { db.connectionDao().upsert(it) } }
    }

    private fun LiveConnection.toEntity() = ConnectionEntity(
        flowKey, uid, packageName, appName, protocol, host, port,
        startedAt, lastActiveAt, bytesUp, bytesDown, state, error
    )
}
