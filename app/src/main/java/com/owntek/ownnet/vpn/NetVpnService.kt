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
import com.owntek.ownnet.data.GameIsolationMode
import com.owntek.ownnet.data.GameModeRepository
import com.owntek.ownnet.data.NetworkConfig
import com.owntek.ownnet.data.NetworkConfigRepository
import com.owntek.ownnet.data.SettingsRepository
import com.owntek.ownnet.tile.TileUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
        private const val UID_CACHE_MAX_SIZE = 8192
        private const val POSITIVE_UID_CACHE_TTL_MS = 10_000L
        private const val NEGATIVE_UID_CACHE_TTL_MS = 2_000L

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
    private var directTunWriter: DirectTunWriter? = null
    @Volatile private var tun: ParcelFileDescriptor? = null
    private var tcpForwarder: TcpForwarder? = null
    private var udpForwarder: UdpForwarder? = null
    private var tunReaderThread: Thread? = null
    private var autoGameJob: Job? = null
    @Volatile private var autoActivatedByWatcher = false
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

    private data class CachedUid(
        val uid: Int,
        val cachedAtMs: Long
    )

    /**
     * مجمع خيوط مجزأ حسب flowKey (Striped Executor) لحل UID للتدفقات الجديدة خارج خيط قراءة TUN
     * مع الحفاظ التام على ترتيب الحزم داخل كل تدفق ومنع حجب التطبيقات المسموحة بسبب إعادة محاولات المحظورة.
     */
    private class StripedFlowExecutor(private val laneCount: Int = 4) {
        private val counter = AtomicInteger(1)
        private val factory = ThreadFactory { r ->
            Thread(r, "tun-flow-${counter.getAndIncrement()}").apply { isDaemon = true }
        }
        private val lanes = Array(laneCount) {
            ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                ArrayBlockingQueue(512),
                factory
            )
        }

        fun submit(flowKey: String, task: Runnable): Boolean {
            val idx = (flowKey.hashCode() and 0x7FFFFFFF) % laneCount
            return try {
                lanes[idx].execute(task)
                true
            } catch (_: RejectedExecutionException) {
                false
            }
        }

        fun shutdownNow() {
            for (lane in lanes) {
                lane.shutdownNow()
            }
        }
    }

    private val appNameCache = ConcurrentHashMap<Int, String>()
    private val pkgNameCache = ConcurrentHashMap<Int, String>()
    private val uidCache = ConcurrentHashMap<String, CachedUid>()
    private val uidCacheTrimLock = Any()
    private val resolvingTcpFlows = ConcurrentHashMap<String, Boolean>()
    private val resolvingUdpCounts = ConcurrentHashMap<String, Int>()
    @Volatile private var flowExecutor: StripedFlowExecutor? = null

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
        // فحص وضع الألعاب (في وضع العزل الكامل يحظر غير الألعاب ويسمح لـ DNS فقط)
        if (!GameModeEngine.isTcpAllowed(uid, destPort)) {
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
        if (!GameModeEngine.isUidAllowedToStayOpen(uid)) return false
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
        GameModeEngine.reloadFromRepository(this)
        GameModeNotificationManager.sync(this)
        syncAutoGameWatcher()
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

        val gameCfg = GameModeRepository.load(this)
        GameModeEngine.resetFlowCounters()
        GameModeEngine.applySettings(this, gameCfg)
        val strictGameOnLegacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            gameCfg.enabled && gameCfg.isolationMode == GameIsolationMode.STRICT_BLOCK

        // على Android 5–9 مع تفعيل جدار الحماية أو وضع الألعاب بالعزل الكامل: نوجّه المحظورين فقط للنفق لحظرهم بدقة 100%
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && (whitelistMode || strictGameOnLegacy)) {
            legacyBlockingTunnel = true
            val allowedPkgs = when {
                whitelistMode && strictGameOnLegacy ->
                    (allowedPackages.intersect(gameCfg.selectedGames)) + packageName
                strictGameOnLegacy ->
                    gameCfg.selectedGames + packageName
                else ->
                    allowedPackages + packageName
            }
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
            // وضع الألعاب: إخراج الألعاب المختارة عبر مسار النواة المباشر بصفر تأخير VPN وحجم MTU كامل بدون تجزئة
            if (gameCfg.enabled) {
                for (gamePkg in gameCfg.selectedGames) {
                    if (gamePkg == packageName) continue
                    val allowedByFirewall = !whitelistMode || gamePkg in allowedPackages
                    if (allowedByFirewall) {
                        runCatching { builder.addDisallowedApplication(gamePkg) }
                    }
                }
            }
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
        val resolverPool = StripedFlowExecutor()
        tcpForwarder = tcp
        udpForwarder = udp
        flowExecutor = resolverPool
        isRunning = true
        WifiLowLatencyController.setEnabled(this, gameCfg.enabled && gameCfg.lowLatencyWifi)
        GameModeNotificationManager.sync(this)
        syncAutoGameWatcher()
        TrafficHub.setActiveFlowChecker { flowKey ->
            tcp.hasSession(flowKey) || udp.hasSocket(flowKey)
        }
        TrafficHub.onVpnStarted(this)
        TileUpdater.requestAllVpnTilesUpdate(this)

        val reader = Thread({
            val input = FileInputStream(establishedTun.fileDescriptor)
            val output = FileOutputStream(establishedTun.fileDescriptor)
            val writer = DirectTunWriter(output)
            directTunWriter = writer
            tunOutput = writer
            val buf = ByteArray(65535)
            try {
                while (isRunning && !Thread.currentThread().isInterrupted) {
                    val len = input.read(buf)
                    if (len <= 0) continue
                    val pkt = IpPacket.parse(buf, len) ?: continue

                    if (pkt.protocol == 6) {
                        val flowKey = "tcp:${pkt.sourceIp}:${pkt.sourcePort}:${pkt.destIp}:${pkt.destPort}"
                        val existingUid = tcp.getSessionUid(flowKey)
                        if (existingUid != null) {
                            val allowedUid = isAllowed(existingUid, pkt.destPort)
                            tcp.handle(pkt, flowKey, allowedUid)
                            if ((pkt.tcpFlags and IpPacket.FLAG_RST) != 0) {
                                uidCache.remove(flowKey)
                            }
                            continue
                        }

                        val f = pkt.tcpFlags
                        val isSyn = (f and IpPacket.FLAG_SYN != 0) && (f and IpPacket.FLAG_ACK == 0)
                        if (!isSyn) {
                            tcp.handle(pkt, flowKey, null)
                            if ((f and IpPacket.FLAG_RST) != 0) {
                                uidCache.remove(flowKey)
                            }
                            continue
                        }

                        val cachedUid = lookupUidCacheOnly(flowKey)
                        if (cachedUid != null || legacyBlockingTunnel) {
                            val allowedUid = isAllowed(cachedUid ?: -1, pkt.destPort)
                            tcp.handle(pkt, flowKey, allowedUid)
                            continue
                        }

                        if (resolvingTcpFlows.putIfAbsent(flowKey, true) == null) {
                            val submitted = resolverPool.submit(flowKey) {
                                try {
                                    if (!isRunning || tcpForwarder !== tcp) return@submit
                                    val uid = resolveUidCached(
                                        flowKey, 6, pkt.srcIpBytes, pkt.sourcePort, pkt.dstIpBytes, pkt.destPort
                                    )
                                    val allowedUid = isAllowed(uid, pkt.destPort)
                                    tcp.handle(pkt, flowKey, allowedUid)
                                } finally {
                                    resolvingTcpFlows.remove(flowKey)
                                }
                            }
                            if (!submitted) {
                                resolvingTcpFlows.remove(flowKey)
                            }
                        }
                    } else if (pkt.protocol == 17) {
                        val flowKey = "udp:${pkt.sourceIp}:${pkt.sourcePort}:${pkt.destIp}:${pkt.destPort}"
                        if (resolvingUdpCounts.containsKey(flowKey)) {
                            enqueueUdpOnResolverPool(resolverPool, udp, pkt, flowKey)
                            continue
                        }

                        val activeUid = udp.getSocketUid(flowKey)
                        if (activeUid != null) {
                            val allowedUid = isAllowed(activeUid, pkt.destPort)
                            if (allowedUid != null) {
                                handleAllowedUdp(udp, pkt, flowKey, allowedUid)
                            }
                            continue
                        }

                        val cachedUid = lookupUidCacheOnly(flowKey)
                        if (cachedUid != null || legacyBlockingTunnel) {
                            val allowedUid = isAllowed(cachedUid ?: -1, pkt.destPort)
                            if (allowedUid != null) {
                                handleAllowedUdp(udp, pkt, flowKey, allowedUid)
                            }
                            continue
                        }

                        enqueueUdpOnResolverPool(resolverPool, udp, pkt, flowKey)
                    }
                }
            } catch (e: Exception) {
                if (isRunning) Log.e("NetVpn", "tun loop error", e)
            } finally {
                resolverPool.shutdownNow()
                if (flowExecutor === resolverPool) flowExecutor = null
                resolvingTcpFlows.clear()
                resolvingUdpCounts.clear()
                tcp.closeAll()
                udp.closeAll()
                writer.close()
                if (directTunWriter === writer) directTunWriter = null
                if (tunOutput === writer) tunOutput = null
                uidCache.clear()
            }
        }, "tun-reader").apply { isDaemon = false }
        tunReaderThread = reader
        reader.start()
    }

    private fun enqueueUdpOnResolverPool(
        resolverPool: StripedFlowExecutor,
        udp: UdpForwarder,
        pkt: IpPacket,
        flowKey: String
    ) {
        resolvingUdpCounts.compute(flowKey) { _, v -> (v ?: 0) + 1 }
        val submitted = resolverPool.submit(flowKey) {
            try {
                if (!isRunning || udpForwarder !== udp) return@submit
                val uid = udp.getSocketUid(flowKey) ?: resolveUidCached(
                    flowKey, 17, pkt.srcIpBytes, pkt.sourcePort, pkt.dstIpBytes, pkt.destPort
                )
                val allowedUid = isAllowed(uid, pkt.destPort) ?: return@submit
                handleAllowedUdp(udp, pkt, flowKey, allowedUid)
            } finally {
                resolvingUdpCounts.compute(flowKey) { _, v ->
                    if (v == null || v <= 1) null else v - 1
                }
            }
        }
        if (!submitted) {
            resolvingUdpCounts.compute(flowKey) { _, v ->
                if (v == null || v <= 1) null else v - 1
            }
        }
    }

    private fun handleAllowedUdp(
        udp: UdpForwarder,
        pkt: IpPacket,
        flowKey: String,
        allowedUid: Int
    ) {
        val srcBytes = pkt.srcIpBytes
        val dstBytes = pkt.dstIpBytes
        val srcPort = pkt.sourcePort
        val dstPort = pkt.destPort
        if (!GameModeEngine.isUdpAllowed(allowedUid, dstPort)) {
            return
        }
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

    private fun lookupUidCacheOnly(
        flowKey: String,
        now: Long = System.currentTimeMillis()
    ): Int? {
        val entry = uidCache[flowKey] ?: return null
        val ttl = if (entry.uid < 0) NEGATIVE_UID_CACHE_TTL_MS else POSITIVE_UID_CACHE_TTL_MS
        if (now - entry.cachedAtMs > ttl) {
            uidCache.remove(flowKey, entry)
            return null
        }
        return entry.uid
    }

    private fun trimUidCacheIfNeeded(now: Long) {
        if (uidCache.size < UID_CACHE_MAX_SIZE) return
        synchronized(uidCacheTrimLock) {
            if (uidCache.size < UID_CACHE_MAX_SIZE) return
            val targetRemove = UID_CACHE_MAX_SIZE / 4
            var removed = 0
            val it = uidCache.entries.iterator()
            while (it.hasNext() && removed < targetRemove) {
                val e = it.next().value
                val ttl = if (e.uid < 0) NEGATIVE_UID_CACHE_TTL_MS else POSITIVE_UID_CACHE_TTL_MS
                if (now - e.cachedAtMs > ttl) {
                    it.remove()
                    removed++
                }
            }
            if (uidCache.size >= UID_CACHE_MAX_SIZE) {
                val it2 = uidCache.entries.iterator()
                while (it2.hasNext() && removed < targetRemove) {
                    it2.next()
                    it2.remove()
                    removed++
                }
            }
        }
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
        val now = System.currentTimeMillis()
        lookupUidCacheOnly(flowKey, now)?.let { return it }
        val uid = UidResolver.resolve(this, proto, dstIpBytes, dstPort, srcPort, srcIpBytes)
        trimUidCacheIfNeeded(now)
        uidCache[flowKey] = CachedUid(uid, now)
        return uid
    }

    private fun syncAutoGameWatcher() {
        val cfg = GameModeRepository.load(this)
        if (!isRunning || !cfg.autoDetectForegroundGame) {
            autoGameJob?.cancel()
            autoGameJob = null
            return
        }
        if (autoGameJob?.isActive == true) return
        autoGameJob = scope.launch {
            var lastPkg: String? = null
            var nonGameTicks = 0
            while (isActive && isRunning) {
                val currentCfg = GameModeRepository.load(this@NetVpnService)
                if (!currentCfg.autoDetectForegroundGame) break
                val fg = GameModeEngine.currentForegroundPackage(this@NetVpnService, lastPkg)
                if (fg != null) lastPkg = fg
                val isGameFg = fg != null && fg in currentCfg.selectedGames
                val isTransientSystemUi = fg == packageName || fg == "com.android.systemui"

                if (isGameFg) {
                    nonGameTicks = 0
                    if (!currentCfg.enabled) {
                        autoActivatedByWatcher = true
                        val next = GameModeRepository.update(this@NetVpnService) { it.copy(enabled = true) }
                        GameModeEngine.applySettings(this@NetVpnService, next)
                        GameModeNotificationManager.sync(this@NetVpnService)
                        TileUpdater.requestGameTileUpdate(this@NetVpnService)
                        reloadTunnelAsync()
                    }
                } else if (!isTransientSystemUi && autoActivatedByWatcher && currentCfg.enabled) {
                    nonGameTicks++
                    if (nonGameTicks >= 3) {
                        autoActivatedByWatcher = false
                        nonGameTicks = 0
                        val next = GameModeRepository.update(this@NetVpnService) { it.copy(enabled = false) }
                        GameModeEngine.applySettings(this@NetVpnService, next)
                        GameModeNotificationManager.sync(this@NetVpnService)
                        TileUpdater.requestGameTileUpdate(this@NetVpnService)
                        reloadTunnelAsync()
                    }
                }
                delay(2_500L)
            }
        }
    }

    private fun teardownTunnelLocked() {
        isRunning = false
        GameModeEngine.resetFlowCounters()
        flowExecutor?.shutdownNow()
        flowExecutor = null
        resolvingTcpFlows.clear()
        resolvingUdpCounts.clear()
        tcpForwarder?.closeAll()
        udpForwarder?.closeAll()
        TrafficHub.finishAllActive()
        directTunWriter?.close()
        directTunWriter = null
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
        autoGameJob?.cancel()
        autoGameJob = null
        autoActivatedByWatcher = false
        teardownTunnelLocked()
        WifiLowLatencyController.setEnabled(this, false)
        TrafficHub.onVpnStopped()
        GameModeNotificationManager.sync(this)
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
        autoGameJob?.cancel()
        autoGameJob = null
        WifiLowLatencyController.setEnabled(this, false)
        GameModeEngine.resetFlowCounters()
        flowExecutor?.shutdownNow()
        flowExecutor = null
        resolvingTcpFlows.clear()
        resolvingUdpCounts.clear()
        tcpForwarder?.closeAll()
        udpForwarder?.closeAll()
        directTunWriter?.close()
        tun?.let { runCatching { it.close() } }
        tun = null
        uidCache.clear()
        appNameCache.clear()
        pkgNameCache.clear()
        TrafficHub.onVpnStopped()
        GameModeNotificationManager.sync(this)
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
