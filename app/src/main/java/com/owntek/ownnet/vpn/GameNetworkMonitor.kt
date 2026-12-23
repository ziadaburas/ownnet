package com.owntek.ownnet.vpn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlin.math.roundToInt

enum class NetworkStabilityGrade {
    CHECKING,
    EXCELLENT,
    MODERATE,
    UNSTABLE
}

data class NetworkQualitySnapshot(
    val pingMs: Int = 0,
    val jitterMs: Int = 0,
    val packetLossPercent: Int = 0,
    val samples: Int = 0,
    val host: String = "1.1.1.1"
) {
    val grade: NetworkStabilityGrade
        get() = when {
            samples == 0 -> NetworkStabilityGrade.CHECKING
            packetLossPercent >= 5 || jitterMs >= 35 || pingMs >= 165 -> NetworkStabilityGrade.UNSTABLE
            packetLossPercent >= 2 || jitterMs >= 15 || pingMs >= 95 -> NetworkStabilityGrade.MODERATE
            else -> NetworkStabilityGrade.EXCELLENT
        }

    val statusTitle: String
        get() = when (grade) {
            NetworkStabilityGrade.CHECKING -> "جاري فحص استقرار الشبكة..."
            NetworkStabilityGrade.EXCELLENT -> "ممتاز ومستقر — بنج ثابت بدون دمج وهمي"
            NetworkStabilityGrade.MODERATE -> "متوسط — صالح للعب مع تذبذب طفيف"
            NetworkStabilityGrade.UNSTABLE -> "تذبذب مرتفع — احتمال تأخير أو دمج وهمي"
        }
}

/**
 * رادار خفيف جداً لقياس البنج الحقيقي (Ping) وتذبذب الحزم (Jitter) ونسبة ضياع الحزم (Packet Loss %).
 * يعمل فقط أثناء فتح صفحة وضع الألعاب، وبما أن تطبيق OwnNet مستثنى من نفق الـ VPN فإنه يقيس
 * المسار المباشر الحقيقي للشبكة الذي تسلكه اللعبة نفسها بدون أي حمل على الشبكة (< 40 بايت/ث).
 */
class GameNetworkMonitor {

    private val _snapshot = MutableStateFlow(NetworkQualitySnapshot())
    val snapshot: StateFlow<NetworkQualitySnapshot> = _snapshot

    private var job: Job? = null
    @Volatile private var targetHost: String = "1.1.1.1"

    fun setTargetHost(host: String, scope: CoroutineScope) {
        val clean = host.trim().ifBlank { "1.1.1.1" }
        if (clean == targetHost && job?.isActive == true) return
        targetHost = clean
        resetAndStart(scope)
    }

    fun resetAndStart(scope: CoroutineScope) {
        stop()
        _snapshot.value = NetworkQualitySnapshot(host = targetHost)
        start(scope)
    }

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            val recentRtts = ArrayDeque<Int>(20)
            val recentResults = ArrayDeque<Boolean>(25)

            while (isActive) {
                val host = targetHost
                val startNs = System.nanoTime()
                val ok = runCatching {
                    Socket().use { s ->
                        s.tcpNoDelay = true
                        s.connect(InetSocketAddress(host, 53), 1_200)
                    }
                    true
                }.getOrDefault(false)

                if (recentResults.size >= 25) recentResults.removeFirst()
                recentResults.addLast(ok)

                if (ok) {
                    val rtt = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                    if (recentRtts.size >= 20) recentRtts.removeFirst()
                    recentRtts.addLast(rtt)
                }

                val avgPing = if (recentRtts.isNotEmpty()) {
                    recentRtts.average().roundToInt()
                } else {
                    0
                }
                val jitter = if (recentRtts.size >= 2) {
                    var sumDiff = 0
                    val list = recentRtts.toList()
                    for (i in 1 until list.size) {
                        sumDiff += abs(list[i] - list[i - 1])
                    }
                    sumDiff / (list.size - 1)
                } else {
                    0
                }
                val lostCount = recentResults.count { !it }
                val lossPct = ((lostCount * 100.0) / recentResults.size).roundToInt()

                _snapshot.value = NetworkQualitySnapshot(
                    pingMs = avgPing,
                    jitterMs = jitter,
                    packetLossPercent = lossPct,
                    samples = recentResults.size,
                    host = host
                )
                delay(1_400L)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
