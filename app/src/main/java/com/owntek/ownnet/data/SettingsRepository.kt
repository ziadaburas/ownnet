package com.owntek.ownnet.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore("settings")

enum class SpeedUnit { KB, MB, AUTO }
enum class SpeedMode { DOWNLOAD, UPLOAD, BOTH }
enum class SpeedSource { WIFI, MOBILE, HOTSPOT, BLUETOOTH }
enum class AppTypeFilter { ALL, USER, SYSTEM }
enum class AppSort { NAME, ALLOWED_FIRST, BLOCKED_FIRST }

data class Settings(
    val showSpeedNotification: Boolean = true,
    val showSpeedOnlyWhenConnected: Boolean = true,
    val updateIntervalMs: Int = 1000,
    val unit: SpeedUnit = SpeedUnit.AUTO,
    val mode: SpeedMode = SpeedMode.BOTH,
    val splitStatusBarSpeed: Boolean = false,
    val speedSources: Set<SpeedSource> = setOf(SpeedSource.WIFI, SpeedSource.MOBILE),
    val firewallEnabled: Boolean = true,
    val appTypeFilter: AppTypeFilter = AppTypeFilter.ALL,
    val appSort: AppSort = AppSort.NAME
)

class SettingsRepository(private val ctx: Context) {

    private object K {
        val show = booleanPreferencesKey("show_speed")
        val showOnlyWhenConnected = booleanPreferencesKey("show_speed_only_when_connected")
        val interval = intPreferencesKey("interval_ms")
        val unit = stringPreferencesKey("unit")
        val mode = stringPreferencesKey("mode")
        val splitStatusBar = booleanPreferencesKey("split_status_bar_speed")
        val speedSources = stringPreferencesKey("speed_sources")
        val firewallEnabled = booleanPreferencesKey("firewall_enabled")
        val appTypeFilter = stringPreferencesKey("app_type_filter")
        val appSort = stringPreferencesKey("app_sort")
    }

    val settings: Flow<Settings> = ctx.dataStore.data.map { p ->
        val rawSources = p[K.speedSources]
        val parsedSources: Set<SpeedSource> = if (rawSources == null) {
            setOf(SpeedSource.WIFI, SpeedSource.MOBILE)
        } else if (rawSources.isBlank()) {
            emptySet()
        } else {
            rawSources.split(",")
                .mapNotNull { token -> runCatching { SpeedSource.valueOf(token) }.getOrNull() }
                .toSet()
        }
        Settings(
            showSpeedNotification = p[K.show] ?: true,
            showSpeedOnlyWhenConnected = p[K.showOnlyWhenConnected] ?: true,
            updateIntervalMs = p[K.interval] ?: 1000,
            unit = runCatching { SpeedUnit.valueOf(p[K.unit] ?: "AUTO") }.getOrDefault(SpeedUnit.AUTO),
            mode = runCatching { SpeedMode.valueOf(p[K.mode] ?: "BOTH") }.getOrDefault(SpeedMode.BOTH),
            splitStatusBarSpeed = p[K.splitStatusBar] ?: false,
            speedSources = parsedSources,
            firewallEnabled = p[K.firewallEnabled] ?: true,
            appTypeFilter = runCatching { AppTypeFilter.valueOf(p[K.appTypeFilter] ?: "ALL") }.getOrDefault(AppTypeFilter.ALL),
            appSort = runCatching { AppSort.valueOf(p[K.appSort] ?: "NAME") }.getOrDefault(AppSort.NAME)
        )
    }

    suspend fun setShowSpeed(v: Boolean) = ctx.dataStore.edit { it[K.show] = v }
    suspend fun setShowOnlyWhenConnected(v: Boolean) = ctx.dataStore.edit { it[K.showOnlyWhenConnected] = v }
    suspend fun setInterval(v: Int) = ctx.dataStore.edit { it[K.interval] = v }
    suspend fun setUnit(v: SpeedUnit) = ctx.dataStore.edit { it[K.unit] = v.name }
    suspend fun setMode(v: SpeedMode) = ctx.dataStore.edit { it[K.mode] = v.name }
    suspend fun setSplitStatusBarSpeed(v: Boolean) = ctx.dataStore.edit { it[K.splitStatusBar] = v }
    suspend fun setSpeedSources(sources: Set<SpeedSource>) = ctx.dataStore.edit {
        it[K.speedSources] = sources.joinToString(",") { s -> s.name }
    }
    suspend fun setFirewallEnabled(v: Boolean) = ctx.dataStore.edit { it[K.firewallEnabled] = v }
    suspend fun setAppTypeFilter(v: AppTypeFilter) = ctx.dataStore.edit { it[K.appTypeFilter] = v.name }
    suspend fun setAppSort(v: AppSort) = ctx.dataStore.edit { it[K.appSort] = v.name }
}