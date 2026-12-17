package com.owntek.ownnet.ui

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.owntek.ownnet.data.AppUsageEntry
import com.owntek.ownnet.data.AppUsageSort
import com.owntek.ownnet.data.StatsNetworkFilter
import com.owntek.ownnet.data.StatsPeriod
import com.owntek.ownnet.data.TimelineBucket
import com.owntek.ownnet.data.TimelineGranularity
import com.owntek.ownnet.data.UsageReport
import com.owntek.ownnet.data.UsageStatsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class StatsTab { OVERVIEW, TIMELINE, APPS }

class StatsViewModel(app: Application) : AndroidViewModel(app) {

    val isSupported: Boolean = UsageStatsRepository.isSupported()

    private val _hasPermission = MutableStateFlow(UsageStatsRepository.hasUsageAccess(app))
    val hasPermission: StateFlow<Boolean> = _hasPermission

    private val _period = MutableStateFlow(StatsPeriod.TODAY)
    val period: StateFlow<StatsPeriod> = _period

    private val initialTodayRange = UsageStatsRepository.computeRange(StatsPeriod.TODAY, 0L, 0L)
    private val _customStartMs = MutableStateFlow(initialTodayRange.first)
    val customStartMs: StateFlow<Long> = _customStartMs

    private val _customEndMs = MutableStateFlow(initialTodayRange.second)
    val customEndMs: StateFlow<Long> = _customEndMs

    private val _activeRange = MutableStateFlow(initialTodayRange)
    val activeRange: StateFlow<Pair<Long, Long>> = _activeRange

    private val _networkFilter = MutableStateFlow(StatsNetworkFilter.ALL)
    val networkFilter: StateFlow<StatsNetworkFilter> = _networkFilter

    private val _granularityOverride = MutableStateFlow<TimelineGranularity?>(null)
    val granularityOverride: StateFlow<TimelineGranularity?> = _granularityOverride

    private val _selectedTab = MutableStateFlow(StatsTab.OVERVIEW)
    val selectedTab: StateFlow<StatsTab> = _selectedTab

    private val _report = MutableStateFlow<UsageReport?>(null)
    val report: StateFlow<UsageReport?> = _report

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    // فلاتر تبويب التطبيقات
    private val _appSearch = MutableStateFlow("")
    val appSearch: StateFlow<String> = _appSearch

    private val _appSort = MutableStateFlow(AppUsageSort.TOTAL)
    val appSort: StateFlow<AppUsageSort> = _appSort

    private val _showSystemApps = MutableStateFlow(true)
    val showSystemApps: StateFlow<Boolean> = _showSystemApps

    // فلاتر تبويب السجل الزمني
    private val _hideEmptyTimeline = MutableStateFlow(false)
    val hideEmptyTimeline: StateFlow<Boolean> = _hideEmptyTimeline

    private val _timelineSortByUsage = MutableStateFlow(false)
    val timelineSortByUsage: StateFlow<Boolean> = _timelineSortByUsage

    // نافذة تفاصيل فترة زمنية (التطبيقات داخل ساعة/يوم محدد)
    private val _inspectedBucket = MutableStateFlow<TimelineBucket?>(null)
    val inspectedBucket: StateFlow<TimelineBucket?> = _inspectedBucket

    private val _inspectedBucketApps = MutableStateFlow<List<AppUsageEntry>>(emptyList())
    val inspectedBucketApps: StateFlow<List<AppUsageEntry>> = _inspectedBucketApps

    private val _isLoadingBucketApps = MutableStateFlow(false)
    val isLoadingBucketApps: StateFlow<Boolean> = _isLoadingBucketApps

    // نافذة تفاصيل تطبيق معيّن (التوزيع الزمني للتطبيق)
    private val _inspectedApp = MutableStateFlow<AppUsageEntry?>(null)
    val inspectedApp: StateFlow<AppUsageEntry?> = _inspectedApp

    private val _inspectedAppTimeline = MutableStateFlow<List<TimelineBucket>>(emptyList())
    val inspectedAppTimeline: StateFlow<List<TimelineBucket>> = _inspectedAppTimeline

    private val _isLoadingAppTimeline = MutableStateFlow(false)
    val isLoadingAppTimeline: StateFlow<Boolean> = _isLoadingAppTimeline

    val filteredApps: StateFlow<List<AppUsageEntry>> = combine(
        _report,
        _networkFilter,
        _appSearch,
        _appSort,
        _showSystemApps
    ) { rep, filter, query, sortMode, showSys ->
        val list = rep?.appUsages ?: return@combine emptyList()
        val q = query.trim().lowercase()
        val filtered = list.filter { entry ->
            val hasData = entry.totalFor(filter) > 0L
            val matchesSystem = showSys || !entry.isSystem
            val matchesSearch = q.isEmpty() ||
                entry.appName.lowercase().contains(q) ||
                entry.packageName.lowercase().contains(q)
            hasData && matchesSystem && matchesSearch
        }
        when (sortMode) {
            AppUsageSort.TOTAL -> filtered.sortedByDescending { it.totalFor(filter) }
            AppUsageSort.WIFI -> filtered.sortedByDescending { it.wifiTotal }
            AppUsageSort.MOBILE -> filtered.sortedByDescending { it.mobileTotal }
            AppUsageSort.DOWNLOAD -> filtered.sortedByDescending { it.rxFor(filter) }
            AppUsageSort.UPLOAD -> filtered.sortedByDescending { it.txFor(filter) }
            AppUsageSort.BACKGROUND -> filtered.sortedByDescending { it.bgFor(filter) }
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val filteredTimeline: StateFlow<List<TimelineBucket>> = combine(
        _report,
        _networkFilter,
        _hideEmptyTimeline,
        _timelineSortByUsage
    ) { rep, filter, hideEmpty, sortByUsage ->
        val list = rep?.timeline ?: return@combine emptyList()
        val base = if (hideEmpty) list.filter { it.totalFor(filter) > 0L } else list
        if (sortByUsage) {
            base.sortedByDescending { it.totalFor(filter) }
        } else {
            base.sortedByDescending { it.startMs }
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var reportJob: Job? = null
    private var bucketDetailJob: Job? = null
    private var appDetailJob: Job? = null

    init {
        if (_hasPermission.value) {
            refresh()
        }
    }

    fun recheckPermissionAndLoad() {
        val granted = UsageStatsRepository.hasUsageAccess(getApplication())
        val changed = granted != _hasPermission.value
        _hasPermission.value = granted
        if (granted && (changed || _report.value == null)) {
            refresh()
        } else if (!granted) {
            _report.value = null
        }
    }

    fun selectPeriod(newPeriod: StatsPeriod) {
        _period.value = newPeriod
        _granularityOverride.value = null
        if (newPeriod != StatsPeriod.CUSTOM) {
            val range = UsageStatsRepository.computeRange(newPeriod, _customStartMs.value, _customEndMs.value)
            _activeRange.value = range
            _customStartMs.value = range.first
            _customEndMs.value = range.second
            loadRange(range.first, range.second)
        }
    }

    fun setCustomRange(startMs: Long, endMs: Long) {
        val range = UsageStatsRepository.computeRange(StatsPeriod.CUSTOM, startMs, endMs)
        _period.value = StatsPeriod.CUSTOM
        _granularityOverride.value = null
        _customStartMs.value = range.first
        _customEndMs.value = range.second
        _activeRange.value = range
        loadRange(range.first, range.second)
    }

    fun shiftRange(direction: Int) {
        val (curStart, curEnd) = _activeRange.value
        val (newStart, newEnd) = UsageStatsRepository.shiftRange(_period.value, curStart, curEnd, direction)
        if (newStart == curStart && newEnd == curEnd) return
        _period.value = StatsPeriod.CUSTOM
        _granularityOverride.value = null
        _customStartMs.value = newStart
        _customEndMs.value = newEnd
        _activeRange.value = newStart to newEnd
        loadRange(newStart, newEnd)
    }

    fun setNetworkFilter(filter: StatsNetworkFilter) {
        _networkFilter.value = filter
    }

    fun setGranularityOverride(granularity: TimelineGranularity?) {
        if (_granularityOverride.value == granularity) return
        _granularityOverride.value = granularity
        val (s, e) = _activeRange.value
        loadRange(s, e)
    }

    fun setSelectedTab(tab: StatsTab) {
        _selectedTab.value = tab
    }

    fun setAppSearch(query: String) {
        _appSearch.value = query
    }

    fun setAppSort(sort: AppUsageSort) {
        _appSort.value = sort
    }

    fun setShowSystemApps(show: Boolean) {
        _showSystemApps.value = show
    }

    fun setHideEmptyTimeline(hide: Boolean) {
        _hideEmptyTimeline.value = hide
    }

    fun setTimelineSortByUsage(byUsage: Boolean) {
        _timelineSortByUsage.value = byUsage
    }

    fun refresh() {
        if (!_hasPermission.value) {
            recheckPermissionAndLoad()
            return
        }
        val range = if (_period.value == StatsPeriod.CUSTOM) {
            _activeRange.value
        } else {
            UsageStatsRepository.computeRange(_period.value, _customStartMs.value, _customEndMs.value)
        }
        _activeRange.value = range
        loadRange(range.first, range.second)
    }

    private fun loadRange(startMs: Long, endMs: Long) {
        if (!isSupported || !_hasPermission.value) return
        reportJob?.cancel()
        reportJob = viewModelScope.launch {
            _isLoading.value = true
            _errorMessage.value = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        UsageStatsRepository.querySystemReport(
                            context = getApplication(),
                            startMs = startMs,
                            endMs = endMs,
                            granularityOverride = _granularityOverride.value
                        )
                    } else {
                        null
                    }
                }
            }
            result.onSuccess { rep ->
                _report.value = rep
            }.onFailure { err ->
                _errorMessage.value = err.localizedMessage ?: "تعذر قراءة إحصائيات النظام"
            }
            _isLoading.value = false
        }
    }

    fun inspectBucket(bucket: TimelineBucket) {
        _inspectedBucket.value = bucket
        _inspectedBucketApps.value = emptyList()
        if (!isSupported || !_hasPermission.value) return
        bucketDetailJob?.cancel()
        bucketDetailJob = viewModelScope.launch {
            _isLoadingBucketApps.value = true
            val apps = withContext(Dispatchers.IO) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        UsageStatsRepository.queryAppsForWindow(
                            context = getApplication(),
                            startMs = bucket.startMs,
                            endMs = bucket.endMs
                        )
                    } else {
                        emptyList()
                    }
                }.getOrDefault(emptyList())
            }
            _inspectedBucketApps.value = apps
            _isLoadingBucketApps.value = false
        }
    }

    fun dismissBucketSheet() {
        bucketDetailJob?.cancel()
        _inspectedBucket.value = null
        _inspectedBucketApps.value = emptyList()
        _isLoadingBucketApps.value = false
    }

    fun inspectApp(app: AppUsageEntry) {
        _inspectedApp.value = app
        _inspectedAppTimeline.value = emptyList()
        val rep = _report.value ?: return
        if (!isSupported || !_hasPermission.value) return
        appDetailJob?.cancel()
        appDetailJob = viewModelScope.launch {
            _isLoadingAppTimeline.value = true
            val timeline = withContext(Dispatchers.IO) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        UsageStatsRepository.queryAppTimeline(
                            context = getApplication(),
                            uid = app.uid,
                            startMs = rep.startMs,
                            endMs = rep.endMs,
                            granularity = rep.granularity
                        )
                    } else {
                        emptyList()
                    }
                }.getOrDefault(emptyList())
            }
            _inspectedAppTimeline.value = timeline
            _isLoadingAppTimeline.value = false
        }
    }

    fun dismissAppSheet() {
        appDetailJob?.cancel()
        _inspectedApp.value = null
        _inspectedAppTimeline.value = emptyList()
        _isLoadingAppTimeline.value = false
    }
}
