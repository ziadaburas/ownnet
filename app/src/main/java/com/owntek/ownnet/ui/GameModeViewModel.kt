package com.owntek.ownnet.ui

import android.app.Application
import android.content.Intent
import android.net.VpnService
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.data.GameIsolationMode
import com.owntek.ownnet.data.GameListFilter
import com.owntek.ownnet.data.GameModeRepository
import com.owntek.ownnet.data.GameModeSettings
import com.owntek.ownnet.tile.TileUpdater
import com.owntek.ownnet.vpn.GameModeEngine
import com.owntek.ownnet.vpn.GameModeNotificationManager
import com.owntek.ownnet.vpn.GameNetworkMonitor
import com.owntek.ownnet.vpn.NetVpnService
import com.owntek.ownnet.vpn.NetworkQualitySnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class GameAppItem(
    val uid: Int,
    val packageName: String,
    val appName: String,
    val isSystem: Boolean,
    val isDetectedGame: Boolean,
    val isSelected: Boolean
)

class GameModeViewModel(app: Application) : AndroidViewModel(app) {

    val settings: StateFlow<GameModeSettings> = GameModeRepository.state(app)
    val vpnRunning: StateFlow<Boolean> = NetVpnService.isRunningFlow

    private val networkMonitor = GameNetworkMonitor()
    val networkQuality: StateFlow<NetworkQualitySnapshot> = networkMonitor.snapshot

    private val _installedApps: StateFlow<List<InstalledApp>> = InstalledAppsStore.apps
    private val _detectedGames = MutableStateFlow<Set<String>>(emptySet())
    private val _isLoadingApps = MutableStateFlow(InstalledAppsStore.apps.value.isEmpty())
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps

    private val _search = MutableStateFlow("")
    val search: StateFlow<String> = _search

    private var applyJob: Job? = null
    private var tunnelReloadJob: Job? = null

    val visibleApps: StateFlow<List<GameAppItem>> =
        combine(_installedApps, _detectedGames, settings, _search) { installed, detected, cfg, query ->
            val ownPkg = getApplication<Application>().packageName
            val q = query.trim().lowercase()
            val selectedSet = cfg.selectedGames

            val mapped = installed.mapNotNull { item ->
                if (item.packageName == ownPkg) return@mapNotNull null
                val isGame = item.packageName in detected ||
                    item.packageName in GameModeSettings.DEFAULT_KNOWN_GAMES
                val isSelected = item.packageName in selectedSet
                // عند البحث نسمح بالوصول لأي تطبيق مستخدم أو لعبة حتى لو كان الفلتر على الألعاب فقط
                val passesFilter = if (q.isNotEmpty()) {
                    !item.isSystem || isGame || isSelected
                } else {
                    when (cfg.listFilter) {
                        GameListFilter.GAMES_AND_SELECTED -> {
                            val hasAnyGamesOrSelected = detected.isNotEmpty() || selectedSet.isNotEmpty()
                            if (hasAnyGamesOrSelected) (isGame || isSelected) else !item.isSystem
                        }
                        GameListFilter.SELECTED_ONLY -> isSelected
                        GameListFilter.ALL_APPS -> !item.isSystem || isGame || isSelected
                    }
                }
                if (!passesFilter) return@mapNotNull null

                if (q.isNotEmpty() &&
                    !item.appName.lowercase().contains(q) &&
                    !item.packageName.lowercase().contains(q)
                ) {
                    return@mapNotNull null
                }

                GameAppItem(
                    uid = item.uid,
                    packageName = item.packageName,
                    appName = item.appName,
                    isSystem = item.isSystem,
                    isDetectedGame = isGame,
                    isSelected = isSelected
                )
            }

            mapped.sortedWith(
                compareByDescending<GameAppItem> { it.isSelected }
                    .thenByDescending { it.isDetectedGame }
                    .thenBy { it.appName.lowercase() }
            )
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            if (_installedApps.value.isEmpty()) _isLoadingApps.value = true
            InstalledAppsStore.ensureLoaded(ctx)
            _detectedGames.value = GameModeRepository.detectInstalledGames(ctx)
            _isLoadingApps.value = false
            val cfg = GameModeRepository.load(ctx)
            GameModeEngine.applySettings(ctx, cfg)
            GameModeNotificationManager.sync(ctx)
        }
    }

    private fun updateSettings(
        reloadTunnel: Boolean = false,
        reloadRulesOnly: Boolean = false,
        debounceTunnel: Boolean = false,
        transform: (GameModeSettings) -> GameModeSettings
    ): GameModeSettings {
        val ctx = getApplication<Application>()
        val next = GameModeRepository.update(ctx, transform)
        applyJob?.cancel()
        applyJob = viewModelScope.launch(Dispatchers.IO) {
            val latest = GameModeRepository.load(ctx)
            GameModeEngine.applySettings(ctx, latest)
            GameModeNotificationManager.sync(ctx)
            TileUpdater.requestGameTileUpdate(ctx)
            if (reloadRulesOnly && NetVpnService.isRunning) {
                NetVpnService.reloadRules()
            }
        }
        if (reloadTunnel && NetVpnService.isRunning) {
            tunnelReloadJob?.cancel()
            if (debounceTunnel) {
                tunnelReloadJob = viewModelScope.launch {
                    delay(400L)
                    if (NetVpnService.isRunning) {
                        NetVpnService.reloadTunnelConfig()
                    }
                }
            } else {
                NetVpnService.reloadTunnelConfig()
            }
        }
        return next
    }

    fun setGameModeEnabled(enabled: Boolean) {
        updateSettings(reloadTunnel = NetVpnService.isRunning) {
            it.copy(enabled = enabled)
        }
        if (enabled && !NetVpnService.isRunning) {
            startVpn()
        }
    }

    fun setShowNotification(show: Boolean) {
        updateSettings { it.copy(showNotification = show) }
    }

    fun syncNotificationNow() {
        GameModeNotificationManager.sync(getApplication())
    }

    fun setIsolationMode(mode: GameIsolationMode) {
        val needsTunnelRebuild = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && settings.value.enabled
        updateSettings(
            reloadTunnel = needsTunnelRebuild,
            reloadRulesOnly = !needsTunnelRebuild && settings.value.enabled
        ) {
            it.copy(isolationMode = mode)
        }
    }

    fun setLowLatencyWifi(enable: Boolean) {
        updateSettings { it.copy(lowLatencyWifi = enable) }
    }

    fun setBlockBackgroundQuic(block: Boolean) {
        updateSettings(reloadRulesOnly = settings.value.enabled) {
            it.copy(blockBackgroundQuic = block)
        }
    }

    fun setAutoDetectForegroundGame(enable: Boolean) {
        updateSettings(reloadRulesOnly = true) {
            it.copy(autoDetectForegroundGame = enable)
        }
    }

    fun setListFilter(filter: GameListFilter) {
        GameModeRepository.update(getApplication()) { it.copy(listFilter = filter) }
    }

    fun setProbeHost(host: String) {
        GameModeRepository.update(getApplication()) { it.copy(probeHost = host) }
        networkMonitor.setTargetHost(host, viewModelScope)
    }

    fun setSearch(query: String) {
        _search.value = query
    }

    fun toggleGameSelection(packageName: String) {
        val isActive = settings.value.enabled
        updateSettings(
            reloadTunnel = isActive,
            debounceTunnel = true
        ) { cfg ->
            val nextSet = if (packageName in cfg.selectedGames) {
                cfg.selectedGames - packageName
            } else {
                cfg.selectedGames + packageName
            }
            cfg.copy(selectedGames = nextSet)
        }
    }

    fun rescanInstalledGames() {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            InstalledAppsStore.ensureLoaded(ctx, force = true)
            val found = GameModeRepository.detectInstalledGames(ctx)
            _detectedGames.value = found
            if (found.isNotEmpty()) {
                val isActive = settings.value.enabled
                updateSettings(reloadTunnel = isActive, debounceTunnel = true) { cfg ->
                    cfg.copy(selectedGames = cfg.selectedGames + found)
                }
            }
        }
    }

    fun startQualityMonitor() {
        val host = settings.value.probeHost
        networkMonitor.setTargetHost(host, viewModelScope)
    }

    fun restartQualityMonitor() {
        networkMonitor.resetAndStart(viewModelScope)
    }

    fun stopQualityMonitor() {
        networkMonitor.stop()
    }

    fun startVpn() {
        val ctx = getApplication<Application>()
        val prepareIntent = runCatching { VpnService.prepare(ctx) }.getOrNull()
        if (prepareIntent == null) {
            ContextCompat.startForegroundService(
                ctx,
                Intent(ctx, NetVpnService::class.java).setAction(NetVpnService.ACTION_START)
            )
        } else {
            ctx.startActivity(
                Intent(ctx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_AUTO_START_VPN, true)
                    putExtra(MainActivity.EXTRA_OPEN_ROUTE, "game_mode")
                }
            )
        }
    }

    override fun onCleared() {
        networkMonitor.stop()
        super.onCleared()
    }
}
