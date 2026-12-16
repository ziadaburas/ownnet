package com.owntek.ownnet.tile

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.widget.Toast
import com.owntek.ownnet.R
import com.owntek.ownnet.data.ProfileEntity

/**
 * يدير اختصارات لوحة الإشعارات الديناميكية الخاصة بالبروفايلات (حتى 8 بروفايلات).
 * عند إنشاء بروفايل جديد يتم تفعيل فتحة (Slot) مخصصة له باسمه، وعند حذفه يتم تعطيلها تلقائياً.
 */
object ProfileTileManager {

    const val MAX_SLOTS = 8
    private const val PREFS_NAME = "profile_tile_slots"
    private fun slotKey(slot: Int) = "slot_$slot"
    private fun slotNameKey(slot: Int) = "slot_name_$slot"

    fun slotClassName(slot: Int): String = "com.owntek.ownnet.tile.ProfileTileSlot${slot}Service"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getProfileIdForSlot(context: Context, slot: Int): Long? {
        val id = prefs(context).getLong(slotKey(slot), -1L)
        return if (id > 0L) id else null
    }

    fun getProfileNameForSlot(context: Context, slot: Int): String? {
        return prefs(context).getString(slotNameKey(slot), null)
    }

    fun getSlotForProfile(context: Context, profileId: Long): Int? {
        val p = prefs(context)
        for (slot in 1..MAX_SLOTS) {
            if (p.getLong(slotKey(slot), -1L) == profileId) return slot
        }
        return null
    }

    fun assignedSlots(context: Context): List<Int> {
        val p = prefs(context)
        return (1..MAX_SLOTS).filter { p.getLong(slotKey(it), -1L) > 0L }
    }

    /**
     * يزامن فتحات الاختصارات مع قائمة البروفايلات الحالية بشكل مستقر
     * (يحافظ على نفس الفتحة لكل بروفايل قائم ويفعّل الفتحات المستخدمة ويعطّل الفارغة).
     */
    @Synchronized
    fun sync(context: Context, profiles: List<ProfileEntity>) {
        val appCtx = context.applicationContext
        val p = prefs(appCtx)
        val validIds = profiles.map { it.id }.toSet()

        val slotToProfile = mutableMapOf<Int, Long>()
        for (slot in 1..MAX_SLOTS) {
            val existingId = p.getLong(slotKey(slot), -1L)
            if (existingId > 0L && existingId in validIds && existingId !in slotToProfile.values) {
                slotToProfile[slot] = existingId
            }
        }

        val assignedProfileIds = slotToProfile.values.toMutableSet()
        for (profile in profiles) {
            if (profile.id in assignedProfileIds) continue
            val freeSlot = (1..MAX_SLOTS).firstOrNull { it !in slotToProfile } ?: break
            slotToProfile[freeSlot] = profile.id
            assignedProfileIds.add(profile.id)
        }

        val nameById = profiles.associate { it.id to it.name }
        val editor = p.edit()
        for (slot in 1..MAX_SLOTS) {
            val assigned = slotToProfile[slot]
            if (assigned != null) {
                editor.putLong(slotKey(slot), assigned)
                nameById[assigned]?.let { editor.putString(slotNameKey(slot), it) }
            } else {
                editor.remove(slotKey(slot))
                editor.remove(slotNameKey(slot))
            }
        }
        editor.commit()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val pm = appCtx.packageManager
            for (slot in 1..MAX_SLOTS) {
                val component = ComponentName(appCtx, slotClassName(slot))
                val shouldEnable = slot in slotToProfile
                val desiredState = if (shouldEnable) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
                runCatching {
                    if (pm.getComponentEnabledSetting(component) != desiredState) {
                        pm.setComponentEnabledSetting(
                            component,
                            desiredState,
                            PackageManager.DONT_KILL_APP
                        )
                    }
                    if (shouldEnable) {
                        TileService.requestListeningState(appCtx, component)
                    }
                }
            }
        }
        TileUpdater.requestVpnTileUpdate(appCtx)
    }

    /**
     * يطلب من النظام (Android 13+) إضافة اختصار البروفايل مباشرة إلى لوحة الإشعارات،
     * أو يعرض إرشاداً واضحاً على الإصدارات الأقدم.
     */
    fun requestAddProfileTile(context: Context, profile: ProfileEntity, allProfiles: List<ProfileEntity>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        if (getSlotForProfile(context, profile.id) == null) {
            sync(context, allProfiles)
        }
        val slot = getSlotForProfile(context, profile.id)
        if (slot == null) {
            Toast.makeText(
                context,
                "الحد الأقصى لاختصارات البروفايلات في لوحة الإشعارات هو $MAX_SLOTS",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestAddTileWithRetry(context, slot, profile.name, retriesLeft = 1)
        } else {
            Toast.makeText(
                context,
                "اسحب لوحة الإشعارات ← تعديل ← أضف «بروفايل $slot» وسيظهر باسم «${profile.name}»",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun requestAddTileWithRetry(
        context: Context,
        slot: Int,
        profileName: String,
        retriesLeft: Int
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val sbm = context.getSystemService(StatusBarManager::class.java) ?: return
        val component = ComponentName(context, slotClassName(slot))
        sbm.requestAddTileService(
            component,
            profileName,
            Icon.createWithResource(context, R.drawable.ic_tile_vpn),
            context.mainExecutor
        ) { resultCode ->
            when (resultCode) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> {
                    runCatching {
                        TileService.requestListeningState(context.applicationContext, component)
                    }
                    Toast.makeText(
                        context,
                        "تمت إضافة اختصار «$profileName» إلى لوحة الإشعارات",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> {
                    runCatching {
                        TileService.requestListeningState(context.applicationContext, component)
                    }
                    Toast.makeText(
                        context,
                        "اختصار «$profileName» مضاف بالفعل في لوحة الإشعارات",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                StatusBarManager.TILE_ADD_REQUEST_ERROR_BAD_COMPONENT,
                StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS,
                StatusBarManager.TILE_ADD_REQUEST_ERROR_APP_NOT_IN_FOREGROUND -> {
                    if (retriesLeft > 0) {
                        Handler(Looper.getMainLooper()).postDelayed({
                            requestAddTileWithRetry(context, slot, profileName, retriesLeft - 1)
                        }, 450L)
                    } else {
                        Toast.makeText(
                            context,
                            "اضغط زر الإضافة مرة أخرى أو أضف «بروفايل $slot» من تعديل لوحة الإشعارات وسيظهر باسم «$profileName»",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> {
                    // ألغى المستخدم نافذة الإضافة
                }
                else -> {
                    Toast.makeText(
                        context,
                        "أضف «بروفايل $slot» من تعديل لوحة الإشعارات وسيظهر مباشرة باسم «$profileName»",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
}
