package com.owntek.ownnet.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.owntek.ownnet.R
import com.owntek.ownnet.data.SpeedMode
import com.owntek.ownnet.data.SpeedSource
import com.owntek.ownnet.data.SpeedUnit
import com.owntek.ownnet.tile.ProfileTileManager
import com.owntek.ownnet.ui.theme.BurgundyHeroCard
import com.owntek.ownnet.ui.theme.ClassicCard
import com.owntek.ownnet.ui.theme.ClassicIconBadge
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.ui.theme.ownNetSwitchColors
import com.owntek.ownnet.util.ArabicLocale
import java.util.Locale

// ============ شاشة الإشعارات: مراقب سرعة الإنترنت وشريط الحالة واختصارات لوحة الإشعارات ============

private val ColorDownload = OwnNetColors.EmeraldActive
private val ColorUpload = OwnNetColors.SteelWifi

@Composable
fun NotificationsScreen(vm: SettingsViewModel = viewModel()) {
    val ctx = LocalContext.current
    val s by vm.settings.collectAsState()
    val profiles by vm.profiles.collectAsState()
    val liveDown by vm.liveDownSpeed.collectAsState()
    val liveUp by vm.liveUpSpeed.collectAsState()
    val speedRunning by vm.speedRunning.collectAsState()
    val speedVisible by vm.speedNotificationVisible.collectAsState()
    val sessionDown by vm.sessionDownBytes.collectAsState()
    val sessionUp by vm.sessionUpBytes.collectAsState()
    val vpnDown by vm.totalDown.collectAsState()
    val vpnUp by vm.totalUp.collectAsState()

    val displaySessionDown = maxOf(sessionDown, vpnDown)
    val displaySessionUp = maxOf(sessionUp, vpnUp)
    val allSourcesChecked = s.speedSources.containsAll(SpeedSource.entries)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {

        // 1) بطاقة لوحة السرعة الحية وإشعار شريط الحالة
        item {
            BurgundyHeroCard(
                modifier = Modifier.fillMaxWidth(),
                active = speedRunning
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClassicIconBadge(
                            icon = Icons.Filled.Speed,
                            active = speedRunning,
                            size = 42.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "مراقب سرعة الإنترنت",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = OwnNetColors.SilverBright
                            )
                            val statusText = when {
                                !speedRunning -> "متوقف حالياً"
                                speedVisible -> "نشط في شريط الحالة"
                                else -> "في انتظار الاتصال بالإنترنت..."
                            }
                            val statusColor = when {
                                !speedRunning -> OwnNetColors.SilverMuted
                                speedVisible -> ColorDownload
                                else -> OwnNetColors.AmberGold
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = statusColor
                            )
                        }
                        Switch(
                            checked = s.showSpeedNotification,
                            onCheckedChange = { vm.setShow(it) },
                            colors = ownNetSwitchColors()
                        )
                    }

                    // مربعا سرعة التنزيل والرفع المباشرة
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SpeedMetricTile(
                            modifier = Modifier.weight(1f),
                            label = "التنزيل",
                            value = formatLiveSpeed(liveDown, s.unit),
                            icon = Icons.Filled.ArrowDownward,
                            accent = ColorDownload
                        )
                        SpeedMetricTile(
                            modifier = Modifier.weight(1f),
                            label = "الرفع",
                            value = formatLiveSpeed(liveUp, s.unit),
                            icon = Icons.Filled.ArrowUpward,
                            accent = ColorUpload
                        )
                    }

                    HorizontalDivider(color = OwnNetColors.CharcoalBorder.copy(alpha = 0.7f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "إجمالي الجلسة",
                            style = MaterialTheme.typography.labelMedium,
                            color = OwnNetColors.SilverMuted
                        )
                        Text(
                            text = "${ArabicLocale.ltr("↓ ${fmtBytes(displaySessionDown)}")}   •   ${ArabicLocale.ltr("↑ ${fmtBytes(displaySessionUp)}")}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = OwnNetColors.SilverBright
                        )
                    }
                }
            }
        }

        // 2) خيار عرض السرعة عند الاتصال بالإنترنت فقط أو عرضها دائماً
        item {
            ClassicCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClassicIconBadge(
                        icon = Icons.Filled.Wifi,
                        active = s.showSpeedOnlyWhenConnected,
                        size = 38.dp
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "العرض عند الاتصال بالإنترنت فقط",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = OwnNetColors.SilverBright
                        )
                        Text(
                            text = if (s.showSpeedOnlyWhenConnected) {
                                "تظهر السرعة فقط عند الاتصال بالواي فاي أو بيانات الجوال وتختفي عند انقطاع الاتصال."
                            } else {
                                "تُعرض السرعة في شريط الحالة دائماً حتى بدون اتصال بالإنترنت."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = s.showSpeedOnlyWhenConnected,
                        onCheckedChange = vm::setShowOnlyWhenConnected,
                        colors = ownNetSwitchColors()
                    )
                }
            }
        }

        // 3) بطاقة مصادر قياس السرعة (واي فاي / بيانات الجوال / نقطة الاتصال / البلوتوث / الكل)
        item {
            ClassicCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.NetworkCheck,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "مصادر قياس السرعة",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = "احسب السرعة للشبكات المحددة فقط لتجنب التداخل عند الإرسال عبر البلوتوث أو نقطة الاتصال.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // زر تحديد الكل
                    SourceCheckboxTile(
                        label = "الكل (جميع الشبكات)",
                        icon = Icons.Filled.DoneAll,
                        checked = allSourcesChecked,
                        onToggle = vm::toggleAllSpeedSources,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // شبكة المصادر (صفّان × عمودان)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SourceCheckboxTile(
                            label = "واي فاي",
                            icon = Icons.Filled.Wifi,
                            checked = SpeedSource.WIFI in s.speedSources,
                            onToggle = { vm.toggleSpeedSource(SpeedSource.WIFI) },
                            modifier = Modifier.weight(1f)
                        )
                        SourceCheckboxTile(
                            label = "بيانات الجوال",
                            icon = Icons.Filled.SignalCellularAlt,
                            checked = SpeedSource.MOBILE in s.speedSources,
                            onToggle = { vm.toggleSpeedSource(SpeedSource.MOBILE) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SourceCheckboxTile(
                            label = "نقطة الاتصال",
                            icon = Icons.Filled.WifiTethering,
                            checked = SpeedSource.HOTSPOT in s.speedSources,
                            onToggle = { vm.toggleSpeedSource(SpeedSource.HOTSPOT) },
                            modifier = Modifier.weight(1f)
                        )
                        SourceCheckboxTile(
                            label = "البلوتوث",
                            icon = Icons.Filled.Bluetooth,
                            checked = SpeedSource.BLUETOOTH in s.speedSources,
                            onToggle = { vm.toggleSpeedSource(SpeedSource.BLUETOOTH) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 3) بطاقة تخصيص عرض السرعة وأيقونة شريط الحالة
        item {
            ClassicCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "إعدادات عرض السرعة",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Text("وحدة العرض", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SpeedUnit.entries.forEach { u ->
                            FilterChip(
                                selected = s.unit == u,
                                onClick = { vm.setUnit(u) },
                                label = {
                                    Text(
                                        when (u) {
                                            SpeedUnit.KB -> ArabicLocale.ltr("KB/s")
                                            SpeedUnit.MB -> ArabicLocale.ltr("MB/s")
                                            SpeedUnit.AUTO -> "تلقائي"
                                        }
                                    )
                                }
                            )
                        }
                    }

                    Text("ما يُعرض في شريط الحالة", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SpeedMode.entries.forEach { m ->
                            FilterChip(
                                selected = s.mode == m,
                                onClick = { vm.setMode(m) },
                                label = {
                                    Text(
                                        when (m) {
                                            SpeedMode.DOWNLOAD -> "تحميل ↓"
                                            SpeedMode.UPLOAD -> "رفع ↑"
                                            SpeedMode.BOTH -> "الاثنان"
                                        }
                                    )
                                }
                            )
                        }
                    }

                    // خيار فصل سرعة الرفع والتحميل في أيقونة شريط الحالة
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "فصل الرفع والتحميل في أيقونة شريط الحالة",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                val modeHint = when {
                                    s.mode == SpeedMode.DOWNLOAD ->
                                        "تُعرض سرعة التحميل في الأيقونة مع سهم ↓ للتمييز"
                                    s.mode == SpeedMode.UPLOAD ->
                                        "تُعرض سرعة الرفع في الأيقونة مع سهم ↑ للتمييز"
                                    s.splitStatusBarSpeed ->
                                        "الأيقونة مقسّمة: التحميل (↓) بالأعلى والرفع (↑) بالأسفل"
                                    else ->
                                        "تُعرض السرعة الإجمالية (تحميل+رفع) بدون سهم"
                                }
                                Text(
                                    text = modeHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = s.splitStatusBarSpeed,
                                onCheckedChange = vm::setSplitStatusBarSpeed,
                                enabled = s.mode == SpeedMode.BOTH,
                                colors = ownNetSwitchColors()
                            )
                        }
                    }

                    // حقل المدة الزمنية (أرقام فقط)
                    var intervalText by remember { mutableStateOf(s.updateIntervalMs.toString()) }
                    LaunchedEffect(s.updateIntervalMs) {
                        if (intervalText.toIntOrNull() != s.updateIntervalMs) {
                            intervalText = s.updateIntervalMs.toString()
                        }
                    }
                    OutlinedTextField(
                        value = intervalText,
                        onValueChange = { input ->
                            val digitsOnly = input.mapNotNull { ch ->
                                when (ch) {
                                    in '0'..'9' -> ch
                                    in '٠'..'٩' -> ('0' + (ch - '٠'))
                                    else -> null
                                }
                            }.joinToString("").take(6)
                            intervalText = digitsOnly
                            val parsed = digitsOnly.toIntOrNull()
                            if (parsed != null && parsed > 0) {
                                vm.setInterval(parsed)
                            }
                        },
                        label = { Text("فترة التحديث (مللي ثانية)") },
                        suffix = { Text("م.ث") },
                        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // 4) بطاقة اختصارات لوحة الإشعارات السريعة
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            item {
                ClassicCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Widgets,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "اختصارات لوحة الإشعارات",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = "أضف اختصار خدمة VPN واختصار سرعة النت إلى الإعدادات السريعة لتشغيلهما بضغطة واحدة.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        requestAddQsTile(
                                            ctx,
                                            "com.owntek.ownnet.tile.VpnTileService",
                                            R.string.vpn_tile_label,
                                            R.drawable.ic_tile_vpn
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("إضافة VPN")
                                }
                                OutlinedButton(
                                    onClick = {
                                        requestAddQsTile(
                                            ctx,
                                            "com.owntek.ownnet.tile.SpeedTileService",
                                            R.string.speed_tile_label,
                                            R.drawable.ic_tile_speed
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("إضافة سرعة النت")
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    requestAddQsTile(
                                        ctx,
                                        "com.owntek.ownnet.tile.GameModeTileService",
                                        R.string.game_tile_label,
                                        R.drawable.ic_tile_game
                                    )
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("إضافة وضع الألعاب")
                            }
                            if (profiles.isNotEmpty()) {
                                Text(
                                    text = "اختصارات البروفايلات (تشغّل VPN + الحظر + البروفايل):",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(profiles, key = { it.id }) { p ->
                                        AssistChip(
                                            onClick = {
                                                ProfileTileManager.requestAddProfileTile(ctx, p, profiles)
                                            },
                                            label = { Text("+ ${p.name}") }
                                        )
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = "اسحب لوحة الإشعارات للأسفل ثم اضغط تعديل (أيقونة القلم) واسحب اختصار «خدمة VPN» و«سرعة النت» أو اختصارات البروفايلات إلى الأعلى.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedMetricTile(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    icon: ImageVector,
    accent: Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.09f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.22f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = ArabicLocale.ltr(value),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SourceCheckboxTile(
    label: String,
    icon: ImageVector,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = if (checked) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }
    val borderColor = if (checked) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = { onToggle() },
                modifier = Modifier.size(32.dp)
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatLiveSpeed(bytesPerSec: Long, unit: SpeedUnit): String {
    val kb = bytesPerSec / 1024.0
    return when (unit) {
        SpeedUnit.KB -> String.format(Locale.US, "%.0f KB/s", kb)
        SpeedUnit.MB -> String.format(Locale.US, "%.2f MB/s", kb / 1024.0)
        SpeedUnit.AUTO -> when {
            kb >= 1024.0 -> String.format(Locale.US, "%.1f MB/s", kb / 1024.0)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB/s", kb)
            bytesPerSec > 0 -> "$bytesPerSec B/s"
            else -> "0 KB/s"
        }
    }
}

private fun requestAddQsTile(
    context: Context,
    serviceClassName: String,
    labelRes: Int,
    iconRes: Int
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val statusBarManager = context.getSystemService(StatusBarManager::class.java) ?: return
    statusBarManager.requestAddTileService(
        ComponentName(context, serviceClassName),
        context.getString(labelRes),
        Icon.createWithResource(context, iconRes),
        context.mainExecutor
    ) { resultCode ->
        val msg = when (resultCode) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "تمت إضافة الاختصار إلى لوحة الإشعارات"
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "الاختصار مضاف بالفعل في لوحة الإشعارات"
            else -> null
        }
        if (msg != null) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }
}
