package com.owntek.ownnet.tile

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.R
import com.owntek.ownnet.speed.SpeedNotificationService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * اختصار سريع في لوحة الإشعارات (Quick Settings Tile) لتشغيل وإيقاف عرض سرعة الإنترنت
 * مباشرة بضغطة واحدة مثل الواي فاي والبلوتوث.
 */
@RequiresApi(Build.VERSION_CODES.N)
class SpeedTileService : TileService() {

    companion object {
        private const val REQ_CODE_NOTIF_PERM = 4002
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null

    override fun onTileAdded() {
        super.onTileAdded()
        updateTile(SpeedNotificationService.isRunning)
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTile(SpeedNotificationService.isRunning)
        observeJob?.cancel()
        observeJob = scope.launch {
            SpeedNotificationService.isRunningFlow.collect { running ->
                updateTile(running)
            }
        }
    }

    override fun onStopListening() {
        observeJob?.cancel()
        observeJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (SpeedNotificationService.isRunning) {
            updateTile(false)
            val stopIntent = Intent(this, SpeedNotificationService::class.java)
                .setAction(SpeedNotificationService.ACTION_STOP)
            runCatching { startService(stopIntent) }
                .onFailure { stopService(Intent(this, SpeedNotificationService::class.java)) }
        } else {
            val needsNotifPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            if (needsNotifPerm) {
                // إذن الإشعارات غير ممنوح بعد على Android 13+: نفتح التطبيق لطلبه وتشغيل عرض السرعة تلقائياً
                val activityIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_AUTO_START_SPEED, true)
                }
                startActivityAndCollapseCompat(activityIntent)
            } else {
                updateTile(true)
                val startIntent = Intent(this, SpeedNotificationService::class.java)
                    .setAction(SpeedNotificationService.ACTION_START)
                runCatching { ContextCompat.startForegroundService(this, startIntent) }
                    .onFailure { updateTile(false) }
            }
        }
    }

    private fun startActivityAndCollapseCompat(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                REQ_CODE_NOTIF_PERM,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile(running: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.speed_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_speed)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(if (running) R.string.tile_state_on else R.string.tile_state_off)
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
