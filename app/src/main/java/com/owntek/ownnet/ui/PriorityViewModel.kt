package com.owntek.ownnet.ui

import android.app.Application
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.data.PriorityAppSort
import com.owntek.ownnet.data.PriorityRepository
import com.owntek.ownnet.data.PrioritySettings
import com.owntek.ownnet.vpn.NetVpnService
import com.owntek.ownnet.vpn.PriorityTrafficEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PriorityAppItem(
    val uid: Int,
    val packageName: String,
    val appName: String,
    val isSystem: Boolean,
    val priority: Int // 0..10 (الافتراضي 0)
)

class PriorityViewModel(app: Application) : AndroidViewModel(app) {

    val settings: StateFlow<PrioritySettings> = PriorityRepository.state(app)
    val vpnRunning: StateFlow<Boolean> = NetVpnService.isRunningFlow

    private val _installedApps: StateFlow<List<InstalledApp>> = InstalledAppsStore.apps
    private val _isLoadingApps = MutableStateFlow(InstalledAppsStore.apps.value.isEmpty())
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps

    private val _search = MutableStateFlow("")
    val search: StateFlow<String> = _search

    val visibleApps: StateFlow<List<PriorityAppItem>> =
        combine(_installedApps, settings, _search) { installed, cfg, query ->
            val q = query.trim().lowercase()
            val filtered = installed.mapNotNull { item ->
                if (!cfg.showSystemApps && item.isSystem) return@mapNotNull null
                if (q.isNotEmpty() &&
                    !item.appName.lowercase().contains(q) &&
                    !item.packageName.lowercase().contains(q)
                ) {
                    return@mapNotNull null
                }
                PriorityAppItem(
                    uid = item.uid,
                    packageName = item.packageName,
                    appName = item.appName,
                    isSystem = item.isSystem,
                    priority = cfg.priorityFor(item.packageName)
                )
            }
            when (cfg.sort) {
                PriorityAppSort.PRIORITY_DESC -> filtered.sortedWith(
                    compareByDescending<PriorityAppItem> { it.priority }.thenBy { it.appName.lowercase() }
                )
                PriorityAppSort.PRIORITY_ASC -> filtered.sortedWith(
                    compareBy<PriorityAppItem> { it.priority }.thenBy { it.appName.lowercase() }
                )
                PriorityAppSort.NAME_ASC -> filtered.sortedBy { it.appName.lowercase() }
                PriorityAppSort.NAME_DESC -> filtered.sortedByDescending { it.appName.lowercase() }
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            if (_installedApps.value.isEmpty()) _isLoadingApps.value = true
            InstalledAppsStore.ensureLoaded(getApplication())
            _isLoadingApps.value = false
            PriorityTrafficEngine.reloadFromRepository(getApplication())
        }
    }

    private var applyJob: Job? = null

    private fun updateAndApply(transform: (PrioritySettings) -> PrioritySettings) {
        val ctx = getApplication<Application>()
        PriorityRepository.update(ctx, transform)
        applyJob?.cancel()
        applyJob = viewModelScope.launch(Dispatchers.IO) {
            // نقرأ دائماً أحدث نسخة محفوظة حتى لا تطغى عملية قديمة على تعديل أحدث عند النقر السريع
            PriorityTrafficEngine.applySettings(ctx, PriorityRepository.load(ctx))
        }
    }

    fun setEnabled(enabled: Boolean) = updateAndApply { it.copy(enabled = enabled) }

    fun setShowSystemApps(show: Boolean) = updateAndApply { it.copy(showSystemApps = show) }

    fun setSort(sort: PriorityAppSort) = updateAndApply { it.copy(sort = sort) }

    fun setSearch(query: String) {
        _search.value = query
    }

    fun changePriority(packageName: String, delta: Int) = updateAndApply { cfg ->
        val current = cfg.priorityFor(packageName)
        val nextVal = (current + delta).coerceIn(PrioritySettings.MIN_PRIORITY, PrioritySettings.MAX_PRIORITY)
        if (nextVal == current) return@updateAndApply cfg
        val map = cfg.priorities.toMutableMap()
        if (nextVal == 0) map.remove(packageName) else map[packageName] = nextVal
        cfg.copy(priorities = map)
    }

    fun resetAllPriorities() = updateAndApply { cfg ->
        cfg.copy(priorities = emptyMap())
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
                }
            )
        }
    }
}
