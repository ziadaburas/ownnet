package com.owntek.ownnet

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.owntek.ownnet.data.GameModeRepository
import com.owntek.ownnet.data.SettingsRepository
import com.owntek.ownnet.speed.SpeedNotificationService
import com.owntek.ownnet.ui.InstalledAppsStore
import com.owntek.ownnet.ui.MainNav
import com.owntek.ownnet.ui.theme.OwnNetTheme
import com.owntek.ownnet.util.ArabicLocale
import com.owntek.ownnet.vpn.GameModeNotificationManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_AUTO_START_VPN = "com.owntek.ownnet.EXTRA_AUTO_START_VPN"
        const val EXTRA_AUTO_START_SPEED = "com.owntek.ownnet.EXTRA_AUTO_START_SPEED"
        const val EXTRA_AUTO_START_PROFILE_ID = "com.owntek.ownnet.EXTRA_AUTO_START_PROFILE_ID"
        const val EXTRA_AUTO_ENABLE_FIREWALL = "com.owntek.ownnet.EXTRA_AUTO_ENABLE_FIREWALL"
        const val EXTRA_OPEN_ROUTE = "com.owntek.ownnet.EXTRA_OPEN_ROUTE"
    }

    private val requestedRoute = MutableStateFlow<String?>(null)

    private var pendingStartVpn = false
    private var pendingProfileId: Long = -1L
    private var pendingEnableFirewall = false
    private var pendingStartSpeed = false

    private val vpnPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val shouldStart = pendingStartVpn && result.resultCode == RESULT_OK
        val profId = pendingProfileId
        val enableFw = pendingEnableFirewall
        pendingStartVpn = false
        pendingProfileId = -1L
        pendingEnableFirewall = false
        if (shouldStart) {
            startVpn(profId, enableFw)
        }
        GameModeNotificationManager.sync(this)
        requestNotificationPermissionIfNeeded()
    }
    private val notifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val shouldStart = pendingStartSpeed && granted
        pendingStartSpeed = false
        if (shouldStart) {
            startSpeedMonitor()
        }
        if (granted) {
            GameModeNotificationManager.sync(this)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ArabicLocale.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Locale.setDefault(ArabicLocale.locale)
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        handleLaunchIntent(intent)
        setContent {
            OwnNetTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MainNav(
                        requestedRoute = requestedRoute,
                        onRouteConsumed = { requestedRoute.value = null }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            InstalledAppsStore.refreshIfPackageCountChanged(application)
            val hasNotifPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (hasNotifPerm && !SpeedNotificationService.isRunning) {
                val showSpeed = runCatching { SettingsRepository(this@MainActivity).settings.first().showSpeedNotification }
                    .getOrDefault(false)
                if (showSpeed) {
                    startSpeedMonitor()
                }
            }
            if (hasNotifPerm && GameModeRepository.load(this@MainActivity).showNotification) {
                GameModeNotificationManager.sync(this@MainActivity)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(launchIntent: Intent?) {
        val autoStartVpn = launchIntent?.getBooleanExtra(EXTRA_AUTO_START_VPN, false) == true
        val autoStartSpeed = launchIntent?.getBooleanExtra(EXTRA_AUTO_START_SPEED, false) == true
        val autoProfileId = launchIntent?.getLongExtra(EXTRA_AUTO_START_PROFILE_ID, -1L) ?: -1L
        val autoEnableFirewall = launchIntent?.getBooleanExtra(EXTRA_AUTO_ENABLE_FIREWALL, false) == true
        val openRoute = launchIntent?.getStringExtra(EXTRA_OPEN_ROUTE)
        launchIntent?.removeExtra(EXTRA_AUTO_START_VPN)
        launchIntent?.removeExtra(EXTRA_AUTO_START_SPEED)
        launchIntent?.removeExtra(EXTRA_AUTO_START_PROFILE_ID)
        launchIntent?.removeExtra(EXTRA_AUTO_ENABLE_FIREWALL)
        launchIntent?.removeExtra(EXTRA_OPEN_ROUTE)

        if (!openRoute.isNullOrBlank()) {
            requestedRoute.value = openRoute
        }

        if (autoStartSpeed) {
            pendingStartSpeed = true
        }

        // طلب إذن VPN فقط إذا لم يكن ممنوحاً بالفعل (prepare يعيد null إذا كان ممنوحاً)
        val prepareIntent = runCatching { VpnService.prepare(this) }.getOrNull()
        if (prepareIntent != null) {
            if (autoStartVpn) {
                pendingStartVpn = true
                pendingProfileId = autoProfileId
                pendingEnableFirewall = autoEnableFirewall
            }
            vpnPermission.launch(prepareIntent)
        } else {
            if (autoStartVpn) startVpn(autoProfileId, autoEnableFirewall)
            requestNotificationPermissionIfNeeded()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (pendingStartSpeed) {
            pendingStartSpeed = false
            startSpeedMonitor()
        }
    }

    fun startVpn(profileId: Long = -1L, enableFirewall: Boolean = false) {
        val intent = Intent(this, com.owntek.ownnet.vpn.NetVpnService::class.java)
            .setAction(com.owntek.ownnet.vpn.NetVpnService.ACTION_START)
        if (profileId > 0L) {
            intent.putExtra(com.owntek.ownnet.vpn.NetVpnService.EXTRA_ACTIVATE_PROFILE_ID, profileId)
        }
        if (enableFirewall) {
            intent.putExtra(com.owntek.ownnet.vpn.NetVpnService.EXTRA_ENABLE_FIREWALL, true)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    fun stopVpn() {
        startService(
            Intent(this, com.owntek.ownnet.vpn.NetVpnService::class.java)
                .setAction(com.owntek.ownnet.vpn.NetVpnService.ACTION_STOP)
        )
    }

    fun startSpeedMonitor() {
        ContextCompat.startForegroundService(
            this,
            Intent(this, com.owntek.ownnet.speed.SpeedNotificationService::class.java)
                .setAction(com.owntek.ownnet.speed.SpeedNotificationService.ACTION_START)
        )
    }
}