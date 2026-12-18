package com.owntek.ownnet.speed

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import com.owntek.ownnet.data.SpeedSource
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * قارئ ذكي لبايتات الاستقبال والإرسال حسب مصادر الشبكة المختارة
 * (واي فاي، بيانات الجوال، نقطة الاتصال، البلوتوث).
 */
object NetworkSpeedReader {

    private val WHITESPACE_REGEX = Regex("\\s+")

    private data class IfaceStats(val name: String, val rx: Long, val tx: Long)

    fun readBytes(context: Context, sources: Set<SpeedSource>): Pair<Long, Long> {
        if (sources.isEmpty()) return 0L to 0L

        val totalRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
        val totalTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
        val mobileRx = TrafficStats.getMobileRxBytes().coerceAtLeast(0L)
        val mobileTx = TrafficStats.getMobileTxBytes().coerceAtLeast(0L)

        // عند تحديد جميع المصادر نفضّل جمع الواجهات الحقيقية (دون tun0) لمنع المضاعفة أثناء تشغيل VPN على الأجهزة القديمة
        if (sources.size == SpeedSource.entries.size) {
            val ifaceList = readInterfaceStats()
            if (ifaceList.isNotEmpty()) {
                var nonMobRx = 0L
                var nonMobTx = 0L
                var matched = false
                for (iface in ifaceList) {
                    val cat = classifyNonMobileInterface(iface.name, hasDedicatedHotspotIface = false, softApInterfaces = emptySet())
                    if (cat != null) {
                        matched = true
                        nonMobRx += iface.rx
                        nonMobTx += iface.tx
                    }
                }
                if (matched) {
                    return (mobileRx + nonMobRx) to (mobileTx + nonMobTx)
                }
            }
            return totalRx to totalTx
        }

        var rxSum = 0L
        var txSum = 0L

        // 1) بيانات الجوال: TrafficStats.getMobile* هي الأدق ولا تضاعف واجهات المودم
        if (SpeedSource.MOBILE in sources) {
            rxSum += mobileRx
            txSum += mobileTx
        }

        val nonMobileSelected = sources.filter { it != SpeedSource.MOBILE }.toSet()
        if (nonMobileSelected.isEmpty()) {
            return rxSum to txSum
        }

        // 2) المصادر غير الخلوية (واي فاي، نقطة الاتصال، بلوتوث):
        // نحاول أولاً قراءة عدادات كل واجهة شبكة بدقة من النظام
        val ifaceList = readInterfaceStats()
        if (ifaceList.isNotEmpty()) {
            val wifiConnected = hasActiveTransport(context, NetworkCapabilities.TRANSPORT_WIFI)
            val hasDedicatedHotspotIface = ifaceList.any { isDedicatedHotspotName(it.name) }
            val softApAddresses = if (!wifiConnected && !hasDedicatedHotspotIface) {
                detectSoftApInterfaceNames()
            } else {
                emptySet()
            }

            var matchedAnyCategory = false
            for (iface in ifaceList) {
                val category = classifyNonMobileInterface(
                    name = iface.name,
                    hasDedicatedHotspotIface = hasDedicatedHotspotIface,
                    softApInterfaces = softApAddresses
                ) ?: continue
                matchedAnyCategory = true
                if (category in nonMobileSelected) {
                    rxSum += iface.rx
                    txSum += iface.tx
                }
            }
            if (matchedAnyCategory) {
                return rxSum to txSum
            }
        }

        // 3) بديل متوافق مع أجهزة Android 11+ الصارمة حيث يمنع SELinux قراءة /proc/net/dev:
        // نستخدم الفرق (الإجمالي - بيانات الجوال) مقترناً بحالة الاتصالات النشطة الفعلية.
        val nonMobileRx = (totalRx - mobileRx).coerceAtLeast(0L)
        val nonMobileTx = (totalTx - mobileTx).coerceAtLeast(0L)

        val wifiActive = hasActiveTransport(context, NetworkCapabilities.TRANSPORT_WIFI)
        val btActive = hasActiveTransport(context, NetworkCapabilities.TRANSPORT_BLUETOOTH)
        val hotspotActive = isHotspotInterfaceUp()

        val shouldIncludeNonMobile = when {
            nonMobileSelected.size == 3 -> true
            SpeedSource.WIFI in nonMobileSelected && wifiActive -> true
            SpeedSource.HOTSPOT in nonMobileSelected && hotspotActive -> true
            SpeedSource.BLUETOOTH in nonMobileSelected && btActive -> true
            else -> false
        }

        if (shouldIncludeNonMobile) {
            rxSum += nonMobileRx
            txSum += nonMobileTx
        }

        return rxSum to txSum
    }

    private fun readInterfaceStats(): List<IfaceStats> {
        val fromProc = readFromProcNetDev()
        if (fromProc.isNotEmpty()) return fromProc
        return readFromSysClassNet()
    }

    private fun readFromProcNetDev(): List<IfaceStats> = runCatching {
        val file = File("/proc/net/dev")
        if (!file.canRead()) return emptyList()
        val result = mutableListOf<IfaceStats>()
        file.forEachLine { line ->
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) return@forEachLine
            val name = line.substring(0, colonIdx).trim()
            val parts = line.substring(colonIdx + 1).trim().split(WHITESPACE_REGEX)
            if (parts.size >= 9) {
                val rx = parts[0].toLongOrNull() ?: return@forEachLine
                val tx = parts[8].toLongOrNull() ?: return@forEachLine
                result.add(IfaceStats(name, rx.coerceAtLeast(0L), tx.coerceAtLeast(0L)))
            }
        }
        result
    }.getOrDefault(emptyList())

    private fun readFromSysClassNet(): List<IfaceStats> = runCatching {
        val result = mutableListOf<IfaceStats>()
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return emptyList()
        for (ni in ifaces) {
            val name = ni.name ?: continue
            val rxFile = File("/sys/class/net/$name/statistics/rx_bytes")
            val txFile = File("/sys/class/net/$name/statistics/tx_bytes")
            if (!rxFile.canRead() || !txFile.canRead()) continue
            val rx = rxFile.readText().trim().toLongOrNull() ?: continue
            val tx = txFile.readText().trim().toLongOrNull() ?: continue
            result.add(IfaceStats(name, rx.coerceAtLeast(0L), tx.coerceAtLeast(0L)))
        }
        result
    }.getOrDefault(emptyList())

    private fun isDedicatedHotspotName(rawName: String): Boolean {
        val n = rawName.lowercase()
        return n.startsWith("ap0") ||
            n.startsWith("ap1") ||
            n.startsWith("ap_br") ||
            n.startsWith("swlan") ||
            n.startsWith("softap") ||
            n.startsWith("rndis") ||
            n.startsWith("ncm") ||
            n.startsWith("usb") ||
            n == "wlan1" ||
            n == "wlan2"
    }

    private fun classifyNonMobileInterface(
        name: String,
        hasDedicatedHotspotIface: Boolean,
        softApInterfaces: Set<String>
    ): SpeedSource? {
        val n = name.lowercase()
        // تجاهل الواجهات المحلية أو الافتراضية أو نفق VPN أو شبكات الجوال
        if (n == "lo" ||
            n.startsWith("tun") ||
            n.startsWith("tap") ||
            n.startsWith("ppp") ||
            n.startsWith("dummy") ||
            n.startsWith("ifb") ||
            n.startsWith("sit") ||
            n.startsWith("ip6tnl") ||
            n.startsWith("ip_vti") ||
            n.startsWith("ip6_vti") ||
            n.startsWith("gre") ||
            n.startsWith("erspan") ||
            n.startsWith("p2p") ||
            n.startsWith("rmnet") ||
            n.startsWith("r_rmnet") ||
            n.startsWith("v4-rmnet") ||
            n.startsWith("ccmni") ||
            n.startsWith("pdp") ||
            n.startsWith("wwan") ||
            n.startsWith("clat") ||
            n.startsWith("seth_lte") ||
            n.startsWith("radio") ||
            n.startsWith("qmi")
        ) {
            return null
        }

        if (n.startsWith("bt-pan") || n.startsWith("bnep") || n.startsWith("bt")) {
            return SpeedSource.BLUETOOTH
        }

        if (isDedicatedHotspotName(n)) {
            return SpeedSource.HOTSPOT
        }

        if (n.startsWith("wlan") || n.startsWith("wifi") || n.startsWith("ath") || n.startsWith("mlan") || n.startsWith("eth")) {
            if (!hasDedicatedHotspotIface && n in softApInterfaces) {
                return SpeedSource.HOTSPOT
            }
            return SpeedSource.WIFI
        }

        return null
    }

    /** يكتشف واجهات SoftAP التي تحمل عناوين بوابة نقطة الاتصال الشائعة في أندرويد */
    private fun detectSoftApInterfaceNames(): Set<String> = runCatching {
        val result = mutableSetOf<String>()
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return emptySet()
        for (ni in ifaces) {
            if (!ni.isUp || ni.isLoopback) continue
            val hasApIp = ni.inetAddresses.toList().any { addr ->
                addr is Inet4Address && (
                    addr.hostAddress?.startsWith("192.168.43.") == true ||
                        addr.hostAddress?.startsWith("192.168.42.") == true ||
                        addr.hostAddress?.startsWith("192.168.137.") == true
                    )
            }
            if (hasApIp) {
                ni.name?.lowercase()?.let { result.add(it) }
            }
        }
        result
    }.getOrDefault(emptySet())

    private fun isHotspotInterfaceUp(): Boolean = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return false
        ifaces.any { ni ->
            ni.isUp && !ni.isLoopback && (
                isDedicatedHotspotName(ni.name ?: "") ||
                    ni.inetAddresses.toList().any { addr ->
                        addr is Inet4Address && addr.hostAddress?.startsWith("192.168.43.") == true
                    }
                )
        }
    }.getOrDefault(false)

    /**
     * يتحقق هل الجهاز متصل فعلياً بالإنترنت (واي فاي أو بيانات الجوال أو إيثرنت)،
     * مع استبعاد نفق الـ VPN المحلي حتى لا يُحتسب اتصالاً بالإنترنت عند انقطاع الواي فاي والبيانات.
     */
    fun isConnectedToInternet(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (isInternetNetworkCapabilities(caps)) return true
            }
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            activeCaps != null && isInternetNetworkCapabilities(activeCaps)
        } else {
            @Suppress("DEPRECATION")
            val info = cm.activeNetworkInfo
            @Suppress("DEPRECATION")
            info?.isConnected == true && (
                info.type == ConnectivityManager.TYPE_WIFI ||
                    info.type == ConnectivityManager.TYPE_MOBILE ||
                    info.type == ConnectivityManager.TYPE_ETHERNET
                )
        }
    }.getOrDefault(false)

    fun isInternetNetworkCapabilities(caps: NetworkCapabilities): Boolean {
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun hasActiveTransport(context: Context, transport: Int): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val active = cm.activeNetwork
            val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps?.hasTransport(transport) == true) return true
            @Suppress("DEPRECATION")
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(transport) == true
            }
        } else {
            @Suppress("DEPRECATION")
            val info = cm.activeNetworkInfo
            if (info?.isConnected != true) return false
            @Suppress("DEPRECATION")
            when (transport) {
                NetworkCapabilities.TRANSPORT_WIFI -> info.type == ConnectivityManager.TYPE_WIFI
                NetworkCapabilities.TRANSPORT_CELLULAR -> info.type == ConnectivityManager.TYPE_MOBILE
                NetworkCapabilities.TRANSPORT_BLUETOOTH -> info.type == ConnectivityManager.TYPE_BLUETOOTH
                else -> false
            }
        }
    }.getOrDefault(false)
}
