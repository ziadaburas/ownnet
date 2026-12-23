package com.owntek.ownnet.tile

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.TileService

/**
 * أداة آمنة لتحديث حالة اختصارات لوحة الإشعارات (Quick Settings Tiles)
 * متوافقة مع minSdk 21 بحيث لا تُحمّل فئات TileService على الإصدارات الأقدم من Android 7.
 */
object TileUpdater {

    private const val VPN_TILE_CLASS = "com.owntek.ownnet.tile.VpnTileService"
    private const val SPEED_TILE_CLASS = "com.owntek.ownnet.tile.SpeedTileService"
    private const val GAME_TILE_CLASS = "com.owntek.ownnet.tile.GameModeTileService"

    fun requestVpnTileUpdate(context: Context) {
        requestTileUpdate(context, VPN_TILE_CLASS)
    }

    fun requestGameTileUpdate(context: Context) {
        requestTileUpdate(context, GAME_TILE_CLASS)
    }

    fun requestAllVpnTilesUpdate(context: Context) {
        requestTileUpdate(context, VPN_TILE_CLASS)
        requestTileUpdate(context, GAME_TILE_CLASS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            for (slot in ProfileTileManager.assignedSlots(context)) {
                requestTileUpdate(context, ProfileTileManager.slotClassName(slot))
            }
        }
    }

    fun requestSpeedTileUpdate(context: Context) {
        requestTileUpdate(context, SPEED_TILE_CLASS)
    }

    private fun requestTileUpdate(context: Context, serviceClassName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val appCtx = context.applicationContext
            runCatching {
                TileService.requestListeningState(
                    appCtx,
                    ComponentName(appCtx, serviceClassName)
                )
            }
        }
    }
}
