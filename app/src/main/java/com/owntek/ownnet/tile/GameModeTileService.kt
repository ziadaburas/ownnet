package com.owntek.ownnet.tile

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.R
import com.owntek.ownnet.data.GameModeRepository
import com.owntek.ownnet.vpn.GameModeNotificationManager
import com.owntek.ownnet.vpn.NetVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * اختصار سريع في لوحة الإشعارات (Quick Settings Tile) لتشغيل وإيقاف «وضع الألعاب» بضغطة واحدة.
 */
@RequiresApi(Build.VERSION_CODES.N)
class GameModeTileService : TileService() {

    companion object {
        private const val REQ_CODE_GAME_VPN_PERM = 4010
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null

    override fun onTileAdded() {
        super.onTileAdded()
        val active = GameModeRepository.load(this).enabled && NetVpnService.isRunning
        updateTile(active)
    }

    override fun onStartListening() {
        super.onStartListening()
        val initial = GameModeRepository.load(this).enabled && NetVpnService.isRunning
        updateTile(initial)
        observeJob?.cancel()
        observeJob = scope.launch {
            combine(
                GameModeRepository.state(this@GameModeTileService),
                NetVpnService.isRunningFlow
            ) { cfg, vpnRunning ->
                cfg.enabled && vpnRunning
            }.collect { active ->
                updateTile(active)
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
        val handled = GameModeNotificationManager.toggleFromSystemUi(this)
        val activeNow = GameModeRepository.load(this).enabled && NetVpnService.isRunning
        updateTile(activeNow)
        if (!handled) {
            val activityIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_AUTO_START_VPN, true)
                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "game_mode")
            }
            startActivityAndCollapseCompat(activityIntent)
        }
    }

    private fun startActivityAndCollapseCompat(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                REQ_CODE_GAME_VPN_PERM,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile(active: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.game_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_game)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(if (active) R.string.tile_state_on else R.string.tile_state_off)
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
