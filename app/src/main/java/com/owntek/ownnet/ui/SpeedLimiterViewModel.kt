package com.owntek.ownnet.ui

import android.app.Application
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.data.AppTypeFilter
import com.owntek.ownnet.data.BandwidthUnit
import com.owntek.ownnet.data.LimiterAppSort
import com.owntek.ownnet.data.SpeedLimitScope
import com.owntek.ownnet.data.SpeedLimiterRepository
import com.owntek.ownnet.data.SpeedLimiterSettings
import com.owntek.ownnet.vpn.NetVpnService
import com.owntek.ownnet.vpn.SpeedLimiterEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LimiterAppItem(
    val uid: Int,
    val packageName: String,
    val appName: String,
    val isSystem: Boolean,
    val isLimited: Boolean
)

class SpeedLimiterViewModel(app: Application) : AndroidViewModel(app) {

    val settings: StateFlow<SpeedLimiterSettings> = SpeedLimiterRepository.state(app)
    val vpnRunning: StateFlow<Boolean> = NetVpnService.isRunningFlow

    private val _installedApps: StateFlow<List<InstalledApp>> = InstalledAppsStore.apps
    private val _isLoadingApps = MutableStateFlow(InstalledAppsStore.apps.value.isEmpty())
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps

    private val _search = MutableStateFlow("")
    val search: StateFlow<String> = _search

    private val resolvedApps: StateFlow<List<LimiterAppItem>> =
        combine(_installedApps, settings) { installed, cfg ->
            val limitedSet = cfg.limitedPackages
            installed.map { item ->
                LimiterAppItem(
                    uid = item.uid,
                    packageName = item.packageName,
                    appName = item.appName,
                    isSystem = item.isSystem,
                    isLimited = item.packageName in limitedSet
                )
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val limitedCount: StateFlow<Int> =
        resolvedApps.map { list -> list.count { it.isLimited } }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val unlimitedCount: StateFlow<Int> =
        resolvedApps.map { list -> list.count { !it.isLimited } }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val visibleApps: StateFlow<List<LimiterAppItem>> =
        combine(resolvedApps, _search, settings) { all, query, cfg ->
            val q = query.trim().lowercase()
            val filtered = all.filter { item ->
                val matchesType = when (cfg.appTypeFilter) {
                    AppTypeFilter.ALL -> true
                    AppTypeFilter.USER -> !item.isSystem
                    AppTypeFilter.SYSTEM -> item.isSystem
                }
                val matchesQuery = q.isEmpty() ||
                    item.appName.lowercase().contains(q) ||
                    item.packageName.lowercase().contains(q)
                matchesType && matchesQuery
            }
            when (cfg.appSort) {
                LimiterAppSort.NAME_ASC -> filtered.sortedBy { it.appName.lowercase() }
                LimiterAppSort.NAME_DESC -> filtered.sortedByDescending { it.appName.lowercase() }
                LimiterAppSort.LIMITED_FIRST -> filtered.sortedWith(
                    compareByDescending<LimiterAppItem> { it.isLimited }.thenBy { it.appName.lowercase() }
                )
                LimiterAppSort.UNLIMITED_FIRST -> filtered.sortedWith(
                    compareBy<LimiterAppItem> { it.isLimited }.thenBy { it.appName.lowercase() }
                )
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            if (_installedApps.value.isEmpty()) _isLoadingApps.value = true
            InstalledAppsStore.ensureLoaded(getApplication())
            _isLoadingApps.value = false
            SpeedLimiterEngine.reloadFromRepository(getApplication())
        }
    }

    private var applyJob: Job? = null

    private fun updateAndApply(transform: (SpeedLimiterSettings) -> SpeedLimiterSettings) {
        val ctx = getApplication<Application>()
        SpeedLimiterRepository.update(ctx, transform)
        applyJob?.cancel()
        applyJob = viewModelScope.launch(Dispatchers.IO) {
            // نقرأ دائماً أحدث نسخة محفوظة حتى لا تطغى عملية قديمة على تعديل أحدث أثناء الكتابة السريعة
            SpeedLimiterEngine.applySettings(ctx, SpeedLimiterRepository.load(ctx))
        }
    }

    fun setEnabled(enabled: Boolean) = updateAndApply { it.copy(enabled = enabled) }

    fun setDownloadValue(raw: String) {
        val normalized = SpeedLimiterSettings.normalizeNumericInput(raw)
        updateAndApply { it.copy(downloadValue = normalized) }
    }

    fun setDownloadUnit(unit: BandwidthUnit) = updateAndApply { it.copy(downloadUnit = unit) }

    fun setUploadValue(raw: String) {
        val normalized = SpeedLimiterSettings.normalizeNumericInput(raw)
        updateAndApply { it.copy(uploadValue = normalized) }
    }

    fun setUploadUnit(unit: BandwidthUnit) = updateAndApply { it.copy(uploadUnit = unit) }

    fun applyQuickPreset(value: String, unit: BandwidthUnit) = updateAndApply {
        it.copy(
            downloadValue = value,
            downloadUnit = unit,
            uploadValue = value,
            uploadUnit = unit
        )
    }

    fun setScope(scope: SpeedLimitScope) = updateAndApply { it.copy(scope = scope) }

    fun setExemptDns(exempt: Boolean) = updateAndApply { it.copy(exemptDns = exempt) }

    fun setAppTypeFilter(filter: AppTypeFilter) = updateAndApply { it.copy(appTypeFilter = filter) }

    fun setAppSort(sort: LimiterAppSort) = updateAndApply { it.copy(appSort = sort) }

    fun setSearch(query: String) {
        _search.value = query
    }

    fun setAppLimited(packageName: String, limited: Boolean) = updateAndApply { cfg ->
        val nextSet = if (limited) cfg.limitedPackages + packageName else cfg.limitedPackages - packageName
        cfg.copy(limitedPackages = nextSet)
    }

    fun setAllVisibleLimited(limited: Boolean) = updateAndApply { cfg ->
        val visiblePkgs = visibleApps.value.map { it.packageName }.toSet()
        val nextSet = if (limited) cfg.limitedPackages + visiblePkgs else cfg.limitedPackages - visiblePkgs
        cfg.copy(limitedPackages = nextSet)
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
