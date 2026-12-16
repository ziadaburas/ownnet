package com.owntek.ownnet.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * بروفايل خاص بصفحة مراقبة الاتصالات (مستقل تماماً عن بروفايلات حظر VPN ولا يظهر في لوحة الإشعارات).
 */
data class ConnectionProfile(
    val id: Long,
    val name: String,
    val packageNames: Set<String>
)

class ConnectionProfileRepository(context: Context) {

    companion object {
        private const val PREFS_NAME = "connection_profiles_prefs"
        private const val KEY_PROFILES = "profiles_json"
        private const val KEY_SELECTED_ID = "selected_profile_id"
        private const val KEY_STATES = "selected_states"
        private const val KEY_SORT = "selected_sort"

        val ALL_STATES = setOf("ACTIVE", "FINISHED", "ERROR")
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadProfiles(): List<ConnectionProfile> {
        val raw = prefs.getString(KEY_PROFILES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val id = obj.getLong("id")
                    val name = obj.getString("name")
                    val pkgsArr = obj.optJSONArray("packages") ?: JSONArray()
                    val pkgs = buildSet {
                        for (j in 0 until pkgsArr.length()) {
                            add(pkgsArr.getString(j))
                        }
                    }
                    add(ConnectionProfile(id, name, pkgs))
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveProfiles(profiles: List<ConnectionProfile>) {
        val arr = JSONArray()
        profiles.forEach { p ->
            val obj = JSONObject()
            obj.put("id", p.id)
            obj.put("name", p.name)
            val pkgsArr = JSONArray()
            p.packageNames.forEach { pkgsArr.put(it) }
            obj.put("packages", pkgsArr)
            arr.put(obj)
        }
        prefs.edit().putString(KEY_PROFILES, arr.toString()).apply()
    }

    fun loadSelectedProfileId(): Long? {
        val id = prefs.getLong(KEY_SELECTED_ID, -1L)
        return if (id > 0L) id else null
    }

    fun saveSelectedProfileId(id: Long?) {
        prefs.edit().putLong(KEY_SELECTED_ID, id ?: -1L).apply()
    }

    fun loadSelectedStates(): Set<String> {
        val saved = prefs.getStringSet(KEY_STATES, null) ?: return ALL_STATES
        return saved.toSet()
    }

    fun saveSelectedStates(states: Set<String>) {
        prefs.edit().putStringSet(KEY_STATES, states).apply()
    }

    fun loadSort(): String = prefs.getString(KEY_SORT, "TIME_DESC") ?: "TIME_DESC"

    fun saveSort(sortName: String) {
        prefs.edit().putString(KEY_SORT, sortName).apply()
    }
}
