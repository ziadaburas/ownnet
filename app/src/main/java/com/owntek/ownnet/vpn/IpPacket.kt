package com.owntek.ownnet.vpn

import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

/**
 * محلل ومنشئ حزم IPv4 و IPv6 عالية الأداء لبروتوكولي TCP و UDP:
 * - بدون نسخ حقل raw غير المستخدم لتقليل تخصيصات الذاكرة (GC) في المسار الساخن.
 * - يحفظ بايتات العناوين مباشرة (4 بايت لـ IPv4 و 16 بايت لـ IPv6) ويقرأ نافذة TCP.
 * - يدعم تجزئة IPv4 التلقائية لحزم UDP الكبيرة التي تتجاوز MTU النفق.
 */
class IpPacket(
    val version: Int,               // 4 = IPv4, 6 = IPv6
    val protocol: Int,              // 6 = TCP, 17 = UDP
    val srcIpBytes: ByteArray,      // 4 أو 16 بايت
    val dstIpBytes: ByteArray,      // 4 أو 16 بايت
    val sourcePort: Int,
    val destPort: Int,
    val payload: ByteArray,         // حمولة TCP/UDP بعد الرؤوس
    val tcpSeq: Long = 0L,
    val tcpAck: Long = 0L,
    val tcpFlags: Int = 0,          // FIN=1 SYN=2 RST=4 PSH=8 ACK=16
    val tcpWindow: Int = 65535,
    val tcpHeaderLen: Int = 20
) {
    val sourceIp: String by lazy(LazyThreadSafetyMode.NONE) { formatIp(srcIpBytes) }
    val destIp: String by lazy(LazyThreadSafetyMode.NONE) { formatIp(dstIpBytes) }

    companion object {
        const val FLAG_FIN = 1
        const val FLAG_SYN = 2
        const val FLAG_RST = 4
        const val FLAG_PSH = 8
        const val FLAG_ACK = 16

        @Volatile var tunMtu: Int = 1500
        private val EMPTY_BYTES = ByteArray(0)
        private val ipIdCounter = AtomicInteger(1)

        fun formatIp(bytes: ByteArray): String {
            if (bytes.size == 4) {
                return "${bytes[0].toInt() and 0xFF}.${bytes[1].toInt() and 0xFF}." +
                    "${bytes[2].toInt() and 0xFF}.${bytes[3].toInt() and 0xFF}"
            }
            return runCatching { InetAddress.getByAddress(bytes).hostAddress ?: "" }.getOrDefault("")
        }

        fun parse(buf: ByteArray, len: Int): IpPacket? {
            if (len < 20) return null
            val version = (buf[0].toInt() and 0xFF) ushr 4
            return when (version) {
                4 -> parseIpv4(buf, len)
                6 -> parseIpv6(buf, len)
                else -> null
            }
        }

        private fun parseIpv4(buf: ByteArray, len: Int): IpPacket? {
            val ihl = (buf[0].toInt() and 0x0F) * 4
            if (ihl < 20 || len < ihl) return null

            // تجاهل الحزم المجزأة غير المكتملة (MF flag أو fragment offset != 0)
            val fragField = ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
            if ((fragField and 0x3FFF) != 0) return null

            val ipTotalLen = ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
            val effectiveLen = if (ipTotalLen in ihl..len) ipTotalLen else len
            val proto = buf[9].toInt() and 0xFF
            if (proto != 6 && proto != 17) return null

            val srcBytes = ByteArray(4)
            val dstBytes = ByteArray(4)
            System.arraycopy(buf, 12, srcBytes, 0, 4)
            System.arraycopy(buf, 16, dstBytes, 0, 4)

            return parseTransport(4, proto, srcBytes, dstBytes, buf, ihl, effectiveLen)
        }

        private fun parseIpv6(buf: ByteArray, len: Int): IpPacket? {
            if (len < 40) return null
            val payloadLen = ((buf[4].toInt() and 0xFF) shl 8) or (buf[5].toInt() and 0xFF)
            val effectiveLen = (40 + payloadLen).coerceAtMost(len)
            var nextHeader = buf[6].toInt() and 0xFF
            var offset = 40

            // تجاوز رؤوس الامتداد البسيطة إن وجدت (Hop-by-Hop / Routing / Destination Options)
            while (nextHeader == 0 || nextHeader == 43 || nextHeader == 60) {
                if (offset + 2 > effectiveLen) return null
                nextHeader = buf[offset].toInt() and 0xFF
                val extLen = ((buf[offset + 1].toInt() and 0xFF) + 1) * 8
                offset += extLen
                if (offset > effectiveLen) return null
            }

            if (nextHeader != 6 && nextHeader != 17) return null

            val srcBytes = ByteArray(16)
            val dstBytes = ByteArray(16)
            System.arraycopy(buf, 8, srcBytes, 0, 16)
            System.arraycopy(buf, 24, dstBytes, 0, 16)

            return parseTransport(6, nextHeader, srcBytes, dstBytes, buf, offset, effectiveLen)
        }

        private fun parseTransport(
            version: Int,
            proto: Int,
            srcBytes: ByteArray,
            dstBytes: ByteArray,
            buf: ByteArray,
            headerOff: Int,
            effectiveLen: Int
        ): IpPacket? {
            if (proto == 6) {
                if (effectiveLen < headerOff + 20) return null
                val sport = readU16(buf, headerOff)
                val dport = readU16(buf, headerOff + 2)
                val seq = readU32(buf, headerOff + 4)
                val ack = readU32(buf, headerOff + 8)
                val offFlags = readU16(buf, headerOff + 12)
                val tcpHlen = (offFlags ushr 12) * 4
                if (tcpHlen < 20 || effectiveLen < headerOff + tcpHlen) return null
                val flags = offFlags and 0x01FF
                val window = readU16(buf, headerOff + 14)
                val dataOff = headerOff + tcpHlen
                val payload = if (effectiveLen > dataOff) {
                    buf.copyOfRange(dataOff, effectiveLen)
                } else {
                    EMPTY_BYTES
                }
                return IpPacket(
                    version = version,
                    protocol = 6,
                    srcIpBytes = srcBytes,
                    dstIpBytes = dstBytes,
                    sourcePort = sport,
                    destPort = dport,
                    payload = payload,
                    tcpSeq = seq,
                    tcpAck = ack,
                    tcpFlags = flags,
                    tcpWindow = window,
                    tcpHeaderLen = tcpHlen
                )
            } else {
                if (effectiveLen < headerOff + 8) return null
                val sport = readU16(buf, headerOff)
                val dport = readU16(buf, headerOff + 2)
                val udpLen = readU16(buf, headerOff + 4)
                val dataOff = headerOff + 8
                val udpEnd = if (udpLen >= 8 && headerOff + udpLen <= effectiveLen) {
                    headerOff + udpLen
                } else {
                    effectiveLen
                }
                val payload = if (udpEnd > dataOff) {
                    buf.copyOfRange(dataOff, udpEnd)
                } else {
                    EMPTY_BYTES
                }
                return IpPacket(
                    version = version,
                    protocol = 17,
                    srcIpBytes = srcBytes,
                    dstIpBytes = dstBytes,
                    sourcePort = sport,
                    destPort = dport,
                    payload = payload
                )
            }
        }

        private fun readU16(buf: ByteArray, off: Int): Int =
            ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)

        private fun readU32(buf: ByteArray, off: Int): Long =
            ((buf[off].toLong() and 0xFF) shl 24) or
                ((buf[off + 1].toLong() and 0xFF) shl 16) or
                ((buf[off + 2].toLong() and 0xFF) shl 8) or
                (buf[off + 3].toLong() and 0xFF)

        private fun writeIpv4Header(
            out: ByteArray,
            totalLen: Int,
            protocol: Int,
            srcIp: ByteArray,
            dstIp: ByteArray,
            id: Int = ipIdCounter.getAndIncrement() and 0xFFFF,
            flagsAndFragOffset: Int = 0x4000 // Don't Fragment افتراضياً
        ) {
            out[0] = 0x45
            out[1] = 0
            out[2] = (totalLen ushr 8).toByte()
            out[3] = (totalLen and 0xFF).toByte()
            out[4] = (id ushr 8).toByte()
            out[5] = (id and 0xFF).toByte()
            out[6] = (flagsAndFragOffset ushr 8).toByte()
            out[7] = (flagsAndFragOffset and 0xFF).toByte()
            out[8] = 64 // TTL
            out[9] = protocol.toByte()
            out[10] = 0
            out[11] = 0
            System.arraycopy(srcIp, 0, out, 12, 4)
            System.arraycopy(dstIp, 0, out, 16, 4)

            val ipCk = onesComplementChecksum(out, 0, 20)
            out[10] = (ipCk ushr 8).toByte()
            out[11] = (ipCk and 0xFF).toByte()
        }

        private fun writeIpv6Header(
            out: ByteArray,
            payloadLen: Int,
            nextHeader: Int,
            srcIp: ByteArray,
            dstIp: ByteArray
        ) {
            out[0] = 0x60 // Version 6
            out[1] = 0
            out[2] = 0
            out[3] = 0
            out[4] = (payloadLen ushr 8).toByte()
            out[5] = (payloadLen and 0xFF).toByte()
            out[6] = nextHeader.toByte()
            out[7] = 64 // Hop Limit
            System.arraycopy(srcIp, 0, out, 8, 16)
            System.arraycopy(dstIp, 0, out, 24, 16)
        }

        private fun transportChecksum(
            out: ByteArray,
            transportOffset: Int,
            transportLen: Int,
            protocol: Int,
            srcIp: ByteArray,
            dstIp: ByteArray
        ): Int {
            var sum = 0L
            if (srcIp.size == 4) {
                sum += ((srcIp[0].toInt() and 0xFF) shl 8) or (srcIp[1].toInt() and 0xFF)
                sum += ((srcIp[2].toInt() and 0xFF) shl 8) or (srcIp[3].toInt() and 0xFF)
                sum += ((dstIp[0].toInt() and 0xFF) shl 8) or (dstIp[1].toInt() and 0xFF)
                sum += ((dstIp[2].toInt() and 0xFF) shl 8) or (dstIp[3].toInt() and 0xFF)
                sum += (protocol and 0xFF).toLong()
                sum += (transportLen and 0xFFFF).toLong()
            } else {
                // IPv6 pseudo-header: srcIp (16) + dstIp (16) + upper-layer length (4) + nextHeader (4)
                sum += sum16BitWords(srcIp, 0, 16)
                sum += sum16BitWords(dstIp, 0, 16)
                sum += ((transportLen ushr 16) and 0xFFFF).toLong()
                sum += (transportLen and 0xFFFF).toLong()
                sum += (protocol and 0xFF).toLong()
            }

            sum += sum16BitWords(out, transportOffset, transportLen)
            while (sum ushr 16 != 0L) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            return sum.inv().toInt() and 0xFFFF
        }

        private fun onesComplementChecksum(buf: ByteArray, offset: Int, len: Int): Int {
            var sum = sum16BitWords(buf, offset, len)
            while (sum ushr 16 != 0L) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            return sum.inv().toInt() and 0xFFFF
        }

        private fun sum16BitWords(buf: ByteArray, offset: Int, len: Int): Long {
            var sum = 0L
            var i = 0
            while (i + 1 < len) {
                sum += ((buf[offset + i].toInt() and 0xFF) shl 8) or
                    (buf[offset + i + 1].toInt() and 0xFF)
                i += 2
            }
            if (i < len) {
                sum += (buf[offset + i].toInt() and 0xFF) shl 8
            }
            return sum
        }

        /** بناء حزمة IP/TCP (IPv4 أو IPv6) مباشرة بدون نسخ وسيط للحمولة. */
        fun buildTcp(
            srcIp: ByteArray,
            dstIp: ByteArray,
            srcPort: Int,
            dstPort: Int,
            seq: Long,
            ack: Long,
            flags: Int,
            payload: ByteArray,
            payloadOffset: Int = 0,
            payloadLen: Int = payload.size,
            window: Int = 65535
        ): ByteArray {
            val isV6 = srcIp.size == 16
            val ipHeaderLen = if (isV6) 40 else 20
            val tcpLen = 20 + payloadLen
            val total = ipHeaderLen + tcpLen
            val out = ByteArray(total)

            if (isV6) {
                writeIpv6Header(out, tcpLen, 6, srcIp, dstIp)
            } else {
                writeIpv4Header(out, total, 6, srcIp, dstIp)
            }

            var o = ipHeaderLen
            out[o] = (srcPort ushr 8).toByte(); out[o + 1] = (srcPort and 0xFF).toByte(); o += 2
            out[o] = (dstPort ushr 8).toByte(); out[o + 1] = (dstPort and 0xFF).toByte(); o += 2
            val seqInt = seq.toInt()
            out[o] = (seqInt ushr 24).toByte(); out[o + 1] = (seqInt ushr 16).toByte()
            out[o + 2] = (seqInt ushr 8).toByte(); out[o + 3] = seqInt.toByte(); o += 4
            val ackInt = ack.toInt()
            out[o] = (ackInt ushr 24).toByte(); out[o + 1] = (ackInt ushr 16).toByte()
            out[o + 2] = (ackInt ushr 8).toByte(); out[o + 3] = ackInt.toByte(); o += 4
            out[o] = 0x50; out[o + 1] = (flags and 0xFF).toByte(); o += 2
            val clampedWin = window.coerceIn(0, 65535)
            out[o] = (clampedWin ushr 8).toByte(); out[o + 1] = (clampedWin and 0xFF).toByte(); o += 2
            out[o] = 0; out[o + 1] = 0; o += 2 // checksum placeholder
            out[o] = 0; out[o + 1] = 0; o += 2 // urgent pointer
            if (payloadLen > 0) {
                System.arraycopy(payload, payloadOffset, out, o, payloadLen)
            }

            val tcpCk = transportChecksum(out, ipHeaderLen, tcpLen, 6, srcIp, dstIp)
            out[ipHeaderLen + 16] = (tcpCk ushr 8).toByte()
            out[ipHeaderLen + 17] = (tcpCk and 0xFF).toByte()
            return out
        }

        /**
         * بناء حزمة (أو أجزاء مجزأة) IP/UDP (IPv4 أو IPv6) مع دعم تلقائي للحزم الأكبر من MTU.
         */
        fun buildUdpPackets(
            srcIp: ByteArray,
            dstIp: ByteArray,
            srcPort: Int,
            dstPort: Int,
            payload: ByteArray,
            payloadOffset: Int = 0,
            payloadLen: Int = payload.size
        ): List<ByteArray> {
            val isV6 = srcIp.size == 16
            val ipHeaderLen = if (isV6) 40 else 20
            val udpLen = 8 + payloadLen
            val total = ipHeaderLen + udpLen

            val activeMtu = tunMtu.coerceIn(576, 1500)

            // المسار السريع (99.9% من الحزم): حزمة واحدة ضمن MTU الفعلي
            if (total <= activeMtu || isV6) {
                val out = ByteArray(total)
                if (isV6) {
                    writeIpv6Header(out, udpLen, 17, srcIp, dstIp)
                } else {
                    writeIpv4Header(out, total, 17, srcIp, dstIp)
                }
                writeUdpHeaderAndPayload(out, ipHeaderLen, srcPort, dstPort, udpLen, payload, payloadOffset, payloadLen, srcIp, dstIp)
                return listOf(out)
            }

            // تجزئة IPv4 تلقائية لحزم UDP الكبيرة التي تتجاوز MTU
            val udpDatagram = ByteArray(udpLen)
            writeUdpHeaderAndPayload(udpDatagram, 0, srcPort, dstPort, udpLen, payload, payloadOffset, payloadLen, srcIp, dstIp)

            val id = ipIdCounter.getAndIncrement() and 0xFFFF
            val maxFragPayload = ((activeMtu - 20) / 8) * 8 // مضاعف 8 بايت
            val fragments = ArrayList<ByteArray>((udpLen + maxFragPayload - 1) / maxFragPayload)
            var offset = 0
            while (offset < udpLen) {
                val fragLen = minOf(maxFragPayload, udpLen - offset)
                val moreFragments = (offset + fragLen) < udpLen
                val flagsAndOffset = (if (moreFragments) 0x2000 else 0) or (offset / 8)
                val pkt = ByteArray(20 + fragLen)
                writeIpv4Header(pkt, 20 + fragLen, 17, srcIp, dstIp, id = id, flagsAndFragOffset = flagsAndOffset)
                System.arraycopy(udpDatagram, offset, pkt, 20, fragLen)
                fragments.add(pkt)
                offset += fragLen
            }
            return fragments
        }

        private fun writeUdpHeaderAndPayload(
            out: ByteArray,
            udpOffset: Int,
            srcPort: Int,
            dstPort: Int,
            udpLen: Int,
            payload: ByteArray,
            payloadOffset: Int,
            payloadLen: Int,
            srcIp: ByteArray,
            dstIp: ByteArray
        ) {
            out[udpOffset] = (srcPort ushr 8).toByte()
            out[udpOffset + 1] = (srcPort and 0xFF).toByte()
            out[udpOffset + 2] = (dstPort ushr 8).toByte()
            out[udpOffset + 3] = (dstPort and 0xFF).toByte()
            out[udpOffset + 4] = (udpLen ushr 8).toByte()
            out[udpOffset + 5] = (udpLen and 0xFF).toByte()
            out[udpOffset + 6] = 0
            out[udpOffset + 7] = 0
            if (payloadLen > 0) {
                System.arraycopy(payload, payloadOffset, out, udpOffset + 8, payloadLen)
            }
            var udpCk = transportChecksum(out, udpOffset, udpLen, 17, srcIp, dstIp)
            if (udpCk == 0) udpCk = 0xFFFF
            out[udpOffset + 6] = (udpCk ushr 8).toByte()
            out[udpOffset + 7] = (udpCk and 0xFF).toByte()
        }
    }
}
