package com.owntek.ownnet.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.data.AppDatabase
import com.owntek.ownnet.data.NetworkConfig
import com.owntek.ownnet.data.NetworkConfigRepository
import com.owntek.ownnet.data.SettingsRepository
import com.owntek.ownnet.tile.TileUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.concurrent.ConcurrentHashMap

class NetVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.owntek.ownnet.START"
        const val ACTION_STOP = "com.owntek.ownnet.STOP"
        const val ACTION_RELOAD_RULES = "com.owntek.ownnet.RELOAD_RULES"
        const val ACTION_RELOAD_TUN = "com.owntek.ownnet.RELOAD_TUN"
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

        /** يعيد تهيئة نفق VPN بسلاسة عند تغيير حجم MTU أو خوادم DNS أثناء التشغيل. */
        fun reloadTunnelConfig() {
            activeInstance?.reloadTunnelAsync()
        }
    }

    @Volatile var tunOutput: TunWriter? = null
    private var priorityTunWriter: PriorityTunWriter? = null
    @Volatile private var tun: ParcelFileDescriptor? = null
    private var tcpForwarder: TcpForwarder? = null
    private var udpForwarder: UdpForwarder? = null
    private var tunReaderThread: Thread? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()

    /** ذاكرة قواعد الحظر المحمّلة: uid -> مسموح؟ */
    @Volatile private var allowedUids: Set<Int> = emptySet()
    /** حزم التطبيقات المسموحة (مستخدمة كبديل على Android 5–9 حيث لا يتوفر getConnectionOwnerUid) */
    @Volatile private var allowedPackages: Set<String> = emptySet()
    /** وضع القائمة البيضاء (السماح للمحدد فقط عند وجود بروفايل نشط) */
    @Volatile private var whitelistMode = false
    @Volatile private var legacyBlockingTunnel = false
    @Volatile private var netConfig: NetworkConfig = NetworkConfig()
    @Volatile private var customDnsV4Bytes: ByteArray? = null
    @Volatile private var customDnsV6Bytes: ByteArray? = null

    val dnsTimeoutMs: Int get() = netConfig.dnsTimeoutMs

    fun shouldPrioritizeDns(): Boolean = netConfig.prioritizeDnsPackets

    fun redirectedDnsIpFor(origDstBytes: ByteArray): ByteArray? {
        val cfg = netConfig
        if (!cfg.customDnsEnabled || !cfg.forceRedirectDns53) return null
        return if (origDstBytes.size == 16) customDnsV6Bytes else customDnsV4Bytes
    }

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
                } ?: "عملية $uid"
            } catch (_: Exception) { "عملية $uid" }
        }
    }

    fun onFlowClosed(flowKey: String) {
        uidCache.remove(flowKey)
    }

    /** هل يُسمح لهذا الاتصال؟ null يعني حظر. */
    private fun isAllowed(uid: Int, destPort: Int): Int? {
        if (legacyBlockingTunnel) return null
        val cfg = netConfig
        // حجب DNS-over-TLS على المنفذ 853 عند تفعيل خيار منع تجاوز DNS المخصص
        if (cfg.customDnsEnabled && cfg.blockDotPort853 && destPort == 853) {
            return null
        }
        if (!whitelistMode) return uid.coerceAtLeast(0)
        // السماح لحل أسماء النطاقات (DNS) من خدمة النظام (netd/dns) حسب إعداد المستخدم
        if (cfg.allowSystemDnsThroughFirewall && destPort == 53 && uid < Process.FIRST_APPLICATION_UID) {
            return uid.coerceAtLeast(0)
        }
        // اتصالات نواة/نظام أساسية (UID 0 / 1000..9999)؛ أما فشل حل الـ UID (< 0) فيُسمح لـ DNS فقط
        if (uid in 0 until Process.FIRST_APPLICATION_UID) return uid
        if (uid < 0) return if (destPort == 53 && cfg.allowSystemDnsThroughFirewall) 0 else null
        return if (allowedUids.contains(uid)) uid else null
    }

    private fun isUidCurrentlyAllowed(uid: Int): Boolean {
        if (legacyBlockingTunnel) return false
        if (!whitelistMode) return true
        if (uid in 0 until Process.FIRST_APPLICATION_UID) return true
        if (uid < 0) return false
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
                scope.launch {
                    lifecycleMutex.withLock {
                        stopVpnLocked()
                        if (disableFirewall) {
                            runCatching { SettingsRepository(this@NetVpnService).setFirewallEnabled(false) }
                            TileUpdater.requestAllVpnTilesUpdate(this@NetVpnService)
                        }
                        stopSelf()
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_RELOAD_RULES -> {
                reloadRulesAsync()
                return START_STICKY
            }
            ACTION_RELOAD_TUN -> {
                reloadTunnelAsync()
                return START_STICKY
            }
        }
        startAsForeground()
        val activateProfileId = intent?.getLongExtra(EXTRA_ACTIVATE_PROFILE_ID, -1L) ?: -1L
        val enableFirewall = intent?.getBooleanExtra(EXTRA_ENABLE_FIREWALL, false) == true
        scope.launch {
            lifecycleMutex.withLock {
                if (activateProfileId > 0L) {
                    val db = AppDatabase.get(this@NetVpnService)
                    db.profileDao().deactivateAll()
                    db.profileDao().setActive(activateProfileId, true)
                }
                if (enableFirewall) {
                    runCatching { SettingsRepository(this@NetVpnService).setFirewallEnabled(true) }
                }
                loadRules()
                if (isRunning) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        // على Android 5–9 نعيد بناء النفق لتطبيق addAllowedApplication على الحزم المحظورة
                        teardownTunnelLocked()
                        setupVpnLocked()
                    } else {
                        tcpForwarder?.closeDisallowed { uid -> isUidCurrentlyAllowed(uid) }
                        udpForwarder?.closeDisallowed { uid -> isUidCurrentlyAllowed(uid) }
                        TileUpdater.requestAllVpnTilesUpdate(this@NetVpnService)
                    }
                } else {
                    setupVpnLocked()
                }
            }
        }
        return START_STICKY
    }

    fun reloadRulesAsync() {
        scope.launch {
            lifecycleMutex.withLock {
                loadRules()
                if (!isRunning) {
                    TileUpdater.requestAllVpnTilesUpdate(this@NetVpnService)
                    return@withLock
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    teardownTunnelLocked()
                    setupVpnLocked()
                } else {
                    tcpForwarder?.closeDisallowed { uid -> isUidCurrentlyAllowed(uid) }
                    udpForwarder?.closeDisallowed { uid -> isUidCurrentlyAllowed(uid) }
                    TileUpdater.requestAllVpnTilesUpdate(this@NetVpnService)
                }
            }
        }
    }

    fun reloadTunnelAsync() {
        scope.launch {
            lifecycleMutex.withLock {
                loadRules()
                if (!isRunning) return@withLock
                teardownTunnelLocked()
                setupVpnLocked()
            }
        }
    }

    private suspend fun loadRules() {
        val cfg = NetworkConfigRepository.load(this)
        netConfig = cfg
        IpPacket.tunMtu = cfg.effectiveMtu
        customDnsV4Bytes = if (cfg.customDnsEnabled) {
            NetworkConfigRepository.parseIpv4Bytes(cfg.primaryDnsV4)
                ?: NetworkConfigRepository.parseIpv4Bytes(cfg.secondaryDnsV4)
        } else {
            null
        }
        customDnsV6Bytes = if (cfg.customDnsEnabled && cfg.customIpv6DnsEnabled) {
            NetworkConfigRepository.parseIpv6Bytes(cfg.primaryDnsV6)
                ?: NetworkConfigRepository.parseIpv6Bytes(cfg.secondaryDnsV6)
        } else {
            null
        }
        SpeedLimiterEngine.reloadFromRepository(this)
        PriorityTrafficEngine.reloadFromRepository(this)
        val settings = runCatching { SettingsRepository(this).settings.first() }.getOrNull()
        if (settings != null && !settings.firewallEnabled) {
            whitelistMode = false
            allowedUids = emptySet()
            allowedPackages = emptySet()
            Log.i("NetVpn", "Firewall disabled: allowing all apps")
            return
        }
        val db = AppDatabase.get(this)
        val profile = db.profileDao().activeProfile()
        if (profile != null) {
            val rules = db.appRuleDao().rulesForNow(profile.id).filter { it.allowed }
            whitelistMode = true
            allowedUids = rules.map { it.uid }.toSet()
            allowedPackages = rules.map { it.packageName }.toSet()
            Log.i("NetVpn", "Loaded profile '${profile.name}': allowedCount=${allowedUids.size}")
        } else {
            whitelistMode = false
            allowedUids = emptySet()
            allowedPackages = emptySet()
            Log.i("NetVpn", "Active profile 'none': allowing all apps")
        }
    }

    private fun detectNetworkDnsAndIpv6(): Triple<List<String>, List<String>, Boolean> {
        val v4Dns = mutableListOf<String>()
        val v6Dns = mutableListOf<String>()
        var hasGlobalIpv6 = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val activeNet = cm.activeNetwork
                val lp = activeNet?.let { cm.getLinkProperties(it) }
                if (lp != null) {
                    hasGlobalIpv6 = lp.linkAddresses.any { la ->
                        val a = la.address
                        a is Inet6Address && !a.isLinkLocalAddress && !a.isLoopbackAddress
                    }
                    for (dns in lp.dnsServers) {
                        val host = dns.hostAddress ?: continue
                        if (dns is Inet4Address && !dns.isLoopbackAddress) {
                            v4Dns.add(host)
                        } else if (dns is Inet6Address && !dns.isLinkLocalAddress && !dns.isLoopbackAddress) {
                            v6Dns.add(host)
                        }
                    }
                }
            }
        }
        if (v4Dns.isEmpty()) {
            v4Dns.add("8.8.8.8")
            v4Dns.add("1.1.1.1")
        }
        return Triple(v4Dns, v6Dns, hasGlobalIpv6)
    }

    private fun setupVpnLocked() {
        val cfg = netConfig
        val activeMtu = cfg.effectiveMtu
        IpPacket.tunMtu = activeMtu

        val (detectedV4Dns, detectedV6Dns, hasGlobalIpv6) = detectNetworkDnsAndIpv6()

        // اختيار خوادم DNS: المخصصة عند التفعيل أو التلقائية من الشبكة عند الإيقاف
        val effectiveV4Dns = if (cfg.customDnsEnabled) {
            buildList {
                if (NetworkConfigRepository.isValidIpv4(cfg.primaryDnsV4)) add(cfg.primaryDnsV4.trim())
                if (NetworkConfigRepository.isValidIpv4(cfg.secondaryDnsV4) &&
                    cfg.secondaryDnsV4.trim() != cfg.primaryDnsV4.trim()
                ) {
                    add(cfg.secondaryDnsV4.trim())
                }
            }.ifEmpty { detectedV4Dns }
        } else {
            detectedV4Dns
        }

        val effectiveV6Dns = if (cfg.customDnsEnabled && cfg.customIpv6DnsEnabled) {
            buildList {
                if (NetworkConfigRepository.isValidIpv6(cfg.primaryDnsV6)) add(cfg.primaryDnsV6.trim())
                if (NetworkConfigRepository.isValidIpv6(cfg.secondaryDnsV6) &&
                    cfg.secondaryDnsV6.trim() != cfg.primaryDnsV6.trim()
                ) {
                    add(cfg.secondaryDnsV6.trim())
                }
            }.ifEmpty { detectedV6Dns }
        } else {
            detectedV6Dns
        }

        val builder = Builder()
            .setSession("OwnNet")
            .setMtu(activeMtu)
            .addAddress("10.111.222.1", 24)
            .addRoute("0.0.0.0", 0)

        for (dns in effectiveV4Dns) {
            runCatching { builder.addDnsServer(dns) }
        }

        // دعم IPv6 كامل عندما تدعم الشبكة الحالية IPv6 ويكون MTU >= 1280 (الحد الأدنى الرسمي لـ IPv6)
        if (hasGlobalIpv6 && activeMtu >= NetworkConfig.IPV6_MIN_MTU) {
            runCatching {
                builder.addAddress("fd00:1111:2222::1", 64)
                builder.addRoute("::", 0)
                for (dns6 in effectiveV6Dns) {
                    runCatching { builder.addDnsServer(dns6) }
                }
            }
        }

        // على Android 5–9 مع تفعيل جدار الحماية: نوجّه التطبيقات المحظورة فقط للنفق لحظرها بدقة 100%
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && whitelistMode) {
            legacyBlockingTunnel = true
            val allowedPkgs = allowedPackages + packageName
            val installed = runCatching { packageManager.getInstalledPackages(0) }.getOrDefault(emptyList())
            var addedAnyBlocked = false
            for (pi in installed) {
                val pkg = pi.packageName
                if (pkg !in allowedPkgs) {
                    if (runCatching { builder.addAllowedApplication(pkg) }.isSuccess) {
                        addedAnyBlocked = true
                    }
                }
            }
            if (!addedAnyBlocked) {
                legacyBlockingTunnel = false
                runCatching { builder.addDisallowedApplication(packageName) }
            }
        } else {
            legacyBlockingTunnel = false
            // استثناء التطبيق نفسه لتجنب حلقة توجيه ذاتية
            runCatching { builder.addDisallowedApplication(packageName) }
        }

        val establishedTun = try {
            builder.establish()
        } catch (e: Exception) {
            Log.e("NetVpn", "establish failed", e)
            null
        }

        if (establishedTun == null) {
            Log.e("NetVpn", "establish() = null — أذونات VPN مرفوضة؟")
            stopVpnLocked()
            stopSelf()
            return
        }

        tun = establishedTun
        val tcp = TcpForwarder(this)
        val udp = UdpForwarder(this)
        tcpForwarder = tcp
        udpForwarder = udp
        isRunning = true
        TrafficHub.onVpnStarted(this)
        TileUpdater.requestAllVpnTilesUpdate(this)

        val reader = Thread({
            val input = FileInputStream(establishedTun.fileDescriptor)
            val output = FileOutputStream(establishedTun.fileDescriptor)
            val writer = PriorityTunWriter(output)
            priorityTunWriter = writer
            tunOutput = writer
            val buf = ByteArray(65535)
            try {
                while (isRunning && !Thread.currentThread().isInterrupted) {
                    val len = input.read(buf)
                    if (len <= 0) continue
                    val pkt = IpPacket.parse(buf, len) ?: continue

                    if (pkt.protocol == 6) {
                        val flowKey = "tcp:${pkt.sourceIp}:${pkt.sourcePort}:${pkt.destIp}:${pkt.destPort}"
                        val uid = resolveUidCached(
                            flowKey, 6, pkt.srcIpBytes, pkt.sourcePort, pkt.dstIpBytes, pkt.destPort
                        )
                        val allowedUid = isAllowed(uid, pkt.destPort)
                        tcp.handle(pkt, flowKey, allowedUid)
                        if ((pkt.tcpFlags and IpPacket.FLAG_RST) != 0) {
                            uidCache.remove(flowKey)
                        }
                    } else if (pkt.protocol == 17) {
                        val flowKey = "udp:${pkt.sourceIp}:${pkt.sourcePort}:${pkt.destIp}:${pkt.destPort}"
                        val uid = resolveUidCached(
                            flowKey, 17, pkt.srcIpBytes, pkt.sourcePort, pkt.dstIpBytes, pkt.destPort
                        )
                        val allowedUid = isAllowed(uid, pkt.destPort)
                        if (allowedUid == null) {
                            continue
                        }
                        val srcBytes = pkt.srcIpBytes
                        val dstBytes = pkt.dstIpBytes
                        val srcPort = pkt.sourcePort
                        val dstPort = pkt.destPort
                        val isDns = (dstPort == 53)
                        if (!TrafficHub.isConnectionActive(flowKey)) {
                            val resolvedDomain = if (isDns) {
                                ConnectionInspector.extractDnsQueryDomain(pkt.payload, pkt.payload.size)
                            } else {
                                ConnectionInspector.lookupDomain(pkt.destIp)
                            }
                            val initialUrl = ConnectionInspector.buildDefaultUrl(
                                protocol = "UDP",
                                domain = resolvedDomain,
                                ip = pkt.destIp,
                                port = dstPort
                            )
                            TrafficHub.startConnection(
                                flowKey = flowKey,
                                uid = allowedUid,
                                packageName = packageNameFor(allowedUid),
                                appName = appNameFor(allowedUid),
                                protocol = "UDP",
                                host = pkt.destIp,
                                port = dstPort,
                                now = System.currentTimeMillis(),
                                domain = resolvedDomain,
                                url = initialUrl
                            )
                        }
                        val redirectDnsIp = if (isDns) redirectedDnsIpFor(dstBytes) else null
                        udp.forward(
                            flowKey = flowKey,
                            uid = allowedUid,
                            destIpBytes = dstBytes,
                            destPort = dstPort,
                            payload = pkt.payload,
                            overrideDestIpBytes = redirectDnsIp
                        ) { replyBuf, replyLen ->
                            if (isDns) {
                                ConnectionInspector.recordDnsResponse(replyBuf, replyLen)
                            }
                            val prio = PriorityTrafficEngine.priorityFor(allowedUid)
                            val packets = IpPacket.buildUdpPackets(
                                srcIp = dstBytes,
                                dstIp = srcBytes,
                                srcPort = dstPort,
                                dstPort = srcPort,
                                payload = replyBuf,
                                payloadOffset = 0,
                                payloadLen = replyLen
                            )
                            val currentOut = tunOutput ?: return@forward
                            val prioritizeDns = isDns && shouldPrioritizeDns()
                            for (i in 0 until packets.size) {
                                currentOut.write(
                                    b = packets[i],
                                    priority = prio,
                                    isControl = prioritizeDns,
                                    droppable = !isDns
                                )
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (isRunning) Log.e("NetVpn", "tun loop error", e)
            } finally {
                tcp.closeAll()
                udp.closeAll()
                writer.close()
                if (priorityTunWriter === writer) priorityTunWriter = null
                if (tunOutput === writer) tunOutput = null
                uidCache.clear()
            }
        }, "tun-reader").apply { isDaemon = false }
        tunReaderThread = reader
        reader.start()
    }

    private fun resolveUidCached(
        flowKey: String,
        proto: Int,
        srcIpBytes: ByteArray,
        srcPort: Int,
        dstIpBytes: ByteArray,
        dstPort: Int
    ): Int {
        if (legacyBlockingTunnel) return -1
        uidCache[flowKey]?.let { cached ->
            if (cached > 0) return cached
        }
        val uid = UidResolver.resolve(this, proto, dstIpBytes, dstPort, srcPort, srcIpBytes)
        if (uid > 0) {
            if (uidCache.size > 4096) uidCache.clear()
            uidCache[flowKey] = uid
        }
        return uid
    }

    private fun teardownTunnelLocked() {
        isRunning = false
        tcpForwarder?.closeAll()
        udpForwarder?.closeAll()
        priorityTunWriter?.close()
        priorityTunWriter = null
        tunOutput = null
        tcpForwarder = null
        udpForwarder = null
        tunReaderThread?.interrupt()
        tunReaderThread = null
        tun?.let { runCatching { it.close() } }
        tun = null
        uidCache.clear()
    }

    private fun stopVpnLocked() {
        teardownTunnelLocked()
        TrafficHub.onVpnStopped()
        TileUpdater.requestAllVpnTilesUpdate(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    override fun onRevoke() {
        scope.launch {
            lifecycleMutex.withLock {
                stopVpnLocked()
                stopSelf()
            }
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        isRunning = false
        tcpForwarder?.closeAll()
        udpForwarder?.closeAll()
        priorityTunWriter?.close()
        tun?.let { runCatching { it.close() } }
        tun = null
        uidCache.clear()
        appNameCache.clear()
        pkgNameCache.clear()
        TrafficHub.onVpnStopped()
        TileUpdater.requestAllVpnTilesUpdate(this)
        if (activeInstance === this) activeInstance = null
        scope.cancel()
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
        fun write(
            b: ByteArray,
            priority: Int = 0,
            isControl: Boolean = false,
            droppable: Boolean = false
        )
    }
}
