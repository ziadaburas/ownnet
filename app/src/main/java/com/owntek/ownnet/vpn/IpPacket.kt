package com.owntek.ownnet.vpn

import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/**
 * محلل/منشئ حزم IPv4 مع TCP/UDP. يكفي لأغراض المراقبة وإعادة التوجيه.
 */
data class IpPacket(
    val version: Int,
    val protocol: Int,          // 6=TCP 17=UDP
    val sourceIp: String,
    val destIp: String,
    val sourcePort: Int,
    val destPort: Int,
    val payload: ByteArray,     // حمولة TCP/UDP بعد رؤوسها
    val raw: ByteArray,
    val tcpSeq: Long = 0,
    val tcpAck: Long = 0,
    val tcpFlags: Int = 0,      // FIN=1 SYN=2 RST=4 PSH=8 ACK=16
    val tcpHeaderLen: Int = 20
) {
    companion object {
        const val FLAG_FIN = 1; const val FLAG_SYN = 2; const val FLAG_RST = 4
        const val FLAG_PSH = 8; const val FLAG_ACK = 16

        private val ipIdCounter = AtomicInteger(1)

        fun parse(buf: ByteArray, len: Int): IpPacket? {
            if (len < 20) return null
            val vIhl = buf[0].toInt() and 0xFF
            val version = vIhl ushr 4
            if (version != 4) return null
            val ihl = (vIhl and 0x0F) * 4
            if (ihl < 20 || len < ihl) return null
            val ipTotalLen = ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
            val effectiveLen = if (ipTotalLen in ihl..len) ipTotalLen else len

            val bb = ByteBuffer.wrap(buf, 0, effectiveLen)
            val proto = buf[9].toInt() and 0xFF
            val src = buf.copyOfRange(12, 16); val dst = buf.copyOfRange(16, 20)
            val srcIp = InetAddress.getByAddress(src).hostAddress ?: return null
            val dstIp = InetAddress.getByAddress(dst).hostAddress ?: return null

            var sport = 0; var dport = 0; var seq = 0L; var ack = 0L
            var flags = 0; var tcpHlen = 20; var payload = ByteArray(0)
            if (proto == 6 && effectiveLen >= ihl + 20) {
                bb.position(ihl)
                sport = bb.short.toInt() and 0xFFFF
                dport = bb.short.toInt() and 0xFFFF
                seq = bb.int.toLong() and 0xFFFFFFFFL
                ack = bb.int.toLong() and 0xFFFFFFFFL
                val offFlags = bb.short.toInt() and 0xFFFF
                tcpHlen = ((offFlags ushr 12) * 4)
                if (tcpHlen < 20 || effectiveLen < ihl + tcpHlen) return null
                flags = offFlags and 0x01FF
                val dataOff = ihl + tcpHlen
                if (effectiveLen > dataOff) payload = buf.copyOfRange(dataOff, effectiveLen)
            } else if (proto == 17 && effectiveLen >= ihl + 8) {
                bb.position(ihl)
                sport = bb.short.toInt() and 0xFFFF
                dport = bb.short.toInt() and 0xFFFF
                val udpLen = bb.short.toInt() and 0xFFFF
                val dataOff = ihl + 8
                val udpEnd = if (udpLen >= 8 && ihl + udpLen <= effectiveLen) ihl + udpLen else effectiveLen
                if (udpEnd > dataOff) payload = buf.copyOfRange(dataOff, udpEnd)
            } else return null
            return IpPacket(version, proto, srcIp, dstIp, sport, dport, payload,
                buf.copyOfRange(0, effectiveLen), seq, ack, flags, tcpHlen)
        }

        private fun writeIpv4Header(
            out: ByteArray,
            totalLen: Int,
            protocol: Int,
            srcIp: ByteArray,
            dstIp: ByteArray
        ) {
            val id = ipIdCounter.getAndIncrement() and 0xFFFF
            out[0] = 0x45
            out[1] = 0
            out[2] = (totalLen ushr 8).toByte()
            out[3] = (totalLen and 0xFF).toByte()
            out[4] = (id ushr 8).toByte()
            out[5] = (id and 0xFF).toByte()
            out[6] = 0x40 // Don't Fragment
            out[7] = 0
            out[8] = 64   // TTL
            out[9] = protocol.toByte()
            out[10] = 0   // checksum placeholder
            out[11] = 0
            System.arraycopy(srcIp, 0, out, 12, 4)
            System.arraycopy(dstIp, 0, out, 16, 4)

            val ipCk = onesComplementChecksum(out, 0, 20)
            out[10] = (ipCk ushr 8).toByte()
            out[11] = (ipCk and 0xFF).toByte()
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
            // IPv4 pseudo-header: srcIp (4) + dstIp (4) + zero/proto (2) + transportLen (2)
            sum += ((srcIp[0].toInt() and 0xFF) shl 8) or (srcIp[1].toInt() and 0xFF)
            sum += ((srcIp[2].toInt() and 0xFF) shl 8) or (srcIp[3].toInt() and 0xFF)
            sum += ((dstIp[0].toInt() and 0xFF) shl 8) or (dstIp[1].toInt() and 0xFF)
            sum += ((dstIp[2].toInt() and 0xFF) shl 8) or (dstIp[3].toInt() and 0xFF)
            sum += (protocol and 0xFF).toLong()
            sum += (transportLen and 0xFFFF).toLong()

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

        /** بناء حزمة IP/TCP للكتابة في الـ TUN (من "الخادم" إلى الجهاز). */
        fun buildTcp(
            srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int,
            seq: Long, ack: Long, flags: Int, payload: ByteArray,
            window: Int = 65535
        ): ByteArray {
            val tcpLen = 20 + payload.size
            val total = 20 + tcpLen
            val out = ByteArray(total)
            writeIpv4Header(out, total, 6, srcIp, dstIp)

            // TCP header
            var o = 20
            fun put16(v: Int) { out[o] = (v ushr 8).toByte(); out[o + 1] = (v and 0xFF).toByte(); o += 2 }
            put16(srcPort); put16(dstPort)
            var v = seq.toInt()
            out[o] = (v ushr 24).toByte(); out[o + 1] = (v ushr 16).toByte()
            out[o + 2] = (v ushr 8).toByte(); out[o + 3] = v.toByte(); o += 4
            v = ack.toInt()
            out[o] = (v ushr 24).toByte(); out[o + 1] = (v ushr 16).toByte()
            out[o + 2] = (v ushr 8).toByte(); out[o + 3] = v.toByte(); o += 4
            out[o] = 0x50; out[o + 1] = (flags and 0xFF).toByte(); o += 2
            put16(window.coerceIn(0, 65535))  // dynamic TCP receive window
            put16(0)      // checksum placeholder
            put16(0)      // urgent
            if (payload.isNotEmpty()) {
                System.arraycopy(payload, 0, out, o, payload.size)
            }

            val tcpCk = transportChecksum(out, 20, tcpLen, 6, srcIp, dstIp)
            out[36] = (tcpCk ushr 8).toByte()
            out[37] = (tcpCk and 0xFF).toByte()
            return out
        }

        /** بناء حزمة IP/UDP للكتابة في الـ TUN (من "الخادم" إلى الجهاز). */
        fun buildUdp(
            srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int,
            payload: ByteArray
        ): ByteArray {
            val udpLen = 8 + payload.size
            val total = 20 + udpLen
            val out = ByteArray(total)
            writeIpv4Header(out, total, 17, srcIp, dstIp)

            // UDP header
            out[20] = (srcPort ushr 8).toByte(); out[21] = (srcPort and 0xFF).toByte()
            out[22] = (dstPort ushr 8).toByte(); out[23] = (dstPort and 0xFF).toByte()
            out[24] = (udpLen ushr 8).toByte(); out[25] = (udpLen and 0xFF).toByte()
            out[26] = 0; out[27] = 0 // checksum placeholder
            if (payload.isNotEmpty()) {
                System.arraycopy(payload, 0, out, 28, payload.size)
            }

            var udpCk = transportChecksum(out, 20, udpLen, 17, srcIp, dstIp)
            if (udpCk == 0) udpCk = 0xFFFF
            out[26] = (udpCk ushr 8).toByte()
            out[27] = (udpCk and 0xFF).toByte()
            return out
        }
    }
}