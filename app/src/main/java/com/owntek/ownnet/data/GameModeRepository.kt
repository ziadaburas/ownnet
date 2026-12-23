package com.owntek.ownnet.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class GameIsolationMode {
    SMART_SQUEEZE, // خنق ذكي للخلفية (يبقي الرسائل النصية الخفيفة ويمنع أي تضخم طابور أو دمج وهمي)
    STRICT_BLOCK   // عزل كامل (قطع الإنترنت عن كل البرامج غير الألعاب المختارة أثناء اللعب)
}

enum class GameListFilter {
    GAMES_AND_SELECTED,
    SELECTED_ONLY,
    ALL_APPS
}

data class GameModeSettings(
    val enabled: Boolean = false,
    val showNotification: Boolean = false,
    val isolationMode: GameIsolationMode = GameIsolationMode.SMART_SQUEEZE,
    val lowLatencyWifi: Boolean = true,
    val blockBackgroundQuic: Boolean = true,
    val autoDetectForegroundGame: Boolean = false,
    val probeHost: String = "1.1.1.1",
    val listFilter: GameListFilter = GameListFilter.GAMES_AND_SELECTED,
    val selectedGames: Set<String> = emptySet()
) {
    companion object {
        /** أشهر الألعاب التنافسية على أندرويد لاكتشافها تلقائياً حتى لو لم يصنّفها المتجر كفئة GAME. */
        val DEFAULT_KNOWN_GAMES = setOf(
            "com.tencent.ig",                      // PUBG Mobile Global
            "com.pubg.krmobile",                   // PUBG Mobile KR
            "com.vng.pubgmobile",                  // PUBG Mobile VN
            "com.rekoo.pubgm",                     // PUBG Mobile TW
            "com.pubg.imobile",                    // BGMI
            "com.tencent.iglite",                  // PUBG Mobile Lite
            "com.dts.freefireth",                  // Free Fire
            "com.dts.freefiremax",                 // Free Fire MAX
            "com.activision.callofduty.shooter",   // Call of Duty Mobile
            "com.activision.callofduty.warzone",   // Warzone Mobile
            "com.mobile.legends",                  // Mobile Legends
            "com.supercell.brawlstars",            // Brawl Stars
            "com.supercell.clashroyale",           // Clash Royale
            "com.supercell.clashofclans",          // Clash of Clans
            "com.konami.pesam",                    // eFootball
            "com.ea.gp.fifamobile",                // EA Sports FC Mobile
            "com.miHoYo.GenshinImpact",            // Genshin Impact
            "com.HoYoverse.hkrpgoversea",          // Honkai: Star Rail
            "com.epicgames.fortnite",              // Fortnite
            "com.roblox.client",                   // Roblox
            "com.riotgames.league.wildrift",       // League of Legends: Wild Rift
            "com.riotgames.league.teamfighttactics",
            "com.garena.game.codm",                // CODM Garena
            "com.proximabeta.mf.uamo",             // Arena Breakout
            "com.farlightgames.samo.gp",           // Farlight 84
            "com.netease.newspike",                // Blood Strike
            "com.levelinfinite.sgameGlobal"        // Honor of Kings
        )
    }
}

/**
 * مستودع إعدادات «وضع الألعاب» (محفوظ محلياً في SharedPreferences ومشترك فورياً بين الواجهة والإشعار وخدمة VPN).
 */
object GameModeRepository {

    private const val PREFS_NAME = "game_mode_prefs"
    private const val KEY_INITIALIZED_GAMES = "initialized_games"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SHOW_NOTIF = "show_notif"
    private const val KEY_ISOLATION_MODE = "isolation_mode"
    private const val KEY_LOW_LATENCY_WIFI = "low_latency_wifi"
    private const val KEY_BLOCK_BG_QUIC = "block_bg_quic"
    private const val KEY_AUTO_DETECT = "auto_detect"
    private const val KEY_PROBE_HOST = "probe_host"
    private const val KEY_LIST_FILTER = "list_filter"
    private const val KEY_SELECTED_GAMES = "selected_games"

    private val _state = MutableStateFlow<GameModeSettings?>(null)

    fun state(context: Context): StateFlow<GameModeSettings> {
        ensureLoaded(context)
        @Suppress("UNCHECKED_CAST")
        return _state as StateFlow<GameModeSettings>
    }

    @Synchronized
    fun load(context: Context): GameModeSettings {
        val current = _state.value
        if (current != null) return current

        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val alreadyInitialized = prefs.getBoolean(KEY_INITIALIZED_GAMES, false)
        val savedSet = prefs.getStringSet(KEY_SELECTED_GAMES, null)
        val initialGames = if (!alreadyInitialized || savedSet == null) {
            val detected = detectInstalledGames(appCtx)
            prefs.edit()
                .putBoolean(KEY_INITIALIZED_GAMES, true)
                .putStringSet(KEY_SELECTED_GAMES, ArrayList(detected).toSet())
                .apply()
            detected
        } else {
            HashSet(savedSet)
        }

        val loaded = GameModeSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            showNotification = prefs.getBoolean(KEY_SHOW_NOTIF, false),
            isolationMode = runCatching {
                GameIsolationMode.valueOf(
                    prefs.getString(KEY_ISOLATION_MODE, GameIsolationMode.SMART_SQUEEZE.name)
                        ?: GameIsolationMode.SMART_SQUEEZE.name
                )
            }.getOrDefault(GameIsolationMode.SMART_SQUEEZE),
            lowLatencyWifi = prefs.getBoolean(KEY_LOW_LATENCY_WIFI, true),
            blockBackgroundQuic = prefs.getBoolean(KEY_BLOCK_BG_QUIC, true),
            autoDetectForegroundGame = prefs.getBoolean(KEY_AUTO_DETECT, false),
            probeHost = prefs.getString(KEY_PROBE_HOST, "1.1.1.1") ?: "1.1.1.1",
            listFilter = runCatching {
                GameListFilter.valueOf(
                    prefs.getString(KEY_LIST_FILTER, GameListFilter.GAMES_AND_SELECTED.name)
                        ?: GameListFilter.GAMES_AND_SELECTED.name
                )
            }.getOrDefault(GameListFilter.GAMES_AND_SELECTED),
            selectedGames = initialGames - appCtx.packageName
        )
        _state.value = loaded
        return loaded
    }

    private fun ensureLoaded(context: Context) {
        if (_state.value == null) load(context)
    }

    @Synchronized
    fun update(context: Context, transform: (GameModeSettings) -> GameModeSettings): GameModeSettings {
        val appCtx = context.applicationContext
        val rawNext = transform(load(appCtx))
        val next = rawNext.copy(selectedGames = rawNext.selectedGames - appCtx.packageName)
        _state.value = next

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_INITIALIZED_GAMES, true)
            .putBoolean(KEY_ENABLED, next.enabled)
            .putBoolean(KEY_SHOW_NOTIF, next.showNotification)
            .putString(KEY_ISOLATION_MODE, next.isolationMode.name)
            .putBoolean(KEY_LOW_LATENCY_WIFI, next.lowLatencyWifi)
            .putBoolean(KEY_BLOCK_BG_QUIC, next.blockBackgroundQuic)
            .putBoolean(KEY_AUTO_DETECT, next.autoDetectForegroundGame)
            .putString(KEY_PROBE_HOST, next.probeHost)
            .putString(KEY_LIST_FILTER, next.listFilter.name)
            .putStringSet(KEY_SELECTED_GAMES, HashSet(next.selectedGames))
            .apply()
        return next
    }

    fun isGameAppInfo(ai: ApplicationInfo, ownPackageName: String): Boolean {
        if (ai.packageName == ownPackageName) return false
        if (ai.packageName in GameModeSettings.DEFAULT_KNOWN_GAMES) return true
        val isCategoryGame = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            ai.category == ApplicationInfo.CATEGORY_GAME
        @Suppress("DEPRECATION")
        val isLegacyFlag = (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        return isCategoryGame || isLegacyFlag
    }

    /** يكتشف جميع الألعاب المثبتة على الهاتف تلقائياً. */
    fun detectInstalledGames(context: Context): Set<String> {
        val pm = context.packageManager
        val ownPkg = context.packageName
        val apps = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        val found = HashSet<String>()
        for (ai in apps) {
            if (isGameAppInfo(ai, ownPkg)) {
                found.add(ai.packageName)
            }
        }
        return found
    }

    /** يحوّل حزم الألعاب المختارة إلى مجموعة UIDs سريعة للمقارنة داخل محرك الشبكة. */
    fun resolveUids(context: Context, packages: Set<String>): Set<Int> {
        if (packages.isEmpty()) return emptySet()
        val pm = context.packageManager
        val out = HashSet<Int>(packages.size)
        for (pkg in packages) {
            val uid = runCatching {
                pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES).uid
            }.recoverCatching {
                pm.getApplicationInfo(pkg, 0).uid
            }.getOrDefault(-1)
            if (uid > 0) out.add(uid)
        }
        return out
    }
}
