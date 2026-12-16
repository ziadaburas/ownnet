package com.owntek.ownnet.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * حل الـ UID: نحاول معرفة التطبيق صاحب الاتصال (API 29+ عبر getConnectionOwnerUid).
 * تعمل على UDP و TCP. قبل ذلك تم تحويل IP→المنفذ المحلي عبر تتبع NAT.
 */
object UidResolver {

    private const val TAG = "UidResolver"

    fun resolve(
        ctx: Context,
        protocol: Int,          // 6=TCP, 17=UDP
        remoteIp: String,
        remotePort: Int,
        localPort: Int,         // منفذ المقبس المحلي الذي فتحناه في الـ forwarder
        localIp: String? = null // اختياري: عنوان IP المحلي للـ VPN
    ): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val localAddress = if (localIp != null) {
                InetSocketAddress(InetAddress.getByName(localIp), localPort)
            } else {
                InetSocketAddress(localPort)
            }
            val remoteAddress = InetSocketAddress(InetAddress.getByName(remoteIp), remotePort)
            cm.getConnectionOwnerUid(protocol, localAddress, remoteAddress)
        } catch (e: Exception) {
            Log.w(TAG, "resolve failed: ${e.message}")
            -1
        }
    }
}