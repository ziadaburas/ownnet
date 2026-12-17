package com.owntek.ownnet.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * حل الـ UID للتطبيق صاحب الاتصال (API 29+ عبر getConnectionOwnerUid):
 * - يدعم IPv4 و IPv6 مباشرة من مصفوفات البايتات بدون تحليل نصي (Zero-DNS-Lookup).
 * - يخزن مرجع ConnectivityManager لتجنب استدعاء getSystemService على كل حزمة.
 */
object UidResolver {

    private const val TAG = "UidResolver"
    @Volatile private var cachedCm: ConnectivityManager? = null

    fun resolve(
        ctx: Context,
        protocol: Int,              // 6=TCP, 17=UDP
        remoteIpBytes: ByteArray,
        remotePort: Int,
        localPort: Int,
        localIpBytes: ByteArray? = null
    ): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1
        return try {
            val cm = cachedCm ?: (ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
                .also { cachedCm = it }
            val localAddress = if (localIpBytes != null) {
                InetSocketAddress(InetAddress.getByAddress(localIpBytes), localPort)
            } else {
                InetSocketAddress(localPort)
            }
            val remoteAddress = InetSocketAddress(InetAddress.getByAddress(remoteIpBytes), remotePort)
            cm.getConnectionOwnerUid(protocol, localAddress, remoteAddress)
        } catch (e: Exception) {
            Log.w(TAG, "resolve failed: ${e.message}")
            -1
        }
    }
}
