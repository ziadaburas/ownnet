package com.owntek.ownnet.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.data.AppDatabase
import com.owntek.ownnet.data.SettingsRepository
import com.owntek.ownnet.tile.TileUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

class NetVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.owntek.ownnet.START"
        const val ACTION_STOP = "com.owntek.ownnet.STOP"
        const val ACTION_RELOAD_RULES = "com.owntek.ownnet.RELOAD_RULES"
        const val EXTRA_ACTIVATE_PROFILE_ID = "com.owntek.ownnet.EXTRA_ACTIVATE_PROFILE_ID"
        const val EXTRA_ENABLE_FIREWALL = "com.owntek.ownnet.EXTRA_ENABLE_FIREWALL"
        const val EXTRA_DISABLE_FIREWALL = "com.owntek.ownnet.EXTRA_DISABLE_FIREWALL"
        const val CHANNEL_ID = "ownnet_channel"
        const val NOTIF_ID = 1001

        private val _isRunning = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunning
        var isRunning: Boolean
            get() = _isRunning.value
            private set(value) { _isRunning.value = value }

        @Volatile private var activeInstance: NetVpnService? = null

        fun reloadRules() {
            activeInstance?.reloadRulesAsync()
        }
    }

    var tunOutput: TunWriter? = null
    private var priorityTunWriter: PriorityTunWriter? = null
    private lateinit var tun: ParcelFileDescriptor
    private var tcpForwarder: TcpForwarder? = null
    private var udpForwarder: UdpForwarder? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** ذاكرة قواعد الحظر المحمّلة: uid -> مسموح؟ */
    @Volatile private var allowedUids: Set<Int> = emptySet()
    /** وضع "القائمة البيضاء" (السماح للمحدد فقط عند وجود بروفايل نشط) */
    @Volatile private var whitelistMode = false

    private val appNameCache = ConcurrentHashMap<Int, String>()
    private val pkgNameCache = ConcurrentHashMap<Int, String>()
    private val uidCache = ConcurrentHashMap<String, Int>()

    fun packageNameFor(uid: Int): String {
        if (uid <= 0) return "system"
        return pkgNameCache.getOrPut(uid) {
            runCatching { packageManager.getPackagesForUid(uid)?.firstOrNull() }.getOrNull()
                ?: "uid:$uid"
        }
    }

    fun appNameFor(uid: Int): String {
        if (uid <= 0) return "النظام"
        return appNameCache.getOrPut(uid) {
            try {
                val pm = packageManager
                pm.getPackagesForUid(uid)?.firstOrNull()?.let { pkg ->
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                } ?: "UID $uid"
            } catch (_: Exception) { "UID $uid" }
        }
    }

    /** هل يُسمح لهذا الاتصال؟ null يعني حظر. */
    private fun isAllowed(uid: Int, destPort: Int): Int? {
        if (!whitelistMode) return uid.coerceAtLeast(0)
        // السماح لحل أسماء النطاقات (DNS) من خدمة النظام (netd/dns) حتى تعمل التطبيقات المسموحة
        if (destPort == 53 && uid < Process.FIRST_APPLICATION_UID) {
            return uid.coerceAtLeast(0)
        }
        // اتصالات نواة/نظام مجهولة الـ UID (أو على إصدارات أقدم من Android 10)
        if (uid <= 0) return 0
        return if (allowedUids.contains(uid)) uid else null
    }

    private fun isUidCurrentlyAllowed(uid: Int): Boolean {
        if (!whitelistMode) return true
        if (uid <= 0) return true
        return allowedUids.contains(uid)
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        TrafficHub.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val disableFirewall = intent.getBooleanExtra(EXTRA_DISABLE_FIREWALL, false)
                if (disableFirewall) {
                    stopVpn(deferStopSelf = true)
                    scope.launch {
                        runCatching { SettingsRepository(this@NetVpnService).setFirewallEnabled(false) }
                        TileUpdater.requestAllVpnTilesUpdate(this@NetVpnService)
                        stopSelf()
                    }
                } else {
                    stopVpn()
                }
                return START_NOT_STICKY
            }
            ACTION_RELOAD_RULES -> {
                reloadRulesAsync()
                return START_STICKY
            }
        }
        startAsForeground()
        val activateProfileId = intent?.getLongExtra(EXTRA_ACTIVATE_PROFILE_ID, -1L) ?: -1L
        val enableFirewall = intent?.getBooleanExtra(EXTRA_ENABLE_FIREWALL, false) == true
        val alreadyRunning = isRunning
        scope.launch {
            if (activateProfileId > 0L) {
                val db = AppDatabase.get(this@NetVpnService)
                db.profileDao().deactivateAll()
                db.profileDao().setActive(activateProfileId, true)
            }
            if (enableFirewall) {
                runCatching { SettingsRepository(this@NetVpnService).setFirewallEnabled(true) }
            }
            loadRules()
            if (alreadyRunning) {
                tcpForwarder?.closeDisallowed { uid -> isUidCurrentlyAllowed(uid) }
                udpForwarder?.closeDisallowed { uid -> isUidCurrentlyAllowed(uid) }
                TileUpdater.requestAllVpnTilesUpdate(this@NetVpnService)
            } else {
                setupVpn()
            }
        }
        return START_STICKY
    }

    fun reloadRulesAsync() {
        scope.launch {
            loadRules()
            tcpForwarder?.closeDisallowed { uid -> isUidCurrentlyAllowed(uid) }
            udpForwarder?.closeDisallowed { uid -> isUidCurrentlyAllowed(uid) }
            TileUpdater.requestAllVpnTilesUpdate(this@NetVpnService)
        }
    }

    private suspend fun loadRules() {
        SpeedLimiterEngine.reloadFromRepository(this)
        PriorityTrafficEngine.reloadFromRepository(this)
        val settings = runCatching { SettingsRepository(this).settings.first() }.getOrNull()
        if (settings != null && !settings.firewallEnabled) {
            whitelistMode = false
            allowedUids = emptySet()
            Log.i("NetVpn", "Firewall disabled: allowing all apps")
            return
        }
        val db = AppDatabase.get(this)
        val profile = db.profileDao().activeProfile()
        if (profile != null) {
            whitelistMode = true
            allowedUids = db.appRuleDao().rulesForNow(profile.id)
                .filter { it.allowed }
                .map { it.uid }
                .toSet()
            Log.i("NetVpn", "Loaded profile '${profile.name}': allowedUids=$allowedUids")
        } else {
            whitelistMode = false
            allowedUids = emptySet() // بروفايل none: السماح للجميع
            Log.i("NetVpn", "Active profile 'none': allowing all apps")
        }
    }

    private fun setupVpn() {
        val builder = Builder()
            .setSession("OwnNet")
            .setMtu(1500)
            .addAddress("10.111.222.1", 24)
            .addDnsServer("8.8.8.8")
            .addDnsServer("8.8.4.4")
            .addRoute("0.0.0.0", 0)

        // استثناء التطبيق نفسه لتجنب حلقة توجيه ذاتية
        runCatching { builder.addDisallowedApplication(packageName) }

        try {
            tun = builder.establish() ?: run {
                Log.e("NetVpn", "establish() = null — أذونات VPN مرفوضة؟")
                stopVpn()
                return
            }
        } catch (e: Exception) {
            Log.e("NetVpn", "establish failed", e)
            stopVpn()
            return
        }

        val tcp = TcpForwarder(this)
        val udp = UdpForwarder(this)
        tcpForwarder = tcp
        udpForwarder = udp
        isRunning = true
        TileUpdater.requestAllVpnTilesUpdate(this)

        Thread {
            val input = FileInputStream(tun.fileDescriptor)
            val output = FileOutputStream(tun.fileDescriptor)
            val writer = PriorityTunWriter(output)
            priorityTunWriter = writer
            tunOutput = writer
            val buf = ByteArray(65535)
            try {
                while (isRunning) {
                    val len = input.read(buf)
                    if (len <= 0) continue
                    val pkt = IpPacket.parse(buf, len) ?: continue

                    if (pkt.protocol == 6) {
                        val flowKey = "tcp:${pkt.sourceIp}:${pkt.sourcePort}:${pkt.destIp}:${pkt.destPort}"
                        val uid = resolveUidCached(
                            flowKey, 6, pkt.sourceIp, pkt.sourcePort, pkt.destIp, pkt.destPort
                        )
                        val allowedUid = isAllowed(uid, pkt.destPort)
                        tcp.handle(pkt, allowedUid, uid)
                        if ((pkt.tcpFlags and (IpPacket.FLAG_FIN or IpPacket.FLAG_RST)) != 0) {
                            uidCache.remove(flowKey)
                        }
                    } else if (pkt.protocol == 17) {
                        val flowKey = "udp:${pkt.sourceIp}:${pkt.sourcePort}:${pkt.destIp}:${pkt.destPort}"
                        val uid = resolveUidCached(
                            flowKey, 17, pkt.sourceIp, pkt.sourcePort, pkt.destIp, pkt.destPort
                        )
                        val allowedUid = isAllowed(uid, pkt.destPort)
                        if (allowedUid == null) {
                            // حظر حزمة UDP دون إغراق سجل الاتصالات
                            continue
                        }
                        if (TrafficHub.live.value[flowKey]?.state != "ACTIVE") {
                            TrafficHub.startConnection(
                                flowKey, allowedUid,
                                packageNameFor(allowedUid), appNameFor(allowedUid),
                                "UDP", pkt.destIp, pkt.destPort, System.currentTimeMillis()
                            )
                        }
                        val srcBytes = pkt.ipBytesSrc()
                        val dstBytes = pkt.ipBytesDst()
                        val srcPort = pkt.sourcePort
                        val dstPort = pkt.destPort
                        udp.forward(flowKey, allowedUid, pkt.destIp, pkt.destPort, pkt.payload) { reply ->
                            val prio = PriorityTrafficEngine.priorityFor(allowedUid)
                            tunOutput?.write(
                                IpPacket.buildUdp(dstBytes, srcBytes, dstPort, srcPort, reply),
                                priority = prio,
                                isControl = (dstPort == 53)
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                if (isRunning) Log.e("NetVpn", "tun loop error", e)
            } finally {
                tcp.closeAll()
                udp.closeAll()
                priorityTunWriter?.close()
                priorityTunWriter = null
                tunOutput = null
                uidCache.clear()
            }
        }.apply { isDaemon = false; name = "tun-reader" }.start()
    }

    private fun resolveUidCached(
        flowKey: String,
        proto: Int,
        srcIp: String,
        srcPort: Int,
        dstIp: String,
        dstPort: Int
    ): Int {
        uidCache[flowKey]?.let { cached ->
            if (cached > 0) return cached
        }
        val uid = UidResolver.resolve(this, proto, dstIp, dstPort, srcPort, srcIp)
        if (uid > 0) {
            if (uidCache.size > 4096) uidCache.clear()
            uidCache[flowKey] = uid
        }
        return uid
    }

    private fun stopVpn(deferStopSelf: Boolean = false) {
        isRunning = false
        TileUpdater.requestAllVpnTilesUpdate(this)
        TrafficHub.persistNow()
        tcpForwarder?.closeAll()
        udpForwarder?.closeAll()
        priorityTunWriter?.close()
        priorityTunWriter = null
        tunOutput = null
        tcpForwarder = null
        udpForwarder = null
        if (::tun.isInitialized) {
            runCatching { tun.close() }
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (!deferStopSelf) {
            stopSelf()
        }
    }

    override fun onRevoke() { stopVpn(); super.onRevoke() }

    override fun onDestroy() {
        isRunning = false
        TileUpdater.requestAllVpnTilesUpdate(this)
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
    }

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "OwnNet", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("OwnNet يعمل")
            .setContentText("مراقبة وحماية حركة المرور نشطة")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID, n,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    interface TunWriter {
        fun write(b: ByteArray, priority: Int = 0, isControl: Boolean = false)
    }
}
