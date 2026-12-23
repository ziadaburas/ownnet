package com.owntek.ownnet.vpn

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.R
import com.owntek.ownnet.data.GameIsolationMode
import com.owntek.ownnet.data.GameModeRepository
import com.owntek.ownnet.tile.TileUpdater

/**
 * مدير إشعار التحكم السريع بـ «وضع الألعاب» في شريط الإشعارات:
 * يعرض إشعاراً ثابتاً (عند تفعيل خيار «إظهار في الإشعارات») يتيح تشغيل أو إيقاف وضع الألعاب
 * بضغطة واحدة من داخل اللعبة دون مغادرتها.
 */
object GameModeNotificationManager {

    const val CHANNEL_ID = "ownnet_game_mode_channel"
    const val NOTIF_ID = 1003

    const val ACTION_TOGGLE_GAME_MODE = "com.owntek.ownnet.ACTION_TOGGLE_GAME_MODE"
    const val ACTION_HIDE_GAME_NOTIF = "com.owntek.ownnet.ACTION_HIDE_GAME_NOTIF"

    private const val REQ_OPEN_APP = 5101
    private const val REQ_TOGGLE = 5102
    private const val REQ_HIDE = 5103

    fun sync(context: Context) {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val settings = GameModeRepository.load(appCtx)

        if (!settings.showNotification) {
            runCatching { nm.cancel(NOTIF_ID) }
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "وضع الألعاب",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "تحكم سريع لتشغيل وإيقاف وضع الألعاب من الإشعارات"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }

        val vpnRunning = NetVpnService.isRunning
        val isActiveNow = settings.enabled && vpnRunning
        val gamesCount = settings.selectedGames.size

        val title = when {
            isActiveNow -> "وضع الألعاب نشط"
            settings.enabled && !vpnRunning -> "وضع الألعاب مفعّل (بانتظار VPN)"
            else -> "وضع الألعاب متوقف"
        }

        val modeText = if (settings.isolationMode == GameIsolationMode.STRICT_BLOCK) {
            "عزل كامل للخلفية"
        } else {
            "خنق ذكي للخلفية"
        }

        val body = when {
            isActiveNow ->
                "المسار المباشر مفعّل ($gamesCount لعبة) • $modeText لتحسين البنج"
            settings.enabled && !vpnRunning ->
                "اضغط «تشغيل الآن» لتفعيل نفق العزل وتخصيص الشبكة للألعاب"
            else ->
                "اضغط «تشغيل وضع الألعاب» لتقليل البنج ومنع الدمج الوهمي"
        }

        val toggleLabel = when {
            isActiveNow -> "إيقاف وضع الألعاب"
            settings.enabled && !vpnRunning -> "تشغيل الآن"
            else -> "تشغيل وضع الألعاب"
        }

        val openIntent = Intent(appCtx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(MainActivity.EXTRA_OPEN_ROUTE, "game_mode")
        }
        val openPi = PendingIntent.getActivity(
            appCtx,
            REQ_OPEN_APP,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val toggleIntent = Intent(appCtx, GameModeActionReceiver::class.java).apply {
            action = ACTION_TOGGLE_GAME_MODE
        }
        val togglePi = PendingIntent.getBroadcast(
            appCtx,
            REQ_TOGGLE,
            toggleIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val hideIntent = Intent(appCtx, GameModeActionReceiver::class.java).apply {
            action = ACTION_HIDE_GAME_NOTIF
        }
        val hidePi = PendingIntent.getBroadcast(
            appCtx,
            REQ_HIDE,
            hideIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif = NotificationCompat.Builder(appCtx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_game)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .addAction(R.drawable.ic_tile_game, toggleLabel, togglePi)
            .addAction(0, "إخفاء", hidePi)
            .build()

        runCatching { nm.notify(NOTIF_ID, notif) }
    }

    /** يبدّل حالة وضع الألعاب من الإشعار أو اختصار الإعدادات السريعة ويشغّل VPN تلقائياً عند الحاجة. */
    fun toggleFromSystemUi(context: Context): Boolean {
        val appCtx = context.applicationContext
        val current = GameModeRepository.load(appCtx)
        val vpnRunning = NetVpnService.isRunning
        val currentlyEffective = current.enabled && vpnRunning

        if (currentlyEffective) {
            val next = GameModeRepository.update(appCtx) { it.copy(enabled = false) }
            GameModeEngine.applySettings(appCtx, next)
            if (NetVpnService.isRunning) {
                NetVpnService.reloadTunnelConfig()
            }
            sync(appCtx)
            TileUpdater.requestGameTileUpdate(appCtx)
            return true
        }

        // نريد التفعيل: نتحقق أولاً من إذن الـ VPN
        val prepareIntent = runCatching { VpnService.prepare(appCtx) }.getOrNull()
        val next = GameModeRepository.update(appCtx) { it.copy(enabled = true) }
        GameModeEngine.applySettings(appCtx, next)

        return if (prepareIntent == null) {
            if (NetVpnService.isRunning) {
                NetVpnService.reloadTunnelConfig()
            } else {
                val startIntent = Intent(appCtx, NetVpnService::class.java)
                    .setAction(NetVpnService.ACTION_START)
                runCatching { ContextCompat.startForegroundService(appCtx, startIntent) }
            }
            sync(appCtx)
            TileUpdater.requestGameTileUpdate(appCtx)
            true
        } else {
            sync(appCtx)
            TileUpdater.requestGameTileUpdate(appCtx)
            false // يحتاج فتح النشاط لطلب إذن VPN لأول مرة
        }
    }
}

class GameModeActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            GameModeNotificationManager.ACTION_TOGGLE_GAME_MODE -> {
                val handledDirectly = GameModeNotificationManager.toggleFromSystemUi(context)
                if (!handledDirectly) {
                    val launch = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(MainActivity.EXTRA_AUTO_START_VPN, true)
                        putExtra(MainActivity.EXTRA_OPEN_ROUTE, "game_mode")
                    }
                    runCatching { context.startActivity(launch) }
                }
            }
            GameModeNotificationManager.ACTION_HIDE_GAME_NOTIF -> {
                GameModeRepository.update(context) { it.copy(showNotification = false) }
                GameModeNotificationManager.sync(context)
            }
        }
    }
}
