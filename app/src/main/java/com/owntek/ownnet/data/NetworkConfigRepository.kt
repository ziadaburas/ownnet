package com.owntek.ownnet.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

data class DnsPreset(
    val id: String,
    val name: String,
    val subtitle: String,
    val primaryV4: String,
    val secondaryV4: String,
    val primaryV6: String,
    val secondaryV6: String
)

data class NetworkConfig(
    // ===== إعدادات حجم MTU =====
    val customMtuEnabled: Boolean = false,
    val customMtuValue: Int = DEFAULT_MTU,

    // ===== إعدادات خوادم DNS =====
    val customDnsEnabled: Boolean = false,
    val primaryDnsV4: String = "1.1.1.1",
    val secondaryDnsV4: String = "1.0.0.1",
    val customIpv6DnsEnabled: Boolean = false,
    val primaryDnsV6: String = "2606:4700:4700::1111",
    val secondaryDnsV6: String = "2606:4700:4700::1001",

    // ===== خيارات تخصيص DNS المتقدمة =====
    val forceRedirectDns53: Boolean = true,
    val prioritizeDnsPackets: Boolean = true,
    val allowSystemDnsThroughFirewall: Boolean = true,
    val blockDotPort853: Boolean = false,
    val dnsTimeoutMs: Int = 10_000
) {
    /** حجم MTU الفعلي الذي سيعمل به النفق (المخصص عند التفعيل، أو 1500 الافتراضي عند الإيقاف). */
    val effectiveMtu: Int
        get() = if (customMtuEnabled) customMtuValue.coerceIn(MIN_MTU, MAX_MTU) else DEFAULT_MTU

    companion object {
        const val DEFAULT_MTU = 1500
        const val MIN_MTU = 576
        const val IPV6_MIN_MTU = 1280
        const val MAX_MTU = 1500
        const val MIN_DNS_TIMEOUT_MS = 2_000
        const val MAX_DNS_TIMEOUT_MS = 30_000
    }
}

/**
 * مستودع إعدادات الشبكة المتقدمة (MTU + DNS) محفوظ محلياً ومتشارك لحظياً بين الواجهة وخدمة VPN.
 */
object NetworkConfigRepository {

    private const val PREFS_NAME = "network_config_prefs"
    private const val K_MTU_ENABLED = "custom_mtu_enabled"
    private const val K_MTU_VALUE = "custom_mtu_value"
    private const val K_DNS_ENABLED = "custom_dns_enabled"
    private const val K_DNS_V4_1 = "primary_dns_v4"
    private const val K_DNS_V4_2 = "secondary_dns_v4"
    private const val K_DNS_V6_ENABLED = "custom_ipv6_dns_enabled"
    private const val K_DNS_V6_1 = "primary_dns_v6"
    private const val K_DNS_V6_2 = "secondary_dns_v6"
    private const val K_DNS_REDIRECT_53 = "force_redirect_dns_53"
    private const val K_DNS_PRIO = "prioritize_dns_packets"
    private const val K_DNS_ALLOW_FW = "allow_system_dns_fw"
    private const val K_DNS_BLOCK_DOT = "block_dot_853"
    private const val K_DNS_TIMEOUT = "dns_timeout_ms"

    val DNS_PRESETS: List<DnsPreset> = listOf(
        DnsPreset(
            id = "cloudflare",
            name = "Cloudflare",
            subtitle = "الأسرع للألعاب والتصفح",
            primaryV4 = "1.1.1.1",
            secondaryV4 = "1.0.0.1",
            primaryV6 = "2606:4700:4700::1111",
            secondaryV6 = "2606:4700:4700::1001"
        ),
        DnsPreset(
            id = "google",
            name = "Google DNS",
            subtitle = "ثبات وموثوقية عالية",
            primaryV4 = "8.8.8.8",
            secondaryV4 = "8.8.4.4",
            primaryV6 = "2001:4860:4860::8888",
            secondaryV6 = "2001:4860:4860::8844"
        ),
        DnsPreset(
            id = "adguard",
            name = "AdGuard",
            subtitle = "حجب الإعلانات والتتبع",
            primaryV4 = "94.140.14.14",
            secondaryV4 = "94.140.15.15",
            primaryV6 = "2a10:50c0::ad1:ff",
            secondaryV6 = "2a10:50c0::ad2:ff"
        ),
        DnsPreset(
            id = "adguard_family",
            name = "AdGuard العائلي",
            subtitle = "حجب الإعلانات والمحتوى غير اللائق",
            primaryV4 = "94.140.14.15",
            secondaryV4 = "94.140.15.16",
            primaryV6 = "2a10:50c0::bad1:ff",
            secondaryV6 = "2a10:50c0::bad2:ff"
        ),
        DnsPreset(
            id = "quad9",
            name = "Quad9",
            subtitle = "حماية ضد المواقع الضارة والاحتيال",
            primaryV4 = "9.9.9.9",
            secondaryV4 = "149.112.112.112",
            primaryV6 = "2620:fe::fe",
            secondaryV6 = "2620:fe::9"
        ),
        DnsPreset(
            id = "opendns",
            name = "OpenDNS",
            subtitle = "استقرار وحماية سريعة",
            primaryV4 = "208.67.222.222",
            secondaryV4 = "208.67.220.220",
            primaryV6 = "2620:119:35::35",
            secondaryV6 = "2620:119:53::53"
        ),
        DnsPreset(
            id = "cleanbrowsing",
            name = "CleanBrowsing",
            subtitle = "تصفح عائلي آمن",
            primaryV4 = "185.228.168.168",
            secondaryV4 = "185.228.169.168",
            primaryV6 = "2a0d:2a00:1::",
            secondaryV6 = "2a0d:2a00:2::"
        ),
        DnsPreset(
            id = "yandex",
            name = "Yandex DNS",
            subtitle = "بديل سريع ومستقر",
            primaryV4 = "77.88.8.8",
            secondaryV4 = "77.88.8.1",
            primaryV6 = "2a02:6b8::feed:0ff",
            secondaryV6 = "2a02:6b8:0:1::feed:0ff"
        )
    )

    private val _state = MutableStateFlow<NetworkConfig?>(null)

    fun state(context: Context): StateFlow<NetworkConfig> {
        ensureLoaded(context)
        @Suppress("UNCHECKED_CAST")
        return _state as StateFlow<NetworkConfig>
    }

    @Synchronized
    fun load(context: Context): NetworkConfig {
        val current = _state.value
        if (current != null) return current
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = NetworkConfig(
            customMtuEnabled = p.getBoolean(K_MTU_ENABLED, false),
            customMtuValue = p.getInt(K_MTU_VALUE, NetworkConfig.DEFAULT_MTU)
                .coerceIn(NetworkConfig.MIN_MTU, NetworkConfig.MAX_MTU),
            customDnsEnabled = p.getBoolean(K_DNS_ENABLED, false),
            primaryDnsV4 = p.getString(K_DNS_V4_1, "1.1.1.1") ?: "1.1.1.1",
            secondaryDnsV4 = p.getString(K_DNS_V4_2, "1.0.0.1") ?: "1.0.0.1",
            customIpv6DnsEnabled = p.getBoolean(K_DNS_V6_ENABLED, false),
            primaryDnsV6 = p.getString(K_DNS_V6_1, "2606:4700:4700::1111") ?: "2606:4700:4700::1111",
            secondaryDnsV6 = p.getString(K_DNS_V6_2, "2606:4700:4700::1001") ?: "2606:4700:4700::1001",
            forceRedirectDns53 = p.getBoolean(K_DNS_REDIRECT_53, true),
            prioritizeDnsPackets = p.getBoolean(K_DNS_PRIO, true),
            allowSystemDnsThroughFirewall = p.getBoolean(K_DNS_ALLOW_FW, true),
            blockDotPort853 = p.getBoolean(K_DNS_BLOCK_DOT, false),
            dnsTimeoutMs = p.getInt(K_DNS_TIMEOUT, 10_000)
                .coerceIn(NetworkConfig.MIN_DNS_TIMEOUT_MS, NetworkConfig.MAX_DNS_TIMEOUT_MS)
        )
        _state.value = loaded
        return loaded
    }

    private fun ensureLoaded(context: Context) {
        if (_state.value == null) load(context)
    }

    @Synchronized
    fun update(context: Context, transform: (NetworkConfig) -> NetworkConfig): NetworkConfig {
        val raw = transform(load(context))
        val next = raw.copy(
            customMtuValue = raw.customMtuValue.coerceIn(NetworkConfig.MIN_MTU, NetworkConfig.MAX_MTU),
            dnsTimeoutMs = raw.dnsTimeoutMs.coerceIn(NetworkConfig.MIN_DNS_TIMEOUT_MS, NetworkConfig.MAX_DNS_TIMEOUT_MS)
        )
        _state.value = next
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(K_MTU_ENABLED, next.customMtuEnabled)
            .putInt(K_MTU_VALUE, next.customMtuValue)
            .putBoolean(K_DNS_ENABLED, next.customDnsEnabled)
            .putString(K_DNS_V4_1, next.primaryDnsV4)
            .putString(K_DNS_V4_2, next.secondaryDnsV4)
            .putBoolean(K_DNS_V6_ENABLED, next.customIpv6DnsEnabled)
            .putString(K_DNS_V6_1, next.primaryDnsV6)
            .putString(K_DNS_V6_2, next.secondaryDnsV6)
            .putBoolean(K_DNS_REDIRECT_53, next.forceRedirectDns53)
            .putBoolean(K_DNS_PRIO, next.prioritizeDnsPackets)
            .putBoolean(K_DNS_ALLOW_FW, next.allowSystemDnsThroughFirewall)
            .putBoolean(K_DNS_BLOCK_DOT, next.blockDotPort853)
            .putInt(K_DNS_TIMEOUT, next.dnsTimeoutMs)
            .apply()
        return next
    }

    fun isValidIpv4(ip: String): Boolean {
        val s = ip.trim()
        val parts = s.split('.')
        if (parts.size != 4) return false
        for (part in parts) {
            if (part.isEmpty() || part.length > 3) return false
            if (part.length > 1 && part.startsWith('0')) return false
            val v = part.toIntOrNull() ?: return false
            if (v !in 0..255) return false
        }
        return true
    }

    fun isValidIpv6(ip: String): Boolean {
        val s = ip.trim()
        if (s.isEmpty() || !s.contains(':')) return false
        if (s.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' && it != ':' && it != '.' }) {
            return false
        }
        return runCatching { InetAddress.getByName(s) is Inet6Address }.getOrDefault(false)
    }

    fun parseIpv4Bytes(ip: String): ByteArray? {
        if (!isValidIpv4(ip)) return null
        return runCatching {
            val addr = InetAddress.getByName(ip.trim())
            if (addr is Inet4Address) addr.address else null
        }.getOrNull()
    }

    fun parseIpv6Bytes(ip: String): ByteArray? {
        if (!isValidIpv6(ip)) return null
        return runCatching {
            val addr = InetAddress.getByName(ip.trim())
            if (addr is Inet6Address) addr.address else null
        }.getOrNull()
    }

    /**
     * اختبار حقيقي لزمن استجابة خادم DNS (بالمللي ثانية) عبر إرسال استعلام DNS فعلي (UDP/53).
     * يعيد زمن الاستجابة بالمللي ثانية، أو null عند فشل الاتصال أو انتهاء المهلة.
     */
    suspend fun testDnsLatencyMs(serverIp: String, timeoutMs: Int = 3_000): Long? =
        withContext(Dispatchers.IO) {
            val trimmed = serverIp.trim()
            if (!isValidIpv4(trimmed) && !isValidIpv6(trimmed)) return@withContext null
            runCatching {
                val addr = InetAddress.getByName(trimmed)
                // حزمة استعلام DNS قياسية للنطاق example.com (Type A, Class IN)
                val query = byteArrayOf(
                    0x12, 0x34,             // Transaction ID
                    0x01, 0x00,             // Standard query (RD=1)
                    0x00, 0x01,             // Questions: 1
                    0x00, 0x00,             // Answer RRs: 0
                    0x00, 0x00,             // Authority RRs: 0
                    0x00, 0x00,             // Additional RRs: 0
                    0x07, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(),
                    'm'.code.toByte(), 'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
                    0x03, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
                    0x00,                   // End of name
                    0x00, 0x01,             // Type A
                    0x00, 0x01              // Class IN
                )
                DatagramSocket().use { sock ->
                    sock.soTimeout = timeoutMs.coerceIn(1_000, 5_000)
                    val startNs = System.nanoTime()
                    sock.send(DatagramPacket(query, query.size, addr, 53))
                    val replyBuf = ByteArray(512)
                    val reply = DatagramPacket(replyBuf, replyBuf.size)
                    sock.receive(reply)
                    val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    if (reply.length >= 12) elapsedMs else null
                }
            }.getOrNull()
        }
}
