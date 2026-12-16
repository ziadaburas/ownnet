package com.owntek.ownnet.vpn

import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * جدول NAT مساعد لتتبع الجلسات النشطة.
 */
object ForwardTable {
    val flowToLocalPort = ConcurrentHashMap<String, Int>()
    val localPortToFlow = ConcurrentHashMap<Int, String>()
    private val counter = AtomicLong(60000)

    fun allocPort(flowKey: String): Int {
        val p = (counter.incrementAndGet() % 65535).toInt()
        flowToLocalPort[flowKey] = p
        localPortToFlow[p] = flowKey
        return p
    }
    fun free(flowKey: String) {
        flowToLocalPort.remove(flowKey)?.let { localPortToFlow.remove(it) }
    }
}

/**
 * إعادة توجيه UDP عالية الكفاءة مع طابور إرسال مرتّب لكل تدفق (FIFO) وتقييد سرعة آمن للألعاب (QUIC/UDP):
 * - يحافظ على ترتيب الحزم لكل جلسة UDP دون تنافس خيوط.
 * - يتفادى تراكم الحزم القديمة (Anti-Bufferbloat) عند الضغط العالي حتى لا يرتفع الـ Ping في الألعاب.
 */
class UdpForwarder(private val service: NetVpnService) {

    companion object {
        private const val MAX_UDP_QUEUE_PACKETS = 128
        private val UDP_POISON_PILL = ByteArray(0)
    }

    private class UdpEntry(
        val flowKey: String,
        val uid: Int,
        val destAddr: InetAddress,
        val destPort: Int,
        val socket: DatagramSocket
    ) {
        val closed = AtomicBoolean(false)
        val sendQueue = ArrayBlockingQueue<ByteArray>(MAX_UDP_QUEUE_PACKETS)

        fun enqueue(payload: ByteArray) {
            if (closed.get()) return
            if (!sendQueue.offer(payload)) {
                // عند امتلاء الطابور نسقط أقدم حزمة لإبقاء أحدث حالة للألعاب والاتصالات الحية
                sendQueue.poll()
                sendQueue.offer(payload)
            }
        }

        fun close() {
            if (closed.compareAndSet(false, true)) {
                sendQueue.clear()
                sendQueue.offer(UDP_POISON_PILL)
                runCatching { socket.close() }
            }
        }
    }

    private val sockets = ConcurrentHashMap<String, UdpEntry>()
    private val executor = Executors.newCachedThreadPool()

    fun forward(
        flowKey: String,
        uid: Int,
        destIp: String,
        destPort: Int,
        payload: ByteArray,
        onReply: (ByteArray) -> Unit
    ) {
        val existing = sockets[flowKey]
        if (existing != null && !existing.closed.get()) {
            existing.enqueue(payload)
            return
        }

        executor.execute {
            try {
                val entry = sockets.computeIfAbsent(flowKey) {
                    val sock = DatagramSocket(null)
                    service.protect(sock)
                    sock.bind(InetSocketAddress(0))
                    sock.soTimeout = if (destPort == 53) 10_000 else 45_000
                    var appliedTos = PriorityTrafficEngine.dscpTrafficClassFor(uid)
                    if (appliedTos != 0) runCatching { sock.trafficClass = appliedTos }
                    val addr = InetAddress.getByAddress(ipToBytes(destIp))
                    val created = UdpEntry(flowKey, uid, addr, destPort, sock)

                    // خيط الإرسال المرتّب (Upload) لكل جلسة UDP
                    executor.execute {
                        try {
                            while (!created.closed.get() && !sock.isClosed && NetVpnService.isRunning) {
                                val data = created.sendQueue.take()
                                if (data === UDP_POISON_PILL || created.closed.get()) break
                                val desiredTos = PriorityTrafficEngine.dscpTrafficClassFor(created.uid)
                                if (desiredTos != appliedTos) {
                                    appliedTos = desiredTos
                                    runCatching { sock.trafficClass = desiredTos }
                                }
                                PriorityTrafficEngine.yieldIfContended(
                                    uid = created.uid,
                                    destPort = created.destPort,
                                    bytes = data.size,
                                    isCancelled = { created.closed.get() || sock.isClosed || !NetVpnService.isRunning }
                                )
                                if (created.closed.get() || sock.isClosed) break
                                val pass = SpeedLimiterEngine.acquireUdp(
                                    uid = created.uid,
                                    destPort = created.destPort,
                                    bytes = data.size,
                                    isDownload = false,
                                    isCancelled = { created.closed.get() || sock.isClosed || !NetVpnService.isRunning }
                                )
                                if (!pass) continue
                                if (created.closed.get() || sock.isClosed) break
                                sock.send(DatagramPacket(data, data.size, created.destAddr, created.destPort))
                                TrafficHub.updateBytes(flowKey, data.size.toLong(), 0)
                            }
                        } catch (e: Exception) {
                            if (!created.closed.get() && NetVpnService.isRunning) {
                                Log.w("UdpForwarder", "send loop failed for $flowKey: ${e.message}")
                            }
                        } finally {
                            sockets.remove(flowKey, created)
                            created.close()
                        }
                    }

                    // خيط الاستقبال (Download) لكل جلسة UDP
                    executor.execute {
                        val buf = ByteArray(4096)
                        try {
                            while (!created.closed.get() && !sock.isClosed && NetVpnService.isRunning) {
                                val p = DatagramPacket(buf, buf.size)
                                sock.receive(p)
                                if (p.length <= 0) continue
                                PriorityTrafficEngine.yieldIfContended(
                                    uid = created.uid,
                                    destPort = created.destPort,
                                    bytes = p.length,
                                    isCancelled = { created.closed.get() || sock.isClosed || !NetVpnService.isRunning }
                                )
                                if (created.closed.get() || sock.isClosed) break
                                val pass = SpeedLimiterEngine.acquireUdp(
                                    uid = created.uid,
                                    destPort = created.destPort,
                                    bytes = p.length,
                                    isDownload = true,
                                    isCancelled = { created.closed.get() || sock.isClosed || !NetVpnService.isRunning }
                                )
                                if (!pass) continue
                                if (created.closed.get() || sock.isClosed) break
                                TrafficHub.updateBytes(flowKey, 0, p.length.toLong())
                                onReply(buf.copyOf(p.length))
                            }
                        } catch (_: SocketTimeoutException) {
                            // انتهاء مهلة الخمول بشكل طبيعي
                        } catch (_: Exception) {
                        } finally {
                            sockets.remove(flowKey, created)
                            created.close()
                            TrafficHub.finishConnection(flowKey)
                            ForwardTable.free(flowKey)
                        }
                    }
                    created
                }
                entry.enqueue(payload)
            } catch (e: Exception) {
                Log.w("UdpForwarder", "init failed for $flowKey: ${e.message}")
                sockets.remove(flowKey)?.close()
                TrafficHub.finishConnection(flowKey, "UDP_ERROR: ${e.message}")
            }
        }
    }

    fun close(flowKey: String) {
        sockets.remove(flowKey)?.close()
        ForwardTable.free(flowKey)
    }

    fun closeDisallowed(isUidAllowed: (Int) -> Boolean) {
        sockets.entries.forEach { (key, entry) ->
            if (!isUidAllowed(entry.uid)) {
                close(key)
            }
        }
    }

    fun closeAll() {
        sockets.values.forEach { it.close() }
        sockets.clear()
        executor.shutdownNow()
    }
}

/**
 * إعادة توجيه TCP: معالجة غير حاجبة للاتصالات، تتبع دقيق لأرقام SEQ/ACK،
 * تحكم ديناميكي بنافذة الاستقبال (TCP Flow Control) لتقييد سرعة الرفع بدون تضخم ذاكرة،
 * وتقطيع تكيفي سلس لتقييد سرعة التحميل والرفع على جميع مقابس TCP و WebSockets.
 */
class TcpForwarder(private val service: NetVpnService) {

    companion object {
        private const val MAX_TCP_PAYLOAD = 1400
        private val POISON_PILL = ByteArray(0)
    }

    inner class Session(
        val flowKey: String,
        val uid: Int,
        val client: ByteArray,   // IP العميل (الجهاز) داخل الـ TUN
        val dstIp: ByteArray,
        val srcPort: Int,        // منفذ التطبيق المحلي
        val dstPort: Int,
        initialClientSeq: Long
    ) {
        @Volatile var socket: Socket? = null
        var serverSeq: Long = ThreadLocalRandom.current().nextLong(1000L, 0x7FFFFFFFL)
        var clientSeq: Long = initialClientSeq and 0xFFFFFFFFL
        val lock = Any()
        @Volatile var established = false
        val closed = AtomicBoolean(false)
        val writeQueue = LinkedBlockingQueue<ByteArray>()
        val queuedBytes = AtomicLong(0L)
        @Volatile var lastAdvertisedWindow: Int = 65535

        fun currentAdvertisedWindow(): Int {
            val limiterCap = SpeedLimiterEngine.recommendedUploadWindowCap(uid, dstPort)
            val priorityCap = PriorityTrafficEngine.recommendedUploadWindowCap(uid, dstPort)
            val cap = minOf(limiterCap, priorityCap).toLong()
            val queued = queuedBytes.get().coerceAtLeast(0L)
            return (cap - queued).coerceIn(0L, 65535L).toInt()
        }

        fun closeSocket() {
            if (closed.compareAndSet(false, true)) {
                writeQueue.clear()
                queuedBytes.set(0L)
                writeQueue.offer(POISON_PILL)
                runCatching { socket?.close() }
            }
        }
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val executor = Executors.newCachedThreadPool()

    /** معالجة حزمة TCP قادمة من الـ TUN (دون حجب خيط قراءة TUN أبداً). */
    fun handle(pkt: IpPacket, allowedUid: Int?, resolvedUid: Int) {
        val flowKey = "tcp:${pkt.sourceIp}:${pkt.sourcePort}:${pkt.destIp}:${pkt.destPort}"
        val f = pkt.tcpFlags
        val tun = service.tunOutput ?: return

        val isSyn = (f and IpPacket.FLAG_SYN != 0) && (f and IpPacket.FLAG_ACK == 0)
        val isRst = (f and IpPacket.FLAG_RST != 0)
        val isFin = (f and IpPacket.FLAG_FIN != 0)

        if (isSyn) {
            if (allowedUid == null) {
                // حظر: نرد بـ RST+ACK مباشرة دون إغراق سجل الاتصالات
                tun.write(
                    IpPacket.buildTcp(
                        pkt.ipBytesDst(), pkt.ipBytesSrc(),
                        pkt.destPort, pkt.sourcePort,
                        0L, (pkt.tcpSeq + 1L) and 0xFFFFFFFFL,
                        IpPacket.FLAG_RST or IpPacket.FLAG_ACK, ByteArray(0)
                    ),
                    isControl = true
                )
                sessions.remove(flowKey)?.closeSocket()
                ForwardTable.free(flowKey)
                return
            }

            // تجاهل إعادة إرسال SYN إذا كانت الجلسة قائمة بالفعل
            val existing = sessions[flowKey]
            if (existing != null) {
                if (existing.established) {
                    synchronized(existing.lock) {
                        val win = existing.currentAdvertisedWindow()
                        existing.lastAdvertisedWindow = win
                        tun.write(
                            IpPacket.buildTcp(
                                existing.dstIp, existing.client,
                                existing.dstPort, existing.srcPort,
                                (existing.serverSeq - 1L) and 0xFFFFFFFFL,
                                existing.clientSeq,
                                IpPacket.FLAG_SYN or IpPacket.FLAG_ACK, ByteArray(0),
                                window = win
                            ),
                            isControl = true
                        )
                    }
                }
                return
            }

            val ses = Session(
                flowKey = flowKey,
                uid = allowedUid,
                client = ipToBytes(pkt.sourceIp),
                dstIp = ipToBytes(pkt.destIp),
                srcPort = pkt.sourcePort,
                dstPort = pkt.destPort,
                initialClientSeq = (pkt.tcpSeq + 1L) and 0xFFFFFFFFL
            )
            if (sessions.putIfAbsent(flowKey, ses) != null) return

            val uidForLog = allowedUid.coerceAtLeast(0)
            TrafficHub.startConnection(
                flowKey, uidForLog,
                service.packageNameFor(uidForLog), service.appNameFor(uidForLog),
                "TCP", pkt.destIp, pkt.destPort, System.currentTimeMillis()
            )

            // الاتصال بالخادم في خيط خلفي حتى لا نحجز خيط قراءة TUN
            executor.execute { connectAndRelay(ses, tun) }
            return
        }

        val ses = sessions[flowKey]
        if (ses == null) {
            if (!isRst) {
                tun.write(
                    IpPacket.buildTcp(
                        pkt.ipBytesDst(), pkt.ipBytesSrc(),
                        pkt.destPort, pkt.sourcePort,
                        pkt.tcpAck, (pkt.tcpSeq + pkt.payload.size + if (isFin) 1 else 0) and 0xFFFFFFFFL,
                        IpPacket.FLAG_RST or IpPacket.FLAG_ACK, ByteArray(0)
                    ),
                    isControl = true
                )
            }
            return
        }

        if (isRst) {
            ses.closeSocket()
            sessions.remove(flowKey)
            TrafficHub.finishConnection(flowKey)
            ForwardTable.free(flowKey)
            return
        }

        if (pkt.payload.isNotEmpty()) {
            synchronized(ses.lock) {
                if (ses.closed.get()) return
                val pktSeq = pkt.tcpSeq and 0xFFFFFFFFL
                if (pktSeq == ses.clientSeq) {
                    ses.clientSeq = (ses.clientSeq + pkt.payload.size) and 0xFFFFFFFFL
                    ses.queuedBytes.addAndGet(pkt.payload.size.toLong())
                    ses.writeQueue.offer(pkt.payload)
                }
                val win = ses.currentAdvertisedWindow()
                ses.lastAdvertisedWindow = win
                // إرسال ACK للعميل مع نافذة الاستقبال الديناميكية للتحكم السلس بسرعة الرفع
                tun.write(
                    IpPacket.buildTcp(
                        ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                        ses.serverSeq, ses.clientSeq, IpPacket.FLAG_ACK, ByteArray(0),
                        window = win
                    ),
                    isControl = true
                )
            }
        }

        if (isFin) {
            synchronized(ses.lock) {
                val finEnd = (pkt.tcpSeq + pkt.payload.size + 1L) and 0xFFFFFFFFL
                ses.clientSeq = finEnd
                if (!ses.closed.get()) {
                    tun.write(
                        IpPacket.buildTcp(
                            ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                            ses.serverSeq, ses.clientSeq,
                            IpPacket.FLAG_FIN or IpPacket.FLAG_ACK, ByteArray(0)
                        ),
                        isControl = true
                    )
                    ses.serverSeq = (ses.serverSeq + 1L) and 0xFFFFFFFFL
                }
            }
            ses.closeSocket()
            sessions.remove(flowKey)
            TrafficHub.finishConnection(flowKey)
            ForwardTable.free(flowKey)
        }
    }

    private fun maybeSendWindowUpdate(ses: Session, tun: NetVpnService.TunWriter) {
        val currentWin = ses.currentAdvertisedWindow()
        val prevWin = ses.lastAdvertisedWindow
        val cap = minOf(
            SpeedLimiterEngine.recommendedUploadWindowCap(ses.uid, ses.dstPort),
            PriorityTrafficEngine.recommendedUploadWindowCap(ses.uid, ses.dstPort)
        )
        // عند انفتاح النافذة من الصفر أو انخفاض شديد نرسل تحديث نافذة فوري للعميل لمنع التوقف
        if (prevWin < MAX_TCP_PAYLOAD && currentWin >= minOf(MAX_TCP_PAYLOAD, cap / 2)) {
            synchronized(ses.lock) {
                if (ses.closed.get()) return
                val freshWin = ses.currentAdvertisedWindow()
                if (freshWin > ses.lastAdvertisedWindow) {
                    ses.lastAdvertisedWindow = freshWin
                    tun.write(
                        IpPacket.buildTcp(
                            ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                            ses.serverSeq, ses.clientSeq, IpPacket.FLAG_ACK, ByteArray(0),
                            window = freshWin
                        ),
                        isControl = true
                    )
                }
            }
        }
    }

    private fun connectAndRelay(ses: Session, tun: NetVpnService.TunWriter) {
        var error: String? = null
        try {
            val s = Socket()
            service.protect(s)
            s.tcpNoDelay = true
            s.keepAlive = true
            var appliedTos = PriorityTrafficEngine.dscpTrafficClassFor(ses.uid)
            if (appliedTos != 0) runCatching { s.trafficClass = appliedTos }
            s.connect(InetSocketAddress(InetAddress.getByAddress(ses.dstIp), ses.dstPort), 10_000)

            if (ses.closed.get()) {
                runCatching { s.close() }
                return
            }

            ses.socket = s
            ses.established = true

            // إرسال SYN+ACK إلى التطبيق الآن بعد نجاح الاتصال الحقيقي
            synchronized(ses.lock) {
                val win = ses.currentAdvertisedWindow()
                ses.lastAdvertisedWindow = win
                tun.write(
                    IpPacket.buildTcp(
                        ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                        ses.serverSeq, ses.clientSeq,
                        IpPacket.FLAG_SYN or IpPacket.FLAG_ACK, ByteArray(0),
                        window = win
                    ),
                    isControl = true
                )
                ses.serverSeq = (ses.serverSeq + 1L) and 0xFFFFFFFFL
            }

            // خيط كتابة البيانات الواردة من التطبيق إلى الخادم (الرفع مع الأولوية وتقييد السرعة التكيفي)
            executor.execute {
                try {
                    val out = s.getOutputStream()
                    while (!ses.closed.get() && !s.isClosed && NetVpnService.isRunning) {
                        val chunk = ses.writeQueue.take()
                        if (chunk === POISON_PILL || ses.closed.get()) break

                        val desiredTos = PriorityTrafficEngine.dscpTrafficClassFor(ses.uid)
                        if (desiredTos != appliedTos) {
                            appliedTos = desiredTos
                            runCatching { s.trafficClass = desiredTos }
                        }

                        var offset = 0
                        while (offset < chunk.size && !ses.closed.get() && !s.isClosed && NetVpnService.isRunning) {
                            val remaining = chunk.size - offset
                            val upLimit = SpeedLimiterEngine.uploadLimitFor(ses.uid, ses.dstPort)
                            val sliceSize = if (upLimit > 0L) {
                                minOf(remaining, SpeedLimiterEngine.recommendedTcpChunkSize(upLimit, remaining))
                            } else {
                                remaining
                            }

                            PriorityTrafficEngine.yieldIfContended(
                                uid = ses.uid,
                                destPort = ses.dstPort,
                                bytes = sliceSize,
                                isCancelled = { ses.closed.get() || s.isClosed || !NetVpnService.isRunning }
                            )
                            if (ses.closed.get() || s.isClosed || !NetVpnService.isRunning) break

                            if (upLimit > 0L) {
                                SpeedLimiterEngine.acquireTcp(
                                    uid = ses.uid,
                                    destPort = ses.dstPort,
                                    bytes = sliceSize,
                                    isDownload = false,
                                    isCancelled = { ses.closed.get() || s.isClosed || !NetVpnService.isRunning }
                                )
                                if (ses.closed.get() || s.isClosed || !NetVpnService.isRunning) break
                            }

                            out.write(chunk, offset, sliceSize)
                            offset += sliceSize
                            val remQueued = ses.queuedBytes.addAndGet(-sliceSize.toLong())
                            if (remQueued < 0L) ses.queuedBytes.set(0L)
                            TrafficHub.updateBytes(ses.flowKey, sliceSize.toLong(), 0)
                            if (upLimit > 0L) {
                                out.flush()
                                maybeSendWindowUpdate(ses, tun)
                            }
                        }
                        out.flush()
                        maybeSendWindowUpdate(ses, tun)
                    }
                } catch (e: Exception) {
                    if (!ses.closed.get()) {
                        Log.w("TcpForwarder", "write error ${ses.flowKey}: ${e.message}")
                    }
                }
            }

            // قراءة البيانات من الخادم → كتابة في طابور أولوية الـ TUN بحجم تكيفي مع تقييد سرعة التحميل
            val buf = ByteArray(MAX_TCP_PAYLOAD)
            val ins = s.getInputStream()
            while (!ses.closed.get() && !s.isClosed && NetVpnService.isRunning) {
                val downLimit = SpeedLimiterEngine.downloadLimitFor(ses.uid, ses.dstPort)
                val maxRead = SpeedLimiterEngine.recommendedTcpChunkSize(downLimit, MAX_TCP_PAYLOAD)
                val n = ins.read(buf, 0, maxRead)
                if (n < 0) break
                if (n == 0) continue

                PriorityTrafficEngine.yieldIfContended(
                    uid = ses.uid,
                    destPort = ses.dstPort,
                    bytes = n,
                    isCancelled = { ses.closed.get() || s.isClosed || !NetVpnService.isRunning }
                )
                if (ses.closed.get() || s.isClosed || !NetVpnService.isRunning) break

                if (downLimit > 0L) {
                    SpeedLimiterEngine.acquireTcp(
                        uid = ses.uid,
                        destPort = ses.dstPort,
                        bytes = n,
                        isDownload = true,
                        isCancelled = { ses.closed.get() || s.isClosed || !NetVpnService.isRunning }
                    )
                    if (ses.closed.get() || s.isClosed || !NetVpnService.isRunning) break
                }

                TrafficHub.updateBytes(ses.flowKey, 0, n.toLong())
                val payload = buf.copyOf(n)
                val prio = PriorityTrafficEngine.priorityFor(ses.uid)
                val stopped = synchronized(ses.lock) {
                    if (ses.closed.get()) return@synchronized true
                    val win = ses.currentAdvertisedWindow()
                    ses.lastAdvertisedWindow = win
                    tun.write(
                        IpPacket.buildTcp(
                            ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                            ses.serverSeq, ses.clientSeq,
                            IpPacket.FLAG_PSH or IpPacket.FLAG_ACK, payload,
                            window = win
                        ),
                        priority = prio,
                        isControl = (ses.dstPort == 53)
                    )
                    ses.serverSeq = (ses.serverSeq + n) and 0xFFFFFFFFL
                    false
                }
                if (stopped) break
            }

            // إغلاق نظيف من جهة الخادم
            synchronized(ses.lock) {
                if (!ses.closed.get()) {
                    tun.write(
                        IpPacket.buildTcp(
                            ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                            ses.serverSeq, ses.clientSeq,
                            IpPacket.FLAG_FIN or IpPacket.FLAG_ACK, ByteArray(0)
                        ),
                        isControl = true
                    )
                    ses.serverSeq = (ses.serverSeq + 1L) and 0xFFFFFFFFL
                }
            }
        } catch (e: Exception) {
            if (!ses.closed.get()) {
                error = "CONNECT_ERROR: ${e.message}"
                synchronized(ses.lock) {
                    runCatching {
                        tun.write(
                            IpPacket.buildTcp(
                                ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                                ses.serverSeq, ses.clientSeq,
                                IpPacket.FLAG_RST or IpPacket.FLAG_ACK, ByteArray(0)
                            ),
                            isControl = true
                        )
                    }
                }
            }
        } finally {
            ses.closeSocket()
            sessions.remove(ses.flowKey)
            TrafficHub.finishConnection(ses.flowKey, error)
            ForwardTable.free(ses.flowKey)
        }
    }

    fun closeDisallowed(isUidAllowed: (Int) -> Boolean) {
        val tun = service.tunOutput
        sessions.entries.forEach { (key, ses) ->
            if (!isUidAllowed(ses.uid)) {
                if (tun != null) {
                    synchronized(ses.lock) {
                        if (!ses.closed.get()) {
                            runCatching {
                                tun.write(
                                    IpPacket.buildTcp(
                                        ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                                        ses.serverSeq, ses.clientSeq,
                                        IpPacket.FLAG_RST or IpPacket.FLAG_ACK, ByteArray(0)
                                    ),
                                    isControl = true
                                )
                            }
                        }
                    }
                }
                ses.closeSocket()
                sessions.remove(key)
                TrafficHub.finishConnection(key, "BLOCKED_BY_FIREWALL")
                ForwardTable.free(key)
            }
        }
    }

    fun closeAll() {
        sessions.values.forEach { it.closeSocket() }
        sessions.clear()
        executor.shutdownNow()
    }
}

fun ipToBytes(ip: String): ByteArray = InetAddress.getByName(ip).address
fun IpPacket.ipBytesSrc(): ByteArray = ipToBytes(sourceIp)
fun IpPacket.ipBytesDst(): ByteArray = ipToBytes(destIp)
