package com.owntek.ownnet.vpn

import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.TreeMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private fun createBoundedIoPool(prefix: String, maxThreads: Int): ThreadPoolExecutor {
    val counter = AtomicInteger(1)
    val factory = ThreadFactory { r ->
        Thread(r, "$prefix-${counter.getAndIncrement()}").apply { isDaemon = true }
    }
    return ThreadPoolExecutor(
        0,
        maxThreads,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        factory
    )
}

/**
 * إعادة توجيه UDP عالية الكفاءة (IPv4 و IPv6) ومصممة للألعاب والاتصالات الحية:
 * - طابور إرسال مرتّب لكل تدفق (FIFO) يمنع تراكم الحزم القديمة (Anti-Bufferbloat).
 * - مجمع خيوط محدود السعة يمنع استنزاف الذاكرة تحت الضغط.
 * - تمرير مباشر للحزم بدون نسخ إضافي مع دعم حزم UDP حتى 8192 بايت.
 */
class UdpForwarder(private val service: NetVpnService) {

    companion object {
        private const val MAX_UDP_QUEUE_PACKETS = 128
        private const val MAX_UDP_THREADS = 128
        private const val UDP_RECV_BUF_SIZE = 8192
        private const val UDP_IDLE_TIMEOUT_MS = 45_000
        private const val DNS_POST_REPLY_TIMEOUT_MS = 1_500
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
    private val executor = createBoundedIoPool("udp-io", MAX_UDP_THREADS)

    private fun tryExecute(block: () -> Unit): Boolean = try {
        executor.execute(block)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    fun hasSocket(flowKey: String): Boolean {
        val e = sockets[flowKey] ?: return false
        return !e.closed.get()
    }

    fun getSocketUid(flowKey: String): Int? =
        sockets[flowKey]?.takeIf { !it.closed.get() }?.uid

    fun forward(
        flowKey: String,
        uid: Int,
        destIpBytes: ByteArray,
        destPort: Int,
        payload: ByteArray,
        overrideDestIpBytes: ByteArray? = null,
        onReply: (ByteArray, Int) -> Unit
    ) {
        val existing = sockets[flowKey]
        if (existing != null && !existing.closed.get()) {
            existing.enqueue(payload)
            return
        }

        val scheduled = tryExecute {
            try {
                val entry = sockets.computeIfAbsent(flowKey) {
                    val sock = DatagramSocket(null)
                    service.protect(sock)
                    sock.bind(InetSocketAddress(0))
                    sock.soTimeout = if (destPort == 53) service.dnsTimeoutMs else UDP_IDLE_TIMEOUT_MS
                    val targetIp = overrideDestIpBytes ?: destIpBytes
                    val addr = InetAddress.getByAddress(targetIp)
                    val created = UdpEntry(flowKey, uid, addr, destPort, sock)

                    // خيط الإرسال المرتّب (Upload) لكل جلسة UDP
                    val sendStarted = tryExecute {
                        try {
                            while (!created.closed.get() && !sock.isClosed && NetVpnService.isRunning) {
                                val data = created.sendQueue.take()
                                if (data === UDP_POISON_PILL || created.closed.get()) break
                                // UDP لا ينتظر أبداً: إما تمرير فوري أو إسقاط (لا يرتفع Ping الألعاب)
                                if (!GameModeEngine.allowBackgroundUdpPacket(
                                        uid = created.uid,
                                        destPort = created.destPort,
                                        bytes = data.size,
                                        isDownload = false
                                    )
                                ) {
                                    continue
                                }
                                val prioPass = PriorityTrafficEngine.acquire(
                                    uid = created.uid,
                                    destPort = created.destPort,
                                    bytes = data.size,
                                    isDownload = false,
                                    isUdp = true,
                                    isCancelled = { created.closed.get() || sock.isClosed || !NetVpnService.isRunning }
                                )
                                if (!prioPass) continue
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
                                TrafficHub.updateBytes(flowKey, data.size.toLong(), 0L)
                            }
                        } catch (_: InterruptedException) {
                            // إغلاق طبيعي عند إيقاف مجمع الخيوط
                        } catch (e: Exception) {
                            if (!created.closed.get() && NetVpnService.isRunning) {
                                Log.w("UdpForwarder", "send loop failed for $flowKey: ${e.message}")
                            }
                        } finally {
                            sockets.remove(flowKey, created)
                            created.close()
                            TrafficHub.finishConnection(flowKey)
                            service.onFlowClosed(flowKey)
                        }
                    }

                    // خيط الاستقبال (Download) لكل جلسة UDP
                    val recvStarted = sendStarted && tryExecute {
                        val buf = ByteArray(UDP_RECV_BUF_SIZE)
                        var dnsReplyReceived = false
                        try {
                            while (!created.closed.get() && !sock.isClosed && NetVpnService.isRunning) {
                                val p = DatagramPacket(buf, buf.size)
                                sock.receive(p)
                                if (p.length <= 0) continue
                                if (!GameModeEngine.allowBackgroundUdpPacket(
                                        uid = created.uid,
                                        destPort = created.destPort,
                                        bytes = p.length,
                                        isDownload = true
                                    )
                                ) {
                                    continue
                                }
                                val prioPass = PriorityTrafficEngine.acquire(
                                    uid = created.uid,
                                    destPort = created.destPort,
                                    bytes = p.length,
                                    isDownload = true,
                                    isUdp = true,
                                    isCancelled = { created.closed.get() || sock.isClosed || !NetVpnService.isRunning }
                                )
                                if (!prioPass) continue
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
                                TrafficHub.updateBytes(flowKey, 0L, p.length.toLong())
                                onReply(buf, p.length)
                                if (destPort == 53 && !dnsReplyReceived) {
                                    dnsReplyReceived = true
                                    runCatching { sock.soTimeout = DNS_POST_REPLY_TIMEOUT_MS }
                                }
                            }
                        } catch (_: SocketTimeoutException) {
                            // انتهاء مهلة الخمول بشكل طبيعي
                        } catch (_: Exception) {
                        } finally {
                            sockets.remove(flowKey, created)
                            created.close()
                            TrafficHub.finishConnection(flowKey)
                            service.onFlowClosed(flowKey)
                        }
                    }

                    if (!recvStarted) {
                        created.close()
                        throw RejectedExecutionException("UDP worker pool full")
                    }
                    created
                }
                entry.enqueue(payload)
            } catch (e: Exception) {
                Log.w("UdpForwarder", "init failed for $flowKey: ${e.message}")
                sockets.remove(flowKey)?.close()
                TrafficHub.finishConnection(flowKey, "UDP_ERROR: ${e.message}")
                service.onFlowClosed(flowKey)
            }
        }
        if (!scheduled) {
            Log.w("UdpForwarder", "UDP worker pool full for $flowKey")
            TrafficHub.finishConnection(flowKey, "UDP_ERROR: thread pool saturated")
            service.onFlowClosed(flowKey)
        }
    }

    fun close(flowKey: String, error: String? = null) {
        sockets.remove(flowKey)?.close()
        TrafficHub.finishConnection(flowKey, error)
        service.onFlowClosed(flowKey)
    }

    fun closeDisallowed(isUidAllowed: (Int) -> Boolean) {
        sockets.entries.forEach { (key, entry) ->
            if (!isUidAllowed(entry.uid)) {
                close(key, "BLOCKED_BY_FIREWALL")
            }
        }
    }

    fun closeAll() {
        val keys = sockets.keys.toList()
        sockets.values.forEach { it.close() }
        sockets.clear()
        keys.forEach { TrafficHub.finishConnection(it) }
        executor.shutdownNow()
    }
}

/**
 * إعادة توجيه TCP عالية الاستقرار والأداء (IPv4 و IPv6):
 * - تدعم إعادة ترتيب الحزم (Out-of-Order Buffer) لتفادي تجمد الرفع.
 * - تدعم TCP Half-Close (shutdownOutput عند FIN) لحماية ردود HTTP/API.
 * - طابور رفع محدود السعة (Bounded) مع تحكم ديناميكي بنافذة الاستقبال وتحديث Zero-Window.
 * - مجمع خيوط محدود السعة ومهلة خمول للسوكت لمنع استنزاف الذاكرة والخيوط.
 * - كتابة صفرية النسخ إلى الـ TUN بدون إسقاط حزم TCP.
 */
class TcpForwarder(private val service: NetVpnService) {

    companion object {
        private const val MAX_TCP_PAYLOAD_V4 = 1400
        private const val MAX_TCP_PAYLOAD_V6 = 1380
        private const val MAX_TCP_THREADS = 256
        private const val MAX_WRITE_QUEUE_ITEMS = 256
        private const val MAX_OOO_SEGMENTS = 16
        private const val TCP_SOCKET_READ_TIMEOUT_MS = 30_000
        private const val TCP_HALF_CLOSE_TIMEOUT_MS = 25_000L
        private const val TCP_IDLE_TIMEOUT_MS = 120_000L
        private val POISON_PILL = ByteArray(0)
        private val FIN_MARKER = ByteArray(0)

        /** مقارنة أرقام تسلسل 32-بت بأمان مع التفاف العداد (Wrap-around). */
        private fun seqDiff(a: Long, b: Long): Int = ((a - b) and 0xFFFFFFFFL).toInt()
    }

    inner class Session(
        val flowKey: String,
        val uid: Int,
        val client: ByteArray,   // IP العميل داخل الـ TUN (4 أو 16 بايت)
        val dstIp: ByteArray,    // IP الوجهة (4 أو 16 بايت)
        val dstIpStr: String,
        val srcPort: Int,
        val dstPort: Int,
        initialClientSeq: Long,
        val startedAt: Long
    ) {
        val isIpv6: Boolean = dstIp.size == 16
        val maxPayload: Int = run {
            val ipHdr = if (isIpv6) 40 else 20
            val maxCap = if (isIpv6) MAX_TCP_PAYLOAD_V6 else MAX_TCP_PAYLOAD_V4
            (IpPacket.tunMtu - ipHdr - 40).coerceIn(480, maxCap)
        }

        @Volatile var socket: Socket? = null
        var serverSeq: Long = ThreadLocalRandom.current().nextLong(1000L, 0x7FFFFFFFL)
        var clientSeq: Long = initialClientSeq and 0xFFFFFFFFL
        val lock = Any()
        @Volatile var established = false
        @Volatile var clientFinReceived = false
        val clientFinAt = AtomicLong(0L)
        val lastActiveAt = AtomicLong(startedAt)
        var pendingFinSeq: Long? = null
        val closed = AtomicBoolean(false)
        val writeQueue = ArrayBlockingQueue<ByteArray>(MAX_WRITE_QUEUE_ITEMS)
        val oooBuffer = TreeMap<Long, ByteArray> { a, b -> seqDiff(a, b) }
        val queuedBytes = AtomicLong(0L)
        @Volatile var lastAdvertisedWindow: Int = 65535
        private var inspectDone = false
        private var inspectBuf: ByteArray? = null
        private var inspectLen = 0

        /** يفحص بداية بيانات العميل لاستخراج TLS SNI أو HTTP Host والرابط الكامل دون إبطاء المسار. */
        fun inspectUploadChunk(chunk: ByteArray) {
            if (inspectDone || chunk.isEmpty()) return
            if (dstPort == 53 && chunk.size > 14) {
                val query = ConnectionInspector.extractDnsQueryDomain(
                    chunk.copyOfRange(2, chunk.size),
                    chunk.size - 2
                )
                if (query != null) {
                    TrafficHub.updateConnectionMeta(flowKey, domain = query, url = "dns://$query")
                }
                inspectDone = true
                inspectBuf = null
                return
            }

            if (inspectBuf == null) {
                val res = ConnectionInspector.inspectTcpClientPayload(chunk, chunk.size, dstIpStr, dstPort)
                if (res != null) {
                    TrafficHub.updateConnectionMeta(flowKey, res.domain, res.url, res.httpMethod)
                    inspectDone = true
                    return
                }
                if (!ConnectionInspector.mightNeedMoreBytes(chunk, chunk.size) || chunk.size >= 4096) {
                    inspectDone = true
                    return
                }
                val buf = ByteArray(4096)
                val toCopy = minOf(chunk.size, buf.size)
                System.arraycopy(chunk, 0, buf, 0, toCopy)
                inspectBuf = buf
                inspectLen = toCopy
                return
            }

            val buf = inspectBuf ?: return
            val space = buf.size - inspectLen
            val toCopy = minOf(chunk.size, space)
            if (toCopy > 0) {
                System.arraycopy(chunk, 0, buf, inspectLen, toCopy)
                inspectLen += toCopy
            }
            val res = ConnectionInspector.inspectTcpClientPayload(buf, inspectLen, dstIpStr, dstPort)
            if (res != null) {
                TrafficHub.updateConnectionMeta(flowKey, res.domain, res.url, res.httpMethod)
                inspectDone = true
                inspectBuf = null
            } else if (inspectLen >= 4096 || !ConnectionInspector.mightNeedMoreBytes(buf, inspectLen)) {
                inspectDone = true
                inspectBuf = null
            }
        }

        fun currentAdvertisedWindow(): Int {
            if (writeQueue.remainingCapacity() <= 4) return 0
            val cap = minOf(
                SpeedLimiterEngine.recommendedUploadWindowCap(uid, dstPort),
                GameModeEngine.recommendedUploadWindowCap(uid, dstPort)
            ).toLong()
            val queued = queuedBytes.get().coerceAtLeast(0L)
            return (cap - queued).coerceIn(0L, 65535L).toInt()
        }

        fun closeSocket() {
            if (closed.compareAndSet(false, true)) {
                synchronized(lock) {
                    oooBuffer.clear()
                }
                inspectDone = true
                inspectBuf = null
                writeQueue.clear()
                queuedBytes.set(0L)
                writeQueue.offer(POISON_PILL)
                runCatching { socket?.close() }
            }
        }
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val executor = createBoundedIoPool("tcp-io", MAX_TCP_THREADS)

    fun hasSession(flowKey: String): Boolean {
        val s = sessions[flowKey] ?: return false
        return !s.closed.get()
    }

    fun getSessionUid(flowKey: String): Int? =
        sessions[flowKey]?.takeIf { !it.closed.get() }?.uid

    private fun tryExecute(block: () -> Unit): Boolean = try {
        executor.execute(block)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    /** معالجة حزمة TCP قادمة من الـ TUN (بدون حجب خيط قراءة TUN أبداً). */
    fun handle(pkt: IpPacket, flowKey: String, allowedUid: Int?) {
        val f = pkt.tcpFlags
        val tun = service.tunOutput ?: return

        val isSyn = (f and IpPacket.FLAG_SYN != 0) && (f and IpPacket.FLAG_ACK == 0)
        val isRst = (f and IpPacket.FLAG_RST != 0)
        val isFin = (f and IpPacket.FLAG_FIN != 0)

        if (isSyn) {
            if (allowedUid == null) {
                tun.write(
                    IpPacket.buildTcp(
                        pkt.dstIpBytes, pkt.srcIpBytes,
                        pkt.destPort, pkt.sourcePort,
                        0L, (pkt.tcpSeq + 1L) and 0xFFFFFFFFL,
                        IpPacket.FLAG_RST or IpPacket.FLAG_ACK, POISON_PILL
                    ),
                    isControl = true
                )
                val removed = sessions.remove(flowKey)
                if (removed != null) {
                    removed.closeSocket()
                    TrafficHub.finishConnection(flowKey, "BLOCKED_BY_FIREWALL", removed.startedAt)
                }
                service.onFlowClosed(flowKey)
                return
            }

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
                                IpPacket.FLAG_SYN or IpPacket.FLAG_ACK, POISON_PILL,
                                window = win
                            ),
                            isControl = true
                        )
                    }
                }
                return
            }

            val now = System.currentTimeMillis()
            val ses = Session(
                flowKey = flowKey,
                uid = allowedUid,
                client = pkt.srcIpBytes,
                dstIp = pkt.dstIpBytes,
                dstIpStr = pkt.destIp,
                srcPort = pkt.sourcePort,
                dstPort = pkt.destPort,
                initialClientSeq = (pkt.tcpSeq + 1L) and 0xFFFFFFFFL,
                startedAt = now
            )
            if (sessions.putIfAbsent(flowKey, ses) != null) return

            val uidForLog = allowedUid.coerceAtLeast(0)
            val cachedDomain = ConnectionInspector.lookupDomain(pkt.destIp)
            val initialUrl = ConnectionInspector.buildDefaultUrl("TCP", cachedDomain, pkt.destIp, pkt.destPort)
            TrafficHub.startConnection(
                flowKey = flowKey,
                uid = uidForLog,
                packageName = service.packageNameFor(uidForLog),
                appName = service.appNameFor(uidForLog),
                protocol = "TCP",
                host = pkt.destIp,
                port = pkt.destPort,
                now = now,
                domain = cachedDomain,
                url = initialUrl
            )

            if (!tryExecute { connectAndRelay(ses, tun) }) {
                sessions.remove(flowKey, ses)
                ses.closeSocket()
                TrafficHub.finishConnection(flowKey, "CONNECT_ERROR: thread pool saturated", ses.startedAt)
                service.onFlowClosed(flowKey)
                tun.write(
                    IpPacket.buildTcp(
                        pkt.dstIpBytes, pkt.srcIpBytes,
                        pkt.destPort, pkt.sourcePort,
                        0L, (pkt.tcpSeq + 1L) and 0xFFFFFFFFL,
                        IpPacket.FLAG_RST or IpPacket.FLAG_ACK, POISON_PILL
                    ),
                    isControl = true
                )
            }
            return
        }

        val ses = sessions[flowKey]
        if (ses == null) {
            if (!isRst) {
                tun.write(
                    IpPacket.buildTcp(
                        pkt.dstIpBytes, pkt.srcIpBytes,
                        pkt.destPort, pkt.sourcePort,
                        pkt.tcpAck, (pkt.tcpSeq + pkt.payload.size + if (isFin) 1 else 0) and 0xFFFFFFFFL,
                        IpPacket.FLAG_RST or IpPacket.FLAG_ACK, POISON_PILL
                    ),
                    isControl = true
                )
            }
            return
        }

        if (isRst) {
            ses.closeSocket()
            sessions.remove(flowKey, ses)
            TrafficHub.finishConnection(flowKey, expectedStartedAt = ses.startedAt)
            service.onFlowClosed(flowKey)
            return
        }

        if (pkt.payload.isNotEmpty() || isFin) {
            synchronized(ses.lock) {
                if (ses.closed.get()) return
                val pktSeq = pkt.tcpSeq and 0xFFFFFFFFL

                if (pkt.payload.isNotEmpty()) {
                    val diff = seqDiff(pktSeq, ses.clientSeq)
                    when {
                        diff == 0 -> {
                            // الحزمة بالترتيب الصحيح
                            if (enqueueUploadChunkLocked(ses, pkt.payload)) {
                                ses.clientSeq = (ses.clientSeq + pkt.payload.size) and 0xFFFFFFFFL
                                drainOooBufferLocked(ses)
                            }
                        }
                        diff > 0 -> {
                            // حزمة وصلت مبكراً (Out-of-Order): نحفظها مؤقتاً ونرسل Duplicate ACK لتسريع إعادة الإرسال
                            if (ses.oooBuffer.size < MAX_OOO_SEGMENTS && !ses.oooBuffer.containsKey(pktSeq)) {
                                ses.oooBuffer[pktSeq] = pkt.payload
                            }
                        }
                        else -> {
                            // تداخل جزئي مع بيانات أقدم بالفعل (Retransmission + بيانات جديدة)
                            val overlap = -diff
                            if (overlap < pkt.payload.size) {
                                val tail = pkt.payload.copyOfRange(overlap, pkt.payload.size)
                                if (enqueueUploadChunkLocked(ses, tail)) {
                                    ses.clientSeq = (ses.clientSeq + tail.size) and 0xFFFFFFFFL
                                    drainOooBufferLocked(ses)
                                }
                            }
                        }
                    }
                }

                if (isFin) {
                    val finSeq = (pktSeq + pkt.payload.size) and 0xFFFFFFFFL
                    if (seqDiff(finSeq, ses.clientSeq) == 0) {
                        completeClientFinLocked(ses)
                    } else if (seqDiff(finSeq, ses.clientSeq) > 0) {
                        ses.pendingFinSeq = finSeq
                    }
                } else {
                    val pFin = ses.pendingFinSeq
                    if (pFin != null && seqDiff(pFin, ses.clientSeq) == 0) {
                        completeClientFinLocked(ses)
                    }
                }

                val win = ses.currentAdvertisedWindow()
                ses.lastAdvertisedWindow = win
                tun.write(
                    IpPacket.buildTcp(
                        ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                        ses.serverSeq, ses.clientSeq, IpPacket.FLAG_ACK, POISON_PILL,
                        window = win
                    ),
                    isControl = true
                )
            }
        } else {
            // حزمة ACK صافية أو Zero-Window Probe: إذا انفتحت النافذة نحدّث العميل فوراً
            maybeSendWindowUpdate(ses, tun)
        }
    }

    private fun enqueueUploadChunkLocked(ses: Session, data: ByteArray): Boolean {
        if (!ses.writeQueue.offer(data)) {
            return false
        }
        ses.queuedBytes.addAndGet(data.size.toLong())
        return true
    }

    private fun drainOooBufferLocked(ses: Session) {
        while (ses.oooBuffer.isNotEmpty()) {
            val firstKey = ses.oooBuffer.firstKey()
            val diff = seqDiff(firstKey, ses.clientSeq)
            if (diff > 0) break
            val seg = ses.oooBuffer.remove(firstKey) ?: break
            if (diff == 0) {
                if (enqueueUploadChunkLocked(ses, seg)) {
                    ses.clientSeq = (ses.clientSeq + seg.size) and 0xFFFFFFFFL
                } else {
                    ses.oooBuffer[firstKey] = seg
                    break
                }
            } else {
                val overlap = -diff
                if (overlap < seg.size) {
                    val tail = seg.copyOfRange(overlap, seg.size)
                    if (enqueueUploadChunkLocked(ses, tail)) {
                        ses.clientSeq = (ses.clientSeq + tail.size) and 0xFFFFFFFFL
                    } else {
                        ses.oooBuffer[ses.clientSeq] = tail
                        break
                    }
                }
            }
        }
    }

    private fun completeClientFinLocked(ses: Session) {
        if (ses.clientFinReceived) return
        ses.clientFinReceived = true
        ses.clientFinAt.set(System.currentTimeMillis())
        ses.pendingFinSeq = null
        ses.clientSeq = (ses.clientSeq + 1L) and 0xFFFFFFFFL
        // نُدرج علامة إغلاق الإرسال (Half-Close) في نهاية الطابور بدلاً من قتل السوكت قبل استلام رد الخادم
        ses.writeQueue.offer(FIN_MARKER)
    }

    private fun maybeSendWindowUpdate(ses: Session, tun: NetVpnService.TunWriter) {
        val currentWin = ses.currentAdvertisedWindow()
        val prevWin = ses.lastAdvertisedWindow
        val cap = minOf(
            SpeedLimiterEngine.recommendedUploadWindowCap(ses.uid, ses.dstPort),
            GameModeEngine.recommendedUploadWindowCap(ses.uid, ses.dstPort)
        )
        if (prevWin < ses.maxPayload && currentWin >= minOf(ses.maxPayload, cap / 2)) {
            synchronized(ses.lock) {
                if (ses.closed.get()) return
                val freshWin = ses.currentAdvertisedWindow()
                if (freshWin > ses.lastAdvertisedWindow) {
                    ses.lastAdvertisedWindow = freshWin
                    tun.write(
                        IpPacket.buildTcp(
                            ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                            ses.serverSeq, ses.clientSeq, IpPacket.FLAG_ACK, POISON_PILL,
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
        var countedBgSlot = false
        try {
            val (slotAllowed, counted) = GameModeEngine.tryAcquireBackgroundTcpSlot(ses.uid, ses.dstPort)
            countedBgSlot = counted
            if (!slotAllowed) {
                throw RejectedExecutionException("Game Mode background flow cap")
            }
            val s = Socket()
            service.protect(s)
            s.tcpNoDelay = true
            s.keepAlive = true
            s.soTimeout = TCP_SOCKET_READ_TIMEOUT_MS
            // لا وسم DSCP لاتصالات TCP: وسمها كان يضعف التطبيق ذا الأولوية على الواي فاي والراوترات
            val connectIp = if (ses.dstPort == 53) {
                service.redirectedDnsIpFor(ses.dstIp) ?: ses.dstIp
            } else {
                ses.dstIp
            }
            s.connect(InetSocketAddress(InetAddress.getByAddress(connectIp), ses.dstPort), 10_000)

            if (ses.closed.get()) {
                runCatching { s.close() }
                return
            }

            ses.socket = s
            ses.established = true
            ses.lastActiveAt.set(System.currentTimeMillis())

            // إرسال SYN+ACK إلى التطبيق الآن بعد نجاح الاتصال الحقيقي
            synchronized(ses.lock) {
                val win = ses.currentAdvertisedWindow()
                ses.lastAdvertisedWindow = win
                tun.write(
                    IpPacket.buildTcp(
                        ses.dstIp, ses.client, ses.dstPort, ses.srcPort,
                        ses.serverSeq, ses.clientSeq,
                        IpPacket.FLAG_SYN or IpPacket.FLAG_ACK, POISON_PILL,
                        window = win
                    ),
                    isControl = true
                )
                ses.serverSeq = (ses.serverSeq + 1L) and 0xFFFFFFFFL
            }

            // خيط كتابة البيانات الواردة من التطبيق إلى الخادم (الرفع مع دعم Half-Close)
            val writerStarted = tryExecute {
                try {
                    val out = s.getOutputStream()
                    while (!ses.closed.get() && !s.isClosed && NetVpnService.isRunning) {
                        val chunk = ses.writeQueue.take()
                        if (chunk === POISON_PILL || ses.closed.get()) break
                        if (chunk === FIN_MARKER) {
                            runCatching {
                                out.flush()
                                s.shutdownOutput()
                            }
                            break
                        }

                        ses.inspectUploadChunk(chunk)

                        var offset = 0
                        while (offset < chunk.size && !ses.closed.get() && !s.isClosed && NetVpnService.isRunning) {
                            val remaining = chunk.size - offset
                            val upLimit = SpeedLimiterEngine.uploadLimitFor(ses.uid, ses.dstPort)
                            val sliceSize = if (upLimit > 0L) {
                                minOf(remaining, SpeedLimiterEngine.recommendedTcpChunkSize(upLimit, remaining))
                            } else {
                                remaining
                            }

                            PriorityTrafficEngine.acquire(
                                uid = ses.uid,
                                destPort = ses.dstPort,
                                bytes = sliceSize,
                                isDownload = false,
                                isUdp = false,
                                isCancelled = { ses.closed.get() || s.isClosed || !NetVpnService.isRunning }
                            )
                            if (ses.closed.get() || s.isClosed || !NetVpnService.isRunning) break

                            GameModeEngine.throttleBackgroundTcp(
                                uid = ses.uid,
                                destPort = ses.dstPort,
                                bytes = sliceSize,
                                isDownload = false,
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
                            ses.lastActiveAt.set(System.currentTimeMillis())
                            val remQueued = ses.queuedBytes.addAndGet(-sliceSize.toLong())
                            if (remQueued < 0L) ses.queuedBytes.set(0L)
                            TrafficHub.updateBytes(ses.flowKey, sliceSize.toLong(), 0L)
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
                        runCatching { s.close() }
                    }
                }
            }

            if (!writerStarted) {
                throw RejectedExecutionException("TCP writer pool full")
            }

            // قراءة البيانات من الخادم → كتابة في طابور أولوية الـ TUN بدون نسخ وسيط وبدون إسقاط حزم TCP
            val buf = ByteArray(ses.maxPayload)
            val ins = s.getInputStream()
            var appliedRcvBuf = 0
            while (!ses.closed.get() && !s.isClosed && NetVpnService.isRunning) {
                val downLimit = SpeedLimiterEngine.downloadLimitFor(ses.uid, ses.dstPort)
                // تصغير مخزن الاستقبال عند وجود حد سرعة أو تقييد أولوية نشط:
                // الخادم يبطئ عبر نافذة TCP بدل تكديس ميجابايتات داخل الهاتف والراوتر (السبب الرئيسي لارتفاع الـ Ping)
                val limiterRcvBuf = SpeedLimiterEngine.recommendedReceiveBuffer(downLimit)
                val prioRcvBuf = PriorityTrafficEngine.recommendedReceiveBuffer(ses.uid, ses.dstPort)
                val gameRcvBuf = GameModeEngine.recommendedReceiveBuffer(ses.uid, ses.dstPort)
                var desiredRcvBuf = 0
                if (limiterRcvBuf > 0) desiredRcvBuf = limiterRcvBuf
                if (prioRcvBuf > 0) desiredRcvBuf = if (desiredRcvBuf > 0) minOf(desiredRcvBuf, prioRcvBuf) else prioRcvBuf
                if (gameRcvBuf > 0) desiredRcvBuf = if (desiredRcvBuf > 0) minOf(desiredRcvBuf, gameRcvBuf) else gameRcvBuf
                val shouldUpdateRcvBuf = when {
                    desiredRcvBuf == appliedRcvBuf -> false
                    desiredRcvBuf == 0 || appliedRcvBuf == 0 -> true
                    else -> kotlin.math.abs(desiredRcvBuf - appliedRcvBuf) > appliedRcvBuf / 4
                }
                if (shouldUpdateRcvBuf) {
                    val target = if (desiredRcvBuf > 0) desiredRcvBuf else SpeedLimiterEngine.UNLIMITED_RCVBUF_BYTES
                    runCatching { s.receiveBufferSize = target }
                    appliedRcvBuf = desiredRcvBuf
                }
                val maxRead = SpeedLimiterEngine.recommendedTcpChunkSize(downLimit, ses.maxPayload)
                val n = try {
                    ins.read(buf, 0, maxRead)
                } catch (_: SocketTimeoutException) {
                    val now = System.currentTimeMillis()
                    val idleMs = now - ses.lastActiveAt.get()
                    val finAt = ses.clientFinAt.get()
                    // إغلاق نظيف عند إيقاف VPN أو انتهاء مهلة Half-Close أو خمول الاتصال بالكامل
                    if (!NetVpnService.isRunning ||
                        (ses.clientFinReceived && finAt > 0L && now - finAt >= TCP_HALF_CLOSE_TIMEOUT_MS) ||
                        idleMs >= TCP_IDLE_TIMEOUT_MS
                    ) {
                        break
                    }
                    continue
                }
                if (n < 0) break
                if (n == 0) continue
                ses.lastActiveAt.set(System.currentTimeMillis())

                if (ses.dstPort == 53 && n > 14) {
                    ConnectionInspector.recordDnsResponse(buf.copyOfRange(2, n), n - 2)
                }

                PriorityTrafficEngine.acquire(
                    uid = ses.uid,
                    destPort = ses.dstPort,
                    bytes = n,
                    isDownload = true,
                    isUdp = false,
                    isCancelled = { ses.closed.get() || s.isClosed || !NetVpnService.isRunning }
                )
                if (ses.closed.get() || s.isClosed || !NetVpnService.isRunning) break

                GameModeEngine.throttleBackgroundTcp(
                    uid = ses.uid,
                    destPort = ses.dstPort,
                    bytes = n,
                    isDownload = true,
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

                TrafficHub.updateBytes(ses.flowKey, 0L, n.toLong())
                val prio = PriorityTrafficEngine.priorityFor(ses.uid)
                val stopped = synchronized(ses.lock) {
                    if (ses.closed.get()) return@synchronized true
                    val win = ses.currentAdvertisedWindow()
                    ses.lastAdvertisedWindow = win
                    val pktBytes = IpPacket.buildTcp(
                        srcIp = ses.dstIp,
                        dstIp = ses.client,
                        srcPort = ses.dstPort,
                        dstPort = ses.srcPort,
                        seq = ses.serverSeq,
                        ack = ses.clientSeq,
                        flags = IpPacket.FLAG_PSH or IpPacket.FLAG_ACK,
                        payload = buf,
                        payloadOffset = 0,
                        payloadLen = n,
                        window = win
                    )
                    ses.serverSeq = (ses.serverSeq + n) and 0xFFFFFFFFL
                    tun.write(
                        b = pktBytes,
                        priority = prio,
                        isControl = (ses.dstPort == 53 && service.shouldPrioritizeDns()),
                        droppable = false
                    )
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
                            IpPacket.FLAG_FIN or IpPacket.FLAG_ACK, POISON_PILL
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
                                IpPacket.FLAG_RST or IpPacket.FLAG_ACK, POISON_PILL
                            ),
                            isControl = true
                        )
                    }
                }
            }
        } finally {
            GameModeEngine.releaseBackgroundTcpSlot(countedBgSlot)
            ses.closeSocket()
            sessions.remove(ses.flowKey, ses)
            TrafficHub.finishConnection(ses.flowKey, error, ses.startedAt)
            service.onFlowClosed(ses.flowKey)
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
                                        IpPacket.FLAG_RST or IpPacket.FLAG_ACK, POISON_PILL
                                    ),
                                    isControl = true
                                )
                            }
                        }
                    }
                }
                ses.closeSocket()
                sessions.remove(key, ses)
                TrafficHub.finishConnection(key, "BLOCKED_BY_FIREWALL", ses.startedAt)
                service.onFlowClosed(key)
            }
        }
    }

    fun closeAll() {
        val snapshot = sessions.values.toList()
        sessions.clear()
        snapshot.forEach { ses ->
            ses.closeSocket()
            TrafficHub.finishConnection(ses.flowKey, expectedStartedAt = ses.startedAt)
        }
        executor.shutdownNow()
    }
}
