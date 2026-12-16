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
import com.owntek.ownnet.data.ProfileEntity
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
 * فئة أساسية لاختصار بروفايل ديناميكي في لوحة الإشعارات:
 * يعرض اسم البروفايل، وعند الضغط عليه يشغّل خدمة VPN + يفعّل الحظر + يفعّل هذا البروفايل،
 * وعند الضغط عليه وهو نشط يوقف الخدمة والحظر.
 */
@RequiresApi(Build.VERSION_CODES.N)
abstract class BaseProfileTileService(private val slot: Int) : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null

    @Volatile private var lastProfile: ProfileEntity? = null
    @Volatile private var lastFirewallEnabled: Boolean = true

    override fun onTileAdded() {
        super.onTileAdded()
        applyCachedLabelImmediately()
        startObserving()
    }

    override fun onStartListening() {
        super.onStartListening()
        applyCachedLabelImmediately()
        startObserving()
    }

    /**
     * يطبّق اسم البروفايل المخزن فوراً وبشكل متزامن قبل انتهاء استعلام قاعدة البيانات
     * حتى لا يظهر الاسم المؤقت (بروفايل 1) عند تثبيت الاختصار.
     */
    private fun applyCachedLabelImmediately() {
        val tile = qsTile ?: return
        val cachedName = ProfileTileManager.getProfileNameForSlot(this, slot) ?: return
        tile.label = cachedName
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_vpn)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && tile.subtitle == null) {
            tile.subtitle = getString(R.string.tile_state_off)
        }
        tile.updateTile()
    }

    override fun onStopListening() {
        observeJob?.cancel()
        observeJob = null
        super.onStopListening()
    }

    private fun startObserving() {
        observeJob?.cancel()
        val db = AppDatabase.get(this)
        val settingsRepo = SettingsRepository(this)
        observeJob = scope.launch {
            combine(
                NetVpnService.isRunningFlow,
                settingsRepo.settings,
                db.profileDao().all()
            ) { vpnRunning, settings, profiles ->
                val assignedId = ProfileTileManager.getProfileIdForSlot(this@BaseProfileTileService, slot)
                val profile = assignedId?.let { id -> profiles.firstOrNull { it.id == id } }
                Triple(vpnRunning, settings.firewallEnabled, profile)
            }.collect { (vpnRunning, firewallEnabled, profile) ->
                lastProfile = profile
                lastFirewallEnabled = firewallEnabled
                updateTile(vpnRunning, firewallEnabled, profile)
            }
        }
    }

    override fun onClick() {
        super.onClick()
        val assignedId = lastProfile?.id ?: ProfileTileManager.getProfileIdForSlot(this, slot)
        if (assignedId == null) {
            updateTile(NetVpnService.isRunning, lastFirewallEnabled, null)
            return
        }

        val isThisTileActive =
            NetVpnService.isRunning && lastFirewallEnabled && (lastProfile?.isActive == true)

        if (isThisTileActive) {
            // إيقاف الخدمة وإلغاء تفعيل الحظر
            updateTile(vpnRunning = false, firewallEnabled = false, profile = lastProfile)
            val stopIntent = Intent(this, NetVpnService::class.java)
                .setAction(NetVpnService.ACTION_STOP)
                .putExtra(NetVpnService.EXTRA_DISABLE_FIREWALL, true)
            runCatching { startService(stopIntent) }
                .onFailure { stopService(Intent(this, NetVpnService::class.java)) }
        } else {
            val prepareIntent = runCatching { VpnService.prepare(this) }.getOrNull()
            if (prepareIntent == null) {
                // تشغيل VPN + تفعيل الحظر + تفعيل هذا البروفايل دفعة واحدة
                updateTile(vpnRunning = true, firewallEnabled = true, profile = lastProfile)
                val startIntent = Intent(this, NetVpnService::class.java)
                    .setAction(NetVpnService.ACTION_START)
                    .putExtra(NetVpnService.EXTRA_ACTIVATE_PROFILE_ID, assignedId)
                    .putExtra(NetVpnService.EXTRA_ENABLE_FIREWALL, true)
                runCatching { ContextCompat.startForegroundService(this, startIntent) }
                    .onFailure { updateTile(false, lastFirewallEnabled, lastProfile) }
            } else {
                // إذن VPN غير ممنوح بعد: نفتح التطبيق لطلبه وتشغيل البروفايل تلقائياً
                val activityIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_AUTO_START_VPN, true)
                    putExtra(MainActivity.EXTRA_AUTO_START_PROFILE_ID, assignedId)
                    putExtra(MainActivity.EXTRA_AUTO_ENABLE_FIREWALL, true)
                }
                startActivityAndCollapseCompat(activityIntent)
            }
        }
    }

    private fun startActivityAndCollapseCompat(intent: Intent) {
        val reqCode = 4100 + slot
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                reqCode,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile(vpnRunning: Boolean, firewallEnabled: Boolean, profile: ProfileEntity?) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_vpn)
        if (profile == null) {
            tile.state = Tile.STATE_UNAVAILABLE
            tile.label = getString(R.string.profile_tile_empty)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = null
            }
        } else {
            val active = vpnRunning && firewallEnabled && profile.isActive
            tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.label = profile.name
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = getString(if (active) R.string.tile_state_on else R.string.tile_state_off)
            }
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

@RequiresApi(Build.VERSION_CODES.N)
class ProfileTileSlot1Service : BaseProfileTileService(1)

@RequiresApi(Build.VERSION_CODES.N)
class ProfileTileSlot2Service : BaseProfileTileService(2)

@RequiresApi(Build.VERSION_CODES.N)
class ProfileTileSlot3Service : BaseProfileTileService(3)

@RequiresApi(Build.VERSION_CODES.N)
class ProfileTileSlot4Service : BaseProfileTileService(4)

@RequiresApi(Build.VERSION_CODES.N)
class ProfileTileSlot5Service : BaseProfileTileService(5)

@RequiresApi(Build.VERSION_CODES.N)
class ProfileTileSlot6Service : BaseProfileTileService(6)

@RequiresApi(Build.VERSION_CODES.N)
class ProfileTileSlot7Service : BaseProfileTileService(7)

@RequiresApi(Build.VERSION_CODES.N)
class ProfileTileSlot8Service : BaseProfileTileService(8)
