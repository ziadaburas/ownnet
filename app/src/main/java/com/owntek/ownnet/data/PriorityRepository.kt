package com.owntek.ownnet.data

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

enum class PriorityAppSort {
    PRIORITY_DESC,
    PRIORITY_ASC,
    NAME_ASC,
    NAME_DESC
}

data class PrioritySettings(
    val enabled: Boolean = true,
    val priorities: Map<String, Int> = emptyMap(), // packageName -> 1..10 (الافتراضي 0 لا يُخزن)
    val showSystemApps: Boolean = false,
    val sort: PriorityAppSort = PriorityAppSort.PRIORITY_DESC
) {
    fun priorityFor(packageName: String): Int =
        (priorities[packageName] ?: 0).coerceIn(MIN_PRIORITY, MAX_PRIORITY)

    val prioritizedCount: Int get() = priorities.count { it.value > 0 }

    companion object {
        const val MIN_PRIORITY = 0
        const val MAX_PRIORITY = 10
    }
}

/**
 * مستودع إعدادات أولوية التطبيقات (0..10، الافتراضي 0 لكل التطبيقات).
 */
object PriorityRepository {

    private const val PREFS_NAME = "app_priority_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PRIORITIES_JSON = "priorities_json"
    private const val KEY_SHOW_SYSTEM = "show_system_apps"
    private const val KEY_SORT = "sort"

    private val _state = MutableStateFlow<PrioritySettings?>(null)

    fun state(context: Context): StateFlow<PrioritySettings> {
        ensureLoaded(context)
        @Suppress("UNCHECKED_CAST")
        return _state as StateFlow<PrioritySettings>
    }

    @Synchronized
    fun load(context: Context): PrioritySettings {
        val existing = _state.value
        if (existing != null) return existing
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val map = mutableMapOf<String, Int>()
        val rawJson = prefs.getString(KEY_PRIORITIES_JSON, null)
        if (!rawJson.isNullOrBlank()) {
            runCatching {
                val obj = JSONObject(rawJson)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val pkg = keys.next()
                    val v = obj.optInt(pkg, 0).coerceIn(PrioritySettings.MIN_PRIORITY, PrioritySettings.MAX_PRIORITY)
                    if (v > 0) map[pkg] = v
                }
            }
        }
        val loaded = PrioritySettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            priorities = map,
            showSystemApps = prefs.getBoolean(KEY_SHOW_SYSTEM, false),
            sort = runCatching {
                PriorityAppSort.valueOf(prefs.getString(KEY_SORT, PriorityAppSort.PRIORITY_DESC.name) ?: PriorityAppSort.PRIORITY_DESC.name)
            }.getOrDefault(PriorityAppSort.PRIORITY_DESC)
        )
        _state.value = loaded
        return loaded
    }

    private fun ensureLoaded(context: Context) {
        if (_state.value == null) load(context)
    }

    @Synchronized
    fun update(context: Context, transform: (PrioritySettings) -> PrioritySettings): PrioritySettings {
        val nextRaw = transform(load(context))
        val cleanedMap = nextRaw.priorities
            .mapValues { it.value.coerceIn(PrioritySettings.MIN_PRIORITY, PrioritySettings.MAX_PRIORITY) }
            .filterValues { it > 0 }
        val next = nextRaw.copy(priorities = cleanedMap)
        _state.value = next

        val obj = JSONObject()
        cleanedMap.forEach { (pkg, prio) -> obj.put(pkg, prio) }

        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putString(KEY_PRIORITIES_JSON, obj.toString())
            .putBoolean(KEY_SHOW_SYSTEM, next.showSystemApps)
            .putString(KEY_SORT, next.sort.name)
            .apply()
        return next
    }

    /** يحول خريطة أولويات الحزم إلى خريطة سريعة (uid -> priority 1..10) لاستخدامها في محرك VPN. */
    fun resolveUidPriorities(context: Context, priorities: Map<String, Int>): Map<Int, Int> {
        if (priorities.isEmpty()) return emptyMap()
        val pm = context.packageManager
        val result = HashMap<Int, Int>(priorities.size)
        for ((pkg, prio) in priorities) {
            if (prio <= 0) continue
            val uid = runCatching {
                pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES).uid
            }.recoverCatching {
                pm.getApplicationInfo(pkg, 0).uid
            }.getOrDefault(-1)
            if (uid > 0) {
                // إذا اشتركت حزمتان في نفس الـ UID نأخذ الأولوية الأعلى
                val prev = result[uid] ?: 0
                if (prio > prev) result[uid] = prio
            }
        }
        return result
    }
}
