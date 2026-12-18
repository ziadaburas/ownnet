package com.owntek.ownnet.vpn

import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * محلل حزم خفيف وسريع لاستخراج اسم المضيف (Host/Domain) والرابط الكامل (URL)
 * من حركة المرور العابرة عبر النفق:
 * 1) التقاط استجابات DNS (سجلات A و AAAA) لربط كل عنوان IP باسم النطاق الأصلي.
 * 2) استخراج اسم النطاق من استعلامات DNS (المنفذ 53).
 * 3) تحليل طلبات HTTP غير المشفرة لاستخراج Host + المسار الكامل (الرابط الكامل مع المعاملات).
 * 4) تحليل حزم TLS ClientHello لاستخراج حقل SNI بدقة (حتى مع الامتدادات الكبيرة لـ TLS 1.3).
 */
object ConnectionInspector {

    data class HostUrlInfo(
        val domain: String? = null,
        val url: String? = null,
        val httpMethod: String? = null,
        val isFinal: Boolean = true
    )

    private data class CachedDomain(
        val domain: String,
        val updatedAtMs: Long
    )

    private const val MAX_CACHE_ENTRIES = 4096
    private const val CACHE_TTL_MS = 30L * 60L * 1000L // 30 دقيقة

    private val ipToDomain = ConcurrentHashMap<String, CachedDomain>()

    private val HTTP_METHODS = listOf(
        "GET ", "POST ", "PUT ", "DELETE ", "PATCH ", "HEAD ", "OPTIONS ", "CONNECT "
    )

    fun lookupDomain(ip: String): String? {
        val key = normalizeIpKey(ip)
        val entry = ipToDomain[key] ?: return null
        if (System.currentTimeMillis() - entry.updatedAtMs > CACHE_TTL_MS) {
            ipToDomain.remove(key, entry)
            return null
        }
        return entry.domain
    }

    fun clearCache() {
        ipToDomain.clear()
    }

    /** يبني رابطاً افتراضياً واضحاً بناءً على البروتوكول والمضيف/الـ IP والمنفذ. */
    fun buildDefaultUrl(
        protocol: String,
        domain: String?,
        ip: String,
        port: Int
    ): String {
        val cleanDomain = domain?.trim()?.takeIf { it.isNotEmpty() }
        val hostPart = cleanDomain ?: formatIpForUrl(ip)
        return when (port) {
            443 -> "https://$hostPart"
            80 -> "http://$hostPart"
            8443 -> "https://$hostPart:8443"
            8080, 8000, 8888 -> "http://$hostPart:$port"
            53 -> if (cleanDomain != null) "dns://$cleanDomain" else "dns://$hostPart:53"
            853 -> "tls://$hostPart:853"
            else -> "${protocol.lowercase(Locale.US)}://$hostPart:$port"
        }
    }

    /** يستخرج اسم النطاق من حزمة استعلام DNS (UDP أو payload خام). */
    fun extractDnsQueryDomain(data: ByteArray, length: Int): String? {
        if (length < 13 || length > data.size) return null
        val flags = u16(data, 2)
        // بت QR = 0 يعني استعلام
        if ((flags and 0x8000) != 0) return null
        val qdCount = u16(data, 4)
        if (qdCount <= 0) return null
        val decoded = readDnsName(data, length, 12) ?: return null
        return sanitizeDomain(decoded.first)
    }

    /** يقرأ استجابة DNS ويربط جميع عناوين IPv4/IPv6 الراجعة باسم النطاق المطلوب في الذاكرة المؤقتة. */
    fun recordDnsResponse(data: ByteArray, length: Int) {
        if (length < 12 || length > data.size) return
        val flags = u16(data, 2)
        // بت QR = 1 يعني استجابة
        if ((flags and 0x8000) == 0) return
        val qdCount = u16(data, 4)
        val anCount = u16(data, 6)
        if (anCount <= 0 || anCount > 128) return

        var pos = 12
        var queryDomain: String? = null

        for (i in 0 until qdCount) {
            val qName = readDnsName(data, length, pos) ?: return
            if (i == 0) {
                queryDomain = sanitizeDomain(qName.first)
            }
            pos = qName.second + 4 // QTYPE (2) + QCLASS (2)
            if (pos > length) return
        }

        val now = System.currentTimeMillis()
        for (i in 0 until anCount) {
            if (pos >= length) break
            val rrName = readDnsName(data, length, pos) ?: break
            pos = rrName.second
            if (pos + 10 > length) break

            val rType = u16(data, pos)
            val rdLen = u16(data, pos + 8)
            pos += 10
            if (pos + rdLen > length) break

            val domainToStore = queryDomain ?: sanitizeDomain(rrName.first)
            if (domainToStore != null) {
                if (rType == 1 && rdLen == 4) {
                    val ip = "${data[pos].toInt() and 0xFF}.${data[pos + 1].toInt() and 0xFF}." +
                        "${data[pos + 2].toInt() and 0xFF}.${data[pos + 3].toInt() and 0xFF}"
                    putDomainMapping(ip, domainToStore, now)
                } else if (rType == 28 && rdLen == 16) {
                    val ipBytes = data.copyOfRange(pos, pos + 16)
                    val ip6 = runCatching { InetAddress.getByAddress(ipBytes).hostAddress }.getOrNull()
                    if (!ip6.isNullOrBlank()) {
                        putDomainMapping(ip6, domainToStore, now)
                    }
                }
            }
            pos += rdLen
        }
    }

    /**
     * يحلل بداية بيانات العميل في جلسة TCP لاستخراج:
     * - طلب HTTP (الطريقة + المضيف + الرابط الكامل بالمسار والمعاملات).
     * - مصافحة TLS ClientHello (اسم المضيف عبر امتداد SNI).
     * يعيد null إذا لم تكن البيانات كافية بعد أو لا تنتمي لـ HTTP/TLS.
     */
    fun inspectTcpClientPayload(
        data: ByteArray,
        length: Int,
        destIp: String,
        destPort: Int
    ): HostUrlInfo? {
        if (length <= 0 || length > data.size) return null

        // 1) فحص TLS ClientHello (أول بايت 0x16 Handshake وثاني بايت 0x03)
        if ((data[0].toInt() and 0xFF) == 0x16 && length >= 5 && (data[1].toInt() and 0xFF) == 0x03) {
            return parseTlsClientHelloSni(data, length, destPort)
        }

        // 2) فحص طلبات HTTP النصية
        if (looksLikeHttpRequest(data, length)) {
            return parseHttpRequest(data, length, destIp, destPort)
        }

        return null
    }

    /** يعيد true إذا كانت البداية تشير إلى TLS أو HTTP ولكن قد تحتاج حزمة إضافية لإكمال الترويسة/الـ SNI. */
    fun mightNeedMoreBytes(data: ByteArray, length: Int): Boolean {
        if (length <= 0) return false
        val b0 = data[0].toInt() and 0xFF
        if (b0 == 0x16) {
            if (length < 5) return true
            val recLen = u16(data, 3)
            return length < (5 + recLen)
        }
        if (looksLikeHttpRequest(data, length)) {
            return indexOfHeaderEnd(data, length) < 0
        }
        return false
    }

    private fun parseTlsClientHelloSni(data: ByteArray, length: Int, destPort: Int): HostUrlInfo? {
        if (length < 43) return null
        val recLen = u16(data, 3)
        val recEnd = minOf(5 + recLen, length)

        var pos = 5
        if (pos + 4 > recEnd) return null
        // HandshakeType == 0x01 (ClientHello)
        if ((data[pos].toInt() and 0xFF) != 0x01) return null
        pos += 4 // type (1) + handshake length (3)

        // client_version (2) + random (32)
        pos += 34
        if (pos >= recEnd) return null

        // session_id
        val sessionIdLen = data[pos].toInt() and 0xFF
        pos += 1 + sessionIdLen
        if (pos + 2 > recEnd) return null

        // cipher_suites
        val cipherSuitesLen = u16(data, pos)
        pos += 2 + cipherSuitesLen
        if (pos + 1 > recEnd) return null

        // compression_methods
        val compLen = data[pos].toInt() and 0xFF
        pos += 1 + compLen
        if (pos + 2 > recEnd) return null

        // extensions
        val extTotalLen = u16(data, pos)
        pos += 2
        val extEnd = minOf(pos + extTotalLen, recEnd)

        while (pos + 4 <= extEnd) {
            val extType = u16(data, pos)
            val extLen = u16(data, pos + 2)
            pos += 4
            if (pos + extLen > extEnd) break

            if (extType == 0x0000 && extLen >= 5) { // server_name extension
                val listLen = u16(data, pos)
                var sPos = pos + 2
                val sEnd = minOf(pos + 2 + listLen, pos + extLen)
                while (sPos + 3 <= sEnd) {
                    val nameType = data[sPos].toInt() and 0xFF
                    val nameLen = u16(data, sPos + 1)
                    sPos += 3
                    if (sPos + nameLen > sEnd) break
                    if (nameType == 0 && nameLen > 0) {
                        val rawSni = String(data, sPos, nameLen, Charsets.US_ASCII)
                        val sni = sanitizeDomain(rawSni)
                        if (sni != null) {
                            val url = if (destPort == 443) "https://$sni" else "https://$sni:$destPort"
                            return HostUrlInfo(domain = sni, url = url, isFinal = true)
                        }
                    }
                    sPos += nameLen
                }
            }
            pos += extLen
        }
        return null
    }

    private fun looksLikeHttpRequest(data: ByteArray, length: Int): Boolean {
        val sampleLen = minOf(length, 10)
        val prefix = String(data, 0, sampleLen, Charsets.US_ASCII)
        return HTTP_METHODS.any { prefix.startsWith(it) || (length < it.length && it.startsWith(prefix)) }
    }

    private fun parseHttpRequest(
        data: ByteArray,
        length: Int,
        destIp: String,
        destPort: Int
    ): HostUrlInfo? {
        val headerEnd = indexOfHeaderEnd(data, length)
        val scanLen = if (headerEnd >= 0) headerEnd else minOf(length, 2048)
        val text = String(data, 0, scanLen, Charsets.ISO_8859_1)
        val lines = text.split("\r\n", "\n")
        if (lines.isEmpty()) return null

        val firstLine = lines[0].trim()
        val parts = firstLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.US)
        if (!HTTP_METHODS.any { it.trim() == method }) return null
        val rawTarget = parts[1].trim()
        if (rawTarget.isEmpty()) return null

        var hostHeader: String? = null
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            if (line.startsWith("Host:", ignoreCase = true)) {
                hostHeader = line.substring(5).trim().takeIf { it.isNotEmpty() }
                break
            }
        }

        if (method == "CONNECT") {
            val targetHost = rawTarget.substringBefore(':').trim()
            val cleanDomain = sanitizeDomain(targetHost) ?: targetHost
            val url = if (rawTarget.endsWith(":443")) "https://$cleanDomain" else "https://$rawTarget"
            return HostUrlInfo(domain = cleanDomain, url = url, httpMethod = method, isFinal = true)
        }

        // إذا كانت الترويسات لم تكتمل ولم نجد Host بعد، ننتظر الحزمة التالية
        if (hostHeader == null && headerEnd < 0) return null

        val effectiveHostHeader = hostHeader ?: formatIpForUrl(destIp)
        val domainOnly = extractHostWithoutPort(effectiveHostHeader)
        val cleanDomain = sanitizeDomain(domainOnly) ?: domainOnly

        val fullUrl = when {
            rawTarget.startsWith("http://", ignoreCase = true) ||
                rawTarget.startsWith("https://", ignoreCase = true) -> rawTarget
            else -> {
                val scheme = if (destPort == 443) "https" else "http"
                val path = if (rawTarget.startsWith("/")) rawTarget else "/$rawTarget"
                val hasExplicitPort = hasExplicitPort(effectiveHostHeader)
                val authority = if (hasExplicitPort ||
                    (scheme == "http" && destPort == 80) ||
                    (scheme == "https" && destPort == 443)
                ) {
                    effectiveHostHeader
                } else {
                    "$effectiveHostHeader:$destPort"
                }
                "$scheme://$authority$path"
            }
        }

        return HostUrlInfo(
            domain = cleanDomain,
            url = fullUrl,
            httpMethod = method,
            isFinal = true
        )
    }

    private fun indexOfHeaderEnd(data: ByteArray, length: Int): Int {
        val limit = minOf(length, 4096) - 3
        for (i in 0 until limit) {
            if (data[i] == 13.toByte() &&
                data[i + 1] == 10.toByte() &&
                data[i + 2] == 13.toByte() &&
                data[i + 3] == 10.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    private fun extractHostWithoutPort(hostHeader: String): String {
        val trimmed = hostHeader.trim()
        if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx > 1) return trimmed.substring(1, closeIdx)
        }
        val colonIdx = trimmed.lastIndexOf(':')
        return if (colonIdx > 0 && trimmed.indexOf(':') == colonIdx) {
            trimmed.substring(0, colonIdx)
        } else {
            trimmed
        }
    }

    private fun hasExplicitPort(hostHeader: String): Boolean {
        val trimmed = hostHeader.trim()
        if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            return closeIdx > 0 && closeIdx + 1 < trimmed.length && trimmed[closeIdx + 1] == ':'
        }
        val firstColon = trimmed.indexOf(':')
        return firstColon > 0 && trimmed.lastIndexOf(':') == firstColon
    }

    private fun readDnsName(data: ByteArray, length: Int, startOffset: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        var pos = startOffset
        var endOffset = -1
        var jumps = 0

        while (pos < length) {
            val len = data[pos].toInt() and 0xFF
            if (len == 0) {
                if (endOffset < 0) endOffset = pos + 1
                break
            }
            if ((len and 0xC0) == 0xC0) {
                if (pos + 1 >= length) return null
                val ptr = ((len and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF)
                if (ptr >= length) return null
                if (endOffset < 0) endOffset = pos + 2
                pos = ptr
                jumps++
                if (jumps > 16) return null
            } else {
                pos++
                if (pos + len > length) return null
                if (sb.isNotEmpty()) sb.append('.')
                for (i in 0 until len) {
                    val ch = (data[pos + i].toInt() and 0xFF).toChar()
                    sb.append(ch)
                }
                pos += len
            }
        }

        if (endOffset < 0) return null
        return sb.toString() to endOffset
    }

    private fun sanitizeDomain(raw: String?): String? {
        val cleaned = raw?.trim()?.trimEnd('.')?.lowercase(Locale.US) ?: return null
        if (cleaned.isEmpty() || cleaned.length > 253) return null
        for (ch in cleaned) {
            val ok = ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '_'
            if (!ok) return null
        }
        return cleaned
    }

    private fun formatIpForUrl(ip: String): String =
        if (ip.contains(':') && !ip.startsWith("[")) "[$ip]" else ip

    private fun normalizeIpKey(ip: String): String = ip.trim().lowercase(Locale.US)

    private fun putDomainMapping(ip: String, domain: String, now: Long) {
        val key = normalizeIpKey(ip)
        if (ipToDomain.size >= MAX_CACHE_ENTRIES && !ipToDomain.containsKey(key)) {
            val cutoff = now - (CACHE_TTL_MS / 2)
            val it = ipToDomain.entries.iterator()
            var removed = 0
            while (it.hasNext() && removed < MAX_CACHE_ENTRIES / 2) {
                val entry = it.next()
                if (entry.value.updatedAtMs < cutoff) {
                    it.remove()
                    removed++
                }
            }
            if (ipToDomain.size >= MAX_CACHE_ENTRIES) {
                ipToDomain.clear()
            }
        }
        ipToDomain[key] = CachedDomain(domain, now)
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
}
