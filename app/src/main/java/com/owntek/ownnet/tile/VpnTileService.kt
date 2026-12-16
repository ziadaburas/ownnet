package com.owntek.ownnet.tile

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.R
import com.owntek.ownnet.data.AppDatabase
import com.owntek.ownnet.data.SettingsRepository
import com.owntek.ownnet.vpn.NetVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * اختصار سريع في لوحة الإشعارات (Quick Settings Tile) لتشغيل وإيقاف خدمة VPN
 * مباشرة بضغطة واحدة مثل الواي فاي والبلوتوث.
 */
@RequiresApi(Build.VERSION_CODES.N)
class VpnTileService : TileService() {

    companion object {
        private const val REQ_CODE_VPN_PERM = 4001
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null

    override fun onTileAdded() {
        super.onTileAdded()
        updateTile(NetVpnService.isRunning)
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTile(NetVpnService.isRunning, null)
        observeJob?.cancel()
        val db = AppDatabase.get(this)
        val settingsRepo = SettingsRepository(this)
        observeJob = scope.launch {
            combine(
                NetVpnService.isRunningFlow,
                settingsRepo.settings,
                db.profileDao().all()
            ) { running, settings, profiles ->
                val activeName = if (settings.firewallEnabled) {
                    profiles.firstOrNull { it.isActive }?.name
                } else null
                running to activeName
            }.collect { (running, activeName) ->
                updateTile(running, activeName)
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
        if (NetVpnService.isRunning) {
            updateTile(false)
            val stopIntent = Intent(this, NetVpnService::class.java)
                .setAction(NetVpnService.ACTION_STOP)
            runCatching { startService(stopIntent) }
                .onFailure { stopService(Intent(this, NetVpnService::class.java)) }
        } else {
            val prepareIntent = runCatching { VpnService.prepare(this) }.getOrNull()
            if (prepareIntent == null) {
                updateTile(true)
                val startIntent = Intent(this, NetVpnService::class.java)
                    .setAction(NetVpnService.ACTION_START)
                runCatching { ContextCompat.startForegroundService(this, startIntent) }
                    .onFailure { updateTile(false) }
            } else {
                // إذن VPN غير ممنوح بعد: نفتح التطبيق لطلب الإذن وتشغيل الخدمة تلقائياً
                val activityIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_AUTO_START_VPN, true)
                }
                startActivityAndCollapseCompat(activityIntent)
            }
        }
    }

    private fun startActivityAndCollapseCompat(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                REQ_CODE_VPN_PERM,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile(running: Boolean, activeProfileName: String? = null) {
        val tile = qsTile ?: return
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.vpn_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_vpn)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !running -> getString(R.string.tile_state_off)
                !activeProfileName.isNullOrBlank() -> activeProfileName
                else -> getString(R.string.tile_state_on)
            }
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
