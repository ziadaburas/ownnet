package com.owntek.ownnet.vpn

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/**
 * مثبّت شريحة الواي فاي بوضع التأخير المنخفض (WIFI_MODE_FULL_LOW_LATENCY):
 * يمنع شريحة الـ Wi-Fi من الدخول في وضع توفير الطاقة الجزئي بين حزم اللعبة (PSM Sleep)،
 * ما يقلل تذبذب البنج (Jitter) والدمج الوهمي في ألعاب مثل PUBG بدون روت.
 */
object WifiLowLatencyController {

    private var wifiLock: WifiManager.WifiLock? = null

    @Synchronized
    fun setEnabled(context: Context, enable: Boolean) {
        if (!enable) {
            releaseInternal()
            return
        }
        if (wifiLock?.isHeld == true) return

        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return

        val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }

        val lock = runCatching {
            wm.createWifiLock(lockMode, "OwnNet:GameLowLatencyLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        wifiLock = lock
    }

    @Synchronized
    private fun releaseInternal() {
        runCatching {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        }
        wifiLock = null
    }
}
