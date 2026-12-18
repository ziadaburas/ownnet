package com.owntek.ownnet.ui

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.net.VpnService
import android.os.Process
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.data.AppDatabase
import com.owntek.ownnet.data.AppRuleEntity
import com.owntek.ownnet.data.AppSort
import com.owntek.ownnet.data.AppTypeFilter
import com.owntek.ownnet.data.ConnectionProfile
import com.owntek.ownnet.data.ConnectionProfileRepository
import com.owntek.ownnet.data.ProfileDao
import com.owntek.ownnet.data.ProfileEntity
import com.owntek.ownnet.data.Settings
import com.owntek.ownnet.data.SettingsRepository
import com.owntek.ownnet.data.SpeedSource
import com.owntek.ownnet.speed.SpeedNotificationService
import com.owntek.ownnet.tile.ProfileTileManager
import com.owntek.ownnet.tile.TileUpdater
import com.owntek.ownnet.vpn.LiveConnection
import com.owntek.ownnet.vpn.NetVpnService
import com.owntek.ownnet.vpn.TrafficHub
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ================= ViewModel الإعدادات =================

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = SettingsRepository(app)
    private val db = AppDatabase.get(app)
    val settings: StateFlow<Settings> =
        repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val profiles: StateFlow<List<ProfileEntity>> =
        db.profileDao().all().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch {
            val s = repo.settings.first()
            if (s.showSpeedNotification && !SpeedNotificationService.isRunning) {
                startSpeedService()
            }
        }
    }

    fun setShow(v: Boolean) = viewModelScope.launch {
        repo.setShowSpeed(v)
        if (v) startSpeedService() else stopSpeedService()
    }
    fun setShowOnlyWhenConnected(v: Boolean) = viewModelScope.launch {
        repo.setShowOnlyWhenConnected(v)
    }
    fun setInterval(v: Int) = viewModelScope.launch { repo.setInterval(v) }
    fun setUnit(u: com.owntek.ownnet.data.SpeedUnit) = viewModelScope.launch { repo.setUnit(u) }
    fun setMode(m: com.owntek.ownnet.data.SpeedMode) = viewModelScope.launch { repo.setMode(m) }
    fun setSplitStatusBarSpeed(v: Boolean) = viewModelScope.launch { repo.setSplitStatusBarSpeed(v) }

    fun toggleSpeedSource(source: SpeedSource) = viewModelScope.launch {
        val current = settings.value.speedSources.toMutableSet()
        if (source in current) current.remove(source) else current.add(source)
        repo.setSpeedSources(current)
    }

    fun toggleAllSpeedSources() = viewModelScope.launch {
        val all = SpeedSource.entries.toSet()
        val next = if (settings.value.speedSources.containsAll(all)) emptySet() else all
        repo.setSpeedSources(next)
    }

    val liveDownSpeed: StateFlow<Long> = SpeedNotificationService.downSpeed
    val liveUpSpeed: StateFlow<Long> = SpeedNotificationService.upSpeed
    val speedRunning: StateFlow<Boolean> = SpeedNotificationService.isRunningFlow
    val speedNotificationVisible: StateFlow<Boolean> = SpeedNotificationService.isNotificationVisibleFlow
    val sessionDownBytes: StateFlow<Long> = SpeedNotificationService.sessionDownBytes
    val sessionUpBytes: StateFlow<Long> = SpeedNotificationService.sessionUpBytes

    fun startSpeedService() {
        val ctx = getApplication<Application>()
        ContextCompat.startForegroundService(
            ctx,
            Intent(ctx, SpeedNotificationService::class.java)
                .setAction(SpeedNotificationService.ACTION_START)
        )
    }
    fun stopSpeedService() {
        val ctx = getApplication<Application>()
        val stopIntent = Intent(ctx, SpeedNotificationService::class.java)
            .setAction(SpeedNotificationService.ACTION_STOP)
        runCatching { ctx.startService(stopIntent) }
            .onFailure { ctx.stopService(Intent(ctx, SpeedNotificationService::class.java)) }
    }

    val vpnRunning: StateFlow<Boolean> = NetVpnService.isRunningFlow
    fun toggleVpn(on: Boolean) {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, NetVpnService::class.java)
            .setAction(if (on) NetVpnService.ACTION_START else NetVpnService.ACTION_STOP)
        if (on) {
            ContextCompat.startForegroundService(ctx, intent)
        } else {
            ctx.startService(intent)
        }
    }

    val totalDown = TrafficHub.totalDown
    val totalUp = TrafficHub.totalUp
}

// ================= ViewModel التطبيقات والبروفايلات =================

data class AppInfo(
    val uid: Int,
    val packageName: String,
    val appName: String,
    val isSystem: Boolean,
    val allowed: Boolean
)

data class InstalledApp(
    val uid: Int,
    val packageName: String,
    val appName: String,
    val isSystem: Boolean
)

/** تخزين مشترك لقائمة التطبيقات المثبتة حتى لا يُعاد فحصها في شاشة التطبيقات وشاشة الاتصالات */
object InstalledAppsStore {
    private val _apps = MutableStateFlow<List<InstalledApp>>(emptyList())
    val apps: StateFlow<List<InstalledApp>> = _apps

    @Volatile private var loaded = false
    @Volatile private var lastPkgCount = -1

    suspend fun ensureLoaded(app: Application, force: Boolean = false) {
        if (loaded && !force && _apps.value.isNotEmpty()) return
        withContext(Dispatchers.IO) {
            if (loaded && !force && _apps.value.isNotEmpty()) return@withContext
            val pm = app.packageManager
            val raw = pm.getInstalledPackages(0)
            lastPkgCount = raw.size
            val list = raw.mapNotNull { pi ->
                val appInfo = pi.applicationInfo ?: return@mapNotNull null
                InstalledApp(
                    uid = appInfo.uid,
                    packageName = pi.packageName,
                    appName = pm.getApplicationLabel(appInfo).toString(),
                    isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                )
            }.sortedBy { it.appName.lowercase() }
            _apps.value = list
            loaded = true
        }
    }

    /** يعيد تحميل القائمة بهدوء في الخلفية فقط إذا تغيّر عدد الحزم المثبتة (تثبيت أو حذف تطبيق جديد). */
    suspend fun refreshIfPackageCountChanged(app: Application) {
        if (!loaded) return
        withContext(Dispatchers.IO) {
            val currentCount = runCatching { app.packageManager.getInstalledPackages(0).size }.getOrDefault(-1)
            if (currentCount > 0 && currentCount != lastPkgCount) {
                ensureLoaded(app, force = true)
            }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppsViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDatabase.get(app)
    private val settingsRepo = SettingsRepository(app)

    val profiles: StateFlow<List<ProfileEntity>> =
        db.profileDao().all()
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** البروفايل النشط حالياً (null فقط عند عدم وجود أي بروفايلات بعد). */
    val activeProfile: StateFlow<ProfileEntity?> =
        profiles.map { list -> list.firstOrNull { it.isActive } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val settingsState: StateFlow<Settings> =
        settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())

    val firewallEnabled: StateFlow<Boolean> =
        settingsState.map { it.firewallEnabled }
            .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    val typeFilter: StateFlow<AppTypeFilter> =
        settingsState.map { it.appTypeFilter }
            .stateIn(viewModelScope, SharingStarted.Eagerly, AppTypeFilter.ALL)

    val sort: StateFlow<AppSort> =
        settingsState.map { it.appSort }
            .stateIn(viewModelScope, SharingStarted.Eagerly, AppSort.NAME)

    val vpnRunning: StateFlow<Boolean> = NetVpnService.isRunningFlow

    private val _installedApps: StateFlow<List<InstalledApp>> = InstalledAppsStore.apps
    private val _isLoading = MutableStateFlow(InstalledAppsStore.apps.value.isEmpty())
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _search = MutableStateFlow("")
    val search: StateFlow<String> = _search

    private val activeRuleMap: StateFlow<Map<Int, Boolean>> =
        activeProfile.flatMapLatest { prof ->
            if (prof == null) flowOf(emptyMap())
            else db.appRuleDao().rulesFor(prof.id).map { rules ->
                rules.associateBy({ it.uid }, { it.allowed })
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val resolvedApps: StateFlow<List<AppInfo>> =
        combine(_installedApps, activeProfile, activeRuleMap) { installed, active, ruleMap ->
            installed.map { item ->
                AppInfo(
                    uid = item.uid,
                    packageName = item.packageName,
                    appName = item.appName,
                    isSystem = item.isSystem,
                    allowed = if (active == null) true else (ruleMap[item.uid] ?: false)
                )
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allowedCount: StateFlow<Int> =
        resolvedApps.map { list -> list.count { it.allowed } }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val blockedCount: StateFlow<Int> =
        resolvedApps.map { list -> list.count { !it.allowed } }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val apps: StateFlow<List<AppInfo>> =
        combine(resolvedApps, _search, typeFilter, sort) { all, query, filter, sortMode ->
            val q = query.trim().lowercase()
            val filtered = all.filter { appInfo ->
                val matchesType = when (filter) {
                    AppTypeFilter.ALL -> true
                    AppTypeFilter.USER -> !appInfo.isSystem
                    AppTypeFilter.SYSTEM -> appInfo.isSystem
                }
                val matchesQuery = q.isEmpty() ||
                    appInfo.appName.lowercase().contains(q) ||
                    appInfo.packageName.lowercase().contains(q)
                matchesType && matchesQuery
            }
            when (sortMode) {
                AppSort.NAME -> filtered.sortedBy { it.appName.lowercase() }
                AppSort.ALLOWED_FIRST -> filtered.sortedWith(
                    compareByDescending<AppInfo> { it.allowed }.thenBy { it.appName.lowercase() }
                )
                AppSort.BLOCKED_FIRST -> filtered.sortedWith(
                    compareBy<AppInfo> { it.allowed }.thenBy { it.appName.lowercase() }
                )
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        refreshInstalledApps()
        viewModelScope.launch(Dispatchers.IO) {
            db.profileDao().all().collect { list ->
                if (list.isNotEmpty() && list.none { it.isActive }) {
                    db.profileDao().setActive(list.first().id, true)
                    NetVpnService.reloadRules()
                }
                ProfileTileManager.sync(getApplication(), list)
            }
        }
    }

    fun refreshInstalledApps(force: Boolean = false) = viewModelScope.launch(Dispatchers.IO) {
        if (_installedApps.value.isEmpty()) {
            _isLoading.value = true
        }
        InstalledAppsStore.ensureLoaded(getApplication(), force = force)
        _isLoading.value = false
    }

    fun setSearch(q: String) { _search.value = q }
    fun setTypeFilter(f: AppTypeFilter) = viewModelScope.launch(Dispatchers.IO) {
        settingsRepo.setAppTypeFilter(f)
    }
    fun setSort(s: AppSort) = viewModelScope.launch(Dispatchers.IO) {
        settingsRepo.setAppSort(s)
    }

    fun setFirewallEnabled(enabled: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        settingsRepo.setFirewallEnabled(enabled)
        NetVpnService.reloadRules()
        TileUpdater.requestAllVpnTilesUpdate(getApplication())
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

    fun createProfile(name: String, onCreated: ((ProfileEntity, List<ProfileEntity>) -> Unit)? = null) =
        viewModelScope.launch(Dispatchers.IO) {
            val trimmed = name.trim()
            if (trimmed.isEmpty()) return@launch
            db.profileDao().deactivateAll()
            val newId = db.profileDao().insert(ProfileEntity(name = trimmed, isActive = true))
            val allProfiles = db.profileDao().allNow()
            ProfileTileManager.sync(getApplication(), allProfiles)
            NetVpnService.reloadRules()
            val created = allProfiles.firstOrNull { it.id == newId }
            if (created != null && onCreated != null) {
                delay(300L)
                withContext(Dispatchers.Main) {
                    onCreated(created, allProfiles)
                }
            }
        }

    fun renameProfile(id: Long, newName: String) = viewModelScope.launch(Dispatchers.IO) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@launch
        db.profileDao().rename(id, trimmed)
        val allProfiles = db.profileDao().allNow()
        ProfileTileManager.sync(getApplication(), allProfiles)
    }

    fun activateProfile(id: Long) = viewModelScope.launch(Dispatchers.IO) {
        db.profileDao().deactivateAll()
        db.profileDao().setActive(id, true)
        NetVpnService.reloadRules()
        TileUpdater.requestAllVpnTilesUpdate(getApplication())
    }

    fun deleteProfile(p: ProfileEntity) = viewModelScope.launch(Dispatchers.IO) {
        db.appRuleDao().deleteFor(p.id)
        db.profileDao().delete(p)
        val remaining = db.profileDao().allNow()
        if (remaining.isNotEmpty() && remaining.none { it.isActive }) {
            db.profileDao().setActive(remaining.first().id, true)
        }
        ProfileTileManager.sync(getApplication(), remaining)
        NetVpnService.reloadRules()
    }

    /** تعيين قاعدة: السماح/الحظر لتطبيق في البروفايل النشط */
    fun setAllowed(info: AppInfo, allowed: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        val profId = activeProfile.value?.id ?: return@launch
        db.appRuleDao().upsertAll(
            listOf(AppRuleEntity(profId, info.uid, info.packageName, allowed))
        )
        NetVpnService.reloadRules()
    }

    /** حظر الكل أو فك حظر الكل (يطبق على القائمة المعروضة حالياً). */
    fun setAllVisibleAllowed(allowed: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        val profId = activeProfile.value?.id ?: return@launch
        val isUnfiltered = typeFilter.value == AppTypeFilter.ALL && _search.value.isBlank()
        if (!allowed && isUnfiltered) {
            db.appRuleDao().deleteFor(profId)
        } else {
            val rules = apps.value
                .distinctBy { it.uid }
                .map { AppRuleEntity(profId, it.uid, it.packageName, allowed) }
            if (rules.isNotEmpty()) {
                db.appRuleDao().upsertAll(rules)
            }
        }
        NetVpnService.reloadRules()
    }
}

// ================= ViewModel الاتصالات الحية =================

enum class ConnSort { TIME_DESC, APP_NAME, SIZE }

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionsViewModel(app: Application) : AndroidViewModel(app) {

    private val db = AppDatabase.get(app)
    private val settingsRepo = SettingsRepository(app)
    private val profileRepo = ConnectionProfileRepository(app)

    val live = TrafficHub.live
    val totalDown = TrafficHub.totalDown
    val totalUp = TrafficHub.totalUp
    val vpnRunning: StateFlow<Boolean> = NetVpnService.isRunningFlow

    fun toggleVpn(on: Boolean) {
        val ctx = getApplication<Application>()
        if (on) {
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
        } else {
            ctx.startService(
                Intent(ctx, NetVpnService::class.java).setAction(NetVpnService.ACTION_STOP)
            )
        }
    }

    val installedApps: StateFlow<List<InstalledApp>> = InstalledAppsStore.apps

    private val _profiles = MutableStateFlow(profileRepo.loadProfiles())
    val profiles: StateFlow<List<ConnectionProfile>> = _profiles

    private val _selectedProfileId = MutableStateFlow(
        profileRepo.loadSelectedProfileId()?.takeIf { id -> _profiles.value.any { it.id == id } }
    )
    val selectedProfile: StateFlow<ConnectionProfile?> =
        combine(_profiles, _selectedProfileId) { list, id ->
            if (id == null) null else list.firstOrNull { it.id == id }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _selectedStates = MutableStateFlow(profileRepo.loadSelectedStates())
    val selectedStates: StateFlow<Set<String>> = _selectedStates

    private val _sort = MutableStateFlow(
        runCatching { ConnSort.valueOf(profileRepo.loadSort()) }.getOrDefault(ConnSort.TIME_DESC)
    )
    val sort: StateFlow<ConnSort> = _sort

    /**
     * عند تفعيل الحظر مع وجود بروفايل حظر نشط، يعيد مجموعة الـ UIDs المسموحة فقط؛
     * وعند إيقاف الحظر يعيد null (عدم الاستبعاد بناءً على قائمة الحظر).
     */
    private val firewallAllowedUids: StateFlow<Set<Int>?> =
        combine(
            settingsRepo.settings.map { it.firewallEnabled },
            db.profileDao().all().map { list -> list.firstOrNull { it.isActive } }
        ) { fwEnabled, activeFwProfile ->
            if (fwEnabled && activeFwProfile != null) activeFwProfile.id else null
        }.flatMapLatest { fwProfileId ->
            if (fwProfileId == null) flowOf(null)
            else db.appRuleDao().rulesFor(fwProfileId).map { rules ->
                rules.filter { it.allowed }.map { it.uid }.toSet()
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** القائمة المعروضة بعد استبعاد التطبيقات المحظورة (عند تفعيل الحظر) والفلترة بالبروفايل والحالات والترتيب */
    val display: StateFlow<List<com.owntek.ownnet.vpn.LiveConnection>> =
        combine(
            live,
            selectedProfile,
            _selectedStates,
            _sort,
            firewallAllowedUids
        ) { liveMap, prof, states, sortMode, allowedUids ->
            var list = liveMap.values.toList()
            if (allowedUids != null) {
                list = list.filter { c ->
                    c.error != "BLOCKED_BY_FIREWALL" && (
                        c.uid <= 0 ||
                            (c.port == 53 && c.uid < Process.FIRST_APPLICATION_UID) ||
                            c.uid in allowedUids
                        )
                }
            }
            if (prof != null) {
                list = list.filter { it.packageName in prof.packageNames }
            }
            list = list.filter { it.state in states }
            when (sortMode) {
                ConnSort.TIME_DESC -> list.sortedByDescending { it.startedAt }
                ConnSort.APP_NAME -> list.sortedBy { it.appName.lowercase() }
                ConnSort.SIZE -> list.sortedByDescending { it.bytesUp + it.bytesDown }
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            InstalledAppsStore.ensureLoaded(getApplication())
        }
    }

    fun selectProfile(id: Long?) {
        _selectedProfileId.value = id
        profileRepo.saveSelectedProfileId(id)
    }

    fun createProfile(name: String, packageNames: Set<String>) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val newId = (System.currentTimeMillis()).coerceAtLeast((_profiles.value.maxOfOrNull { it.id } ?: 0L) + 1L)
        val newProfile = ConnectionProfile(id = newId, name = trimmed, packageNames = packageNames)
        val updated = _profiles.value + newProfile
        _profiles.value = updated
        profileRepo.saveProfiles(updated)
        selectProfile(newId)
    }

    fun updateProfile(id: Long, name: String, packageNames: Set<String>) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val updated = _profiles.value.map { p ->
            if (p.id == id) p.copy(name = trimmed, packageNames = packageNames) else p
        }
        _profiles.value = updated
        profileRepo.saveProfiles(updated)
    }

    fun deleteProfile(id: Long) {
        val updated = _profiles.value.filterNot { it.id == id }
        _profiles.value = updated
        profileRepo.saveProfiles(updated)
        if (_selectedProfileId.value == id) {
            selectProfile(null)
        }
    }

    fun toggleState(state: String) {
        val current = _selectedStates.value.toMutableSet()
        if (state in current) current.remove(state) else current.add(state)
        _selectedStates.value = current
        profileRepo.saveSelectedStates(current)
    }

    fun toggleAllStates() {
        val next = if (_selectedStates.value.containsAll(ConnectionProfileRepository.ALL_STATES)) {
            emptySet()
        } else {
            ConnectionProfileRepository.ALL_STATES
        }
        _selectedStates.value = next
        profileRepo.saveSelectedStates(next)
    }

    fun setSort(s: ConnSort) {
        _sort.value = s
        profileRepo.saveSort(s.name)
    }

    fun clearHistory() = viewModelScope.launch(Dispatchers.IO) {
        AppDatabase.get(getApplication()).connectionDao().clear()
    }

    /** يحذف جميع الاتصالات المعروضة على الشاشة الرئيسية فوراً مع مسح السجل. */
    fun clearScreenConnections() {
        TrafficHub.clearConnections()
        clearHistory()
    }

    /** يصدّر قائمة الاتصالات المحددة إلى ملف JSON منسّق على المسار الذي اختاره المستخدم. */
    fun exportConnectionsToUri(
        uri: Uri,
        connections: List<LiveConnection>,
        onResult: (Result<Int>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val jsonText = buildConnectionsJson(connections)
                val ctx = getApplication<Application>()
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(jsonText.toByteArray(Charsets.UTF_8))
                    out.flush()
                } ?: error("تعذر فتح الملف للكتابة")
                connections.size
            }
            withContext(Dispatchers.Main) {
                onResult(result)
            }
        }
    }

    private fun buildConnectionsJson(connections: List<LiveConnection>): String {
        val now = System.currentTimeMillis()
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val localFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

        val arr = JSONArray()
        for (c in connections) {
            val obj = JSONObject()
            obj.put("flowKey", c.flowKey)
            obj.put("uid", c.uid)
            obj.put("appName", c.appName)
            obj.put("packageName", c.packageName)
            obj.put("protocol", c.protocol)
            obj.put("ip", c.host)
            obj.put("host", c.domain ?: JSONObject.NULL)
            obj.put("url", c.url.ifBlank { JSONObject.NULL })
            obj.put("httpMethod", c.httpMethod ?: JSONObject.NULL)
            obj.put("port", c.port)
            obj.put("state", c.state)
            obj.put("bytesUp", c.bytesUp)
            obj.put("bytesDown", c.bytesDown)
            obj.put("totalBytes", c.bytesUp + c.bytesDown)
            obj.put("startedAt", localFmt.format(Date(c.startedAt)))
            obj.put("startedAtMs", c.startedAt)
            obj.put("lastActiveAt", localFmt.format(Date(c.lastActiveAt)))
            obj.put("lastActiveAtMs", c.lastActiveAt)
            obj.put("error", c.error ?: JSONObject.NULL)
            arr.put(obj)
        }

        val root = JSONObject()
        root.put("app", "OwnNet")
        root.put("exportedAt", isoFmt.format(Date(now)))
        root.put("exportedAtMs", now)
        root.put("profile", selectedProfile.value?.name ?: "الكل")
        root.put("totalConnections", connections.size)
        root.put("connections", arr)
        return root.toString(2)
    }
}